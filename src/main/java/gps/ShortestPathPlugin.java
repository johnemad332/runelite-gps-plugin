package gps;

import com.google.common.collect.ImmutableListMultimap;
import com.google.gson.*;
import com.google.inject.*;
import gps.leagues.*;
import gps.pathfinder.*;
import java.awt.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.api.gameval.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.callback.*;
import net.runelite.client.config.*;
import net.runelite.client.eventbus.*;
import net.runelite.client.events.*;
import net.runelite.client.game.*;
import net.runelite.client.input.*;
import net.runelite.client.plugins.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.worldmap.*;
import gps.transport.*;
import net.runelite.client.util.*;

import static gps.WorldPointUtil.*;
import gps.HostedHouseVisit.Kind;

@Slf4j @SuppressWarnings("SameParameterValue")
// configName is REQUIRED here: without it RuneLite keys the on/off state by the class's simple
// name, and the original Shortest Path plugin's main class has the same one — the two plugins
// were reading and writing each other's enabled state (a disabled Shortest Path read as enabled
// while GPS was on, and toggling one toggled the other's stored state).
@PluginDescriptor(name = "GPS", configName = "GpsPlugin", description = "Turn-by-turn navigation for Gielinor:<br>" +
    "live directions with ETA, alternative teleport routes and closed-door hints.<br>" +
    "Right click on the world map or shift right click a tile to set a destination", tags = {"gps", "navigation",
    "directions", "route", "pathfinder", "map", "waypoint", "shortest", "path", "teleport", "eta"})
public class ShortestPathPlugin extends Plugin {
    protected static final String CONFIG_GROUP = "gps";

    private final List<PendingTask> pendingTasks = new ArrayList<>(3);
    @Getter @Inject private Client client;
    @Getter @Inject private ClientThread clientThread;
    @Inject private ShortestPathConfig config;
    @Inject private ConfigManager configManager;
    // The config items by key, from the ConfigManager's descriptor at start: the side panel builds its
    // controls from their names and descriptions (shipped code may not use reflection).
    private final Map<String, ConfigItem> configItems = new HashMap<>();
    @Inject private Gson gson;
    @Inject private EventBus eventBus;
    @Inject private OverlayManager overlayManager;
    @Inject private PathTileOverlay pathOverlay;
    @Inject private PathMinimapOverlay pathMinimapOverlay;
    @Inject private PathMapOverlay pathMapOverlay;
    @Inject private RouteDirectionsOverlay routeDirectionsOverlay;
    // The next item step's highlight on the inventory, equipment and bank widgets.
    private RouteItemOverlay routeItemOverlay;
    private RouteWidgetOverlay routeWidgetOverlay;
    private RouteItemCue itemCue;
    private int itemCueTick = -1;
    private int itemCueProgress;
    private RouteOption itemCueRoute;
    private Set<Integer> pickupIds = Set.of();
    private int pickupTick = -1;
    @Inject private SpriteManager spriteManager;
    @Inject private WorldMapPointManager worldMapPointManager;
    @Inject private KeyManager keyManager;
    @Inject private MouseManager mouseManager;
    @Inject private PluginManager pluginManager;
    // The Shortest Path conflict and the Quest Helper option (see CompanionPlugins); startup.
    private CompanionPlugins companions;
    // The plugin-message integration (see PluginMessageBridge). Supplier: the event bus is injected
    // after field initialisation.
    private final PluginMessageBridge messages = new PluginMessageBridge(this, () -> eventBus);
    @Inject private ClientToolbar clientToolbar;
    // Item images for the panel's Log storage icons.
    @Inject @Getter private ItemManager itemManager;
    // Alternative-routes feature: panel, async route generator, the methods the user has excluded, the
    // generated routes, and which one is currently shown on the map.
    private ShortestPathPanel altPanel;
    // The sidebar button, mounted in-game only (see SidebarButton); startup.
    private SidebarButton sidebar;
    // The panel's boat banner (see BoatBannerService); constructed at startup, before the panel.
    private BoatBannerService boatBannerService;
    // Smart house furniture detection (see PohDetectionService); constructed at startup, before the panel.
    private FossilTravel fossilTravel;
    private final HostedHouseVisit hostVisit = new HostedHouseVisit();
    HostedHouseVisit hostedHouseVisit() { return hostVisit; }
    private PohDetectionService pohDetection;
    private PohFurnitureSettings houseFurniture;
    private volatile PohNexus nexus;
    private volatile List<String> nexusMenuExtras = List.of();

    // The persisted choices (exclusions, mode, history, favourites; see ChoiceStore). Suppliers:
    // the injected services arrive after field initialisation.
    private final ChoiceStore choices = new ChoiceStore(() -> configManager, () -> gson, CONFIG_GROUP);
    // The search box's recent selections and the saved favourites (see SearchMemory).
    private final SearchMemory searchMemory = new SearchMemory(choices);
    // The methods the user excluded (see MethodExclusions): a change persists and refreshes the panel.
    private final MethodExclusions exclusions = new MethodExclusions(choices, () -> this.routes.refreshPanel());
    // The alternative-routes session (see RouteSession): the page, the pick, the displayed route,
    // the in-flight flag, the last generation's inputs and the "more" budget. The limit is
    // initialised from config in startUp (config is not injected at field-init time).
    private final RouteSession session = new RouteSession();
    // The alternative-routes generation: the generator, the mode, the catalog, the page budget and
    // the panel push (see RouteController). Built on the final collaborators above.
    private final RouteController routes = new RouteController(this, session, exclusions, choices, messages);
    // The bank knowledge and its cross-session snapshot (see BankSnapshotService); constructed at
    // startup with the pathfinder config.
    private BankSnapshotService bankSnapshots;
    private final CheckedCharges charges = new CheckedCharges();
    private Map<Integer, Integer> routedCharges = Map.of();
    // The right-click menu entries (see MapMenu); startup, after the map projection and minimap clip.
    private MapMenu mapMenu;
    // The destination pin on the world map (see WorldMapMarker). Supplier: the manager is injected
    // after field initialisation.
    private final WorldMapMarker mapMarker = new WorldMapMarker(() -> worldMapPointManager);
    // Off-route bands, the transport-jump grace and the distance from the path (see OffRouteTracker).
    private final OffRouteTracker offRoute = new OffRouteTracker();
    // Passive sea-obstacle learning from live scene collision (see SeaObstacleLearner).
    private SeaObstacleLearner seaObstacles;
    // World-map pixel projection and the minimap clip shape (see WorldMapProjection, MinimapClip);
    // constructed at startup (they read injected client services).
    private WorldMapProjection worldMap;
    private MinimapClip minimapClip;
    private GameState lastGameState = null;
    private GameState lastLastGameState = null;
    @Getter private PathfinderConfig pathfinderConfig;
    // The journey wall-clock reported on arrival (see JourneyTracker): armed by a new destination
    // or a newly chosen path, started by the player's first action after that.
    private final JourneyTracker journey = new JourneyTracker();
    // The destination and every way of setting it (see DestinationController): the single source
    // of truth for where the player is going, written on the client thread, read from ticks and overlays.
    private final DestinationController destination = new DestinationController(this, session, routes, mapMarker, offRoute, journey);
    // The hotkeys and the arrival-panel click (see PluginHotkeys); registered at startup. The
    // bindings are read on each press (config is injected after field initialisation).
    private final PluginHotkeys hotkeys = new PluginHotkeys(
        point -> routeDirectionsOverlay != null && routeDirectionsOverlay.dismissArrivalAt(point),
        PluginHotkeys.hotkey(() -> config.clearPathHotkey(), destination::clear),
        PluginHotkeys.hotkey(() -> config.focusSearchHotkey(), this::focusSearch),
        PluginHotkeys.hotkey(() -> config.nearestBankHotkey(), () -> goToNearestBank(false)),
        PluginHotkeys.hotkey(() -> config.nearestBankAndBackHotkey(), () -> goToNearestBank(true)));
    private SpiritTreeSync spiritTrees;
    private BalloonLogStorage balloonStorage;
    private Set<Integer> balloonStations;
    private int[] routedBalloonCounts;

