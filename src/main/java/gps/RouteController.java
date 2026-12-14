package gps;

import lombok.*;
import lombok.experimental.Accessors;

import gps.pathfinder.*;
import java.util.*;
import javax.swing.*;
import net.runelite.api.*;

import static gps.AlternativeRoutesMode.*;

/**
 * The alternative-routes generation (plan step L35, out of the plugin class): when a generation
 * runs (auto on a target-set change, the panel's Find routes, show more, a mode change), what it
 * runs with (the page budget, the cost band, the mode, the exclusions snapshot) and what happens
 * to its results (the effective order, the session's stream and settle, the panel push, the
 * broadcast to other plugins), plus catalog and route refreshes after an item change and the
 * panel's route pick. The plugin supplies the client-bound facts (the player's tile, the tick,
 * the game state, the round-trip wish) and the collaborators.
 */
@RequiredArgsConstructor @Accessors(fluent = true) final class RouteController {
    private final ShortestPathPlugin plugin;
    private final RouteSession session;
    private final MethodExclusions exclusions;
    private final ChoiceStore choices;
    private final PluginMessageBridge messages;
    // Whether and when the catalog is re-classified after an item change (see CatalogRefresher).
    private final CatalogRefresher catalogRefresh = new CatalogRefresher();
    // The async generator; created at startup with the planning copy, null before and after.
    @Getter private AlternativeRoutesService service;
    // Gear estimates live outside the navigation session. Updating these cannot replace the HUD route.
    private AlternativeRoutesService gearService;
    private volatile int gearRequest, liveRequest;
    private volatile List<RouteOption> suggestions = List.of();
    @Getter @Accessors(fluent = false) private volatile boolean missingGearIncluded, gearPlanningBusy;
    @Getter private volatile AlternativeRoutesMode mode = OWNED_PREPARED;
    @Getter private volatile List<TeleportMethod> catalog = List.of();
    // Catalog methods the player cannot use in the current mode, mapped to why (the panel markers).
    @Getter private volatile Map<TeleportMethod, MethodAvailability> unavailable = Map.of();
    // Optional gear estimates and background catalog updates only run while the sidebar is visible.
    private volatile boolean panelVisible;

    /** Startup, before the panel exists: the saved mode, the generator, the page budget. */
    void start(AlternativeRoutesService generator) {
        loadMode();
        service = generator;
        session.setLimit(defaultLimit());
    }

    void shutdown() {
        liveRequest++;
        clearGear();
        panelVisible = false;
        if (gearService != null) {
            gearService.shutdown();
            gearService = null;
        }
        if (service != null) {
            service.shutdown();
            service = null;
        }
    }

    AlternativeRoutesMode bankMode() {
        if (mode != OWNED_INVENTORY) return mode;
        var bank = choices.loadMode(ChoiceStore.CONFIG_KEY_BANK_MODE);
        return bank == null || bank == OWNED_INVENTORY ? OWNED_PREPARED : bank;
    }

    /** Panel (EDT) entry point: routing state is client-thread owned, so hop over (invoke runs inline when already there). */
    void setMode(AlternativeRoutesMode newMode) {
        plugin.getClientThread().invoke(() -> changeMode(newMode));
    }

    private AlternativeRoutesMode liveMode() { return mode == OWNED_INVENTORY ? mode : OWNED_WITH_BANK; }

    private void changeMode(AlternativeRoutesMode next) {
        if (next == null || next == mode) return;
        var previousScope = liveMode();
        if (next == OWNED_INVENTORY) choices.saveMode(ChoiceStore.CONFIG_KEY_BANK_MODE, mode);
        else if (next.showsPlanningRoutes()) missingGearIncluded = next == ALL_EVERYTHING;
        else choices.rememberMissingGear(missingGearIncluded); // keep the checkbox when a legacy Everything view closes
        choices.saveMode(ChoiceStore.CONFIG_KEY_MODE, next);
        mode = next;
        if (previousScope != liveMode()) repeatSearch();
        else refreshGear();
    }

    void setGearPlanningOpen(boolean open) {
        plugin.getClientThread().invoke(() -> {
            if (mode != OWNED_INVENTORY)
                changeMode(open ? planningMode(missingGearIncluded) : OWNED_WITH_BANK);
        });
    }

