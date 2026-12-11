package gps.pathfinder;

import gps.*;
import gps.transport.Transport;
import java.util.*;
import java.util.stream.Collectors;
import net.runelite.api.*;
import net.runelite.api.vars.AccountType;
import org.junit.Before;
import org.junit.Test;
import static gps.HostedHouse.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class HostedHouseRoutingTest {
	private final Client client = mock(Client.class);
	private final ShortestPathConfig config = mock(ShortestPathConfig.class);
	private PathfinderConfig base, routes;

	@Before public void setup() {
		when(client.getWorld()).thenReturn(330);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS));
		when(client.getAccountType()).thenReturn(AccountType.NORMAL);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		when(config.calculationCutoff()).thenReturn(30);
		base = new TestPathfinderConfig(client, config, QuestState.FINISHED, false, false);
		routes = base.copyForPlanning();
	}

	private void set(boolean enabled, boolean inside, String scan, Integer... nexus) {
		base.setHostedVisit(enabled ? new HostedHouse(true, inside, PohScanner.decode(scan), Set.of(nexus), WorldPointUtil.UNDEFINED) : HostedHouse.OFF);
		routes.refresh();
	}

	private List<Transport> from(int tile) {
		return Arrays.stream(routes.getTransportsPacked(false).getOrDefault(tile, TransportAvailability.EMPTY_TRANSPORTS))
			.filter(HostedHouse::isRoute).collect(Collectors.toList());
	}

	private boolean reaches(String fragment) {
		return from(LANDING).stream().anyMatch(row -> row.getDisplayInfo().contains(fragment));
	}

	@Test public void normalExitUsesOnlyThisVisitsObservedEntranceAndIgnoresTheVisitorsOwnLocation() {
		int tav = WorldPointUtil.packWorldPoint(2893, 3465, 0);
		assertEquals(Integer.valueOf(tav), base.getHousePortals().get(15477));
		assertEquals(9, base.getHousePortals().size());
		when(client.getVarbitValue(2187)).thenReturn(1); // visitor owns a house in Rimmington
		base.setHostedVisit(new HostedHouse(true, true, null, Set.of(), tav));
		routes.refresh();
		assertEquals(1, from(LANDING).size());
		var exit = from(LANDING).get(0);
		assertEquals(tav, exit.getDestination());
		assertEquals("Leave host house (Taverley)", exit.method().routeLabel());
		assertEquals(Integer.valueOf(4525), exit.objectId());
		assertTrue(ReferenceDijkstra.search(routes, LANDING, Set.of(tav)).reached);
		set(true, true, "NONE");
		assertTrue(from(LANDING).isEmpty());
		set(true, false, "NONE");
		assertFalse(reaches("Leave host house"));
	}

	@Test public void boardOnlyOffersAnExplicitHostWithAnOrnateBox() {
		routes.refresh();
		assertTrue(from(BOARD).isEmpty());
		set(true, false, "NONE");
		assertEquals(1, from(BOARD).size());
		assertEquals(Integer.valueOf(29091), from(BOARD).get(0).objectId());
		assertEquals(LANDING, from(BOARD).get(0).getDestination());
		assertTrue(from(BOARD).get(0).getDisplayInfo().contains("ornate"));
		assertTrue(reaches("Castle Wars"));
		assertTrue(reaches("Grand Exchange"));
		assertFalse(reaches("Nexus"));
		assertFalse(reaches("Chasm of Tears"));
		assertTrue(from(PlayerOwnedHouse.LANDING).isEmpty());
		for (Transport row : from(LANDING)) assertFalse(PlayerOwnedHouse.touches(row));
		assertTrue(ReferenceDijkstra.search(routes, BOARD, Set.of(LANDING)).reached);
		boolean[] directions = new boolean[8];
		routes.getMap().walkingDirections(WorldPointUtil.unpackWorldX(LANDING), WorldPointUtil.unpackWorldY(LANDING),
			WorldPointUtil.unpackWorldPlane(LANDING), directions);
		for (boolean walk : directions) assertFalse(walk);
	}

	@Test public void guestScanGatesEachExitAndKeepsVisitorRequirements() {
		set(true, true, "NONE");
		assertTrue(from(BOARD).isEmpty());
		assertTrue(from(LANDING).isEmpty());
		set(true, true, "BASIC");
		assertTrue(reaches("Castle Wars"));
		assertFalse(reaches("Grand Exchange"));
		set(true, true, "NONE", 1);
		assertTrue(reaches("Portal Nexus: Varrock"));
		assertFalse(reaches("Portal Nexus: Grand Exchange"));
		assertFalse(reaches("Portal Nexus: Falador"));
		when(client.getVarbitValue(4520)).thenReturn(1);
		routes.refresh();
		assertTrue(reaches("Portal Nexus: Grand Exchange"));
		assertFalse(reaches("Castle Wars"));
		set(false, false, "NONE");
		assertTrue(from(BOARD).isEmpty());
		assertTrue(from(LANDING).isEmpty());
	}

	@Test public void onlyScannedChambersAndUsableMountsAppearWithTheirPhysicalIdentity() {
		set(true, true, "NONE,portal:29346,portal:29339,mount:XERICS,mount:MYTHICAL");
		assertTrue(reaches("Kharyrll Portal"));
		assertEquals("Kharyrll Portal", routes.getPohPortalNames().get(29346));
		assertFalse(reaches("Lassar"));
		assertFalse(reaches("Lunar Isle"));
		when(client.getVarbitValue(2448)).thenReturn(125);
		routes.refresh();
		assertTrue(reaches("Lunar Isle"));
		assertFalse(reaches("Honour"));
		assertFalse(reaches("Myths' Guild"));
		assertFalse(reaches("Digsite"));
		var lookout = from(LANDING).stream().filter(row -> row.getDisplayInfo().contains("Lookout")).findFirst().get();
		assertEquals(MethodAvailability.AVAILABLE, routes.getMethodAvailability().get(lookout.method()));
		assertEquals("Host's Xeric's talisman to 1: Lookout", lookout.method().routeLabel());
		assertEquals(lookout.method().routeLabel(), lookout.method().label());
		when(client.getVarbitValue(4916)).thenReturn(1);
		routes.refresh();
		assertTrue(reaches("Honour"));
		routes.rebuildAvailabilityWithExclusions(Set.of(lookout.method()));
		assertFalse(reaches("Lookout"));
		set(true, false, "NONE");
		assertFalse(reaches("Kharyrll"));
		assertFalse(reaches("Honour"));
	}

	private void garden(boolean inside, String scan) {
		routes.setBypassItemPossession(false);
		set(true, inside, scan);
	}

	@Test public void guestRingAndObeliskNeedScannedObjectsAndVisitorUnlocks() {
		garden(true, "NONE,fairyRing,obelisk");
		assertFalse(reaches("B K Q"));
		assertFalse(reaches("Level 19 Wilderness"));
		when(client.getVarbitValue(net.runelite.api.gameval.VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(40);
		routes.refresh();
		assertFalse(reaches("B K Q")); // No staff or diary.
		when(client.getVarbitValue(net.runelite.api.gameval.VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(1);
		when(client.getVarbitValue(4509)).thenReturn(1);
		routes.refresh();
		assertTrue(reaches("B K Q"));
		assertTrue(reaches("Level 19 Wilderness"));
		assertFalse(reaches("D I Q"));
		for (Transport row : from(LANDING)) assertFalse(PlayerOwnedHouse.isInside(row.getDestination()));
		garden(true, "NONE,obelisk");
		assertFalse(reaches("B K Q"));
		assertTrue(reaches("Level 19 Wilderness"));
		garden(false, "NONE,fairyRing,obelisk");
		assertFalse(reaches("B K Q"));
		assertFalse(reaches("Level 19 Wilderness"));
	}

	@Test public void guestSpiritTreeUsesTheVisitorsPlantedPatchesAndQuest() {
		when(config.useSpiritTrees()).thenReturn(true);
		garden(true, "NONE,spiritTree");
		assertTrue(reaches("4: Grand Exchange"));
		assertFalse(reaches("Brimhaven"));
		assertFalse(reaches("Your house"));
		base.availableSpiritTrees = Set.of("Brimhaven");
		routes.refresh();
		assertTrue(reaches("Brimhaven"));
		assertFalse(reaches("Port Sarim"));
		when(config.useSpiritTrees()).thenReturn(false);
		routes.refresh();
		assertFalse(reaches("Brimhaven"));
		when(config.useSpiritTrees()).thenReturn(true);
		base = new TestPathfinderConfig(client, config, QuestState.NOT_STARTED, false, false);
		routes = base.copyForPlanning();
		garden(true, "NONE,spiritTree");
		assertFalse(reaches("4: Grand Exchange"));
	}

	@Test public void positivelyIdentifiedRespawnAndMorytaniaUnlocksBelongToTheVisitor() {
		base = new TestPathfinderConfig(client, config, QuestState.NOT_STARTED, false, false);
		routes = base.copyForPlanning();
		set(true, true, "NONE,portal:29346,portal:60798", 9, 40);
		assertFalse(reaches("Kharyrll"));
		assertTrue(reaches("Respawn (Lumbridge)")); // Prifddinas is impossible before Song of the Elves.
		when(client.getVarbitValue(668)).thenReturn(1);
		routes.refresh();
		assertTrue(reaches("Respawn (Falador)"));
		assertFalse(reaches("Respawn (Prifddinas)"));
		assertFalse(reaches("Respawn (Lumbridge)"));
	}

	@Test public void scannedGuestCanUseFurnitureOnOtherMembersWorlds() {
		when(client.getWorld()).thenReturn(302);
		for (AccountType account : AccountType.values()) {
			when(client.getAccountType()).thenReturn(account);
			boolean allowed = account == AccountType.NORMAL || account.isGroupIronman();
			assertEquals(allowed, HostedHouse.canUseCurrent(client));
			set(true, true, "BASIC");
			assertEquals(allowed, reaches("Castle Wars"));
			assertTrue(from(BOARD).isEmpty());
		}
		when(client.getAccountType()).thenReturn(AccountType.GROUP_IRONMAN);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.SKILL_TOTAL));
		assertTrue(HostedHouse.canUseCurrent(client));
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.DEADMAN));
		assertFalse(HostedHouse.canUseCurrent(client));
		set(true, false, "ORNATE");
		assertTrue(from(BOARD).isEmpty());
		assertTrue(from(LANDING).isEmpty());
	}

	@Test public void boardRequiresAnUnrestrictedAccountOnAHousePartyWorld() {
		set(true, false, "ORNATE", 1);
		for (int world : List.of(330, 426, 465, 512)) {
			when(client.getWorld()).thenReturn(world);
			assertTrue(HostedHouse.eligible(client));
		}
		when(client.getWorld()).thenReturn(331);
		routes.refresh();
		assertTrue(from(BOARD).isEmpty());
		when(client.getWorld()).thenReturn(330);
		for (AccountType account : AccountType.values()) {
			when(client.getAccountType()).thenReturn(account);
			assertEquals(account == AccountType.NORMAL, HostedHouse.eligible(client));
		}
		when(client.getAccountType()).thenReturn(null);
		assertFalse(HostedHouse.eligible(client));
		when(client.getAccountType()).thenReturn(AccountType.NORMAL);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS, WorldType.SEASONAL));
		assertFalse(HostedHouse.eligible(client));
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		assertFalse(HostedHouse.eligible(client));
		when(client.getGameState()).thenReturn(GameState.LOGIN_SCREEN);
		assertFalse(HostedHouse.eligible(client));
	}
}
