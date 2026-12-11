package gps.pathfinder;

import gps.HostedHouse;
import gps.PlayerOwnedHouse;
import gps.ShortestPathConfig;
import gps.transport.Transport;
import gps.transport.TransportType;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.gameval.VarbitID;
import org.junit.Before;
import org.junit.Test;

import static gps.WorldPointUtil.packWorldPoint;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class MinigameAccessTest {
	private final Client client = mock(Client.class, withSettings().stubOnly());
	private final Set<Quest> finished = EnumSet.noneOf(Quest.class);
	private final PathfinderConfig routes = new TestPathfinderConfig(client, new ShortestPathConfig() { }, QuestState.NOT_STARTED, false, false) {
		@Override public QuestState getQuestState(Quest quest) {
			return finished.contains(quest) ? QuestState.FINISHED : QuestState.NOT_STARTED;
		}
	};

	@Before public void login() {
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getWorld()).thenReturn(330);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS));
	}

	private Set<String> available() {
		routes.refresh();
		return Arrays.stream(routes.getUsableTeleports(false))
			.filter(t -> t.getType() == TransportType.TELEPORTATION_MINIGAME)
			.map(t -> t.getDisplayInfo().replace(" Minigame Teleport", "")).collect(Collectors.toSet());
	}

	@Test public void minigameListChecksVisitsConversationsAndBaseSkill() {
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		Set<String> locked = available();
		assertTrue(locked.contains("Bounty Hunter"));
		for (String game : new String[]{"Giants' Foundry", "Tithe Farm", "Mastering Mixology", "Sorceress's Garden", "Mage Training Arena"})
			assertFalse(game, locked.contains(game));
		when(client.getRealSkillLevel(Skill.SMITHING)).thenReturn(15);
		when(client.getRealSkillLevel(Skill.HERBLORE)).thenReturn(60);
		when(client.getRealSkillLevel(Skill.FARMING)).thenReturn(34);
		when(client.getVarbitValue(VarbitID.VARLAMORE_VISITED)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.ZEAH_TITHE_MINIGAME_UNLOCKED)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.OSMAN_WANT_POMES)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.MAGICTRAINING_ENTRA_NOOB)).thenReturn(1);
		finished.add(Quest.CHILDREN_OF_THE_SUN);
		finished.add(Quest.PRINCE_ALI_RESCUE);
		assertTrue(available().containsAll(Set.of("Giants' Foundry", "Tithe Farm", "Mastering Mixology", "Sorceress's Garden", "Mage Training Arena")));
	}

	@Test public void nightmareZoneNeedsFiveDistinctEligibleQuests() {
		finished.addAll(Set.of(Quest.COOKS_ASSISTANT, Quest.FIGHT_ARENA, Quest.LOST_CITY, Quest.HOLY_GRAIL, Quest.TREE_GNOME_VILLAGE));
		assertFalse(available().contains("Nightmare Zone"));
		finished.add(Quest.TROLL_STRONGHOLD);
		assertTrue(available().contains("Nightmare Zone"));
	}

	@Test public void worldRestrictionsApplyToEveryMinigame() {
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		assertEquals(Set.of("Castle Wars", "Clan Wars", "Last Man Standing"), available());
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.PVP));
		assertTrue(available().isEmpty());
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.DEADMAN));
		assertTrue(available().isEmpty());
	}

	@Test public void leavingEitherHouseEnablesCastingOutsideOnTheSameSearch() {
		available();
		for (int house : new int[]{PlayerOwnedHouse.LANDING, HostedHouse.LANDING}) {
			NodeGraph graph = new NodeGraph(32);
			CollisionMap map = routes.getMap();
			VisitedTiles visited = new VisitedTiles(map);
			for (int tile : new int[]{house, packWorldPoint(2953, 3224, 0)}) {
				int start = graph.createStart(tile);
				var candidates = map.getNeighbors(start, visited, routes, 0, false, graph);
				int global = NodeGraph.NO_NODE;
				for (int i = 0; i < candidates.size(); i++)
					if (graph.isAbstract(candidates.get(i))) global = candidates.get(i);
				assertNotEquals(NodeGraph.NO_NODE, global);
				visited.set(global, graph);
				var edges = map.getNeighbors(global, visited, routes, 0, false, graph);
				boolean castle = false;
				for (int i = 0; i < edges.size(); i++) {
					var steps = graph.getPathSteps(edges.get(i));
					Transport transport = steps.get(steps.size() - 1).getTransport();
					if (transport != null && "Castle Wars Minigame Teleport".equals(transport.getDisplayInfo())) castle = true;
				}
				assertEquals(tile != house, castle);
			}
		}
	}
}