    void setMissingGearIncluded(boolean include) {
        plugin.getClientThread().invoke(() -> {
            if (mode.showsPlanningRoutes()) changeMode(planningMode(include));
        });
    }

    private static AlternativeRoutesMode planningMode(boolean include) { return include ? ALL_EVERYTHING : OWNED_PREPARED; }

    private void loadMode() {
        mode = Objects.requireNonNullElse(choices.loadMode(ChoiceStore.CONFIG_KEY_MODE), OWNED_PREPARED);
        var bank = bankMode();
        missingGearIncluded = bank == ALL_EVERYTHING || bank == OWNED_WITH_BANK && choices.rememberedMissingGear();
    }

    void restoreMode() {
        loadMode();
        repeatSearch();
    }

    private void clearGear() {
        gearRequest++;
        suggestions = List.of();
        gearPlanningBusy = false;
        if (gearService != null) gearService.cancel();
    }

    private void refreshGear() {
        clearGear();
        int request = gearRequest;
        var targets = session.lastTargets();
        gearPlanningBusy = service != null && !plugin.isInCutscene() && panelVisible && mode.showsPlanningRoutes() && !targets.isEmpty();
        refreshPanel();
        if (!gearPlanningBusy || session.inFlight()) return;
        if (gearService == null) gearService = plugin.createRouteGenerator();
        gearService.generateGear(session.lastStart(), targets, exclusions.copy(), missingGearIncluded, session.limit(), session.costMultiple(),
            plugin.roundTripReturnTile(), plugin.routeEndpointTolerance(), (rows, methods, locks, done) -> {
                if (!done) return;
                plugin.getClientThread().invoke(() -> {
                    if (request != gearRequest) return;
                    suggestions = List.copyOf(rows);
                    gearPlanningBusy = false;
                    refreshPanel();
                });
            });
    }

    List<RouteOption> panelRoutes() {
        var live = session.routes();
        var gear = suggestions;
        if (gear.isEmpty() || !mode.showsPlanningRoutes()) return live;
        return com.google.common.collect.ImmutableList.<RouteOption>builder().addAll(live).addAll(gear).build();
    }

    /**
     * Manually (re)computes the routes for whatever destination GPS currently has set, read live
     * from the player's position. With no target set there is nothing to route: the methods
     * catalog is marked for its debounced re-classification (see CatalogRefresher) instead of a
     * generation, which used to run, and log, on every bank close.
     */
    void recompute() {
        plugin.getClientThread().invokeLater(() -> {
            var targets = plugin.getPathTargets();
            if (targets.isEmpty()) catalogRefresh.markDirty();
            else searchFromPlayer(targets, defaultLimit());
        });
    }

    /** The configured number of routes to search for per query (clamped to the service's hard cap). */
    int defaultLimit() {
        return routeLimitFor(panelVisible, ConfigOverrides.override("defaultRouteCount", plugin.getGpsConfig().defaultRouteCount()));
    }

    /**
     * The route budget a generation runs with: the SAME whether the side panel is shown or
     * hidden. A panel-hidden run used to search only the primary route (one search, a handful of
     * seeds) and found a different "best" often enough that opening the panel visibly changed
     * the overlay's route (issue #18, field reports). A full run costs tens to a few hundred
     * milliseconds more and streams its first route at the same moment, so the overlay shows that
     * one provisionally and settles once, consistently, with or without the panel. The panel
     * flag is taken only to state the rule where it is decided. Pure, unit-tested.
     */
    static int routeLimitFor(boolean panelVisible, int configured) { return Math.max(1, Math.min(configured, 25)); }

    boolean canLoadMore() { return session.canLoadMore(); }

    /** "Search for more routes": widens the cost band and the route budget, then regenerates. */
    void loadMore() {
        plugin.getClientThread().invoke(() -> {
            // Each poll grows both dimensions of the cap so genuinely more routes surface (see
            // RouteSession.widen): the cost band and the route-count budget, toward the service's
            // runaway backstop. A new destination resets both.
            if (session.widen(defaultLimit(), AlternativeRoutesService.MAX_ROUTES_CAP))
                repeatSearch();
        });
    }

