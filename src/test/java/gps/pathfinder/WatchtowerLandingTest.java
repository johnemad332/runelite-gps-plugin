package gps.pathfinder;

import gps.ShortestPathConfig;
import gps.TeleportMethod;
import gps.transport.Transport;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Skill;
import org.junit.Test;

import static gps.WorldPointUtil.packWorldPoint;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class WatchtowerLandingTest
{
	private static final int TOP_FLOOR = packWorldPoint(2933, 4712, 2);
	private static final int YANILLE = packWorldPoint(2584, 3097, 0);

	@Test
	public void standardAndSwapSpellsKeepBothWatchtowerAndDiaryDestinations()
	{
		PathfinderConfig config = new TestPathfinderConfig(mock(Client.class), new ShortestPathConfig() { });
		Set<String> variants = new HashSet<>();
		for (Transport transport : config.getAllTransports())
		{
			String method = transport.getDisplayInfo();
			if ("Watchtower Teleport".equals(method) || "Watchtower Teleport: Yanille".equals(method))
			{
				assertEquals(method.endsWith("Yanille") ? YANILLE : TOP_FLOOR, transport.getDestination());
				variants.add(method + (transport.getNote() == null ? " standard" : " swap"));
			}
		}
		assertEquals(Set.of("Watchtower Teleport standard", "Watchtower Teleport swap",
			"Watchtower Teleport: Yanille standard", "Watchtower Teleport: Yanille swap"), variants);
	}

	@Test
	public void towerTeleportsRequireBothLaddersBeforeReachingTheGround()
	{
		Client client = mock(Client.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		PathfinderConfig config = new TestPathfinderConfig(client, new ShortestPathConfig() { }).copyForPlanning();
		config.refresh();
		int start = packWorldPoint(3162, 3489, 0);
		int ground = packWorldPoint(2544, 3112, 0);
		for (String method : List.of("Watchtower tablet", "Watchtower Teleport"))
		{
			Set<TeleportMethod> others = new HashSet<>(config.getMethodCatalog());
			others.removeIf(m -> method.equals(m.getDisplayInfo()));
			config.rebuildAvailabilityWithExclusions(others);
			Pathfinder path = new Pathfinder(config, start, Set.of(ground));
			path.run();
			assertTrue(path.getResult().isReached());
			var moves = path.getPath().stream().map(PathStep::getTransport)
				.filter(t -> t != null).collect(Collectors.toList());
			assertEquals(method, moves.get(0).getDisplayInfo());
			assertEquals(TOP_FLOOR, moves.get(0).getDestination());
			assertEquals("Both ladders lead out of the completed-quest tower",
				List.of(2797, 17122), moves.stream().skip(1).map(t -> t.objectId()).collect(Collectors.toList()));
			assertEquals(packWorldPoint(2549, 3112, 1), moves.get(1).getDestination());
		}
	}
}
