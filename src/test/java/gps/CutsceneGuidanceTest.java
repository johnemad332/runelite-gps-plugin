package gps;

import com.google.gson.Gson;
import gps.pathfinder.PathStep;
import gps.pathfinder.PathfinderConfig;
import gps.pathfinder.TestPathfinderConfig;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.QuestState;
import net.runelite.api.WorldType;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.worldmap.WorldMapPointManager;
import org.junit.Before;
import org.junit.Test;

import static gps.WorldPointUtil.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Replay the messages Quest Helper sends while control and the player's location change. */
public class CutsceneGuidanceTest
{
	private static final int START = packWorldPoint(3200, 3200, 0);
	private static final int GOAL = packWorldPoint(3206, 3200, 0);
	private static final int NEXT = packWorldPoint(3240, 3200, 0);
	private static final int LANDING = packWorldPoint(3220, 3200, 0);
	private final ShortestPathPlugin plugin = new ShortestPathPlugin();
	private final PluginManager manager = mock(PluginManager.class);
	private final CompanionPluginsTest.FakeQuestHelper helper = new CompanionPluginsTest.FakeQuestHelper();
	private final Client client = mock(Client.class);
	private final WorldView view = mock(WorldView.class);
	private final Player player = mock(Player.class);
	private final RouteDirectionsOverlay hud = new RouteDirectionsOverlay(client, plugin);
	private final List<Integer> starts = new ArrayList<>();
	private final List<AlternativeRoutesService.ResultListener> searches = new ArrayList<>();
	private int tick;

	private void inject(String name, Object value) throws ReflectiveOperationException
	{
		var field = ShortestPathPlugin.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(plugin, value);
	}