    @Provides public ShortestPathConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(ShortestPathConfig.class);
    }

    @Override protected void startUp() {
        for (var item : configManager.getConfigDescriptor(config).getItems())
            configItems.put(item.key(), item.getItem());
        ConfigOverrides.declareKeys(configItems.keySet());
        cacheConfigValues();
        boatBannerService = new BoatBannerService(client, configManager, CONFIG_GROUP, this::refreshTravelOptions);
        // (Named API constant: POH_BUILDING_MODE is 1 while building.)
        houseFurniture = new PohFurnitureSettings(config, configManager);
        pohDetection = new PohDetectionService(() -> new PlayerOwnedHouse.HouseScene(client.getTopLevelWorldView(), () -> hostVisit.kind() != Kind.OWN || PohNexus.differentOpenMenu(client)),
            () -> client.getVarbitValue(VarbitID.POH_BUILDING_MODE) == 1,
            () -> hostVisit.kind() == Kind.OWN && config.usePoh() && config.pohSmartDetect(), houseFurniture,
            configManager, CONFIG_GROUP, () -> {
            applyPohPortalScan(true);
            refreshTravelOptions();
        }, () -> pathfinderConfig == null ? Map.of() : pathfinderConfig.getPohPortalNames());

        worldMap = new WorldMapProjection(client);
        minimapClip = new MinimapClip(client, spriteManager);
        seaObstacles = new SeaObstacleLearner(client, this::getLastKnownPlayerLocation);
        mapMenu = new MapMenu(client, worldMap, minimapClip, this);

        charges.reset();
        routedCharges = Map.of();
        pathfinderConfig = new PathfinderConfig(client, config, houseFurniture);
        balloonStations = warningStops(pathfinderConfig.getAllTransports(), TransportType.HOT_AIR_BALLOON, null);
        balloonStorage = new BalloonLogStorage(configManager, gson, balloonStations);
        fossilTravel = new FossilTravel(client, configManager);
        bankSnapshots = new BankSnapshotService(configManager, CONFIG_GROUP, config::rememberBank, pathfinderConfig);
        spiritTrees = new SpiritTreeSync(configManager, CONFIG_GROUP, pathfinderConfig, () -> {
            // The panel's Spirit trees section shows the detected planted trees / sync state.
            refreshTravelOptions();
            if (hasPathTargets())
                // Spirit-tree availability just became known: refresh the live config and
                // regenerate so the displayed route can use (or drop) spirit trees accordingly.
                setDestination(destination.start(), new HashSet<>(destination.targets()));
            recomputeAlternatives();
        });
        if (isLoggedIn()) clientThread.invokeLater(pathfinderConfig::refresh);

        overlayManager.add(pathOverlay);
        overlayManager.add(pathMinimapOverlay);
        overlayManager.add(pathMapOverlay);
        overlayManager.add(routeDirectionsOverlay);
        routeItemOverlay = new RouteItemOverlay(this);
        overlayManager.add(routeItemOverlay);
        routeWidgetOverlay = new RouteWidgetOverlay(client, this);
        overlayManager.add(routeWidgetOverlay);

        loadProfileChoices();
        routes.start(createRouteGenerator());
        altPanel = new ShortestPathPanel(this);
        sidebar = new SidebarButton(clientToolbar, NavigationButton.builder().tooltip("GPS").icon(RouteIcons.gpsPin()).priority(70)
            .panel(altPanel).build());
        sidebar.show(isLoggedIn());

        // Populate the teleport-methods catalog so it's visible before any target is set, and check
        // whether the bank contents are already known this session.
        if (isLoggedIn()) {
            clientThread.invokeLater(() -> {
                bankSnapshots.bankOpened(client.getItemContainer(InventoryID.BANK), BankSnapshotService.isOpen(client));
                // Anything not visible live right now (bank, spirit trees, house furniture) falls
                // back to the previous session's saved detections.
                restoreDetectionsFromConfig();
            });
            routes.trigger(UNDEFINED, new HashSet<>());
        }

        hotkeys.register(keyManager, mouseManager);
        // Plugins enabled later are caught by the PluginChanged/ExternalPluginsChanged events.
        companions = new CompanionPlugins(pluginManager, configManager, this, routes::refreshPanel);
        companions.refresh();
    }

    @Override protected void shutDown() {
        forgetHouseEntry();
        if (bankSnapshots != null) bankSnapshots.persist();
        overlayManager.remove(pathOverlay);
        overlayManager.remove(pathMinimapOverlay);
        overlayManager.remove(pathMapOverlay);
        overlayManager.remove(routeDirectionsOverlay);
        overlayManager.remove(routeItemOverlay);
        overlayManager.remove(routeWidgetOverlay);

        if (sidebar != null) {
            sidebar.remove();
            sidebar = null;
        }
        routes.shutdown();

        hotkeys.unregister(keyManager, mouseManager);
        destination.forgetBankTrip();
    }

    /** Records the destination and refreshes the live config (see DestinationController.set). */
    public void setDestination(int start, Set<Integer> ends, boolean canReviveFiltered) {
        destination.set(start, ends, canReviveFiltered);
    }

    public void setDestination(int start, Set<Integer> ends) { setDestination(start, ends, true); }

    /** Whether a destination is currently set (what {@code pathfinder != null} used to mean). */
    public boolean hasPathTargets() { return !destination.targets().isEmpty(); }

    /** The current destination tiles (empty when no destination is set). */
    public Set<Integer> getPathTargets() { return destination.targets(); }

    /** The recalculate distance (outer off-route band), or -1 when recalculation is disabled. */
    public int getRecalculateDistance() { return config.recalculateDistance(); }

    /** Whether drifting past the recalculate distance recomputes (or cancels) the route. */
    public boolean isAutoRecalculateEnabled() { return config.autoRecalculate() && config.recalculateDistance() >= 0; }

    /** The off-route warning distance (inner band), clamped below the recalculate distance. */
    public int getOffRouteWarnDistance() {
        return Math.max(0, Math.min(config.offRouteWarnDistance(), Math.max(0, config.recalculateDistance())));
    }

    /** How far the player is from the path (-1 = no path / unknown), updated each tick. */
    public int getPathDistance() { return offRoute.distance(); }

    /** Whether the player is in the warning band (>= warn, < recalculate), shown in red. */
    public boolean isOffRouteWarning() { return offRoute.isWarning(); }

    // The arrival zone around the displayed path's end (see ArrivalZone); the map arrives with the
    // pathfinder config at startup.
    private final ArrivalZone arrivalZone = new ArrivalZone(() -> pathfinderConfig == null ? null : pathfinderConfig.getMap());

    /**
     * The arrival zone: every tile within the finish distance of the destination in walking steps
     * (see ArrivalZone). Standing on any of these tiles completes the journey; the debug overlay
     * renders exactly this set.
     */
    public Set<Integer> getArrivalTiles() {
        int radius = config.reachedDistance();
        return destination.isReturning() ? destination.returnArrivalTiles(radius) : arrivalZone.tiles(getDisplayPath(), radius);
    }

    /** Whether the player has arrived (see ArrivalZone.arrived): the zone, or moored near a sea target. */
    private boolean hasArrived(int currentLocation) {
        if (destination.isReturning()) return getArrivalTiles().contains(currentLocation);
        return ArrivalZone.arrived(currentLocation, getArrivalTiles(), destination.targets(), SailingSea::isSailable,
            config.seaReachedDistance(), isPathUnreachable());
    }

    /**
     * Progress (path index) along the currently displayed route, from the directions overlay's
     * tracker — 0 when that route isn't the one being tracked.
     */
    public int displayedRouteProgress() {
        RouteOption displayed = getDisplayedRoute();
        return displayed == null || routeDirectionsOverlay == null ? 0 : routeDirectionsOverlay.reachedIndexFor(displayed);
    }

    /**
     * The first path index the player cannot click-walk to yet (see RouteVerdicts): the path from
     * there is drawn blocked in the scene and on the minimap. Only meaningful for the displayed
     * route; any other path is never blocked.
     */
    public int blockedFromIndex(List<PathStep> path) {
        RouteOption route = getDisplayedRoute();
        if (route == null || route.getPath() != path) return Integer.MAX_VALUE;
        return RouteVerdicts.blockedFromIndex(path, getRouteDirections(route), displayedRouteProgress(),
            door -> ClosedDoors.state(client, door) == ClosedDoors.State.OPEN);
    }

    /** Colour for the sailed portions of the displayed route (world-map sea tracks). */
    public Color getSailingPathColor() { return display.colourPathSailing; }

    public Color getPathColor() {
        // The displayed route is a static snapshot: colour it from its own endpoint.
        RouteOption displayed = getDisplayedRoute();
        if (displayed != null) return isRouteEndTooFar(displayed) ? display.colourPathUnreachable : display.colourPath;
        return session.inFlight() ? display.colourPathCalculating : display.colourPath;
    }

    /**
     * Whether a destination is set and its routes are still computing with nothing on the overlay
     * yet — the HUD's "Finding the best route" state. False as soon as a route is displayed (a
     * same-destination regeneration keeps the previous route on screen instead).
     */
    public boolean isFindingRoute() { return session.isFinding(destination.targets()); }

    int routeEndpointTolerance() { return display.unreachableTargetDistance; }

    /** Whether a displayed route's endpoint is too far from the targets for the reached colour (see RouteVerdicts). */
    private boolean isRouteEndTooFar(RouteOption route) {
        return RouteVerdicts.endTooFar(route, session.lastTargets(), routeEndpointTolerance());
    }

    public boolean isPathUnreachable() {
        RouteOption displayed = getDisplayedRoute();
        return displayed != null && isRouteEndTooFar(displayed);
    }

    /**
     * Whether a route actually gets to the current targets, within the unreachable-distance
     * tolerance (see RouteVerdicts). False means the route only got to the closest reachable tile.
     */
    public boolean routeReachesTarget(RouteOption route) {
        return RouteVerdicts.reachesTarget(route, destination.targets(), routeEndpointTolerance());
    }

    @Subscribe public void onConfigChanged(ConfigChanged event) {
        String key = event.getKey();
        // Quest Helper's own "Use Shortest Path plugin" toggle governs whether quest steps
        // reach GPS at all — flipping it shows/clears the panel's integration banner live.
        // Turning it ON re-arms a dismissed banner: the dismissal covered THIS off-period,
        // not a future regression.
        if ("questhelper".equals(event.getGroup()) && "useShortestPath".equals(key)) {
            if (Boolean.parseBoolean(event.getNewValue()))
                configManager.unsetConfiguration(CONFIG_GROUP, "questHelperBannerDismissed");
            companions.refresh();
            return;
        }
        if (!CONFIG_GROUP.equals(event.getGroup()) || "balloonLogSnapshot".equals(key)) return;
        if (event.getProfile() != null && PohFurnitureSettings.contains(key) && pohDetection != null) {
            // One refresh on the next tick also serves a rescan that writes several settings.
            clientThread.invoke(pohDetection::settingsChanged);
            return;
        }

        cacheConfigValues();

        // Transport option changed; rerun pathfinding
        if ("defaultRouteCount".equals(key)) session.setLimit(routes.defaultLimit());

        // Display-order only: the keep-sailing preference re-ranks the routes it already has.
        if ("sailingKeepSailing".equals(key)) resortRoutesByPriority();

        boolean routingChanged = ConfigOverrides.affectsRouting(key);
        if (routingChanged && hasPathTargets()) {
            setDestination(destination.start(), new HashSet<>(destination.targets()));
            recomputeAlternatives();
        }

        if ("rememberBank".equals(key)) {
            if (config.rememberBank())
                // Turned on with the bank already seen this session: save it right away, so the
                // benefit does not depend on opening the bank again before logging out.
                bankSnapshots.rememberNow(isLoggedIn());
            else if (bankSnapshots.forgetStored())
                // Turned off: the stored snapshot is gone, and so is this session's knowledge
                // when it came from the snapshot rather than the bank being opened.
                recomputeAlternatives();
        }

        // Keys mirrored by the panel's configuration sections (POH, wilderness, balloons): rebuild
        // those sections so their labels track changes made from chat parsing or the config UI.
        if (routingChanged || key.startsWith("balloon") || "pohSmartDetect".equals(key) || "rememberBank".equals(key)) refreshTravelOptions();
    }

    /** Whether the original Shortest Path plugin is also enabled: the panel shows a warning. */
    public boolean isShortestPathConflict() { return companions != null && companions.isShortestPathConflict(); }

    /**
     * Whether Quest Helper runs WITHOUT its "Use Shortest Path plugin" option: the panel shows a
     * dismissable banner explaining quest steps will not reach GPS until it is on.
     */
    public boolean isQuestHelperPathingOff() { return companions != null && companions.isQuestHelperPathingOff(); }

    @Subscribe public void onPluginChanged(PluginChanged event) {
        companions.refresh();
    }

    @Subscribe public void onExternalPluginsChanged(ExternalPluginsChanged event) {
        companions.refresh();
    }

    @Subscribe public void onGameStateChanged(GameStateChanged event) {
        GameState state = event.getGameState();
        sidebar.onGameState(state);
        if (state != GameState.LOADING && state != GameState.LOGGED_IN) {
            charges.reset();
            if (pathfinderConfig != null) {
                routes.availabilityChanged();
                pathfinderConfig.setConfirmedRespawn(null);
            }
            forgetHouseEntry();
        }

        // Scene rebuild: the spawn-evidence set belongs to the old scene (LOADING fires before the
        // new scene's object spawns), and the once-per-scene chunk-dump log re-arms.
        if (state == GameState.LOADING) {
            pohDetection.onSceneLoading();
            if (hostVisit.kind() != Kind.OUTSIDE) hostVisit.leave();
        }

        // Logout: save any unsaved bank snapshot (with the profile key captured while logged in) and
        // forget everything this session detected about the character — bank, planted spirit trees,
        // house scan — so a different character logging in next doesn't inherit it. The right
        // character's snapshots are restored at the next login.
        if (state == GameState.LOGIN_SCREEN && pathfinderConfig != null) {
            forgetCharacterTravel();
            applyPohPortalScan(false);
        }

        boolean justLoggedIn = lastLastGameState == GameState.LOGGING_IN && lastGameState == GameState.LOADING
            && state == GameState.LOGGED_IN;
        lastLastGameState = lastGameState;
        lastGameState = state;
        if (pathfinderConfig == null || !justLoggedIn) return;

        // Restored before the catalog refresh below, so in-bank availability, planted spirit trees
        // and the house scan state are right first time.
        nextTick(() -> {
            restoreDetectionsFromConfig();
            pathfinderConfig.refresh();
            recomputeAlternatives();
        });
    }

    /**
     * Refresh the pathfinder when the player hops worlds. The new world's type
     * (e.g. seasonal) is what drives league-mode auto-detection in
     * {@link LeagueModeState}, so we need a fresh
     * {@code PathfinderConfig.refresh()} pass after every hop.
     */
    @Subscribe public void onWorldChanged(WorldChanged event) {
        forgetHouseEntry();
        if (pathfinderConfig == null) return;
        routes.availabilityChanged();
        boatBannerService.markDirty();
        nextTick(pathfinderConfig::refresh);
    }

    private void loadProfileChoices() {
        exclusions.load();
        preferences.load();
        searchMemory.load();
    }

    @Subscribe public void onProfileChanged(ProfileChanged event) {
        clientThread.invoke(() -> {
            loadProfileChoices();
            routes.restoreMode();
            if (altPanel != null) SwingUtilities.invokeLater(altPanel::profileChanged);
        });
    }

    @Subscribe public void onRuneScapeProfileChanged(RuneScapeProfileChanged event) {
        forgetHouseEntry();
        if (pohDetection == null) return;
        clientThread.invokeLater(() -> {
            charges.reset();
            balloonStorage.restore();
            updateBalloonBalances();
            forgetCharacterTravel();
            boolean loggedIn = isLoggedIn();
            if (loggedIn) restoreCharacterTravel();
            applyPohPortalScan(loggedIn);
            refreshTravelOptions();
        });
    }

    @Subscribe public void onPluginMessage(PluginMessage event) {
        messages.receive(event);
    }

    @Subscribe public void onMenuOpened(MenuOpened event) {
        mapMenu.onMenuOpened();
    }

    /** The balloon log-storage counts, tracked from chat (see BalloonLogStorage.track). */
    @Subscribe public void onChatMessage(ChatMessage event) {
        if (event.getType() == ChatMessageType.GAMEMESSAGE || event.getType() == ChatMessageType.SPAM)
            fossilTravel.pendantMessage(event.getMessage());
        charges.message(client, event);
        balloonStorage.track(event.getType(), event.getMessage());
        CanoeAxeStorage.track(event.getType(), event.getMessage(), configManager, CONFIG_GROUP);
    }

    @Subscribe public void onMenuOptionClicked(MenuOptionClicked event) {
        String target = event.getMenuTarget();
        if (event.getParam1() >>> 16 == InterfaceID.CHATMENU && event.getWidget() != null)
            target = event.getWidget().getText();
        Map<Integer, Integer> portals = pathfinderConfig == null ? Map.of() : pathfinderConfig.getHousePortals();
        int interaction = portals.containsKey(event.getId()) ? estatePortalTile(event) : getLastKnownPlayerLocation();
        hostVisit.clicked(event.getParam1(), event.getId(), event.getItemId(), event.getMenuOption(), target,
            client.getTickCount(), client.getVarbitValue(VarbitID.POH_TELE_TOGGLE) == 0, portals, interaction);
        if (NetworkMenuRows.ownHouseSelected(client, event.getParam1(), event.getWidget()))
            hostVisit.expect(Kind.OWN, client.getTickCount());
        fossilTravel.menu(event);
        charges.operation(event.getItemId(), event.getMenuOption(), client.getTickCount());
    }

    /** Resolve a clicked exterior estate portal even while the player is running up to it. */
    private int estatePortalTile(MenuOptionClicked event) {
        WorldView view = client.getTopLevelWorldView();
        int action = event.getMenuAction().getId();
        // Every estate portal's Enter, Home, Build mode and Friend's house are its first four object operations.
        if (action < MenuAction.GAME_OBJECT_FIRST_OPTION.getId() || action > MenuAction.GAME_OBJECT_FOURTH_OPTION.getId()
            || event.getMenuEntry().getWorldViewId() != WorldView.TOPLEVEL || view == null || view.isInstance())
            return UNDEFINED;
        Tile tile = SceneObjects.tile(SceneObjects.floor(view, view.getPlane()), event.getParam0(), event.getParam1());
        return SceneObjects.hasGameObject(tile, event.getId()) ? packWorldPoint(tile.getWorldLocation()) : UNDEFINED;
    }

    @Subscribe public void onAnimationChanged(AnimationChanged event) {
        if (event.getActor() == client.getLocalPlayer()
            && event.getActor().getAnimation() == net.runelite.api.gameval.AnimationID.HUMAN_QUETZAL_WHISTLE) charges.whistleUsed();
    }

    @Getter private volatile boolean inCutscene;

    // Quest Helper can replace or clear the target while the player is watching.
    // Invalidate outstanding work immediately and keep accepting those messages.
    private void pauseGuidance() {
        if (inCutscene) return;
        inCutscene = true;
        session.pausedProgress(displayedRouteProgress());
        routes.cancelPage();
        if (routeDirectionsOverlay != null) routeDirectionsOverlay.pauseGuidance();
    }

    @Subscribe public void onGameTick(GameTick tick) {
        boolean watching = client.getVarbitValue(VarbitID.CUTSCENE_STATUS) == 1;
        if (watching) pauseGuidance();
        trackHouseVisit();
        lastKnownPlayerLocation = getPlayerLocation();
        balloonStorage.restore();
        balloonStorage.visit(lastKnownPlayerLocation);
        boolean balloonChanged = updateBalloonBalances();
        String spawn = RespawnPoint.dialogue(client);
        if (spawn != null && !spawn.equals(pathfinderConfig.getConfirmedRespawn())) {
            pathfinderConfig.setConfirmedRespawn(spawn);
            refreshTravelNetwork();
        }
        int fossilUnlocks = fossilTravel.observe();
        if (balloonChanged || routedCharges != charges.counts() || fossilUnlocks != pathfinderConfig.getFossilUnlocks()) {
            pathfinderConfig.setFossilUnlocks(fossilUnlocks);
            routedCharges = charges.counts();
            pathfinderConfig.setCheckedCharges(routedCharges);
            routes.availabilityChanged();
        }
        // The tick as named steps (plan step L10), in the order they always ran.
        if (!inCutscene) routes.refreshCatalogIfDue();
        boatBannerService.onTick();
        seaObstacles.onTick();
        runPendingTasks();
        if (!inCutscene) routes.maybeAutoCompute();
        if (panelVarbits.onTick(client) || balloonChanged) refreshTravelOptions();
        Player localPlayer = client.getLocalPlayer();
        if (localPlayer == null) return;
        pohDetection.onTick();
        if (inCutscene) {
            if (watching || !isLoggedIn() || lastKnownPlayerLocation == UNDEFINED) return;
            inCutscene = false;
            offRoute.reset(lastKnownPlayerLocation);
            if (hasPathTargets()) destination.recalculateFrom(lastKnownPlayerLocation);
            else routes.refreshPanel();
            return;
        }
        if (hasPathTargets() && !trackJourneyAndArrival(localPlayer, lastKnownPlayerLocation))
            trackOffRoute(lastKnownPlayerLocation);
    }

    private void nextTick(Runnable action) { pendingTasks.add(new PendingTask(client.getTickCount() + 1, action)); }

    private void runPendingTasks() {
        for (int i = 0; i < pendingTasks.size(); i++) {
            if (pendingTasks.get(i).check(client.getTickCount())) pendingTasks.remove(i--).run();
        }
    }

    /**
     * Advances the journey clock and handles arrival. True when the player reached the
     * destination (inside the arrival zone): the "Arrived!" panel is shown, including when the
     * destination was set while already there (a never-started journey reports 0 rather than a
     * stale duration), and the target is cleared.
     */
    private boolean trackJourneyAndArrival(Player localPlayer, int currentLocation) {
        // The journey clock starts on the first move or animation after arming (JourneyTracker).
        journey.tick(currentLocation, localPlayer.getAnimation() != -1, System.currentTimeMillis());
        if (destination.isRoundTrip()) return destination.startReturnIfAtStop(currentLocation, getDisplayedRoute());
        if (!hasArrived(currentLocation)) return false;
        if (!destination.packingList().isEmpty()) return true; // Resume when the player finishes at the bank.
        long elapsed = journey.elapsedMillis(System.currentTimeMillis());
        if (routeDirectionsOverlay != null) routeDirectionsOverlay.markArrived(getDestinationLine(), elapsed);
        if (altPanel != null) altPanel.markArrived(elapsed);
        // Clears the target; a completed bank trip resumes the destination it replaced.
        destination.arrived();
        return true;
    }

    /**
     * The off-route bands (see OffRouteTracker): a warning the overlays show, a recalculation
     * from the player's current position (one at a time: distance is measured against the OLD
     * path until the new routes land, so a player who keeps walking would otherwise restart the
     * generation every moved tick), or cancelling the route when the player prefers that.
     */
    private void trackOffRoute(int currentLocation) {
        boolean aboard = client.getVarbitValue(VarbitID.SAILING_BOARDED_BOAT) != 0;
        OffRouteTracker.Verdict verdict = offRoute.tick(currentLocation,
            () -> OffRouteTracker.distanceFromPath(currentLocation, getDisplayPath(), getDisplayedRoute()),
            config.recalculateDistance(), config.offRouteWarnDistance(), config.autoRecalculate(),
            config.cancelInstead(), aboard);
        switch (verdict) {
            case CANCEL:
                destination.clear();
                break;
            case RECALCULATE:
                if (!session.inFlight()) destination.recalculateFrom(currentLocation);
                break;
            default:
                break;
        }
    }

    @Subscribe public void onMenuEntryAdded(MenuEntryAdded event) {
        mapMenu.onMenuEntryAdded(event);
    }

    @Subscribe public void onItemContainerChanged(ItemContainerChanged event) {
        if (event.getContainerId() == InventoryID.INV || event.getContainerId() == InventoryID.WORN) {
            charges.itemsChanged(client);
            itemsVersion++;
            // Only the routing-relevant slice of the items dirties the catalog (see RouteController.itemsChanged).
            routes.itemsChanged(pathfinderConfig, client.getItemContainer(InventoryID.INV), client.getItemContainer(InventoryID.WORN));
            return;
        }
        if (event.getContainerId() == InventoryID.BANK) syncBank(event.getItemContainer());
    }

    @Subscribe public void onScriptPostFired(ScriptPostFired event) {
        if (event.getScriptId() == ScriptID.BANKMAIN_FINISHBUILDING && bankSnapshots != null && bankSnapshots.needsOpenRead())
            syncBank(client.getItemContainer(InventoryID.BANK));
    }

    private void syncBank(ItemContainer container) {
        if (bankSnapshots == null || !bankSnapshots.bankOpened(container, BankSnapshotService.isOpen(client))) return;
        refreshTravelOptions();
        routes.availabilityChanged();
    }

    @Subscribe public void onScriptPreFired(ScriptPreFired event) {
        if (spiritTrees != null) spiritTrees.scriptPreFired(event);
    }

    @Subscribe public void onWidgetLoaded(WidgetLoaded event) {
        int group = event.getGroupId();
        if (group == InterfaceID.FOSSIL_MUSHTREES) fossilTravel.mushtreeMenu();
        if (group == InterfaceID.BANKMAIN || group == InterfaceID.BANK_DEPOSITBOX || group == InterfaceID.SHARED_BANK
            || group == InterfaceID.TRADEMAIN || group == InterfaceID.TRADECONFIRM) charges.reset();
        pohDetection.widgetLoaded(group);
    }

    @Subscribe public void onWidgetClosed(WidgetClosed event) {
        if (event.getGroupId() == InterfaceID.TELENEXUS_TELEPORT && !nexusMenuExtras.isEmpty()) {
            nexusMenuExtras = List.of();
            refreshTravelOptions();
        }
        // Bank closed: one regeneration per bank session, so items withdrawn or deposited are
        // reflected in the method availability (and the catalog counts) — recomputing on every
        // in-bank container change would run a generation per deposit.
        if (event.getGroupId() == InterfaceID.BANKMAIN) {
            if (!destination.packingList().isEmpty() && !bankSnapshots.needsOpenRead()) destination.arrived();
            else if (bankSnapshots.isKnown()) recomputeAlternatives();
            bankSnapshots.bankClosed();
        }
    }

    /**
     * Restores everything this character's previous sessions detected — bank contents, planted
     * spirit trees, house furniture — so routing starts from the known state instead of asking for
     * a fresh sync of each. Every piece is superseded by its live source the moment that source is
     * seen (bank opened, travel menu read, house entered).
     */
    @Subscribe public void onStatChanged(StatChanged event) {
        // A boost or drain across a level a transport asks for changes what is usable: re-read the
        // levels and reroute (a route planned at Agility 80 looped around the slayer dungeon's 81
        // Agility strange floors after a boost, 2026-10-20).
        if (pathfinderConfig != null && pathfinderConfig.levelGateCrossed(event.getSkill(), event.getBoostedLevel(), event.getLevel()))
            refreshTravelNetwork();
    }

    @Subscribe public void onVarbitChanged(VarbitChanged event) {
        if (event.getVarpId() == VarPlayerID.OPTION_RUN && hasPathTargets()) recomputeAlternatives();
        if (pohDetection != null) pohDetection.varpChanged(event.getVarpId());
        if (boatBannerService != null && boatBannerService.tracks(event.getVarbitId())) boatBannerService.markDirty();
        if (pathfinderConfig != null && RespawnPoint.isFlag(event.getVarbitId())) {
            pathfinderConfig.setConfirmedRespawn(null);
            routes.availabilityChanged();
        }
        int id = event.getVarbitId();
        if (id == VarbitID.CUTSCENE_STATUS && event.getValue() == 1) pauseGuidance();
        if (pathfinderConfig != null && (id == VarbitID.SPELLBOOK || id == 5376 || event.getVarpId() == 302
            || RoundTripItems.tracksVarbit(id))) {
            itemsVersion++;
            if (id == VarbitID.SPELLBOOK) pathfinderConfig.refresh();
            routes.availabilityChanged();
        }
    }

    /** Owned boats as {name, port label} rows for the panel's sailing section; null = never
     * collected for this character. */
    public List<String[]> getBoatBanner() { return boatBannerService == null ? null : boatBannerService.banner(); }

    /** Whether the banner reflects this session's live varbits rather than a restored snapshot. */
    public boolean isBoatBannerLive() { return boatBannerService != null && boatBannerService.isLive(); }

    private void restoreFossilTravel() {
        fossilTravel.restore();
        pathfinderConfig.setFossilUnlocks(fossilTravel.observe());
    }

    private boolean isLoggedIn() { return client.getGameState() == GameState.LOGGED_IN; }

    private void forgetCharacterTravel() {
        routes.availabilityChanged();
        pathfinderConfig.setConfirmedRespawn(null);
        bankSnapshots.forget();
        destination.forgetCharacterTrip();
        spiritTrees.reset();
        fossilTravel.reset();
        pathfinderConfig.setFossilUnlocks(0);
        pohDetection.reset();
        boatBannerService.reset();
    }

    private void restoreCharacterTravel() {
        bankSnapshots.restore();
        restoreFossilTravel();
        spiritTrees.restore();
        pohDetection.restore();
        boatBannerService.restore();
    }

    private void restoreDetectionsFromConfig() {
        balloonStorage.restore();
        updateBalloonBalances();
        restoreCharacterTravel();
        applyPohPortalScan(false);
        // The panel's sections label their sync state — reflect what was just restored.
        refreshTravelOptions();
    }

    /**
     * WARNING: This is a legacy wrapper for coarse display-oriented callers only.
     * <p>
     * It collapses banked/unbanked transport availability into a single view via
     * PathfinderConfig.getTransports(), which is not valid for path-state-sensitive logic.
     * <p>
     * Do not use this for reasoning about which transports are available at a specific
     * step of a path. Use PathfinderConfig.getTransportAvailability(boolean) and the
     * path's PathStep state instead.
     */
    public PrimitiveIntHashMap<Transport[]> getTransports() { return pathfinderConfig.getTransports(); }

    /**
     * Whether the DISPLAYED route uses a teleport method to reach the tile after {@code fromIndex}
     * (edge {@code fromIndex} → {@code fromIndex + 1}). Drives the teleport pulse straight from the
     * shown route's method edges — {@link #transportsForEdge} re-derives transports from the classic
     * config, whose teleport-item setting (e.g. "Inventory (perm)") excludes charged jewellery, so a
     * charged-item leg on an alternative route never pulsed.
     */
    public boolean displayedRouteTeleportsAt(int fromIndex) {
        TeleportMethod method = displayedRouteMethodAt(fromIndex);
        return method != null && method.getType() != null && method.getType().isTeleport();
    }

    /**
     * The method the DISPLAYED route uses to reach the tile after {@code fromIndex}, or null when
     * that edge is plain walking. Lets the world overlay label a leg (e.g. "Varrock tablet") that
     * {@link #transportsForEdge} can't re-derive because the classic config's teleport-item setting
     * excludes it (charged/consumable items under a perm-only setting).
     */
    public TeleportMethod displayedRouteMethodAt(int fromIndex) {
        RouteOption route = getDisplayedRoute();
        return route == null ? null : route.methodArrivingAt(fromIndex + 1);
    }

    /** The item(s) the displayed route uses next (see RouteItemCue), recomputed once per tick for the widget overlay. */
    RouteItemCue nextStepItems() {
        int tick = client.getTickCount();
        RouteOption route = getDisplayedRoute();
        int progress = displayedRouteProgress();
        if (tick != itemCueTick || route != itemCueRoute || progress != itemCueProgress) {
            itemCueTick = tick;
            itemCueRoute = route;
            itemCueProgress = progress;
            itemCue = RouteItemCue.next(route, progress, this::transportsForEdge,
                BankPickupRequirements.fairyRingStaves(client), BankPickupRequirements.collectPlayerItems(client),
                BankPickupRequirements.collectItems(client, false, true, null, false).keySet());
        }
        return itemCue;
    }

    /**
     * The bank slots the displayed route's bank step still has to supply (see BankPickupRequirements),
     * empty once the player is past that step; recomputed once per tick, and only while a bank is open.
     */
    Set<Integer> bankPickupIds() {
        int tick = client.getTickCount();
        if (tick != pickupTick) {
            pickupTick = tick;
            pickupIds = Set.of();
            RouteOption packed = destination.packedChoice();
            RouteOption route = packed != null ? packed : getDisplayedRoute();
            int bank = packed != null ? 0 : RouteItemCue.bankStep(route);
            Item[] snapshot = pathfinderConfig.getBankSnapshot();
            if (bank >= 0 && snapshot != null && (packed != null || displayedRouteProgress() <= bank)) {
                List<PathStep> path = route.getPath();
                if (bank < path.size()) {
                    pickupIds = new HashSet<>(BankPickupRequirements.compute(client, snapshot, pathfinderConfig,
                        (a, b) -> route.receiptCovers(b.getTransport())
                            ? Set.of() : EdgeTransports.forRouteEdge(pathfinderConfig, route, a, b),
                        Set.of(path.get(bank).getPackedPosition()), path, bank).itemIds);
                    if (!route.getRoundTripPickups().isEmpty()) {
                        RoundTripItems live = bankSnapshots.needsOpenRead() ? null : pathfinderConfig.playerSupplies(snapshot);
                        pickupIds.addAll(route.remainingPickups(bank, live));
                    }
                }
            }
        }
        return pickupIds;
    }

    /** Whether an item teleports only from the worn slot, read from its inventory options. */
    boolean wornOnly(int itemId) {
        return RouteItemCue.wornOnly(itemManager.getItemComposition(itemId).getInventoryActions());
    }

    /** The transports a rendered path edge rides (see EdgeTransports), for the overlays and directions. */
    public Set<Transport> transportsForEdge(PathStep currentStep, PathStep nextStep) {
        return EdgeTransports.forRouteEdge(pathfinderConfig, getDisplayedRoute(), currentStep, nextStep);
    }

    // The helm-preference toggle, cached for the comparator (read on the service thread).
    private volatile boolean cachedKeepSailing = true;
    // The overlays' display settings, one snapshot per config change (see OverlaySettings).
    private volatile OverlaySettings display;

    /** The display settings the overlays read; a fresh snapshot after every config change. */
    OverlaySettings display() { return display; }

    /** Config overrides from another plugin's request (see ConfigOverrides), re-cached at once. */
    void applyConfigOverrides(Map<String, Object> overrides) {
        ConfigOverrides.apply(overrides);
        cacheConfigValues();
    }

    /** Drops another plugin's config overrides (its clear request). */
    void clearConfigOverrides() {
        ConfigOverrides.clear();
        cacheConfigValues();
    }

    /** Attributes the destination for the GPS header: the sender's source, "map pin", or null. */
    void setTargetSource(String source) { destination.setSource(source); }

    private void cacheConfigValues() {
        cachedKeepSailing = ConfigOverrides.override("sailingKeepSailing", config.sailingKeepSailing());
        display = OverlaySettings.from(config);
    }

    /** "Set GPS Target" from the map menu: the pick is attributed to the map pin. */
    void pinTarget(int packed) { destination.pin(packed); }

    /** The focus-search hotkey: opens the GPS side panel (if it is not already) and focuses its search box. */
    private void focusSearch() {
        if (altPanel == null || sidebar == null) return;
        SwingUtilities.invokeLater(() -> {
            sidebar.open();
            altPanel.focusSearch();
        });
    }

    /** Clears the destination and its attribution: the map menu's "Clear Path", or another plugin's clear. */
    void clearPinnedTarget() { destination.clear(); }

    /** "Find closest" from a world-map icon: every destination of that kind, the nearest wins. */
    void findClosest(String destinationType) { destination.findClosest(destinationType); }

    /** A searched place or amenity from the panel search box, attributed to {@code source}. */
    public void setDestination(int packedPosition, String source) { destination.setSearched(packedPosition, source); }

    void routeToPlace(Destinations.Entry place) { destination.routeToPlace(place); }

    /** Routes to the nearest of an amenity category (see DestinationController.setNearestCategory). */
    public void setNearestCategory(Set<Integer> tiles, String source) {
        destination.setNearestCategory(tiles, source, false);
    }

    /** The round-trip variant: out to a site and back, ranked by the combined cost. */
    public void setNearestCategory(Set<Integer> tiles, String source, boolean roundTrip) {
        destination.setNearestCategory(tiles, source, roundTrip);
    }

    /** Runs one nearest-X option (see DestinationController.goToNearest). */
    public void goToNearest(Destinations.NearestOption option) { destination.goToNearest(option); }

    static Set<Integer> warningStops(Transport[] rows, TransportType type, String label) {
        Set<Integer> stops = new HashSet<>();
        for (var row : rows) {
            if (row.getType() == type && (label == null || label.equals(row.getDisplayInfo()))
                && row.getDestination() != Transport.UNDEFINED_DESTINATION && row.getDestination() != Transport.LOCATION_PERMUTATION)
                stops.add(row.getDestination());
        }
        return stops;
    }

    private boolean updateBalloonBalances() {
        int[] counts = balloonStorage.counts();
        if (routedBalloonCounts == counts) return false;
        routedBalloonCounts = counts;
        pathfinderConfig.setBalloonStoredLogs(balloonStorage.items());
        return true;
    }

    void routeToBalloon() { destination.visitStop(balloonStations, "balloon station", false); }

    void routeToSpiritTree() {
        destination.visitStop(warningStops(pathfinderConfig.getAllTransports(), TransportType.SPIRIT_TREE, "4: Grand Exchange"),
            "Grand Exchange spirit tree", false);
    }

    void routeToHousePortal() {
        String name = getHouseLocationName();
        destination.visitStop(warningStops(pathfinderConfig.getAllTransports(), TransportType.TELEPORTATION_PORTAL, "Exit house portal (" + name + ")"),
            name + " house portal", false);
    }

    private void refreshTravelOptions() {
        if (altPanel != null) SwingUtilities.invokeLater(altPanel::refreshConfigSections);
    }

    /** Bank trips from the sidebar or their configured hotkeys. */
    public void goToNearestBank(boolean roundTrip) { destination.goToNearestBank(roundTrip, null); }

    /** Another plugin's new destination replaces a bank trip (see PluginMessageBridge). */
    void forgetBankTrip() { destination.forgetBankTrip(); }

    /** The directions header's destination line (see BankDetour.headerLine); null with nothing to say. */
    public String getDestinationLine() { return destination.headerLine(); }

    /** Whether the destination is a bank trip that will resume a replaced route (the header draws a bank). */
    public boolean isBankDetour() { return destination.pendingResume() != null && BankDetour.isBankSource(destination.source()); }

    /** Whether a bank quick button click now would add a stop (the panel badges the buttons). */
    public boolean bankClickAddsStop() { return destination.bankClickAddsStop(); }

    /**
     * The player's packed world position, or {@link WorldPointUtil#UNDEFINED} when not logged
     * in — BOAT-AWARE: aboard, the raw local position lives in the boat's sub-WorldView
     * (template-band coordinates that broke progress tracking and hid the route overlays the
     * moment the player boarded); the Player overload resolves through the boat WorldEntity,
     * returning UNDEFINED transiently during view swaps.
     */
    private volatile int lastKnownPlayerLocation = UNDEFINED;

    /** Where the player was as of the last game tick — safe from ANY thread (see onGameTick). */
    public int getLastKnownPlayerLocation() { return lastKnownPlayerLocation; }

    public int getPlayerLocation() {
        Player local = client.getLocalPlayer();
        return local == null ? UNDEFINED : routingLocation(local);
    }

    private void forgetHouseEntry() {
        hostVisit.reset();
        if (pathfinderConfig != null) pathfinderConfig.setHostedVisit(HostedHouse.OFF);
    }

    private int routingLocation(Player player) {
        if (isLoggedIn() && PlayerOwnedHouse.isHouseScene(player.getWorldView())) {
            if (hostVisit.kind() == Kind.OWN && !PohNexus.differentOpenMenu(client)) return PlayerOwnedHouse.LANDING;
            if (hostVisit.kind() == Kind.HOST && hostVisit.useThisHost() && hostVisit.currentEligible()) return HostedHouse.LANDING;
        }
        return fromLocalInstance(client, player);
    }

    // --- Alternative-routes feature (driven by ShortestPathPanel) ---

    /** The journey wall-clock start, or 0 while it hasn't begun (armed, waiting for movement). */
    public long getJourneyStartMillis() { return journey.startMillis(); }

    /**
     * Hidden type-toggle keys with NO control in the panel: a value stored by an old build (or by
     * upstream Shortest Path's visible config, pre-fork) is unreachable and silently overrides the
     * on-by-default decision — a field report had "useCharterShips=false" with no checkbox
     * anywhere to see or undo it, and charters simply never appeared. Cleared at startup so the
     * defaults apply; per-method control is the catalog's exclusions. Panel-backed toggles
     * (sailing, balloons, POH and its variants, spirit trees) and the deliberate seasonal master
     * switch are NOT listed here.
     */

    /** Re-arms the journey timer so it recounts from the player's next movement. */
    void armJourney() { journey.arm(); }

    /**
     * The live collision map, for the progress tracker's wall-aware checks and the dev audit's
     * capture lane expansion. Null until loaded.
     */
    public CollisionMap getCollisionMap() {
        PathfinderConfig config = pathfinderConfig;
        return config != null ? config.getMap() : null;
    }

    /** Why every route of the current page stops short, for the panel's status (plan step N12). */
    public AlternativeRoutesService.UnreachableCause getUnreachableCause() {
        AlternativeRoutesService service = routes.service();
        return service != null ? service.lastUnreachableCause() : AlternativeRoutesService.UnreachableCause.NONE;
    }

    boolean previousPickUnavailable() { return session.isPickReplaced(); }

    public RouteOption getDisplayedRoute() { return session.displayed(destination.targets()); }

    /**
     * The path the overlays should draw: the displayed route's (the selected one, or by default the
     * first route of the current alternatives list, so the drawn path reflects the chosen
     * mode/exclusions). Empty when no route is displayed.
     */
    public List<PathStep> getDisplayPath() {
        RouteOption route = getDisplayedRoute();
        return route != null ? route.getPath() : List.of();
    }

    /**
     * Path indexes of the displayed route where a SAILING leg departs — the overlays draw
     * those jumps as real sea tracks ({@link SailingSea#seaPath}) instead of dashed lines.
     */
    public Set<Integer> getDisplaySailingEdges() {
        RouteOption route = getDisplayedRoute();
        if (route == null) return Set.of();
        return route.sailingJumpDepartures();
    }

    public Set<TeleportMethod> getUserExclusions() { return exclusions.copy(); }

    // --- Method priorities and preference biases (see RoutePreferences) ------------------------

    // Suppliers: the plugin's injected services arrive after field initialisation, and tests
    // drive the effective order on a bare plugin.
    private final RoutePreferences preferences = new RoutePreferences(exclusions.live(), this::keepSailingFirst, choices);

    /** The method's tier: EXCLUDED when in the exclusion set, else its stored tier or NORMAL. */
    public MethodPriority getMethodPriority(TeleportMethod method) { return preferences.priorityOf(method); }

    /**
     * Sets a method's tier. EXCLUDED delegates to the exclusion set (search-affecting, flags the
     * stale banner); every other tier is ranking-only: the current list re-sorts immediately.
     * Choosing a non-EXCLUDED tier for an excluded method also un-excludes it.
     */
    public void setMethodPriority(TeleportMethod method, MethodPriority priority) {
        clientThread.invoke(() -> setMethodPriorityOnClientThread(method, priority));
    }

    private void setMethodPriorityOnClientThread(TeleportMethod method, MethodPriority priority) {
        if (priority == MethodPriority.EXCLUDED) {
            // Exclusion is a MASK over the stored tier, not a replacement: the tier stays stored
            // (shadowed by the EXCLUDED read-back) so re-including, via this menu, the category
            // toggle, or clearExclusions, restores the user's tuning. This matches the
            // section-toggle path, which never touched the tiers in the first place.
            excludeMethod(method);
            return;
        }
        if (exclusions.contains(method)) includeMethod(method);
        preferences.setTier(method, priority);
        resortRoutesByPriority();
    }

    /** The walk-preference bias in seconds (negative effective ETA for the pure-walk route). */
    public int getWalkPreferenceSeconds() { return preferences.walkPreferenceSeconds(); }

    public void setWalkPreferenceSeconds(int seconds) {
        preferences.setWalkPreferenceSeconds(seconds);
        resortRoutesByPriority();
    }

    /** The bank-detour bias in seconds: positive prefers via-bank routes, negative avoids them. */
    public int getBankPreferenceSeconds() { return preferences.bankPreferenceSeconds(); }

    public void setBankPreferenceSeconds(int seconds) {
        preferences.setBankPreferenceSeconds(seconds);
        resortRoutesByPriority();
    }

    /** The route's ranking adjustment in seconds (see RoutePreferences.adjustmentSeconds). */
    public int routeAdjustmentSeconds(RouteOption route) { return preferences.adjustmentSeconds(route); }

    boolean keepSailingFirst() {
        PathfinderConfig pathConfig = pathfinderConfig;
        return cachedKeepSailing && pathConfig != null && pathConfig.isOnSailingBoat();
    }

    /** Stable re-sort of the current list (tiers changed): display-only, no regeneration. */
    private void resortRoutesByPriority() {
        session.reorder(this::sortByEffectiveOrder);
        routes.refreshPanel();
    }

    /** Apply the same recommendation rule to new results and to a change in sidebar preferences. */
    List<RouteOption> sortByEffectiveOrder(List<RouteOption> options) {
        return preferences.sorted(options, this::routeReachesTarget);
    }

    // The house location and balloon unlock varbits the panel shows (see PanelVarbits), cached each tick.
    private final PanelVarbits panelVarbits = new PanelVarbits();

    /** The player's house location name (varbit 2187), or null when no house is detected. */
    public String getHouseLocationName() { return panelVarbits.houseLocationName(); }

    /**
     * A recognised piece of POH furniture spawning is unambiguous "we're inside a house" evidence
     * (see {@link PohScanner#isRecognised}), independent of any coordinate math.
     */
    @Subscribe public void onGameObjectSpawned(GameObjectSpawned event) {
        pohDetection.furnitureSpawned(event.getGameObject().getId());
    }

    @Subscribe public void onDecorativeObjectSpawned(DecorativeObjectSpawned event) {
        pohDetection.furnitureSpawned(event.getDecorativeObject().getId());
    }

    @Subscribe public void onWallObjectSpawned(WallObjectSpawned event) {
        pohDetection.furnitureSpawned(event.getWallObject().getId());
    }

    /**
     * Hands the house scan's portals to the live config (every planning copy inherits them); a
     * scan that just changed also re-reads the config and reroutes, a restored one waits for the
     * next route.
     */
    private void applyPohPortalScan(boolean changed) {
        if (pathfinderConfig == null || pohDetection == null) return;
        nexus = pohDetection.hasNexus() && isLoggedIn() ? new PohNexus(client) : null;
        nexusMenuExtras = hostVisit.kind() == Kind.OWN && nexus != null && PohNexus.menuOpen(client) && !PohNexus.differentOpenMenu(client)
            ? PohNexus.visibleEntries(client, InterfaceID.TelenexusTeleport.EXTRAS) : List.of();
        pathfinderConfig.setPohPortalScan(pohDetection.isConfirmed() ? pohDetection.builtPortals() : null, pohDetection.hasNexus());
        if (changed) refreshTravelNetwork();
    }

    private void refreshTravelNetwork() {
        pathfinderConfig.refresh();
        routes.recompute();
    }

    public boolean isPohScanned() { return pohDetection != null && pohDetection.isScanned(); }

    /** Called by the panel; the service performs the scan on subsequent client ticks. */
    public void rescanPoh() {
        clientThread.invokeLater(() -> {
            trackHouseVisit();
            if (pohDetection != null && isLoggedIn()
                && (hostVisit.kind() == Kind.OWN || hostVisit.kind() == Kind.OUTSIDE)) pohDetection.requestRescan();
            refreshTravelOptions();
        });
    }

    void hostRouting(boolean enabled) {
        clientThread.invokeLater(() -> {
            hostVisit.enable(enabled && HostedHouse.eligible(client));
            trackHouseVisit();
        });
    }

    void useCurrentHost(boolean enabled, long generation) {
        clientThread.invokeLater(() -> {
            if (hostVisit.kind() == Kind.HOST && hostVisit.generation() == generation) hostVisit.useThisHost(enabled);
        });
    }

    void visitBoard() {
        destination.visitStop(Set.of(HostedHouse.BOARD), "Rimmington house advertisement board", false);
    }

    void scanVisit(Kind choice, long generation) {
        clientThread.invokeLater(() -> {
            trackHouseVisit();
            if (hostVisit.generation() != generation || hostVisit.kind() == Kind.OUTSIDE) return;
            hostVisit.choose(choice);
            if (choice != hostVisit.kind()) return;
            if (choice == Kind.OWN) pohDetection.requestRescan();
            else hostVisit.startScan();
            refreshTravelOptions();
        });
    }

    private void trackHouseVisit() {
        if (!isLoggedIn()) return;
        hostVisit.eligibility(HostedHouse.eligible(client));
        hostVisit.currentEligible(HostedHouse.canUseCurrent(client));
        var view = client.getTopLevelWorldView();
        boolean house = PlayerOwnedHouse.isHouseScene(view);
        var previous = hostVisit.kind();
        hostVisit.locate(house, house && PohNexus.differentOpenMenu(client),
            house && client.getVarbitValue(VarbitID.POH_BUILDING_MODE) == 1, client.getTickCount());
        if (hostVisit.kind() == Kind.OWN) pohDetection.observeOwnVisit();
        if (previous != Kind.HOST && hostVisit.kind() == Kind.HOST) hostVisit.startScan();
        if (hostVisit.sampleDue(client.getTickCount())) {
            var scene = new PlayerOwnedHouse.HouseScene(view, () -> true);
            hostVisit.sample(PohDetectionService.loadedFurniture(scene, pathfinderConfig.getPohPortalNames().keySet()));
        }
        if (hostVisit.kind() == Kind.HOST && PohNexus.menuOpen(client))
            hostVisit.menu(PohNexus.openHouseSlots(client), PohNexus.visibleEntries(client, InterfaceID.TelenexusTeleport.TEXT1));
        if (!hostVisit.consumeChange()) return;
        boolean inside = hostVisit.kind() == Kind.HOST;
        boolean enabled = inside ? hostVisit.useThisHost() && hostVisit.currentEligible() : hostVisit.enabled();
        if (pathfinderConfig != null && pathfinderConfig.setHostedVisit(enabled
            ? new HostedHouse(true, inside, hostVisit.furniture(), hostVisit.slots(), hostVisit.entrance()) : HostedHouse.OFF)) {
            refreshTravelNetwork();
        }
        refreshTravelOptions();
    }

    public boolean isPohRescanPending() { return pohDetection != null && pohDetection.isRescanPending(); }

    List<String> nexusDestinations() {
        PohNexus current = nexus;
        return current == null ? null : current.destinations;
    }

    String nexusShortcut() {
        PohNexus current = nexus;
        return current == null ? null : current.shortcut;
    }

    List<String> houseFurnitureEdits() {
        List<String> edits = new ArrayList<>();
        var saved = hasConfirmedHouse() ? pohDetection().detected() : null;
        if (saved != null) saved.forEachSetting((key, value) -> {
            if (!value.equals(configValue(key, value.getClass()))) edits.add(configItem(key).name());
        });
        else if (configManager != null) {
            for (String key : configManager.getRSProfileConfigurationKeys(CONFIG_GROUP, configManager.getRSProfileKey(), ""))
                if (PohFurnitureSettings.contains(key)) edits.add(configItem(key).name());
            Collections.sort(edits);
        }
        return edits;
    }

    List<String> nexusMenuExtras() { return nexusMenuExtras; }

    boolean hasConfirmedHouse() { return pohDetection != null && pohDetection.isConfirmed(); }

    String houseRescanMessage() { return pohDetection == null ? null : pohDetection.rescanMessage(); }

    ImmutableListMultimap<String, String> detectedFurnitureGroups() {
        return pohDetection == null ? ImmutableListMultimap.of() : pohDetection.furnitureGroups();
    }

    ImmutableListMultimap<String, String> detectedFurnitureGroups(PohScanner.Detected visitFurniture) {
        return pohDetection == null ? ImmutableListMultimap.of() : pohDetection.furnitureGroups(visitFurniture);
    }

    /** The furniture the last house scan recognised, as display names (empty until scanned). */
    public List<String> getDetectedPohFurniture() {
        return pohDetection == null ? List.of() : pohDetection.detectedNames();
    }

    String balloonWarning() { return panelVarbits.balloonWarning(config, visitedBalloonStation(), balloonStorage.counts()); }

    /** The chat-parsed stored log counts, in {@link BalloonLogStorage#TYPE_NAMES} order. */
    public int[] getBalloonStoredCounts() { return balloonStorage.counts().clone(); }

    boolean visitedBalloonStation() { return balloonStorage.visited(); }

    /** Item images for the panel's Log storage icons. */

    /**
     * The specific reason a catalog method is unavailable ("Requires 60 Mining", "Missing item:
     * Willow logs"), or null when nothing more specific than its status is known.
     */
    public String methodUnavailabilityDetail(TeleportMethod method) {
        AlternativeRoutesService service = routes.service();
        return service == null ? null : service.getAvailabilityDetails().get(method);
    }

    /** The live config, for panel controls that mirror config items (the configuration sections). */
    public ShortestPathConfig getGpsConfig() { return config; }

    /**
     * Whether the spirit-tree travel menu has been seen this session, so the planted-tree set is
     * known. Until then the panel shows a sync hint and farmable trees are treated conservatively.
     */
    public boolean isSpiritTreeSynced() { return spiritTrees != null && spiritTrees.isSynced(); }

    /**
     * The farmable spirit trees currently detected as planted-and-grown (menu order), or empty when
     * not synced. For the panel's Spirit trees section.
     */
    public List<String> getAvailablePlantedSpiritTrees() {
        return spiritTrees == null ? List.of() : spiritTrees.planted();
    }

    /**
     * Writes a setting from the panel's configuration sections (POH, wilderness, balloons).
     * Persisting through the ConfigManager keeps the panel and the RuneLite config UI in sync (same
     * keys), and the resulting ConfigChanged event re-caches values and regenerates the routes
     * (route-affecting keys per ConfigOverrides.affectsRouting).
     */
    public void setPanelConfig(String key, Object value) {
        if (PohFurnitureSettings.contains(key) && configManager.getRSProfileKey() != null)
            houseFurniture.set(key, value);
        else configManager.setConfiguration(CONFIG_GROUP, key, value);
    }

    /** A config item the side panel binds by key: its name is the control's label, its description the tooltip. */
    ConfigItem configItem(String key) {
        ConfigItem item = configItems.get(key);
        if (item == null) throw new IllegalArgumentException("no config item " + key);
        return item;
    }

    /** A config item's stored value by key; RuneLite writes every default at plugin start, so one exists. */
    <T> T configValue(String key, Class<T> type) {
        T fallback = configManager.getConfiguration(CONFIG_GROUP, key, type);
        return houseFurniture != null && PohFurnitureSettings.contains(key) ? houseFurniture.value(key, type, fallback) : fallback;
    }

    /**
     * The engine's own accessible-bank standing tiles (upstream-curated; the same set that flips
     * bank-detour routing). Unioned into "nearest bank" targets so the feature can never disagree
     * with what the engine considers a bank — the amenity dump misses oddly-named bank objects
     * (Slepe's "Bank Chest-wreck" defeated its name matching).
     */
    public Set<Integer> getEngineBankTiles() {
        if (pathfinderConfig == null) return Set.of();
        Set<Integer> tiles = pathfinderConfig.getDestinations("bank");
        return tiles == null ? Set.of() : tiles;
    }

    List<RouteOption> panelRoutes() { return routes.panelRoutes(); }

    public void selectRoute(int index) {
        List<RouteOption> page = panelRoutes();
        if (index >= 0 && index < page.size()) selectRoute(page.get(index), getPathTargets());
    }

    void selectRoute(RouteOption route, Set<Integer> targets) { routes.select(route, targets); }

    List<String> packingList() { return destination.packingList(); }

    void bankForRoute(RouteOption route) { destination.goToNearestBank(false, route); }

    // The exclusion API (see MethodExclusions). No recalculation on a change: exclusions apply on
    // the next "Refresh routes to target" (or any other recompute); the panel refreshes so the
    // catalog icons and counts update. Single changes hop to the client thread; the panel's bulk
    // toggles mutate the concurrent set directly.

    public void excludeMethod(TeleportMethod method) { clientThread.invoke(() -> exclusions.exclude(method)); }

    public void includeMethod(TeleportMethod method) { clientThread.invoke(() -> exclusions.include(method)); }

    public void excludeMethods(Collection<TeleportMethod> methods) { exclusions.excludeAll(methods); }

    public void includeMethods(Collection<TeleportMethod> methods) { exclusions.includeAll(methods); }

    /** The search box's recent selections, most recent first. */
    public List<Destinations.Entry> getSearchHistory() { return searchMemory.history(); }

    /** Records a search selection at the front of the persisted history (deduplicated, capped). */
    public void recordSearchSelection(Destinations.Entry entry) { searchMemory.recordSelection(entry); }

    /** The player's saved favourite positions, in saved order. */
    public List<Destinations.Entry> getFavoriteDestinations() { return searchMemory.favorites(); }

    /** Saves a favourite position; a favourite with the same label is replaced. */
    public void addFavoriteDestination(String label, int packedPosition) {
        tryAddFavoriteDestination(label, packedPosition);
    }

    boolean tryAddFavoriteDestination(String label, int packedPosition) { return searchMemory.addFavorite(label, packedPosition); }

    public void removeFavoriteDestination(Destinations.Entry favorite) { searchMemory.removeFavorite(favorite); }

    /**
     * Manually (re)compute the alternative routes for whatever destination GPS currently has
     * set — read live from the active pathfinder. With no target set, just refreshes the methods catalog.
     */
    /** Clears the current destination and its route (panel Clear button / clear-path hotkey). */
    public void clearTarget() { destination.clearLater(); }

    public void recomputeAlternatives() { routes.recompute(); }

    /**
     * The start tile to search alternatives from: the player's current (instance-correct) location,
     * matching what GPS itself uses for recalculation, falling back to the destination's recorded
     * start. Client thread.
     */
    int altStart() {
        Player localPlayer = client.getLocalPlayer();
        if (localPlayer != null) return routingLocation(localPlayer);
        return destination.start();
    }

    public boolean canLoadMoreRoutes() { return routes.canLoadMore(); }

    public void loadMoreRoutes() { routes.loadMore(); }

    // The displayed route's directions, built once per route instance (see DirectionsCache).
    private final DirectionsCache directions = new DirectionsCache();
    // Bumped on every inventory or equipment change: the directions' item callouts follow it.
    private int itemsVersion;

    int itemsVersion() { return itemsVersion; }

    /** The step-by-step directions for {@code route}, cached per route instance. */
    public List<RouteDirections.Step> getRouteDirections(RouteOption route) { return directions.of(this, route); }

    /**
     * Where the current destination came from ("map pin", "Quest Helper", ...) or null when unknown.
     */
    public String getTargetSource() { return destination.source(); }

    /**
     * Reports an issue WITHOUT sending or touching anything outside the panel: the routing
     * context (see IssueReport) is shown in a text box at the top of the panel for the player to
     * copy BY HAND, and a plain, static GitHub new-issue link opens (the repo's issue template
     * says where to paste). No pre-filled URL, no clipboard API: nothing for the hub review to
     * flag, and the player sees exactly what they share.
     */
    public void reportIssue() {
        // Item names come from the item definitions, which are client-thread-only: build the
        // whole body there; the panel work then happens on the EDT.
        clientThread.invokeLater(() -> {
            String context = new IssueReport(this).body();
            SwingUtilities.invokeLater(() -> {
                if (altPanel != null) altPanel.showReportContext(context);
                LinkBrowser.browse(BuildInfo.GITHUB_NEW_ISSUE);
            });
        });
    }

    /** Writes the routing-state snapshot (see DebugSnapshot); the panel's "Save debug snapshot". */
    public void captureDebugSnapshot() { clientThread.invokeLater(() -> new DebugSnapshot(this).capture()); }

    /** World-map pixel projection, for the map overlays. */
    WorldMapProjection worldMap() { return worldMap; }

    /** The minimap clip shape, for the minimap overlay. */
    MinimapClip minimapClip() { return minimapClip; }

    // ---- State the diagnostics classes (IssueReport, DebugSnapshot) read; package-private ----

    RouteSession session() { return session; }

    List<TeleportMethod> teleportCatalog() { return routes.catalog(); }

    Map<TeleportMethod, MethodAvailability> unavailableMethods() { return routes.unavailable(); }

    ShortestPathPanel panel() { return altPanel; }

    /** The original starting tile while on the outbound leg, or UNDEFINED for a one-way generation. */
    int roundTripReturnTile() { return destination.returnTile(); }

    PohDetectionService pohDetection() { return pohDetection; }

    boolean spiritTreesParsedLive() { return spiritTrees != null && spiritTrees.isParsedLive(); }

    AlternativeRoutesService altRoutesService() { return routes.service(); }

    RouteDirectionsOverlay routeDirectionsOverlay() { return routeDirectionsOverlay; }

    Gson gson() { return gson; }

    /** Reset excluded methods (the burger menu). Seasonal methods are gated by their own toggle, not here. */
    public void clearExclusions() { clientThread.invoke(exclusions::clear); }

    /**
     * Whether the displayed route list was generated with different method exclusions than are
     * currently selected — i.e. the user toggled methods since and hasn't pressed Refresh yet.
     */
    public boolean isRouteListStale() { return exclusions.isStale(); }

    public AlternativeRoutesMode getRoutesMode() { return routes.mode(); }

    AlternativeRoutesService createRouteGenerator() { return new AlternativeRoutesService(clientThread, pathfinderConfig.copyForPlanning()); }

    boolean isGearPlanningOpen() { return routes.mode().showsPlanningRoutes(); }
    void setGearPlanningOpen(boolean open) { routes.setGearPlanningOpen(open); }
    boolean isMissingGearIncluded() { return routes.isMissingGearIncluded(); }
    void setMissingGearIncluded(boolean include) { routes.setMissingGearIncluded(include); }
    boolean isGearPlanningBusy() { return routes.isGearPlanningBusy(); }

    AlternativeRoutesMode getBankRoutesMode() { return routes.bankMode(); }

    boolean needsBankSync() { return bankSnapshots != null && bankSnapshots.needsSync(); }

    /** Whether this character has a complete live or saved bank. */
    public boolean isBankContentsKnown() { return bankSnapshots != null && bankSnapshots.isKnown(); }

    /**
     * Whether the known bank contents were restored from a previous session's saved snapshot rather
     * than seen live — the panel labels the source, since a restored snapshot can be stale.
     */
    public boolean isBankRestored() { return bankSnapshots != null && bankSnapshots.isRestored(); }

    public void setRoutesMode(AlternativeRoutesMode mode) { routes.setMode(mode); }

    /** Called by the panel when the GPS sidebar tab is shown or hidden (see RouteController). */
    void setAltPanelVisible(boolean visible) { routes.setPanelVisible(visible); }

}
