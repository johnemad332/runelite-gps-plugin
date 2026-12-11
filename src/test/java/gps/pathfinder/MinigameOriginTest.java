package gps.pathfinder;

import gps.ShortestPathConfig;
import gps.transport.Transport;
import gps.transport.TransportType;
import net.runelite.api.*;
import org.junit.Test;

import static gps.WorldPointUtil.packWorldPoint;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class MinigameOriginTest {
	@Test public void eachSourceRectangleFitsADistinctMapSquareAndPlane() {
		var occupied = new java.util.HashSet<Integer>();
		for (var row : gps.transport.parser.TsvParser.resourceRows("/minigame-origins.tsv")) {
			var area = gps.WorldPointUtil.surfaceArea(row);
			int x = area.getX(), y = area.getY(), plane = Integer.parseInt(row[5]);
			assertEquals(row[0], x >> 6, (x + area.getWidth() - 1) >> 6);
			assertEquals(row[0], y >> 6, (y + area.getHeight() - 1) >> 6);
			assertTrue(row[0], occupied.add(packWorldPoint(x >> 6, y >> 6, plane)));
		}
	}

	@Test public void arenaFightsAndStagingAreSeparateFromTheBankOverworldAndSpectators() {
		Client client = mock(Client.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		PathfinderConfig routes = new TestPathfinderConfig(client, new ShortestPathConfig() { });
		routes.refresh();
		// Exact arena trapdoor, supply chest and staging stairs from the game map.
		for (int[] tile : new int[][]{{3351, 4645, 0}, {3372, 4645, 0}, {3360, 3272, 1}, {3362, 3277, 1},
				{2656, 2591, 0}, {2400, 9500, 0}, {2850, 6050, 0}})
			assertFalse(tile[0] + "," + tile[1], canCast(routes, tile));
		for (int[] tile : new int[][]{{3350, 4646, 1}, {3362, 3277, 0}, {3381, 3268, 0}, {3315, 3235, 0},
				{2658, 2663, 0}, {2442, 3093, 0}, {3140, 3626, 0}})
			assertTrue(tile[0] + "," + tile[1], canCast(routes, tile));
	}

	private static boolean canCast(PathfinderConfig routes, int[] tile) {
		NodeGraph graph = new NodeGraph(32);
		CollisionMap map = routes.getMap();
		VisitedTiles visited = new VisitedTiles(map);
		int start = graph.createStart(packWorldPoint(tile[0], tile[1], tile[2]));
		var neighbors = map.getNeighbors(start, visited, routes, 0, false, graph);
		for (int i = 0; i < neighbors.size(); i++) {
			int node = neighbors.get(i);
			if (!graph.isAbstract(node)) continue;
			var edges = map.getNeighbors(node, visited, routes, 0, false, graph);
			for (int j = 0; j < edges.size(); j++) {
				var steps = graph.getPathSteps(edges.get(j));
				Transport transport = steps.get(steps.size() - 1).getTransport();
				if (transport != null && transport.isType(TransportType.TELEPORTATION_MINIGAME)) return true;
			}
			return false;
		}
		throw new AssertionError("No teleport origin generated");
	}
}