	@Before
	public void setUp() throws ReflectiveOperationException
	{
		ShortestPathConfig config = new ShortestPathConfig() { };
		ConfigManager profiles = mock(ConfigManager.class);
		when(profiles.getConfiguration("questhelper", "useShortestPath")).thenReturn("true");
		when(manager.getPlugins()).thenReturn(List.of(helper));
		when(manager.isPluginEnabled(helper)).thenReturn(true);
		var companions = new CompanionPlugins(manager, profiles, plugin, () -> { });
		companions.refresh();
		inject("companions", companions);
		ClientThread thread = mock(ClientThread.class);
		doAnswer(i -> { ((Runnable) i.getArgument(0)).run(); return null; }).when(thread).invoke(any(Runnable.class));
		doAnswer(i -> { ((Runnable) i.getArgument(0)).run(); return null; }).when(thread).invokeLater(any(Runnable.class));
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS));
		when(client.getWorldView(WorldView.TOPLEVEL)).thenReturn(view);
		when(client.getTopLevelWorldView()).thenReturn(view);
		when(view.getId()).thenReturn(WorldView.TOPLEVEL);
		when(view.getBaseY()).thenReturn(3200);
		when(player.getWorldView()).thenReturn(view);
		when(player.getLocalLocation()).thenReturn(new LocalPoint(64, 64, WorldView.TOPLEVEL));
		when(player.getAnimation()).thenReturn(-1);
		inject("client", client);
		inject("clientThread", thread);
		inject("configManager", profiles);
		inject("config", config);
		inject("display", OverlaySettings.from(config));
		inject("hud", hud);
		inject("worldMapPointManager", mock(WorldMapPointManager.class));
		inject("routing", mock(PathfinderConfig.class));
		inject("logs", new BalloonLogStorage(profiles, new Gson(), Set.of()));
		inject("banners", new BoatBannerService(client, profiles, "gps", () -> { }));
		inject("fossils", new FossilTravel(client, profiles));
		inject("seaObstacles", new SeaObstacleLearner(client, plugin::getPlayerLocation));
		inject("detector", new PohDetectionService(() -> new PlayerOwnedHouse.HouseScene(view, () -> true),
			() -> false, () -> false, new PohFurnitureSettings(config, profiles), profiles, "gps", () -> { }, Map::of));
		var service = mock(AlternativeRoutesService.class);
		doAnswer(i ->
		{
			Set<Integer> targets = i.getArgument(1);
			if (!targets.isEmpty())
			{
				starts.add(i.getArgument(0));
				searches.add(i.getArgument(8));
			}
			return null;
		}).when(service).generate(anyInt(), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), any());
		var field = ShortestPathPlugin.class.getDeclaredField("routes");
		field.setAccessible(true);
		((RouteController) field.get(plugin)).start(service);
		tick(START, false);
		path(GOAL);
		tick(START, false);
		assertEquals(List.of(START), starts);
	}

	private void path(int destination)
	{
		plugin.onPluginMessage(new PluginMessage("shortestpath", "path",
			Map.of("start", unpackWorldPoint(plugin.getPlayerLocation()), "target", unpackWorldPoint(destination))));
	}

	private void clear()
	{
		plugin.onPluginMessage(new PluginMessage("shortestpath", "clear", Map.of()));
	}

	private void tick(int tile, boolean scene)
	{
		when(client.getTickCount()).thenReturn(++tick);
		when(client.getLocalPlayer()).thenReturn(tile == UNDEFINED ? null : player);
		when(view.getBaseX()).thenReturn(unpackWorldX(tile));
		when(view.getBaseY()).thenReturn(unpackWorldY(tile));
		when(view.getPlane()).thenReturn(unpackWorldPlane(tile));
		when(client.getVarbitValue(VarbitID.CUTSCENE_STATUS)).thenReturn(scene ? 1 : 0);
		plugin.onGameTick(new GameTick());
	}

	private void finishSearch(int index)
	{
		var path = new ArrayList<PathStep>();
		for (int i = 0; i <= 6; i++)
		{
			path.add(new PathStep(packWorldPoint(3200 + i, 3200, 0), false, i, i > 0, null, 0, i == 0 ? 0 : 1));
		}
		var walk = new RouteOption(path, List.of(), List.of(), List.of(), 6, 6, true, Set.of(), List.of(), 6);
		walk.markUsableNow();
		searches.get(index).onUpdate(List.of(walk), List.of(), Map.of(), true);
	}

	private boolean visible()
	{
		var graphics = new BufferedImage(600, 400, BufferedImage.TYPE_INT_ARGB).createGraphics();
		try
		{
			graphics.setFont(FontManager.getRunescapeFont());
			return hud.render(graphics) != null;
		}
		finally
		{
			graphics.dispose();
		}
	}

	@Test
	public void clearingNearTheGoalIsNotAnArrival()
	{
		finishSearch(0);
		assertTrue(visible());
		assertFalse(plugin.getArrivalTiles().contains(START));
		assertEquals(3, hud.getLiveRemainingTicks(), 0);
		clear();
		assertFalse(visible());
		assertFalse(hud.isArrivalShowing());
	}

	@Test
	public void realArrivalStillShowsAndCanBeDismissedEarly()
	{
		finishSearch(0);
		tick(GOAL, false);
		assertTrue(visible());
		assertTrue(hud.isArrivalShowing());
		assertFalse(plugin.hasPathTargets());
		hud.getBounds().setBounds(10, 10, 150, 60);
		assertFalse(hud.dismissArrivalAt(new Point(5, 5)));
		assertTrue(hud.dismissArrivalAt(new Point(20, 20)));
		assertFalse(visible());
		assertFalse(hud.dismissArrivalAt(new Point(20, 20)));
	}

	@Test
	public void sceneMovementCannotFinishASelectedRouteOrRevealTheOldPathOnReturn()
	{
		finishSearch(0);
		plugin.selectRoute(plugin.getDisplayedRoute(), Set.of(GOAL));
		assertTrue(visible());
		tick(GOAL, true);
		assertEquals(Set.of(GOAL), plugin.getPathTargets());
		assertFalse(visible());
		assertTrue(plugin.getDisplayPath().isEmpty());
		tick(LANDING, false);
		assertEquals(List.of(START, LANDING), starts);
		assertTrue(plugin.getDisplayPath().isEmpty());
		assertTrue(plugin.isFindingRoute());
	}

	@Test
	public void cutsceneFlagHidesEvenAnArrivalBeforeTheNextTick()
	{
		finishSearch(0);
		tick(GOAL, false);
		assertTrue(hud.isArrivalShowing());
		VarbitChanged event = new VarbitChanged();
		event.setVarbitId(VarbitID.CUTSCENE_STATUS);
		event.setValue(1);
		plugin.onVarbitChanged(event);
		assertFalse(visible());
		assertFalse(hud.isArrivalShowing());
	}

	@Test
	public void ignoreLateResultsAndResumeOnlyTheLastRequestFromTheFirstValidTile()
	{
		tick(GOAL, true);
		finishSearch(0);
		assertTrue(plugin.getDisplayPath().isEmpty());
		assertFalse(visible());
		clear();
		path(GOAL);
		tick(GOAL, true);
		path(NEXT);
		plugin.recomputeAlternatives();
		tick(GOAL, true);
		tick(UNDEFINED, false);
		assertEquals(List.of(START), starts);
		tick(LANDING, false);
		tick(LANDING, false);
		assertEquals(Set.of(NEXT), plugin.getPathTargets());
		assertEquals(List.of(START, LANDING), starts);
	}

	@Test
	public void clearInCutsceneSurvivesResumeAndDoesNotBlockTheSameTargetLater()
	{
		tick(START, true);
		clear();
		tick(LANDING, false);
		assertTrue(plugin.getPathTargets().isEmpty());
		assertFalse(visible());
		assertEquals(List.of(START), starts);
		path(GOAL);
		tick(LANDING, false);
		assertEquals(List.of(START, LANDING), starts);
	}

	@Test
	public void travelChangeDuringSceneDoesNotRepeatTheLandingSearch()
	{
		tick(START, true);
		VarbitChanged event = new VarbitChanged();
		event.setVarbitId(5376);
		plugin.onVarbitChanged(event);
		tick(START, false);
		finishSearch(1);
		for (int i = 0; i < 8; i++) tick(START, false);
		assertEquals(List.of(START, START), starts);
		assertTrue(visible());
		tick(GOAL, false);
		assertTrue(hud.isArrivalShowing());
	}

	@Test
	public void pausedSearchDoesNotReportMissingRoutesInTheSidebar() throws Exception
	{
		tick(START, true);
		SwingUtilities.invokeAndWait(() ->
		{
			NoticesView notices = new NoticesView(plugin, () -> { });
			notices.show(List.of(), true, true);
			int unrelatedHints = notices.getComponentCount();
			notices.show(List.of(), false, true);
			assertEquals(unrelatedHints, notices.getComponentCount());
		});
	}

	private static final int PORTAL = packWorldPoint(3161, 7710, 0);
	private static final int CASTLE = packWorldPoint(3166, 7711, 0);
	private static final int DUNGEON = packWorldPoint(3168, 7842, 0);
	private static final int SUGADINTI = packWorldPoint(3168, 7828, 1);
	private static final int IVAN = packWorldPoint(3175, 7834, 1);
	private static final int UP = packWorldPoint(3164, 7823, 0);
	private static final int DOWN = packWorldPoint(3171, 7823, 1);

	private RouteOption trip(int from, int end, boolean reached, boolean bank)
	{
		var moves = List.of(new PathStep(from, false, 0), new PathStep(end, bank, 2, !bank, null, 0, 2));
		var method = new TeleportMethod(gps.transport.TransportType.TELEPORTATION_ITEM, "Camulet", end);
		var route = new RouteOption(moves, bank ? List.of(method) : List.of(), bank ? List.of(1) : List.of(),
			bank ? List.of(1) : List.of(), bank ? 2 : 8, bank ? 2 : 8, reached, bank ? Set.of(method) : Set.of(), List.of(0), 0);
		route.markUsableNow();
		return route;
	}

	private void settle(RouteOption... options)
	{
		searches.get(searches.size() - 1).onUpdate(List.of(options), List.of(), Map.of(), true);
	}

	private void palace(boolean inside)
	{
		when(client.getVarbitValue(VarbitID.MYQ6)).thenReturn(112);
		when(client.getVarbitValue(VarbitID.CASTLE_DRAKAN_TELEPORT)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.IN_VAMPYRIUM)).thenReturn(inside ? 1 : 0);
		when(client.getVarbitValue(VarbitID.IN_SUGADINTI_HIDEOUT_INSTANCE)).thenReturn(inside ? 1 : 0);
	}

	@Test
	public void unreachableQuestCannotSuggestCamuletAndCanResumeWithoutAnotherMessage()
	{
		var wrong = trip(START, packWorldPoint(3112, 9283, 1), false, true);
		searches.get(0).onUpdate(List.of(wrong), List.of(), Map.of(), false);
		assertTrue(plugin.panelRoutes().isEmpty());
		settle(wrong);
		assertNull(plugin.getDisplayedRoute());
		assertTrue(plugin.getDisplayPath().isEmpty());
		assertFalse(plugin.isFindingRoute());
		assertTrue(visible());
		for (int i = 0; i < 5; i++) tick(START, false);
		assertEquals(1, starts.size());
		tick(LANDING, false);
		assertEquals(List.of(START, LANDING), starts);
		var walk = trip(LANDING, GOAL, true, false);
		settle(walk);
		assertSame(walk, plugin.getDisplayedRoute());
		clear();
		assertFalse(visible());
	}

	@Test
	public void aMissingQuestRouteHasOneQuietHintUntilTheNextStep()
	{
		settle();
		assertTrue(visible());
		assertFalse(hud.isArrivalShowing());
		path(NEXT);
		tick(START, false);
		var walk = trip(START, NEXT, true, false);
		settle(walk);
		assertSame(walk, plugin.getDisplayedRoute());
	}

	@Test
	public void explicitQuestSourceRejectsPartialWalkButKeepsAnAdjacentObject()
	{
		plugin.onPluginMessage(new PluginMessage("gps", "path", Map.of("target", NEXT, "source", "Quest Helper")));
		tick(START, false);
		var adjacent = trip(START, packWorldPoint(3239, 3200, 0), false, false);
		settle(trip(START, GOAL, false, false), adjacent);
		assertEquals(List.of(adjacent), plugin.panelRoutes());
		assertSame(adjacent, plugin.getDisplayedRoute());
	}

	@Test
	public void castlePortalIsOnlyAnIntermediateStopAndReentryRestoresTheNpc()
	{
		palace(false);
		path(SUGADINTI);
		tick(START, false);
		assertEquals(Set.of(PORTAL), plugin.getPathTargets());
		settle(trip(START, PORTAL, true, false));
		tick(CASTLE, false);
		tick(PORTAL, false);
		assertTrue(visible());
		assertFalse(hud.isArrivalShowing());
		assertTrue(plugin.hasPathTargets());
		palace(true);
		tick(IVAN, false);
		assertEquals(Set.of(SUGADINTI), plugin.getPathTargets());
		assertEquals(Integer.valueOf(IVAN), starts.get(starts.size() - 1));
		var walk = trip(IVAN, SUGADINTI, true, false);
		settle(walk);
		tick(SUGADINTI, false);
		assertTrue(hud.isArrivalShowing());
	}

	@Test
	public void bothPalaceStaircasesPreserveTheCurrentQuestGoal()
	{
		palace(true);
		path(SUGADINTI);
		tick(DUNGEON, false);
		assertEquals(Set.of(UP), plugin.getPathTargets());
		assertEquals("Climb upstairs", plugin.getDestinationLine());
		settle(trip(DUNGEON, UP, true, false));
		tick(UP, false);
		assertTrue(visible());
		assertFalse(hud.isArrivalShowing());
		tick(DOWN, false);
		assertEquals(Set.of(SUGADINTI), plugin.getPathTargets());
		path(DUNGEON);
		tick(IVAN, false);
		assertEquals(Set.of(DOWN), plugin.getPathTargets());
		assertEquals("Climb downstairs", plugin.getDestinationLine());
		tick(UP, false);
		assertEquals(Set.of(DUNGEON), plugin.getPathTargets());
	}

	@Test
	public void preferLocalQuestWalkWithoutOverridingARealPlayerChoice()
	{
		palace(true);
		path(SUGADINTI);
		tick(IVAN, false);
		var walk = trip(IVAN, SUGADINTI, true, false);
		var detour = trip(IVAN, SUGADINTI, true, true);
		settle(detour, walk);
		assertSame(walk, plugin.getDisplayedRoute());
		plugin.selectRoute(detour, Set.of(SUGADINTI));
		assertSame(detour, plugin.getDisplayedRoute());
	}

	@Test
	public void manualPinsAndOtherPluginsKeepTheirOwnClosestApproach()
	{
		palace(false);
		for (String source : List.of("map pin", "Different plugin"))
		{
			plugin.setDestination(SUGADINTI, source);
			tick(START, false);
			assertEquals(Set.of(SUGADINTI), plugin.getPathTargets());
			var partial = trip(START, NEXT, false, false);
			settle(partial);
			assertSame(partial, plugin.getDisplayedRoute());
		}
	}

	@Test
	public void onlyThePalacePhaseRedirectsAndCutsceneClearCannotResurrectIt()
	{
		path(IVAN);
		tick(START, false);
		assertEquals(Set.of(IVAN), plugin.getPathTargets());
		palace(false);
		tick(START, false);
		assertEquals(Set.of(PORTAL), plugin.getPathTargets());
		tick(PORTAL, true);
		clear();
		tick(IVAN, false);
		assertTrue(plugin.getPathTargets().isEmpty());
		assertFalse(visible());
	}

	private TestPathfinderConfig loadMap() throws ReflectiveOperationException
	{
		when(client.getWorld()).thenReturn(302);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getBoostedSkillLevel(any())).thenReturn(99);
		when(client.getRealSkillLevel(any())).thenReturn(99);
		when(client.getVarbitValue(1574)).thenReturn(4);
		when(client.getVarbitValue(4485)).thenReturn(1);
		ItemContainer inventory = mock(ItemContainer.class);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(22400, 1)});
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		var live = new TestPathfinderConfig(client, plugin.getGpsConfig(), QuestState.FINISHED, false, false);
		live.setPohPortalScan(Set.of(), true);
		live.setBankSnapshot(new Item[]{new Item(6707, 1)});
		inject("routing", live);
		return live;
	}

	@Test
	public void realMapDoesNotOfferALockedCastleTeleportOrACamuletSubstitute() throws Exception
	{
		int exchange = packWorldPoint(3162, 3489, 0);
		palace(false);
		when(client.getVarbitValue(VarbitID.CASTLE_DRAKAN_TELEPORT)).thenReturn(0);
		var live = loadMap();
		tick(exchange, false);
		path(SUGADINTI);
		tick(exchange, false);
		var generator = new AlternativeRoutesService(plugin.getClientThread(), live.copyForPlanning());
		try
		{
			var page = TestRoutePages.load(generator, exchange, plugin.getPathTargets(), Set.of(),
				AlternativeRoutesMode.OWNED_WITH_BANK, 10, false, 2, null);
			settle(page.toArray(new RouteOption[0]));
			assertNull(plugin.getDisplayedRoute());
			assertEquals("Follow Quest Helper here", plugin.questHint());
			assertTrue(plugin.panelRoutes().isEmpty());
			assertTrue(plugin.getDisplayPath().isEmpty());
		}
		finally
		{
			generator.shutdown();
		}
	}

	@Test
	public void realMapRoutesToThePortalWithTheMedallionAndKeepsTheCamuletBanked() throws Exception
	{
		int exchange = packWorldPoint(3162, 3489, 0);
		palace(false);
		var live = loadMap();
		tick(exchange, false);
		path(SUGADINTI);
		tick(exchange, false);
		var generator = new AlternativeRoutesService(plugin.getClientThread(), live.copyForPlanning());
		try
		{
			assertEquals(Set.of(PORTAL), plugin.getPathTargets());
			var page = TestRoutePages.load(generator, exchange, plugin.getPathTargets(), Set.of(),
				AlternativeRoutesMode.OWNED_WITH_BANK, 10, false, 2, null);
			settle(page.toArray(new RouteOption[0]));
			var flight = plugin.getDisplayedRoute();
			assertNotNull(flight);
			assertTrue(flight.isReached());
			assertFalse(flight.isViaBank());
			assertEquals(PORTAL, RouteVerdicts.arrivalTile(flight));
			assertEquals("Drakan's medallion: Castle Drakan", flight.getMethods().get(0).label());
			assertEquals("Enter the red portal", plugin.getDestinationLine());
			tick(CASTLE, false);
			tick(PORTAL, false);
			assertEquals("Enter the red portal", plugin.questHint());
			assertFalse(hud.isArrivalShowing());

			palace(true);
			tick(DUNGEON, false);
			assertTrue(nearestDistance(UP, plugin.getPathTargets()) <= 1);
			page = TestRoutePages.load(generator, DUNGEON, plugin.getPathTargets(), Set.of(),
				AlternativeRoutesMode.OWNED_WITH_BANK, 10, false, 2, null);
			settle(page.toArray(new RouteOption[0]));
			assertNotNull(plugin.getDisplayedRoute());
			assertTrue(plugin.getDisplayedRoute().isWalkOnly());
			tick(RouteVerdicts.arrivalTile(plugin.getDisplayedRoute()), false);
			assertEquals("Climb upstairs", plugin.questHint());
			assertFalse(hud.isArrivalShowing());
			tick(IVAN, false);
			assertTrue(nearestDistance(SUGADINTI, plugin.getPathTargets()) <= 1);
		}
		finally
		{
			generator.shutdown();
		}
	}

	@Test
	public void disabledHelperDoesNotClaimAnonymousMessages()
	{
		when(manager.isPluginEnabled(helper)).thenReturn(false);
		plugin.onPluginChanged(null);
		palace(false);
		path(IVAN);
		tick(START, false);
		assertEquals(Set.of(IVAN), plugin.getPathTargets());
		assertFalse(plugin.questTarget());
	}

	@Test
	public void directActionsStayVisibleInsteadOfReportingArrival()
	{
		palace(false);
		path(PORTAL);
		tick(CASTLE, false);
		settle(trip(CASTLE, PORTAL, true, false));
		tick(PORTAL, false);
		assertEquals("Enter the red portal", plugin.questHint());
		assertFalse(hud.isArrivalShowing());
		palace(true);
		tick(DUNGEON, false);
		assertFalse("a delayed quest message must not send us back to the lobby", plugin.hasPathTargets());
		path(UP);
		tick(DUNGEON, false);
		settle(trip(DUNGEON, UP, true, false));
		tick(UP, false);
		assertEquals("Climb upstairs", plugin.questHint());
		assertFalse(hud.isArrivalShowing());
		tick(IVAN, false);
		assertFalse(plugin.hasPathTargets());
		assertFalse(hud.isArrivalShowing());
	}

	@Test
	public void anUpdatedStartDoesNotMixThePortalAndTheOriginalGoal()
	{
		palace(false);
		path(IVAN);
		tick(CASTLE, false);
		plugin.onPluginMessage(new PluginMessage("shortestpath", "path", Map.of("start", unpackWorldPoint(CASTLE))));
		tick(CASTLE, false);
		assertEquals(Set.of(PORTAL), plugin.getPathTargets());
		palace(true);
		tick(SUGADINTI, false);
		assertEquals(Set.of(IVAN), plugin.getPathTargets());
	}

	@Test
	public void aDistantQuestStillPrefersAFasterTeleport()
	{
		path(NEXT);
		tick(START, false);
		var teleport = trip(START, NEXT, true, true);
		settle(trip(START, NEXT, true, false), teleport);
		assertSame(teleport, plugin.getDisplayedRoute());
	}

	@Test
	public void manualAndQuestRequestsForTheSameTileDoNotReuseAPartialRoute()
	{
		plugin.setDestination(IVAN, "map pin");
		tick(START, false);
		var partial = trip(START, NEXT, false, true);
		settle(partial);
		assertSame(partial, plugin.getDisplayedRoute());
		path(IVAN);
		tick(START, false);
		assertNull(plugin.getDisplayedRoute());
		settle(partial);
		assertEquals("Follow Quest Helper here", plugin.questHint());
		plugin.setDestination(IVAN, "map pin");
		tick(START, false);
		settle(partial);
		assertSame(partial, plugin.getDisplayedRoute());
	}
}