    /**
     * Light auto-detect, run each game tick: when GPS's destination changes (a new target set
     * manually, by Quest Helper, on reaching the previous one) compute the alternatives once.
     * Deliberately keyed on the target SET only, never on start or movement, so live path recalcs
     * cannot thrash it. If it ever misses, the panel's Find routes button forces a recompute.
     */
    void maybeAutoCompute() {
        if (service == null) return;
        var targets = plugin.getPathTargets();
        // The full route budget, panel shown or hidden (see routeLimitFor).
        int desiredLimit = defaultLimit();
        if (session.shouldAutoCompute(targets, desiredLimit)) searchFromPlayer(targets, desiredLimit);
    }

    private void searchFromPlayer(Set<Integer> targets, int limit) {
        // A route from "More" needs the same search range after a supply refresh.
        if (session.selected() == null || session.shouldAutoCompute(targets, limit)) session.setLimit(limit);
        trigger(plugin.altStart(), targets);
    }

    /**
     * The panel's sidebar tab was shown or hidden. Every generation runs with the full route
     * budget regardless (see routeLimitFor); opening the panel only re-checks the auto-compute
     * decision, so a generation that ran under a smaller budget is widened.
     */
    void setPanelVisible(boolean visible) {
        if (panelVisible == visible) return;
        panelVisible = visible;
        plugin.getClientThread().invokeLater(() -> {
            if (panelVisible != visible || service == null) return;
            int previous = liveRequest;
            if (visible) maybeAutoCompute();
            if (previous == liveRequest && mode.showsPlanningRoutes()) refreshGear();
        });
    }

    private void repeatSearch() { trigger(session.lastStart(), session.lastTargets()); }

    /** Starts a generation for {@code targets} from {@code start}; with no target, the catalog alone streams. */
    void trigger(int start, Set<Integer> targets) {
        if (service == null) return;
        if (plugin.isInCutscene()) {
            if (targets.isEmpty()) session.begin(start, targets);
            return;
        }
        // A fresh search includes changes made during the cutscene. Don't queue a duplicate.
        catalogRefresh.refreshed();
        // The session clears the committed route for a NEW destination (so the overlay stays blank
        // until the fresh routes settle) and keeps it for the same one; the previous routes go
        // immediately (the catalog stays) and the new ones stream in as they are found.
        pendingClick = null;
        int request = ++liveRequest;
        var liveMode = liveMode();
        int home = plugin.roundTripReturnTile();
        session.begin(start, targets, liveMode, home);
        // Snapshot the exclusions this generation runs with, so the panel can flag the route list as
        // stale once the user toggles methods afterwards (recalculation is manual via Refresh).
        exclusions.markGenerated();
        refreshGear();
        service.generate(start, session.lastTargets(), exclusions.live(), liveMode, session.limit(), session.costMultiple(),
            home, plugin.routeEndpointTolerance(), (rows, methods, locks, done) -> plugin.getClientThread().invoke(() -> {
                if (request == liveRequest && service != null) onUpdate(rows, methods, locks, done);
            }));
    }

    /** A generation's stream (partial lists as routes are found) and its settle ({@code done}). */
    void onUpdate(List<RouteOption> routes, List<TeleportMethod> newCatalog,
        Map<TeleportMethod, MethodAvailability> newUnavailable, boolean done) {
        // Priorities re-rank the list (effective ETA = cost + tier adjustments): everything
        // downstream (panel, default display pick, rematch) sees the effective order.
        var ordered = plugin.sortByEffectiveOrder(routes);
        catalog = newCatalog;
        unavailable = newUnavailable;
        if (done) {
            // The session re-matches or drops the pick and commits the overlay's route in one step
            // (see RouteSession.settle); the tracker's progress is the pick's progress.
            session.settle(ordered, service.wasMoreLikely(), AlternativeRoutesService.MAX_ROUTES_CAP, plugin::displayedRouteProgress);
            if (pendingClick != null && session.select(pendingClick, plugin.getPathTargets())) plugin.armJourney();
            pendingClick = null;
            // The displayed route just settled: publish it to other plugins (postTransports).
            messages.postTransports();
            if (gearPlanningBusy) {
                refreshGear();
                return;
            }
        }
        else
            // Mid-stream updates deliberately do NOT clear a stale selection: the overlay keeps
            // drawing the picked route steadily while the new list streams in.
            session.stream(ordered);
        refreshPanel();
    }

    private int selectionRequest;
    // An old card can still receive a click while its replacement page is streaming.
    private RouteOption pendingClick;

