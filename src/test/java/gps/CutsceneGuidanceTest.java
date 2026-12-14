package gps;

import com.google.gson.Gson;
import gps.pathfinder.PathStep;
import gps.pathfinder.PathfinderConfig;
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
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.PluginMessage;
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
		inject("routeDirectionsOverlay", hud);
		inject("worldMapPointManager", mock(WorldMapPointManager.class));
		inject("pathfinderConfig", mock(PathfinderConfig.class));
		inject("balloonStorage", new BalloonLogStorage(profiles, new Gson(), Set.of()));
		inject("boatBannerService", new BoatBannerService(client, profiles, "gps", () -> { }));
		inject("fossilTravel", new FossilTravel(client, profiles));
		inject("seaObstacles", new SeaObstacleLearner(client, plugin::getPlayerLocation));
		inject("pohDetection", new PohDetectionService(() -> new PlayerOwnedHouse.HouseScene(view, () -> true),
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
}
