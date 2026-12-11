package gps.pathfinder;

import gps.*;
import gps.transport.Transport;
import gps.transport.TransportLoader;
import gps.transport.TransportType;
import java.util.*;
import java.util.stream.Collectors;
import net.runelite.api.*;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class RespawnRoutesTest {
	@Test public void aPlannedRingOnlyGoesToOneSelectedSpawnEvenInMissingUnlockMode() {
		var client = mock(Client.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS));
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		var base = new TestPathfinderConfig(client, new ShortestPathConfig() { }, QuestState.FINISHED, false, false);
		var routes = base.copyForPlanning();
		routes.refresh();
		assertTrue(rings(routes).isEmpty());
		when(client.getVarbitValue(VarbitID.FALADOR_SPAWN)).thenReturn(1);
		routes.refresh();
		assertEquals(Set.of("Ring of returning (Falador)"), rings(routes));
		when(client.getVarbitValue(VarbitID.FALADOR_SPAWN)).thenReturn(0);
		base.setConfirmedRespawn(RespawnPoint.PRIFDDINAS);
		routes.refresh();
		assertEquals(Set.of("Ring of returning (Prifddinas)"), rings(routes));
		base.setConfirmedRespawn(null);
		routes.refresh();
		assertTrue(rings(routes).isEmpty());
		routes = new TestPathfinderConfig(client, new ShortestPathConfig() { }, QuestState.NOT_STARTED, false, false).copyForPlanning();
		routes.refresh();
		assertEquals(Set.of("Ring of returning (Lumbridge)"), rings(routes));
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.DEADMAN));
		routes.refresh();
		assertTrue(rings(routes).isEmpty());
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		routes.refresh();
		assertTrue(rings(routes).isEmpty());
	}

	private Set<String> rings(PathfinderConfig routes) {
		return Arrays.stream(routes.getUsableTeleports(false)).filter(row -> row.hasDisplayInfo("Ring of returning"))
			.map(Transport::getDisplayInfo).collect(Collectors.toSet());
	}

	@Test public void bountyTargetAndEmergencyEffectsAreNeverFixedMapShortcuts() {
		for (var group : TransportLoader.loadAllFromResources().values()) for (var row : group) {
			assertFalse(row.hasDisplayInfo("Teleport to Target"));
			if (row.getType() != TransportType.TELEPORTATION_ITEM || row.getItemRequirements() == null) continue;
			for (var req : row.getItemRequirements().getRequirements())
				for (int id : req.getItemIds()) assertFalse("Uncommandable or unknown landing for item " + id,
					id == ItemID.TARGET_TELEPORT || id == ItemID.RING_OF_LIFE);
		}
	}
}