    /** Act on the exact choice the player saw, even if the list has reordered since the click. */
    void select(RouteOption route, Set<Integer> targets) {
        plugin.getClientThread().invoke(() -> {
            if (!targets.equals(plugin.getPathTargets()) || !targets.equals(session.lastTargets())) return;
            int request = ++selectionRequest;
            pendingClick = null;
            if (!route.isOncePacked()) {
                if (session.inFlight() && !session.routes().contains(route)) pendingClick = route;
                else selectReady(route, targets);
                return;
            }
            if (!panelRoutes().contains(route) || route.needsHost() || route.isRoundTrip()
                || !RouteVerdicts.reachesTarget(route, targets, plugin.routeEndpointTolerance())) return;
            int start = plugin.altStart();
            if (start == session.lastStart()) {
                for (var ready : session.routes()) {
                    if (ready.isUsableNow() && ready.matchesPackingTip(route) && Collections.disjoint(ready.getMethods(), exclusions.live())) {
                        if (session.selected() != ready) selectReady(ready, targets);
                        return;
                    }
                }
            }
            var excluded = exclusions.copy();
            int journey = liveRequest;
            service.searchPackedTrip(start, route, excluded, complete -> plugin.getClientThread().invoke(() -> {
                if (request != selectionRequest || journey != liveRequest || !targets.equals(plugin.getPathTargets())) return;
                if (plugin.altStart() != start || !excluded.equals(exclusions.live())) return;
                if (complete == null) {
                    plugin.bankForRoute(route);
                    return;
                }
                var page = new ArrayList<>(session.routes());
                page.add(complete);
                session.stream(plugin.sortByEffectiveOrder(page));
                selectReady(complete, targets);
            }));
        });
    }


    private void selectReady(RouteOption route, Set<Integer> targets) {
        if (session.select(route, targets)) {
            plugin.armJourney();
            messages.postTransports();
            refreshPanel();
        }
    }

    /**
     * An inventory or equipment change: only the routing-relevant slice of the items dirties the
     * catalog (see CatalogRefresher); without a dependency index yet, every change does. Whether
     * the catalog became dirty.
     */
    boolean itemsChanged(PathfinderConfig pathfinderConfig, ItemContainer inventory, ItemContainer equipment) {
        if (pathfinderConfig != null
            && !catalogRefresh.noteItems(pathfinderConfig.getRoutingItemDependencies().fingerprint(inventory, equipment))) return false;
        availabilityChanged();
        return true;
    }

    // Reject queued live, packed, pricing and gear callbacks immediately. Only the new
    // search is debounced. Retain the chosen journey for rematching after a withdrawal.
    void availabilityChanged() {
        catalogRefresh.markDirty();
        cancelPage();
    }

    void cancelPage() {
        liveRequest++;
        clearGear();
        if (service != null) service.cancel();
        session.resetPage(false);
        if (panelVisible || plugin.isInCutscene()) refreshPanel();
    }

    boolean isCatalogDirty() { return catalogRefresh.isDirty(); }

    /** Revalidate active routes, including explicit selections, when travel items change. */
    void refreshCatalogIfDue() {
        if (service == null || !catalogRefresh.isDirty()) return;
        boolean updateRoute = plugin.hasPathTargets() && !exclusions.isStale();
        if (!catalogRefresh.claim(plugin.getClient().getTickCount(), updateRoute || (panelVisible && plugin.panel() != null),
            session.inFlight(), GameState.LOGGED_IN.equals(plugin.getClient().getGameState()))) return;
        if (updateRoute) {
            recompute();
            return;
        }
        int request = liveRequest;
        service.refreshCatalog(liveMode(), (newCatalog, newUnavailable) -> plugin.getClientThread().invoke(() -> {
            if (request != liveRequest || service == null) return;
            catalog = newCatalog;
            unavailable = newUnavailable;
            refreshPanel();
        }));
    }

    /** Pushes the current routes and catalog to the panel (EDT). */
    void refreshPanel() {
        var panel = plugin.panel();
        if (panel != null) SwingUtilities.invokeLater(() ->
            panel.displayRoutes(panelRoutes(), catalog, unavailable, plugin.getUserExclusions(), session.inFlight(), !session.lastTargets().isEmpty()));
    }
}
