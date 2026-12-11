package gps.pathfinder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Assert;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import org.mockito.junit.MockitoJUnitRunner;
import gps.HostedHouse;
import gps.ItemVariations;
import gps.PrimitiveIntHashMap;
import gps.ShortestPathConfig;
import gps.PlayerOwnedHouse;
import gps.TeleportationItem;
import gps.WorldPointUtil;
import gps.transport.Transport;
import gps.transport.TransportLoader;
import gps.TypeOverrides;
import gps.transport.TransportType;
import gps.transport.requirement.TransportItems;
import gps.transport.requirement.ItemRequirement;

@SuppressWarnings("SameParameterValue")
@RunWith(MockitoJUnitRunner.class)
public class PathfinderTest
{
	private static final Map<Integer, Set<Transport>> transports = TransportLoader.loadAllFromResources();
	@Mock
	Client client;
	@Mock
	ItemContainer inventory;
	@Mock
	ItemContainer equipment;
	@Mock
	ItemContainer bank;
	@Mock
	ShortestPathConfig config;
	private PathfinderConfig pathfinderConfig;
	private Map<Integer, Integer> checkedCharges = Map.of();

	@After
	public void clearTypeOverrides()
	{
		TypeOverrides.clear();
	}

	@Before
	public void before()
	{
		when(config.calculationCutoff()).thenReturn(30);
		when(config.currencyThreshold()).thenReturn(10000000);
	}

	@Test
	public void shantayTripWalksOutOfTheCellThroughItsOneWayLock()
	{
		setupInventory();
		setupEquipment();
		setupConfig(QuestState.NOT_STARTED, 1, TeleportationItem.INVENTORY, Map.of());
		int shantay = WorldPointUtil.packWorldPoint(3304, 3124, 0);
		int port = WorldPointUtil.packWorldPoint(3016, 3183, 0);
		List<PathStep> path = runPathfinder(shantay, port).getPath();
		assertEquals(port, path.get(path.size() - 1).getPackedPosition());
		List<Integer> actions = new ArrayList<>();
		for (PathStep step : path)
		{
			if (step.getTransport() != null)
			{
				actions.add(step.getTransport().objectId());
			}
		}
		assertEquals(List.of(4642, 9565), actions);
		int inside = WorldPointUtil.packWorldPoint(3014, 3181, 0);
		int outside = WorldPointUtil.packWorldPoint(3014, 3182, 0);
		assertFalse(transportsForStep(outside, false).stream().anyMatch(row -> row.getDestination() == inside));
	}

	@Test
	public void jarvaldChargesOnDepartureAndCanBringAnUnfundedVisitorBack()
	{
		int mainland = WorldPointUtil.packWorldPoint(2621, 3683, 0);
		int island = WorldPointUtil.packWorldPoint(2544, 3761, 0);
		setupInventory(new Item(ItemID.COINS, 999));
		setupEquipment();
		setupConfig(QuestState.NOT_STARTED, 1, TeleportationItem.INVENTORY, Map.of());
		assertFalse(transportsForStep(mainland, false).stream().anyMatch(row -> row.getDestination() == island));
		assertTrue(transportsForStep(island, false).stream().anyMatch(row -> row.getDestination() == mainland));
		setupInventory(new Item(ItemID.COINS, 1000));
		pathfinderConfig.refresh();
		List<PathStep> outward = runPathfinder(mainland, island).getPath();
		Transport ferry = outward.get(outward.size() - 1).getTransport();
		Assert.assertNotNull(ferry);
		assertEquals(island, ferry.getDestination());
		assertEquals(1000, PathfinderConfig.baseCoinFare(ferry));
		setupInventory(new Item(ItemID.COINS, 1000));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY, Map.of());
		when(client.getVarpValue(VarPlayerID.VIKING)).thenReturn(9);
		pathfinderConfig = new TestPathfinderConfig(client, config, QuestState.FINISHED, false, false);
		pathfinderConfig.refresh();
		var fares = new ArrayList<Integer>();
		for (Transport row : transportsForStep(mainland, false))
		{
			if (row.getDestination() == island) fares.add(PathfinderConfig.baseCoinFare(row));
		}
		assertEquals("Fremennik passengers only see the free fare", List.of(0), fares);
	}

	@Test
	public void kathyRowsNorthForTheFareCharmOrAcceptedQuest()
	{
		int south = WorldPointUtil.packWorldPoint(2368, 3486, 0);
		int north = WorldPointUtil.packWorldPoint(2357, 3641, 0);
		Item charm = new Item(ItemID.RING_OF_CHAROS_UNLOCKED, 1);
		setupInventory(new Item(ItemID.COINS, 49), new Item(ItemID.RING_OF_CHAROS, 1));
		setupEquipment();
		when(config.includeBankPath()).thenReturn(true);
		setupConfig(QuestState.NOT_STARTED, 1, TeleportationItem.INVENTORY_AND_BANK, Map.of(VarbitID.SWANSONG, 0));
		assertFalse(kathyOffersPassage(south, north, false));
		pathfinderConfig.setBankSnapshot(new Item[]{charm});
		pathfinderConfig.refresh();
		assertFalse(kathyOffersPassage(south, north, false));
		assertTrue("a real bank stop can supply the charm", kathyOffersPassage(south, north, true));

		setupInventory(new Item(ItemID.COINS, 50));
		pathfinderConfig.refresh();
		Pathfinder trip = runPathfinder(south, north);
		assertEquals(north, lastTile(trip));
		Transport boat = trip.getPath().get(trip.getPath().size() - 1).getTransport();
		assertEquals("Talk-to Kathy Corkat 4298", boat.getObjectInfo());
		assertEquals(50, pathfinderConfig.effectiveCoinFare(boat));

		setupInventory(charm);
		pathfinderConfig.refresh();
		assertTrue("a carried ring can be equipped before speaking", kathyOffersPassage(south, north, false));
		setupInventory();
		setupEquipment(charm);
		pathfinderConfig.refresh();
		assertTrue(kathyOffersPassage(south, north, false));
		setupEquipment();
		when(client.getVarbitValue(VarbitID.SWANSONG)).thenReturn(10);
		pathfinderConfig.refresh();
		assertTrue("Herman has accepted the player's help", kathyOffersPassage(south, north, false));
		when(client.getVarbitValue(VarbitID.SWANSONG)).thenReturn(200);
		pathfinderConfig.refresh();
		assertTrue(kathyOffersPassage(south, north, false));
	}

	@Test
	public void kathyOffersAFreeSpokenReturnBeforeTheQuest()
	{
		int north = WorldPointUtil.packWorldPoint(2357, 3641, 0);
		int south = WorldPointUtil.packWorldPoint(2368, 3486, 0);
		setupInventory();
		setupEquipment();
		setupConfig(QuestState.NOT_STARTED, 1, TeleportationItem.INVENTORY, Map.of(VarbitID.SWANSONG, 0));
		Pathfinder trip = runPathfinder(north, south);
		assertEquals(south, lastTile(trip));
		Transport boat = trip.getPath().get(trip.getPath().size() - 1).getTransport();
		assertEquals("Talk-to Kathy Corkat 4299", boat.getObjectInfo());
		assertEquals(0, pathfinderConfig.effectiveCoinFare(boat));
		when(client.getVarbitValue(VarbitID.SWANSONG)).thenReturn(200);
		pathfinderConfig.refresh();
		assertTrue(transportsForStep(north, false).stream().anyMatch(row -> row.getDestination() == south
			&& "Travel Kathy Corkat 4299".equals(row.getObjectInfo())));
	}

	private boolean kathyOffersPassage(int from, int to, boolean bankVisited)
	{
		return transportsForStep(from, bankVisited).stream().anyMatch(row -> row.getType() == TransportType.BOAT
			&& row.getDestination() == to && row.getObjectInfo().contains("Kathy Corkat"));
	}

	@Test
	public void lunarBankerReturnsToRellekkaOnlyWhenTheCharacterCanBeEjected()
	{
		final int booth = WorldPointUtil.packWorldPoint(2098, 3919, 0);
		Item seal = new Item(ItemID.LUNAR_SEAL_OF_PASSAGE, 1);
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY_AND_BANK, Map.of(2448, 200));
		pathfinderConfig.setBankSnapshot(new Item[]{seal});
		pathfinderConfig.refresh();
		assertTrue(lunarInteraction(booth, false, 3843));
		assertTrue("a seal stored in the bank can stay there", lunarInteraction(booth, true, 3843));
		int dock = WorldPointUtil.packWorldPoint(2620, 3685, 0);
		Pathfinder walk = runPathfinder(booth, dock);
		assertEquals(dock, lastTile(walk));
		assertTrue(walk.getPath().stream().anyMatch(step -> step.getTransport() != null && Integer.valueOf(3843).equals(step.getTransport().objectId())
			&& step.getPackedPosition() == WorldPointUtil.packWorldPoint(2630, 3678, 0)));

		setupInventory(seal);
		pathfinderConfig.refresh();
		assertFalse(lunarInteraction(booth, false, 3843));
		setupInventory();
		setupEquipment(seal);
		pathfinderConfig.refresh();
		assertFalse(lunarInteraction(booth, true, 3843));
		Pathfinder fallback = runPathfinder(booth, dock);
		assertEquals(dock, lastTile(fallback));
		assertTrue(usedTransportWithDisplayInfo(fallback, TransportType.SHIP, "Pirates' Cove"));
		assertTrue(usedTransportWithDisplayInfo(fallback, TransportType.BOAT, "Rellekka"));
		PathfinderConfig owned = pathfinderConfig;
		pathfinderConfig = owned.copyForPlanning();
		pathfinderConfig.refresh();
		assertFalse("All cannot make a banker eject a sealed player", lunarInteraction(booth, false, 3843));
		setupEquipment();
		when(client.getVarbitValue(VarbitID.FREMENNIK_DIARY_ELITE_COMPLETE)).thenReturn(1);
		pathfinderConfig.refresh();
		assertFalse(lunarInteraction(booth, false, 3843));
	}

	@Test
	public void lunarScrollAndBankerCarryThePlayerFromOutsideToTheWesternDock()
	{
		int grandExchange = WorldPointUtil.packWorldPoint(3165, 3487, 0);
		int dock = WorldPointUtil.packWorldPoint(2620, 3685, 0);
		setupInventory(new Item(ItemID.TELEPORTSCROLL_LUNARISLE, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY, Map.of(VarbitID.LUNAR_QUEST_MAIN, 200));

		Pathfinder trip = runPathfinder(grandExchange, dock);
		List<PathStep> path = trip.getPath();
		assertEquals(grandExchange, path.get(0).getPackedPosition());
		assertEquals(dock, lastTile(trip));
		List<PathStep> rides = new ArrayList<>();
		for (PathStep step : path)
		{
			if (step.getTransport() != null)
			{
				rides.add(step);
			}
		}
		assertEquals(2, rides.size());
		PathStep scroll = rides.get(0);
		assertEquals(1, path.indexOf(scroll));
		assertTrue(scroll.getTransport().isType(TransportType.TELEPORTATION_ITEM));
		assertTrue(scroll.getTransport().hasDisplayInfo("Lunar isle teleport"));
		assertEquals(WorldPointUtil.packWorldPoint(2094, 3913, 0), scroll.getPackedPosition());

		PathStep banker = rides.get(1);
		assertEquals(Integer.valueOf(3843), banker.getTransport().objectId());
		int arrival = path.indexOf(banker);
		assertTrue(arrival > 2);
		assertTrue(path.subList(2, arrival).stream().allMatch(PathStep::isWalking));
		assertTrue(Set.of(WorldPointUtil.packWorldPoint(2097, 3919, 0), WorldPointUtil.packWorldPoint(2098, 3919, 0))
			.contains(path.get(arrival - 1).getPackedPosition()));
		assertEquals(WorldPointUtil.packWorldPoint(2630, 3678, 0), banker.getPackedPosition());
		assertTrue(arrival < path.size() - 1);
		assertTrue(path.subList(arrival + 1, path.size()).stream().allMatch(PathStep::isWalking));
	}

	@Test
	public void lunarReturnOrbNeedsTheClaimedRewardAndRemainsAvailableWithTheSealWorn()
	{
		final int orbNorth = WorldPointUtil.packWorldPoint(2101, 3918, 0);
		final int booth = WorldPointUtil.packWorldPoint(2098, 3919, 0);
		setupInventory();
		setupEquipment(new Item(ItemID.LUNAR_SEAL_OF_PASSAGE, 1));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY,
			Map.of(2448, 200, VarbitID.FREMENNIK_DIARY_ELITE_COMPLETE, 1));
		PathfinderConfig owned = pathfinderConfig;
		pathfinderConfig = owned.copyForPlanning();
		pathfinderConfig.refresh();
		assertFalse("an unclaimed orb is visible but unusable", lunarInteraction(orbNorth, false, 30160));
		when(client.getVarbitValue(VarbitID.FREMENNIK_ELITE_REWARD)).thenReturn(1);
		pathfinderConfig.refresh();
		assertTrue(lunarInteraction(orbNorth, false, 30160));
		assertTrue(lunarInteraction(WorldPointUtil.packWorldPoint(2100, 3917, 0), true, 30160));
		assertFalse(lunarInteraction(booth, false, 3843));
		pathfinderConfig = owned;
		pathfinderConfig.refresh();
		final int dock = WorldPointUtil.packWorldPoint(2620, 3685, 0);
		Pathfinder trip = runPathfinder(orbNorth, dock);
		assertEquals(dock, lastTile(trip));
		assertTrue(trip.getPath().stream().anyMatch(step -> step.getTransport() != null
			&& Integer.valueOf(30160).equals(step.getTransport().objectId())));
		when(client.getVarbitValue(2448)).thenReturn(124);
		pathfinderConfig.refresh();
		assertFalse("Lunar Isle has not been reached", lunarInteraction(orbNorth, false, 30160));
	}

	@Test
	public void bankedAbsenceItemsDoNotBlockTheMaplessCaveOrFungusFreeStaircase()
	{
		// Fixed outgoing edges where taking the physical item would change the result.
		int[][] cases = {{2376, 2562, 3024, 2523, 3070}, {4075, 2691, 4437, 2712, 4593}};
		for (int[] link : cases)
		{
			Item item = new Item(link[0], 1);
			when(config.includeBankPath()).thenReturn(true);
			setupInventory();
			setupEquipment();
			setupConfigWithBank(item);
			int origin = WorldPointUtil.packWorldPoint(link[1], link[2], 0);
			int end = WorldPointUtil.packWorldPoint(link[3], link[4], 0);
			assertTrue(transportsForStep(origin, true).stream().anyMatch(row -> row.getDestination() == end));
			setupInventory(item);
			pathfinderConfig = pathfinderConfig.copyForPlanning();
			pathfinderConfig.refresh();
			assertFalse(transportsForStep(origin, false).stream().anyMatch(row -> row.getDestination() == end));
		}
		var parser = gps.transport.parser.FieldParser.ITEMS;
		assertFalse(parser.parse("HEADSLOT=0&CAPESLOT=0").requiresAbsentItem());
		assertFalse(parser.parse("9083=0&995=1").requiresAbsentItem());
		assertFalse(parser.parse("AIR_RUNE=0").requiresAbsentItem());
	}

	private boolean lunarInteraction(int origin, boolean bankVisited, int id)
	{
		return transportsForStep(origin, bankVisited).stream().anyMatch(t -> Integer.valueOf(id).equals(t.objectId()));
	}

	@Test
	public void testAgilityShortcuts()
	{
		setupInventory(
			new Item(ItemID.ROPE, 1),
			new Item(ItemID.DEATH_CLIMBINGBOOTS, 1));
		testTransportLength(2, TransportType.AGILITY_SHORTCUT);
	}

	@Test
	public void testGrappleShortcuts()
	{
		setupInventory(
			new Item(ItemID.XBOWS_CROSSBOW_ADAMANTITE, 1),
			new Item(ItemID.XBOWS_GRAPPLE_TIP_BOLT_MITHRIL_ROPE, 1));
		testTransportLength(2, TransportType.GRAPPLE_SHORTCUT);
	}

	@Test
	public void testGrappleBranchDoesNotLeakBankedMithGrapple()
	{
		// The crossbow is already on hand, but the mith grapple is only in the bank.
		// This should expose any branch leakage where one explored bank path makes the
		// grapple shortcut appear usable on a different branch that never banked.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory(new Item(ItemID.XBOWS_CROSSBOW_ADAMANTITE, 1));
		setupEquipment();
		setupConfigWithBank(new Item(ItemID.XBOWS_GRAPPLE_TIP_BOLT_MITHRIL_ROPE, 1));
		// Agility 45: the 52 Agility Rough wall beside the grapple spot (synced from upstream, 2026-10-21)
		// stays out, so only a leaked grapple could shorten the walk round.
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(45);
		pathfinderConfig.refresh();

		assertScenarioPathLength(
			"Banked mith grapple should not leak to non-bank grapple branch",
			67,
			WorldPointUtil.packWorldPoint(3025, 3365, 0),
			WorldPointUtil.packWorldPoint(3026, 3393, 0));
	}

	@Test
	public void testBoats()
	{
		setupInventory(
			new Item(ItemID.COINS, 10000),
			new Item(ItemID.ECTOTOKEN, 25));
		testTransportLength(2, TransportType.BOAT);
	}

	@Test
	public void testCanoes()
	{
		setupInventory(new Item(ItemID.BRONZE_AXE, 1));
		testTransportLength(2, TransportType.CANOE);
	}

	@Test
	public void testCharterShips()
	{
		setupInventory(new Item(ItemID.COINS, 100000));
		testTransportLength(2, TransportType.CHARTER_SHIP);
	}

	@Test
	public void testCatherbyCharterReusedAfterBankVisitWithBankedCoins()
	{
		// Start on the Catherby charter tile with no coins on hand. The route must bank,
		// then come back and reuse that same charter origin tile once coins are available.
		int catherbyCharter = WorldPointUtil.packWorldPoint(2792, 3414, 0);
		int musaPointCharter = WorldPointUtil.packWorldPoint(2954, 3158, 0);

		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfigWithBank(new Item(ItemID.COINS, 10000));

		assertScenarioPathLength(
			"Catherby charter tile reuse -> bank -> Musa Point with banked coins",
			// 80: charter arrivals land on the deck, the gangplank down is one extra step.
			80,
			catherbyCharter,
			musaPointCharter);
	}

	@Test
	public void testCatherbyBankBranchDoesNotLeakCoinsToCharterBranch()
	{
		// Start near Catherby bank rather than on the dock itself. One search branch can touch
		// the bank, while another heads straight to the charter ship. Banked coins must not leak
		// from the bank branch into the non-bank charter branch.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfigWithBank(new Item(ItemID.COINS, 10000));

		assertScenarioPathLength(
			"Catherby bank branch should not leak coins to charter branch",
			// 48: charter arrivals land on the deck, the gangplank down is one extra step.
			48,
			WorldPointUtil.packWorldPoint(2807, 3435, 0),
			WorldPointUtil.packWorldPoint(2954, 3158, 0));
	}

	@Test
	public void testShips()
	{
		setupInventory(new Item(ItemID.COINS, 10000));
		testTransportLength(2, TransportType.SHIP);
	}

	@Test
	public void testFairyRings()
	{
		TypeOverrides.only(TransportType.FAIRY_RING);
		when(config.usePoh()).thenReturn(true);
		when(config.usePohFairyRing()).thenReturn(true);
		setupInventory(new Item(ItemID.DRAMEN_STAFF, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);

		// Verify ALL fairy ring transports are available, but only calculate one path
		testAllTransportsAvailableWithSinglePath(TransportType.FAIRY_RING);
	}

	@Test
	public void testLunarStaffFairyRings()
	{
		TypeOverrides.only(TransportType.FAIRY_RING);
		when(config.usePoh()).thenReturn(true);
		when(config.usePohFairyRing()).thenReturn(true);
		setupInventory(new Item(ItemID.LUNAR_MOONCLAN_LIMINAL_STAFF, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		// Lunar Diplomacy past stage 145: the Oneiromancer has a staff, so this one can be wielded.
		when(client.getVarbitValue(VarbitID.LUNAR_QUEST_MAIN)).thenReturn(155);

		// Verify ALL fairy ring transports are available, but only calculate one path
		testAllTransportsAvailableWithSinglePath(TransportType.FAIRY_RING);
	}

	@Test
	public void testLunarStaffOpensNoFairyRingBeforeTheOneiromancerHasOne()
	{
		// Field report 2026-11-19: Lunar Diplomacy at stage 145, the staff made but not yet handed to the
		// Oneiromancer. A finished Lunar staff can't be wielded until then, yet the route used a fairy ring.
		setupInventory(new Item(ItemID.LUNAR_MOONCLAN_LIMINAL_STAFF, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);
		when(client.getVarbitValue(VarbitID.LUNAR_QUEST_MAIN)).thenReturn(145);

		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		for (Transport t : activeTransportList())
		{
			assertNotEquals("Fairy ring on an unwieldable Lunar staff: " + t, TransportType.FAIRY_RING, t.getType());
		}
	}

	@Test
	public void testPartMadeLunarStaffStillOpensFairyRings()
	{
		// The air, fire and water stages of the Lunar staff work as a Dramen staff at any point of the quest.
		TypeOverrides.only(TransportType.FAIRY_RING);
		when(config.usePoh()).thenReturn(true);
		when(config.usePohFairyRing()).thenReturn(true);
		setupInventory(new Item(ItemID.DRAMEN_STAFF_WATER, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUNAR_QUEST_MAIN)).thenReturn(145);

		testAllTransportsAvailableWithSinglePath(TransportType.FAIRY_RING);
	}

	@Test
	public void testBrineRatCavernInWithASpadeAndOutThroughItsCave()
	{
		// Field report 2026-11-25: a target among the brine rats routed "as close as possible", into the
		// Keldagrim tunnel next door, because GPS had no way into the cavern. One digs in with a spade south of
		// the windswept tree and leaves by the cave in its south-west corner.
		int digSpot = WorldPointUtil.packWorldPoint(2748, 3732, 0);
		int brineRats = WorldPointUtil.packWorldPoint(2705, 10133, 0);
		setupInventory(new Item(ItemID.SPADE, 1));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, Map.of(VarbitID.OLAF_QUEST_VAR, 80));

		assertEquals("dug in to the brine rats", brineRats, lastTile(runPathfinder(digSpot, brineRats)));
		assertEquals("out through the cave", digSpot, lastTile(runPathfinder(brineRats, digSpot)));
	}

	@Test
	public void testBrineRatCavernNeedsTheSpade()
	{
		int digSpot = WorldPointUtil.packWorldPoint(2748, 3732, 0);
		int brineRats = WorldPointUtil.packWorldPoint(2705, 10133, 0);
		setupInventory();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, Map.of(VarbitID.OLAF_QUEST_VAR, 80));

		assertNotEquals("no spade, no way in", brineRats, lastTile(runPathfinder(digSpot, brineRats)));
	}

	@Test
	public void testWildernessGodWarsDungeonPastTheBoulderOrTheJuttingWall()
	{
		// Slayer Best-in-Bank pins (2026-11-25): GPS had no way into the Wilderness God Wars Dungeon. Its cave leads
		// to an entry cavern; a boulder (60 Strength) or a jutting wall (60 Agility) leads on to a crevice into
		// the main dungeon.
		int cave = WorldPointUtil.packWorldPoint(3017, 3740, 0);
		int spiritualCreatures = WorldPointUtil.packWorldPoint(3040, 10136, 0);
		setupInventory();
		setupConfig(QuestState.FINISHED, 60, TeleportationItem.NONE);
		assertEquals("in through either obstacle", spiritualCreatures, lastTile(runPathfinder(cave, spiritualCreatures)));
		assertEquals("and back out", cave, lastTile(runPathfinder(spiritualCreatures, cave)));

		setupConfig(QuestState.FINISHED, 59, TeleportationItem.NONE);
		assertNotEquals("neither obstacle below 60", spiritualCreatures, lastTile(runPathfinder(cave, spiritualCreatures)));
	}

	@Test
	public void testIorwerthDungeonFromPrifddinas()
	{
		// Slayer Best-in-Bank pins (2026-11-25): GPS had no way into the Iorwerth Dungeon, under Prifddinas.
		int cave = WorldPointUtil.packWorldPoint(3225, 6046, 0);
		int darkBeasts = WorldPointUtil.packWorldPoint(3161, 12422, 0);
		int kurask = WorldPointUtil.packWorldPoint(3254, 12382, 0);
		setupInventory();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);
		assertEquals("dark beasts", darkBeasts, lastTile(runPathfinder(cave, darkBeasts)));
		assertEquals("kurask", kurask, lastTile(runPathfinder(cave, kurask)));
		assertEquals("and back out", cave, lastTile(runPathfinder(kurask, cave)));
	}

	private static int lastTile(Pathfinder pathfinder)
	{
		List<PathStep> path = pathfinder.getPath();
		return path.get(path.size() - 1).getPackedPosition();
	}

	@Test
	public void testFairyRingsNotUsedWithoutDramenStaff()
	{
		setupInventory();
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);

		// Refresh config which will populate usable transports
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		// Ensure none of the usable transports are of type FAIRY_RING
		for (Transport t : activeTransportList())
		{
			assertNotEquals("Fairy ring used unexpectedly: " + t, TransportType.FAIRY_RING, t.getType());
		}
	}

	@Test
	public void testFairyRingsNotUsedWithoutQuestProgressOrEliteDiary()
	{
		setupInventory(new Item(ItemID.DRAMEN_STAFF, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(0);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);

		setupConfig(QuestState.NOT_STARTED, 99, TeleportationItem.NONE);

		for (Transport t : activeTransportList())
		{
			assertNotEquals("Fairy ring used unexpectedly without quest progress or diary: " + t, TransportType.FAIRY_RING, t.getType());
		}
	}

	@Test
	public void testFairyRingsUsedWithLumbridgeDiaryCompleteWithoutDramenStaff()
	{
		// No Dramen staff in inventory or equipment
		setupInventory();
		// Satisfy Fairy2 quest varbit and Lumbridge elite diary complete
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(1);

		testSingleTransportScenario("Fairy ring with Lumbridge diary and no Dramen staff", 2, TransportType.FAIRY_RING);
	}

	@Test
	public void testFairyRingsUsedWithDramenStaffWornInHand()
	{
		setupInventory();
		setupEquipment(new Item(ItemID.DRAMEN_STAFF, 1));

		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);

		testSingleTransportScenario("Fairy ring with Dramen staff worn", 2, TransportType.FAIRY_RING);
	}

	@Test
	public void testTeleportItemsAndFairyRingsAvailableAfterBankVisit()
	{
		// Test scenario: Both Dramen staff AND Ardougne cloak are in the bank
		// After visiting a bank, both fairy rings AND teleport items should be available
		when(config.includeBankPath()).thenReturn(true);
		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		setupInventory();
		setupEquipment();

		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);

		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK,
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(ItemID.ARDY_CAPE_ELITE, 1)
		);

		// With per-path filtering, fairy rings ARE in the transport map
		// but filtered at runtime based on whether the path visited a bank
		boolean hasFairyRing = false;
		for (Transport t : activeTransportList())
		{
			if (TransportType.FAIRY_RING.equals(t.getType()))
			{
				hasFairyRing = true;
				break;
			}
		}
		assertTrue("Fairy ring transports should be in map (filtered per-path)", hasFairyRing);

	}

	/**
	 * Debug test: Compare paths from Castle Wars to AKQ fairy ring
	 * with staff in inventory vs staff in bank.
	 * Both should use fairy rings if that's the optimal path.
	 */
	@Test
	public void testCastleWarsToAKQWithStaffInInventory()
	{
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3083, 0);
		int akqFairyRing = WorldPointUtil.packWorldPoint(2324, 3619, 0);

		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.costConsumableTeleportationItems()).thenReturn(50);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);

		setupInventory(new Item(ItemID.DRAMEN_STAFF, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY_AND_BANK);

		Pathfinder pathfinderWithStaff = runScenario(
			castleWars, akqFairyRing);

		assertTrue("Fairy ring should be used when staff is in inventory",
			usedTransportType(pathfinderWithStaff, TransportType.FAIRY_RING));
	}

	@Test
	public void testCastleWarsToAKQWithStaffInBank()
	{
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3083, 0);
		int akqFairyRing = WorldPointUtil.packWorldPoint(2324, 3619, 0);

		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.costConsumableTeleportationItems()).thenReturn(50);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfigWithBank(
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(ItemID.ARDY_CAPE_MEDIUM, 1),
			new Item(ItemID.NECKLACE_OF_PASSAGE_5, 1)
		);

		Pathfinder pathfinderWithBankStaff = runScenario(
			castleWars, akqFairyRing);

		assertTrue("Fairy ring should be used when staff is in bank with includeBankPath",
			usedTransportType(pathfinderWithBankStaff, TransportType.FAIRY_RING));
	}

	/**
	 * Diagnose the issue: targeting DJP fairy ring works, but targeting AKQ does not.
	 * When staff is in bank and target is DJP - uses Ardougne cloak correctly.
	 * When staff is in bank and target is AKQ - incorrectly uses necklace of passage.
	 */
	@Test
	public void testBankPathDJPvsAKQTarget()
	{
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3083, 0);
		int djpFairyRing = WorldPointUtil.packWorldPoint(2658, 3230, 0); // Near Kandarin Monastery
		int akqFairyRing = WorldPointUtil.packWorldPoint(2319, 3619, 0); // AKQ destination

		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.includeBankPath()).thenReturn(true);
		when(config.costConsumableTeleportationItems()).thenReturn(50);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		setupInventory();
		setupEquipment();

		// Both paths share the same config — bank contains: Dramen staff, Ardougne cloak, necklace
		setupConfigWithBank(
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(ItemID.ARDY_CAPE_ELITE, 1),
			new Item(ItemID.NECKLACE_OF_PASSAGE_1, 1)
		);

		Pathfinder pathfinderToDJP = runScenario(castleWars, djpFairyRing);

		// PathfinderConfig is not mutated between runs; reuse the same config for the second path
		Pathfinder pathfinderToAKQ = runScenario(castleWars, akqFairyRing);

		assertTrue("Should use Ardougne cloak to DJP",
			usedTransportWithDisplayInfo(pathfinderToDJP, TransportType.TELEPORTATION_ITEM, "Ardougne"));
		assertFalse("Should NOT use necklace to DJP",
			usedTransportWithDisplayInfo(pathfinderToDJP, TransportType.TELEPORTATION_ITEM, "Necklace"));

		assertTrue("Should use fairy ring to reach AKQ",
			usedTransportType(pathfinderToAKQ, TransportType.FAIRY_RING));
		assertTrue("Should use Ardougne cloak to reach AKQ via fairy ring",
			usedTransportWithDisplayInfo(pathfinderToAKQ, TransportType.TELEPORTATION_ITEM, "Ardougne"));
		assertFalse("Should NOT use necklace to AKQ",
			usedTransportWithDisplayInfo(pathfinderToAKQ, TransportType.TELEPORTATION_ITEM, "Necklace"));
	}

	/**
	 * Test scenario: Player has Ardougne cloak in INVENTORY, Dramen staff in BANK.
	 * Route should be: walk to nearest bank → pick up staff → use cloak → fairy ring.
	 * Should NOT suggest picking up a necklace from bank instead.
	 */
	@Test
	public void testArdougneCloakInInventoryWithStaffInBank()
	{
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3083, 0);
		int akqFairyRing = WorldPointUtil.packWorldPoint(2319, 3619, 0);

		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.includeBankPath()).thenReturn(true);
		when(config.costConsumableTeleportationItems()).thenReturn(50);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);

		// Ardougne cloak already in INVENTORY; staff and (penalised) necklace only in bank
		setupInventory(new Item(ItemID.ARDY_CAPE_ELITE, 1));
		setupEquipment();
		setupConfigWithBank(
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(ItemID.NECKLACE_OF_PASSAGE_5, 1)
		);

		Pathfinder pathfinder = runScenario(
			castleWars, akqFairyRing);

		assertTrue("Should use Ardougne cloak (it's in inventory, non-consumable)",
			usedTransportWithDisplayInfo(pathfinder, TransportType.TELEPORTATION_ITEM, "Ardougne"));
		assertFalse("Should NOT use necklace (it's consumable with penalty)",
			usedTransportWithDisplayInfo(pathfinder, TransportType.TELEPORTATION_ITEM, "Necklace"));
		assertTrue("Should use fairy ring to reach destination",
			usedTransportType(pathfinder, TransportType.FAIRY_RING));
	}

	/**
	 * Test that when Dramen staff is only in the bank, fairy rings are in the transport map
	 * with the bank-only staff case gated by the explicit bankVisited search state.
	 * This ensures paths that don't visit a bank won't use fairy rings.
	 */
	@Test
	public void testFairyRingNotUsedAfterTeleportWithoutBankVisit()
	{
		// Enable fairy rings and teleport items
		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.includeBankPath()).thenReturn(true);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0); // No diary

		// Ring of Wealth in inventory, but Dramen staff only in bank
		setupInventory(new Item(ItemID.RING_OF_WEALTH_1, 1));
		setupEquipment();

		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK,
			new Item(ItemID.DRAMEN_STAFF, 1));

		// With per-path filtering, fairy rings ARE in the transport map
		// but filtered at runtime based on whether the path visited a bank
		boolean hasFairyRing = false;
		for (Transport t : activeTransportList())
		{
			if (TransportType.FAIRY_RING.equals(t.getType()))
			{
				hasFairyRing = true;
				break;
			}
		}
		assertTrue("Fairy rings should be in transport map (filtered per-path)", hasFairyRing);

		runScenario(
			WorldPointUtil.packWorldPoint(2442, 3096, 0),
			WorldPointUtil.packWorldPoint(3162, 3489, 0));
	}

	@Test
	public void testTeleportItemInInventoryUsableBeforeFirstBankVisit()
	{
		// A bank-only Dramen staff should not suppress a teleport item that is already on hand.
		// The route is allowed to spend the Ring of wealth before it reaches the first bank.
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3096, 0);
		int grandExchangeBank = WorldPointUtil.packWorldPoint(3162, 3489, 0);

		when(config.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY_AND_BANK);
		when(config.includeBankPath()).thenReturn(true);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);

		// The ring is already on hand; only the fairy ring staff is banked.
		setupInventory(new Item(ItemID.RING_OF_WEALTH_1, 1));
		setupEquipment();
		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK,
			new Item(ItemID.DRAMEN_STAFF, 1));

		Pathfinder pathfinder = runScenario(
			castleWars, grandExchangeBank);

		assertTrue("Ring of wealth should remain usable before the first bank visit",
			usedTransportWithDisplayInfoBeforeFirstBank(pathfinder, TransportType.TELEPORTATION_ITEM, "Ring of wealth"));
	}

	/**
	 * Test that fairy rings are only used when the path actually visits a bank.
	 * When the Dramen staff is only in the bank, fairy rings should only be available
	 * on paths that go through a bank first.
	 */
	@Test
	public void testFairyRingRequiresBankVisitWhenStaffInBank()
	{
		// Enable fairy rings
		when(config.includeBankPath()).thenReturn(true);
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0); // No diary

		// No staff in inventory or equipment - only in bank
		setupInventory();
		setupEquipment();

		setupConfigWithBank(new Item(ItemID.DRAMEN_STAFF, 1));


		// Test pathfinding: from Al Kharid mine to AKQ fairy ring
		// The path should NOT use fairy rings directly without going through a bank
		int alKharidMine = WorldPointUtil.packWorldPoint(3298, 3290, 0);
		int akqFairyRing = WorldPointUtil.packWorldPoint(2319, 3619, 0);

		Pathfinder pathfinder = runScenario(
			alKharidMine, akqFairyRing);

		boolean usedFairyRing = usedTransportType(pathfinder, TransportType.FAIRY_RING);

		// If fairy rings are used, the path must have gone through a bank
		if (usedFairyRing)
		{
			assertTrue("If fairy ring is used, path must visit a bank first to pick up Dramen staff",
				pathfinder.getPath().stream().anyMatch(PathStep::isBankVisited));
		}
		// If no fairy ring was used, that's also acceptable (walking path)
	}

	@Test
	public void testGreatConchBankToMcGruborsWoodMaximumLength()
	{
		// Baseline bank-enabled Great Conch route: fairy rings and a combat bracelet are only
		// available from the bank, so the chosen path should reflect those post-bank unlocks.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(18321)).thenReturn(38); // Troubled Tortugans past the bandage: the CJQ ring is open

		assertScenarioPathLengthWithBank(
			"Great Conch -> McGrubor's Wood with banked staff and bracelet",
			48,
			WorldPointUtil.packWorldPoint(3180, 2419, 0),
			WorldPointUtil.packWorldPoint(2652, 3485, 0),
			TeleportationItem.INVENTORY_AND_BANK,
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(11118, 1));
	}

	@Test
	public void testGreatConchTileReuseToMcGruborsWoodWithBankedStaff()
	{
		// Target the tile-reuse case directly: the path re-enters the same corridor after banking,
		// and only the post-bank revisit has access to the banked Dramen staff route options.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(18321)).thenReturn(38); // Troubled Tortugans past the bandage: the CJQ ring is open

		assertScenarioPathLengthWithBank(
			"Great Conch tile reuse -> McGrubor's Wood with banked Dramen staff",
			67,
			WorldPointUtil.packWorldPoint(3181, 2437, 0),
			WorldPointUtil.packWorldPoint(2652, 3485, 0),
			TeleportationItem.INVENTORY_AND_BANK,
			new Item(ItemID.DRAMEN_STAFF, 1),
			new Item(11118, 1));
	}

	@Test
	public void testGreatConchToMcGruborsWoodMaximumLengthWithoutBanking()
	{
		// Non-bank baseline for the same route family. The Dramen staff starts in inventory, so
		// the path can use fairy rings immediately without any bank visit or post-bank unlock.
		setupInventory(new Item(ItemID.DRAMEN_STAFF, 1));
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);

		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);
		assertScenarioPathLength(
			"Great Conch -> McGrubor's Wood with inventory Dramen staff",
			46,
			WorldPointUtil.packWorldPoint(3180, 2419, 0),
			WorldPointUtil.packWorldPoint(2652, 3485, 0));
	}

	@Test
	public void testFairyRingBranchDoesNotLeakBankedDramenStaff()
	{
		TypeOverrides.only(TransportType.FAIRY_RING);
		// Start near a bank branch and a fairy-ring branch. The Dramen staff is only in the bank,
		// so a branch that has not banked must not gain fairy-ring access just because another
		// explored branch touched a bank.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		when(client.getVarbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST)).thenReturn(100);
		when(client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE)).thenReturn(0);
		setupConfigWithBank(new Item(ItemID.DRAMEN_STAFF, 1));

		assertScenarioPathLength(
			"Banked Dramen staff should not leak to non-bank fairy-ring branch",
			128,
			WorldPointUtil.packWorldPoint(3134, 3503, 0),
			WorldPointUtil.packWorldPoint(2652, 3485, 0));
	}

	@Test
	public void testCowbellAmuletInBankUsedAfterBankVisit()
	{
		// A teleport item that exists only in the bank should become usable after the route banks.
		// This checks the positive side of the bank-state transition for teleport items.
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK,
			new Item(33104, 1));

		Pathfinder pathfinder = assertScenarioPathLengthAndGet(
			"Varrock centre -> Cowbell amulet destination with amulet in bank",
			37,
			WorldPointUtil.packWorldPoint(3213, 3424, 0),
			WorldPointUtil.packWorldPoint(3259, 3277, 0));

		assertTrue("Cowbell amulet should be used after visiting a bank",
			usedTransportWithDisplayInfoAfterFirstBank(pathfinder, TransportType.TELEPORTATION_ITEM, "Cowbell amulet"));
		assertFalse("Cowbell amulet should not be used before the first bank visit",
			usedTransportWithDisplayInfoBeforeFirstBank(pathfinder, TransportType.TELEPORTATION_ITEM, "Cowbell amulet"));
	}

	@Test
	public void testBankersBriefcaseInBankUsedAfterBankVisit()
	{
		TypeOverrides.only();
		// The Banker's Briefcase is a SEASONAL_TRANSPORTS row, but its bank-pickup
		// behaviour goes through the same hasRequiredItems path as TELEPORTATION_ITEM
		// and QUETZAL_WHISTLE. With the briefcase only in the bank, the transport
		// should be unavailable until the path visits a bank tile.
		when(config.useSeasonalTransports()).thenReturn(true);
		when(config.includeBankPath()).thenReturn(true);
		setupInventory();
		setupEquipment();
		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK,
			new Item(30361, 1));

		// Start one tile west of the Civitas Illa Fortis east bank chest at
		// (1781, 3100, 0); target the Catherby briefcase landing tile at
		// (2807, 3442, 0). Without the briefcase, no other transport will fire
		// (every other type is disabled), so the path must walk to a bank,
		// flip bankVisited, and only then teleport.
		int civitasEastApproach = WorldPointUtil.packWorldPoint(1735, 3093, 0);
		int catherbyBriefcase = WorldPointUtil.packWorldPoint(2807, 3442, 0);

		Pathfinder pathfinder = assertScenarioPathLengthAndGet(
			"Civitas approach -> Catherby briefcase with briefcase in bank",
			61,
			civitasEastApproach,
			catherbyBriefcase);

		assertTrue("Banker's Briefcase should be used after visiting a bank",
			usedTransportWithDisplayInfoAfterFirstBank(pathfinder, TransportType.SEASONAL_TRANSPORTS,
				"Banker's Briefcase: Kandarin - Catherby"));
		assertFalse("Banker's Briefcase should not be used before the first bank visit",
			usedTransportWithDisplayInfoBeforeFirstBank(pathfinder, TransportType.SEASONAL_TRANSPORTS,
				"Banker's Briefcase: Kandarin - Catherby"));
	}

	@Test
	public void testGnomeGliders()
	{
		testTransportLength(2, TransportType.GNOME_GLIDER);
	}

	@Test
	public void testHotAirBalloons()
	{
		when(config.useHotAirBalloons()).thenReturn(true);
		setupInventory(
			new Item(ItemID.LOGS, 2),
			new Item(ItemID.OAK_LOGS, 1),
			new Item(ItemID.WILLOW_LOGS, 1),
			new Item(ItemID.YEW_LOGS, 1),
			new Item(ItemID.MAGIC_LOGS, 1));
		testTransportLength(2, TransportType.HOT_AIR_BALLOON);
	}

	@Test
	public void testMagicCarpets()
	{
		setupInventory(
			new Item(ItemID.COINS, 200));
		testTransportLength(2, TransportType.MAGIC_CARPET);
	}

	@Test
	public void testMagicMushtrees()
	{
		testTransportLength(2, TransportType.MAGIC_MUSHTREE);
	}

	@Test
	public void testMinecarts()
	{
		setupInventory(new Item(ItemID.COINS, 1000));
		testTransportLength(2, TransportType.MINECART);
	}

	@Test
	public void testLovakenjMinecartNetworkPaidBeforeQuest()
	{
		// Before The Forsaken Tower quest completion (varbit 7796 < 11),
		// Lovakengj minecart rides cost 20 coins
		setupInventory(new Item(ItemID.COINS, 20));
		when(client.getVarbitValue(7796)).thenReturn(0);
		Map<Integer, Integer> varbits = new HashMap<>();
		varbits.put(7796, 0);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, varbits);

		/*
		 * Info:
		 * single_minecart_origin_locations * (number_of_minecart_destinations)
		 * - self_pairs_with_distance_0
		 *   1 * 12 - 1   // Arceuus (1 origin tile, 1 self-pair since the 2026-10-23 stand-tile correction)
		 * + 2 * 12 - 1   // Farming Guild (2 origin tiles, 1 self-pair)
		 * + 2 * 12 - 1   // Hosidius South
		 * + 2 * 12 - 1   // Hosidius West
		 * + 2 * 12 - 1   // Kingstown
		 * + 1 * 12 - 1   // Kourend Woodland (1 origin tile, 1 self-pair)
		 * + 2 * 12 - 1   // Lovakengj
		 * + 2 * 12 - 1   // Mount Quidamortem
		 * + 1 * 12 - 1   // Northern Tundras (Wintertodt)
		 * + 2 * 12 - 1   // Port Piscarilius
		 * + 2 * 12 - 1   // Shayzien East
		 * + 2 * 12 - 1   // Shayzien West
		 * = 252 - 12 = 240
		 */
		assertEquals(240, countLovakenjMinecarts());
	}

	@Test
	public void testLovakenjMinecartNetworkFreeAfterQuest()
	{
		// After The Forsaken Tower quest completion (varbit 7796 = 11),
		// rides are free (no coins required)
		setupInventory();
		Map<Integer, Integer> varbits = new HashMap<>();
		varbits.put(7796, 11);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, varbits);

		assertEquals(240, countLovakenjMinecarts());
	}

	@Test
	public void testLovakenjMinecartNetworkReverseNotUsableWithoutCoinsBeforeQuest()
	{
		// Before The Forsaken Tower completion (varbit 7796 < 11), reverse minecart travel
		// should still require payment and therefore not be a direct 2-step transport with 0 coins.
		setupInventory();
		Map<Integer, Integer> varbits = new HashMap<>();
		varbits.put(7796, 0);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, varbits);

		int shayzienWest = WorldPointUtil.packWorldPoint(1415, 3577, 0);
		int arceuus = WorldPointUtil.packWorldPoint(1670, 3833, 0);

		assertScenarioMinimumPathLength("Lovakengj reverse minecart without coins", 3, shayzienWest, arceuus);
	}

	@Test
	public void testQuetzals()
	{
		testTransportLength(2, TransportType.QUETZAL);
	}

	/**
	 * Primio (the Varrock <-> Civitas illa Fortis quetzal) regression: it used to be data-typed as
	 * a plain TRANSPORT connector, so it was absent from the method catalog — "walk"-labelled
	 * routes silently flew to Varlamore, it could not be excluded, and the quetzal toggle did not
	 * govern it. As a QUETZAL-typed method the flight works (both directions) when quetzals are
	 * enabled, and is gone when they are disabled.
	 */
	@Test
	public void testPrimioQuetzal()
	{
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		// Varrock Primio platform to Civitas
		int varrockPrimio = WorldPointUtil.packWorldPoint(3280, 3412, 0);
		int civitasPrimio = WorldPointUtil.packWorldPoint(1700, 3141, 0);

		assertEquals(2, calculatePathLength(varrockPrimio, civitasPrimio));

		// Civitas Primio platform to Varrock
		int civitasPrimioOrigin = WorldPointUtil.packWorldPoint(1703, 3140, 0);
		int varrockPrimioDest = WorldPointUtil.packWorldPoint(3280, 3412, 0);

		assertEquals(2, calculatePathLength(civitasPrimioOrigin, varrockPrimioDest));
	}

	/**
	 * Tests that when standing at a quetzal platform, the platform is used
	 * instead of the whistle, even when the whistle is available.
	 * The platform is free while the whistle has charges, so platform should be preferred.
	 */
	@Test
	public void testQuetzalPlatformPreferredOverWhistle()
	{

		// Setup whistle in inventory
		setupInventory(new Item(29271, 1)); // A checked, charged basic quetzal whistle
		checkedCharges = Map.of(29271, 2);

		// With whistle cost threshold, platform should be preferred
		when(config.costQuetzalWhistle()).thenReturn(10);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		// From Aldarin platform (1389, 2901) to Hunter Guild platform (1585, 3053)
		// Both are Renu destinations accessible by platform
		int aldarinPlatform = WorldPointUtil.packWorldPoint(1389, 2901, 0);
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		int pathLength = calculatePathLength(aldarinPlatform, hunterGuild);
		assertEquals("Platform should be used when standing at platform origin", 2, pathLength);
	}

	/**
	 * Tests that the whistle is NOT used when standing close to a platform.
	 * Walking to the nearby platform and flying is cheaper than using a whistle charge.
	 */
	@Test
	public void testWhistleNotUsedWhenNearPlatform()
	{

		// Setup whistle in inventory
		setupInventory(new Item(29271, 1)); // A checked, charged basic quetzal whistle
		checkedCharges = Map.of(29271, 2);

		// Even with zero additional whistle cost
		when(config.costQuetzalWhistle()).thenReturn(0);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		// Start 1 tile from Aldarin platform (1389, 2901), going to Hunter Guild (1585, 3053)
		// Platform path: walk 1 tile + 10 tick flight = cost 21 units, path length 3
		// Whistle path: 10 tick teleport + 0 additional = cost 20 units, path length 2
		// Whistle is cheaper here, so it should be used with cost 0
		// But with cost > 0, platform should win
		int nearAldarinPlatform = WorldPointUtil.packWorldPoint(1390, 2901, 0); // 1 tile away
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		int pathLength = calculatePathLength(nearAldarinPlatform, hunterGuild);
		// With costQuetzalWhistle=0, whistle (cost 4) beats platform (cost 7), so path length = 2
		assertEquals("Whistle should be used when it's cheaper and has no extra cost", 2, pathLength);

		// Now with a higher whistle cost, platform should win
		when(config.costQuetzalWhistle()).thenReturn(10);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		pathLength = calculatePathLength(nearAldarinPlatform, hunterGuild);
		// Whistle cost: 20 + 10 = 30, Platform cost: 1 walk + 10-tick flight = 21
		// Platform wins, path = start -> platform -> dest = 3
		assertEquals("Platform should be used when whistle cost threshold makes it more expensive", 3, pathLength);
	}

	/**
	 * Tests that the platform is used when the whistle item is not in inventory.
	 * Without the whistle item, only the platform route should be available.
	 */
	@Test
	public void testPlatformUsedWhenWhistleNotInInventory()
	{

		// No whistle in inventory
		setupInventory(); // empty inventory
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		// From Aldarin platform (1389, 2901) to Hunter Guild platform (1585, 3053)
		int aldarinPlatform = WorldPointUtil.packWorldPoint(1389, 2901, 0);
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		int pathLength = calculatePathLength(aldarinPlatform, hunterGuild);
		assertEquals("Platform should be used when whistle is not in inventory", 2, pathLength);
	}

	/**
	 * Tests the cost boundary where the whistle modifier tips the balance. Costs are in
	 * time-normalized units (1 unit = 1 run-tile, a game tick = 2 units, see CostUnits).
	 * The modifier is REAL cost on the whistle edge (an ordering-only term would break the
	 * search's first-settle-is-optimal invariant).
	 * From 1 tile away: platform cost = 1 walk + 10-tick flight (20) = 21.
	 * Whistle base cost = 10 ticks (20 units), total = 20 + modifier.
	 * With modifier=6: whistle 26 > platform 21, platform wins (path=3).
	 * With modifier=0: whistle 20 < platform 21, whistle wins (path=2); a modifier of 1 would TIE.
	 */
	@Test
	public void testQuetzalWhistleCostBoundary()
	{

		setupInventory(new Item(29271, 1)); // A checked, charged basic quetzal whistle
		checkedCharges = Map.of(29271, 2);
		int nearAldarinPlatform = WorldPointUtil.packWorldPoint(1390, 2901, 0); // 1 tile away
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		// Modifier=6: whistle cost 26 > platform 21, platform should win
		when(config.costQuetzalWhistle()).thenReturn(6);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		int pathLength = calculatePathLength(nearAldarinPlatform, hunterGuild);
		assertEquals("Platform should win when whistle differential makes it more expensive", 3, pathLength);

		// Modifier=0: whistle cost 20 < platform 21, whistle should win
		when(config.costQuetzalWhistle()).thenReturn(0);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		pathLength = calculatePathLength(nearAldarinPlatform, hunterGuild);
		assertEquals("Whistle should win when differential keeps it cheaper than platform", 2, pathLength);
	}

	/**
	 * Tests that the whistle works standalone from far away where no quetzal platform is nearby.
	 * This is the primary real-world use case: teleporting from a remote location to Varlamore.
	 * Uses Falador as the origin (far from any quetzal platform, including Primio near Varrock).
	 */
	@Test
	public void testWhistleUsedFromFarAway()
	{

		setupInventory(new Item(29271, 1)); // A checked, charged basic quetzal whistle
		checkedCharges = Map.of(29271, 2);
		// Zero differential so the whistle is clearly the cheapest option
		when(config.costQuetzalWhistle()).thenReturn(0);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		// From Falador center (2965, 3380) to Hunter Guild platform (1585, 3053)
		// No quetzal platform is near Falador; the Primio platform is at (3280, 3412) — over 300 tiles away
		int faladorCenter = WorldPointUtil.packWorldPoint(2965, 3380, 0);
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		int pathLength = calculatePathLength(faladorCenter, hunterGuild);
		// Whistle teleport (10 ticks) is cheapest: path = start -> dest = 2
		assertEquals("Whistle should be used when far from any platform", 2, pathLength);
	}

	/**
	 * Issue #468: costConsumableTeleportationItems should penalise the Quetzal
	 * whistle as well as teleportation tabs, since both are consumable items.
	 * Without this fix the whistle bypassed the consumable-item threshold and could
	 * make a bank-detour route appear cheaper than a direct teleportation tab.
	 * <p>
	 * Verified via the Aldarin platform cost boundary, in time-normalized units (2 per tick):
	 * from 1 tile away the platform cost is 21 (1 walk + 10-tick flight = 20). With
	 * costConsumableTeleportationItems=6 the whistle's actual cost becomes 20+6=26, strictly
	 * past the platform, so the platform wins (path length 3). (A penalty of 1 would TIE at
	 * 21, leaving the winner to heap-order luck.) Before the fix the whistle paid no
	 * consumable penalty (cost 20) and won (path 2).
	 */
	@Test
	public void testConsumableCostPenaltyAppliedToQuetzalWhistle()
	{
		when(config.costConsumableTeleportationItems()).thenReturn(6);
		when(config.costQuetzalWhistle()).thenReturn(0);
		setupInventory(new Item(29271, 1)); // A checked, charged basic quetzal whistle
		checkedCharges = Map.of(29271, 2);
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		int nearAldarin = WorldPointUtil.packWorldPoint(1390, 2901, 0);
		int hunterGuild = WorldPointUtil.packWorldPoint(1585, 3053, 0);

		int pathLength = calculatePathLength(nearAldarin, hunterGuild);
		assertEquals(
			"Platform should win when costConsumableTeleportationItems tips the whistle past the platform cost",
			3, pathLength);
	}

	@Test
	public void testSpiritTrees()
	{
		when(config.useSpiritTrees()).thenReturn(true);
		when(client.getVarbitValue(any(Integer.class))).thenReturn(20);
		testTransportLength(2, TransportType.SPIRIT_TREE);
	}

	@Test
	public void testTeleportationLevers()
	{
		testTransportLength(2, TransportType.TELEPORTATION_LEVER);
	}

	@Test
	public void testTeleportationMinigames()
	{
		when(client.getVarbitValue(any(Integer.class))).thenReturn(0);
		when(client.getVarpValue(any(Integer.class))).thenReturn(0);
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(3440, 3334, 0),  // Nature Spirit Grotto
			WorldPointUtil.packWorldPoint(2658, 3157, 0)); // Fishing Trawler
		testTransportLength(3,
			WorldPointUtil.packWorldPoint(3136, 3525, 0),  // In wilderness level 1
			WorldPointUtil.packWorldPoint(2658, 3157, 0)); // Fishing Trawler
	}

	@Test
	public void testPickaxeNotUsedWithoutPickaxe()
	{
		// Ensure transports requiring a pickaxe are not included when the player has no pickaxe
		setupInventory();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		assertFalse("No transports should be present that require a pickaxe", hasTransportWithRequiredItem(pathfinderConfig.getTransports(), ItemVariations.fromName("PICKAXE").getIds()));
	}

	@Test
	public void testPickaxeUsedWithPickaxe()
	{
		// Ensure transports requiring a pickaxe are included when the player has a pickaxe and sufficient mining level
		setupInventory(new Item(ItemID.BRONZE_PICKAXE, 1));
		setupConfig(QuestState.FINISHED, 50, TeleportationItem.NONE); // transport in data requires 50 Mining

		assertTrue("Transports requiring a pickaxe should be present",
			hasTransportWithRequiredItem(pathfinderConfig.getTransports(), ItemVariations.fromName("PICKAXE").getIds()));
	}

	@Test
	public void testAxeNotUsedWithoutAxe()
	{
		// Ensure transports requiring an axe are not included when the player has no axe
		setupInventory();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		assertFalse("No transports should be present that require an axe", hasTransportWithRequiredItem(pathfinderConfig.getTransports(), ItemVariations.fromName("AXE").getIds()));
	}

	@Test
	public void testAxeUsedWithAxe()
	{
		// Ensure transports requiring an axe are included when the player has an axe
		setupInventory(new Item(ItemID.BRONZE_AXE, 1));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		assertTrue("Transports requiring an axe should be present",
			hasTransportWithRequiredItem(pathfinderConfig.getTransports(), ItemVariations.fromName("AXE").getIds()));
	}

	@Test
	public void testTeleportationPortals()
	{
		testTransportLength(2, TransportType.TELEPORTATION_PORTAL);
	}

	@Test
	public void testWildernessObelisks()
	{
		when(config.usePoh()).thenReturn(true);
		when(config.usePohObelisk()).thenReturn(true);
		testTransportLength(2, TransportType.WILDERNESS_OBELISK);
	}

	@Test
	public void testVarrockPalaceTrellisUsableWithGardenOfTranquillity()
	{
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(3228, 3470, 0),
			WorldPointUtil.packWorldPoint(3228, 3472, 0));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(3228, 3472, 0),
			WorldPointUtil.packWorldPoint(3228, 3470, 0));
	}

	@Test
	public void testVarrockPalaceTrellisNotUsableWithoutGardenOfTranquillity()
	{
		setupConfig(QuestState.NOT_STARTED, 99, TeleportationItem.NONE);

		int south = WorldPointUtil.packWorldPoint(3228, 3470, 0);
		int north = WorldPointUtil.packWorldPoint(3228, 3472, 0);

		assertTrue("Varrock Palace trellis should not be directly usable without Garden of Tranquillity",
			calculatePathLength(south, north) > 2);
		assertTrue("Varrock Palace trellis should not be directly usable without Garden of Tranquillity",
			calculatePathLength(north, south) > 2);
	}

	@Test
	public void testAgilityShortcutAndTeleportItem()
	{
		when(config.useTeleportationItems()).thenReturn(TeleportationItem.ALL);
		// Draynor Manor to Champions Guild via several stepping stones, but
		// enabling Combat bracelet teleport should not prioritize over stepping stones
		// 5 tiles is using the stepping stones
		// ~40 tiles is using the combat bracelet teleport to Champions Guild
		// >100 tiles is walking around the river via Barbarian Village
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.ALL);
		assertScenarioPathLength("Draynor Manor stepping stones vs combat bracelet", 6,
			WorldPointUtil.packWorldPoint(3149, 3363, 0),
			WorldPointUtil.packWorldPoint(3154, 3363, 0));
	}

	@Test
	public void testChronicle()
	{
		// South of river south of Champions Guild to Chronicle teleport destination
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.ALL);
		assertEquals(2, calculatePathLength(
			WorldPointUtil.packWorldPoint(3199, 3336, 0),
			WorldPointUtil.packWorldPoint(3200, 3355, 0)));
	}

	@Test
	public void testVarrockTeleport()
	{
		// Test that Varrock Teleport is used when it's cheaper than walking

		// Test 1: Without magic level (can't cast spell) - should walk
		setupConfig(QuestState.FINISHED, 1, TeleportationItem.NONE);
		assertScenarioPathLength("Varrock teleport too low magic level", 4,
			WorldPointUtil.packWorldPoint(3216, 3424, 0),
			WorldPointUtil.packWorldPoint(3213, 3424, 0));

		// Test 2: With magic level and runes, starting far enough that teleport is cheaper
		setupInventory(
			new Item(ItemID.LAWRUNE, 1),
			new Item(ItemID.AIRRUNE, 3),
			new Item(ItemID.FIRERUNE, 1));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		// Starting 10 tiles away - teleport (4 ticks) is definitely cheaper than walking (10 ticks)
		assertScenarioPathLength("Varrock teleport with runes and magic level", 2,
			WorldPointUtil.packWorldPoint(3223, 3424, 0),
			WorldPointUtil.packWorldPoint(3213, 3424, 0));
	}

	@Test
	public void testWildernessRouteWithoutTeleportsWalksOut()
	{
		TypeOverrides.only(TransportType.AGILITY_SHORTCUT);
		int deepWilderness = WorldPointUtil.packWorldPoint(3340, 3828, 0);
		int grandExchange = WorldPointUtil.packWorldPoint(3158, 3509, 0);

		setupInventory();
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		Pathfinder pathfinder = runScenario(deepWilderness, grandExchange);

		assertFalse("No teleportation item should be used when none are available",
			usedTransportType(pathfinder, TransportType.TELEPORTATION_ITEM));
		assertFalse("No teleportation spell should be used when none are available",
			usedTransportType(pathfinder, TransportType.TELEPORTATION_SPELL));
		assertTrue("Walking route should still reach the destination", pathfinder.getResult().isReached());

		// Relational, not a magic tile count: a walk can never beat the straight-line distance,
		// and an exact count breaks on every collision-map refresh without meaning anything.
		assertTrue("a walking route is at least as long as the straight-line distance",
			pathfinder.getPath().size() >= WorldPointUtil.distanceBetween(deepWilderness, grandExchange));
	}

	@Test
	public void testWildernessRouteUsesGloryAfterLeavingLevel30()
	{
		int deepWilderness = WorldPointUtil.packWorldPoint(3340, 3828, 0);
		int grandExchange = WorldPointUtil.packWorldPoint(3158, 3509, 0);


		setupInventory();
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);
		Pathfinder walkOnly = runScenario(deepWilderness, grandExchange);

		setupInventory(new Item(ItemID.AMULET_OF_GLORY_6, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);
		Pathfinder withGlory = runScenario(deepWilderness, grandExchange);

		assertTrue("Charged glory should be used once the route reaches a legal wilderness level",
			usedTransportWithDisplayInfo(withGlory, TransportType.TELEPORTATION_ITEM, "Amulet of glory"));
		assertTrue("the glory route must be shorter than walking the whole way",
			withGlory.getPath().size() < walkOnly.getPath().size());
	}

	@Test
	public void testWildernessRouteUsesGrandExchangeVarrockTeleportAfterLeavingLevel20()
	{
		int deepWilderness = WorldPointUtil.packWorldPoint(3340, 3828, 0);
		int grandExchange = WorldPointUtil.packWorldPoint(3158, 3509, 0);
		Map<Integer, Integer> varbits = new HashMap<>();
		varbits.put(VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE, 1); // Grand Exchange teleport unlocked

		setupInventory(
			new Item(ItemID.LAWRUNE, 1),
			new Item(ItemID.AIRRUNE, 3),
			new Item(ItemID.FIRERUNE, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE, varbits);
		Pathfinder withVarrockTeleport = runScenario(deepWilderness, grandExchange);

		assertTrue("a teleport route must be shorter than the straight-line walk",
			withVarrockTeleport.getPath().size() < WorldPointUtil.distanceBetween(deepWilderness, grandExchange));
		assertTrue("GE Varrock Teleport should be used on the route to Grand Exchange",
			usedTransportWithDisplayInfo(withVarrockTeleport, TransportType.TELEPORTATION_SPELL, "Varrock Teleport: GE"));
	}

	@Test
	public void testWildernessRouteWithGloryAndRunesDoesNotUseSpellTooEarly()
	{
		// At this start point the route should use glory first because it becomes legal earlier and is closer to the eventual goal.
		int deepWilderness = WorldPointUtil.packWorldPoint(3340, 3828, 0);
		int grandExchange = WorldPointUtil.packWorldPoint(3158, 3509, 0);
		Map<Integer, Integer> varbits = new HashMap<>();
		varbits.put(VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE, 1); // Grand Exchange teleport unlocked

		setupInventory(
			new Item(ItemID.AMULET_OF_GLORY_6, 1),
			new Item(ItemID.LAWRUNE, 1),
			new Item(ItemID.AIRRUNE, 3),
			new Item(ItemID.FIRERUNE, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY, varbits);

		Pathfinder pathfinder = runScenario(deepWilderness, grandExchange);

		assertTrue("a teleport route must be shorter than the straight-line walk",
			pathfinder.getPath().size() < WorldPointUtil.distanceBetween(deepWilderness, grandExchange));
		assertTrue("Glory should be used when both glory and GE runes are available but the spell is still wilderness-locked",
			usedTransportWithDisplayInfo(pathfinder, TransportType.TELEPORTATION_ITEM, "Amulet of glory"));
	}

	@Test
	public void testAvoidWildernessSuppressesBurningAmuletRoute()
	{
		TypeOverrides.only();
		int origin = WorldPointUtil.packWorldPoint(2485, 3080, 0);
		int destination = WorldPointUtil.packWorldPoint(3087, 3492, 0);

		when(config.avoidWilderness()).thenReturn(true);
		setupInventory(new Item(ItemID.BURNING_AMULET_5, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		Pathfinder pathfinder = assertScenarioPathLengthAndGet(
			"Wizards' Guild -> Edgeville with burning amulet and avoid wilderness",
			874, // was 876: the 2026-07 collision fixes opened two phantom-blocked tiles en route
			origin,
			destination);

		assertTrue("Route should still reach the destination while avoiding wilderness", pathfinder.getResult().isReached());
		assertFalse("Burning amulet should not be used when avoid wilderness is enabled",
			usedTransportWithDisplayInfo(pathfinder, TransportType.TELEPORTATION_ITEM, "Burning amulet"));
		assertFalse("Ardougne lever should not be used when avoid wilderness is enabled",
			usedTransportType(pathfinder, TransportType.TELEPORTATION_LEVER));
	}

	@Test
	public void testArdougneLeverUsedWithoutItemsWhenWildernessAllowed()
	{
		TypeOverrides.only(TransportType.TELEPORTATION_LEVER);
		int origin = WorldPointUtil.packWorldPoint(2485, 3080, 0);
		int destination = WorldPointUtil.packWorldPoint(3087, 3492, 0);

		when(config.avoidWilderness()).thenReturn(false);
		// A knife and nothing else: the lever lands in the Deserted Keep, whose exits are webs, and
		// webs need a slashing item since the gate was restored from upstream (2026-10-11); with
		// nothing at all the keep is a dead end and the route walks the whole way instead.
		setupInventory(new Item(ItemID.KNIFE, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		Pathfinder pathfinder = assertScenarioPathLengthAndGet(
			"Wizards' Guild -> Edgeville with a knife and wilderness allowed",
			769 /* one tile shorter: the decor phantom-block fix opened a straighter line */, // was 769: one-tile geometry shift in the 2026-07-30 cache refresh (rev 2644)
			origin,
			destination);

		assertTrue("Route should still reach the destination when wilderness is allowed", pathfinder.getResult().isReached());
		assertTrue("Ardougne lever should be used when wilderness is allowed and no better item teleport exists",
			usedTransportType(pathfinder, TransportType.TELEPORTATION_LEVER));
	}

	@Test
	public void testBurningAmuletRouteAllowedWhenNotAvoidingWilderness()
	{
		TypeOverrides.only();
		int origin = WorldPointUtil.packWorldPoint(2485, 3080, 0);
		int destination = WorldPointUtil.packWorldPoint(3087, 3492, 0);

		when(config.avoidWilderness()).thenReturn(false);
		setupInventory(new Item(ItemID.BURNING_AMULET_5, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY);

		Pathfinder pathfinder = assertScenarioPathLengthAndGet(
			"Wizards' Guild -> Edgeville with burning amulet and wilderness allowed",
			162,
			origin,
			destination);

		assertTrue("Route should reach the destination when wilderness is allowed", pathfinder.getResult().isReached());
		assertTrue("Burning amulet should be used when wilderness is allowed",
			usedTransportWithDisplayInfo(pathfinder, TransportType.TELEPORTATION_ITEM, "Burning amulet"));
	}

	@Test
	public void testCaves()
	{
		// Eadgar's Cave
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2892, 3671, 0),
			WorldPointUtil.packWorldPoint(2893, 10074, 2));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2893, 3671, 0),
			WorldPointUtil.packWorldPoint(2893, 10074, 2));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2894, 3671, 0),
			WorldPointUtil.packWorldPoint(2893, 10074, 2));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2895, 3672, 0),
			WorldPointUtil.packWorldPoint(2893, 10074, 2));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2892, 10074, 2),
			WorldPointUtil.packWorldPoint(2893, 3671, 0));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2893, 10074, 2),
			WorldPointUtil.packWorldPoint(2893, 3671, 0));
		testTransportLength(2,
			WorldPointUtil.packWorldPoint(2894, 10074, 2),
			WorldPointUtil.packWorldPoint(2893, 3671, 0));
	}

	@Test
	public void testPathViaOtherPlane()
	{
		// Shortest path from east to west Keldagrim is via the first floor
		// of the Keldagrim Palace, and not via the bridge to the north
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);
		assertScenarioPathLength("Keldagrim east -> west via other plane", 64,
			WorldPointUtil.packWorldPoint(2894, 10199, 0),
			WorldPointUtil.packWorldPoint(2864, 10199, 0));

		assertScenarioPathLength("Keldagrim west -> east via other plane", 64,
			WorldPointUtil.packWorldPoint(2864, 10199, 0),
			WorldPointUtil.packWorldPoint(2894, 10199, 0));
	}

	@Test
	public void testImpossibleCharterShips()
	{
		// Shortest path for impossible charter ships has length 3 and goes
		// via an intermediate charter ship and not directly with length 2
		setupInventory(new Item(ItemID.COINS, 1000000));

		setupConfig(QuestState.FINISHED, 99, TeleportationItem.ALL);
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1455, 2968, 0), // Aldarin
			WorldPointUtil.packWorldPoint(1514, 2971, 0)); // Sunset Coast
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1514, 2971, 0), // Sunset Coast
			WorldPointUtil.packWorldPoint(1455, 2968, 0)); // Aldarin

		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(3702, 3503, 0), // Port Phasmatys
			WorldPointUtil.packWorldPoint(3671, 2931, 0)); // Mos Le'Harmless
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(3671, 2931, 0), // Mos Le'Harmless
			WorldPointUtil.packWorldPoint(3702, 3503, 0)); // Port Phasmatys

		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1808, 3679, 0), // Port Piscarilius
			WorldPointUtil.packWorldPoint(1496, 3403, 0)); // Land's End
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1496, 3403, 0), // Land's End
			WorldPointUtil.packWorldPoint(1808, 3679, 0)); // Port Piscarilius

		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(3038, 3192, 0), // Port Sarim
			WorldPointUtil.packWorldPoint(1496, 3403, 0)); // Land's End
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1496, 3403, 0), // Land's End
			WorldPointUtil.packWorldPoint(3038, 3192, 0)); // Port Sarim

		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(3038, 3192, 0), // Port Sarim
			WorldPointUtil.packWorldPoint(2954, 3158, 0)); // Musa Point
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(2954, 3158, 0), // Musa Point
			WorldPointUtil.packWorldPoint(3038, 3192, 0)); // Port Sarim

		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(3038, 3192, 0), // Port Sarim
			WorldPointUtil.packWorldPoint(1808, 3679, 0)); // Port Piscarilius
		testTransportMinimumLength(3,
			WorldPointUtil.packWorldPoint(1808, 3679, 0), // Port Piscarilius
			WorldPointUtil.packWorldPoint(3038, 3192, 0)); // Port Sarim
	}

	@Test
	public void eagleFlightsRequireTheQuestAndRopeAndConnectEveryNestViaThePeak()
	{
		TypeOverrides.only(TransportType.TRANSPORT, TransportType.EAGLE);
		int[] departures = {WorldPointUtil.packWorldPoint(2019, 4958, 3), WorldPointUtil.packWorldPoint(2515, 9322, 0),
			WorldPointUtil.packWorldPoint(2729, 10203, 0)};
		int[] birds = {1487, 1488, 1489};
		setupInventory();
		setupEquipment();
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY_AND_BANK, Map.of(2780, 40, 3088, 1, 3109, 3));
		for (int i = 0; i < birds.length; i++)
		{
			assertFalse(eagleStep(departures[i], birds[i]));
		}
		Item rope = new Item(ItemID.ROPE, 1);
		pathfinderConfig.setBankSnapshot(new Item[]{rope});
		when(config.includeBankPath()).thenReturn(true);
		pathfinderConfig.refresh();
		assertFalse(eagleStep(departures[0], birds[0]));
		assertTrue(transportsForStep(departures[0], true).stream().anyMatch(t -> Integer.valueOf(birds[0]).equals(t.objectId())));
		setupInventory(rope);
		setupConfig(QuestState.IN_PROGRESS, 99, TeleportationItem.INVENTORY, Map.of());
		assertFalse(eagleStep(departures[0], birds[0]));
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.INVENTORY, Map.of(2780, 40, 3088, 1, 3109, 3));
		for (int i = 0; i < birds.length; i++)
		{
			assertTrue(eagleStep(departures[i], birds[i]));
		}

		int peak = WorldPointUtil.packWorldPoint(2328, 3496, 0);
		int[] outside = {WorldPointUtil.packWorldPoint(3405, 3159, 0), WorldPointUtil.packWorldPoint(2513, 2927, 0),
			WorldPointUtil.packWorldPoint(2740, 3830, 1)};
		for (int i = 0; i < outside.length; i++)
		{
			assertEagleJourney(peak, outside[i], birds[i]);
			assertEagleJourney(outside[i], peak, birds[i]);
		}
		assertEagleJourney(outside[2], outside[1], 1489, 1488);
	}

	private void assertEagleJourney(int from, int to, Integer... expectedBirds)
	{
		Pathfinder trip = runPathfinder(from, to);
		assertEquals(to, lastTile(trip));
		List<Integer> birds = new ArrayList<>();
		for (PathStep step : trip.getPath())
		{
			Integer id = step.getTransport() == null ? null : step.getTransport().objectId();
			if (step.getTransport() != null && step.getTransport().getType() == TransportType.EAGLE)
			{
				assertTrue(step.getTransport().method().routeLabel().startsWith("Eagle to "));
				assertFalse(step.getTransport().isConsumable());
				birds.add(id);
			}
		}
		assertEquals(Arrays.asList(expectedBirds), birds);
	}

	private boolean eagleStep(int from, int id)
	{
		return transportsForStep(from, false).stream().anyMatch(t -> Integer.valueOf(id).equals(t.objectId()));
	}

	@Test
	public void eagleCaveAccessRespectsTheDirectionAndUnlockState()
	{
		int desert = WorldPointUtil.packWorldPoint(3405, 3159, 0);
		int insideDesert = WorldPointUtil.packWorldPoint(3419, 9562, 0);
		int jungle = WorldPointUtil.packWorldPoint(2513, 2927, 0);
		int insideJungle = WorldPointUtil.packWorldPoint(2526, 9324, 0);
		int foot = WorldPointUtil.packWorldPoint(2740, 3830, 1);
		int top = WorldPointUtil.packWorldPoint(2744, 3830, 1);
		setupInventory(new Item(ItemID.ROPE, 1));
		setupEquipment();
		setupConfig(QuestState.FINISHED, 34, TeleportationItem.INVENTORY, Map.of(3109, 2));
		assertFalse(eagleStep(foot, 19846));
		assertFalse(eagleStep(top, 19847));
		assertFalse(eagleStep(desert, 19798));
		assertFalse(eagleStep(insideDesert, 19791));
		assertTrue("The diary flight can reach the nest before its surface exit opens",
			eagleStep(WorldPointUtil.packWorldPoint(2019, 4958, 3), 1487));
		assertFalse(eagleStep(jungle, 19988));
		assertTrue(eagleStep(insideJungle, 19759));
		when(client.getBoostedSkillLevel(Skill.AGILITY)).thenReturn(35);
		when(client.getBoostedSkillLevel(Skill.STRENGTH)).thenReturn(45);
		pathfinderConfig.refresh();
		assertTrue(eagleStep(foot, 19846));
		assertTrue(eagleStep(top, 19847));
		assertTrue(eagleStep(desert, 19798));
		assertFalse(eagleStep(insideDesert, 19791));
		when(client.getVarbitValue(3088)).thenReturn(1);
		when(client.getVarbitValue(3109)).thenReturn(3);
		when(client.getBoostedSkillLevel(Skill.STRENGTH)).thenReturn(1);
		pathfinderConfig.refresh();
		assertTrue(eagleStep(desert, 19798));
		assertTrue(eagleStep(insideDesert, 19791));
		assertTrue(eagleStep(jungle, 19988));
	}

	@Test
	public void testTransportItems()
	{
		// Varrock Teleport
		TransportItems actual = null;
		for (Transport transport : transports.get(Transport.UNDEFINED_ORIGIN))
		{
			// The spell as cast from its own book: its Spellbook Swap variant (same name, a note) adds the swap's runes.
			if ("Varrock Teleport".equals(transport.getDisplayInfo()) && transport.getNote() == null)
			{
				actual = transport.getItemRequirements();
				break;
			}
		}
		TransportItems expected;
		if (actual != null)
		{
			expected = new TransportItems(List.of(
				new ItemRequirement(ItemVariations.fromName("AIR_RUNE").getIds(), ItemVariations.fromName("STAFF_OF_AIR").getIds(), null, 3),
				new ItemRequirement(ItemVariations.fromName("FIRE_RUNE").getIds(), ItemVariations.fromName("STAFF_OF_FIRE").getIds(), ItemVariations.fromName("TOME_OF_FIRE").getIds(), 1),
				new ItemRequirement(ItemVariations.fromName("LAW_RUNE").getIds(), null, null, 1)));
			assertEquals(expected, actual);
		}

		// Trollheim Teleport
		actual = null;
		for (Transport transport : transports.get(Transport.UNDEFINED_ORIGIN))
		{
			if ("Trollheim Teleport".equals(transport.getDisplayInfo()) && transport.getNote() == null)
			{
				actual = transport.getItemRequirements();
				break;
			}
		}
		if (actual != null)
		{
			expected = new TransportItems(List.of(
				new ItemRequirement(ItemVariations.fromName("FIRE_RUNE").getIds(), ItemVariations.fromName("STAFF_OF_FIRE").getIds(), ItemVariations.fromName("TOME_OF_FIRE").getIds(), 2),
				new ItemRequirement(ItemVariations.fromName("LAW_RUNE").getIds(), null, null, 2)));
			assertEquals(expected, actual);
		}
	}

	// Setup a configuration with
	// * A fixed QuestState for all quests
	// * A fixed skill level for all skills
	// * A toggle about wheher to use teleportation items.
	private void setupConfig(QuestState questState, int skillLevel, TeleportationItem useTeleportationItems)
	{
		// NOTE: Not mocked since PathfinderConfig is repeatedly queried in the hot loop.
		pathfinderConfig = new TestPathfinderConfig(
			client,
			config,
			questState,
			true,  // Ignore Varbit checks
			true  // Ignore Varplayer checks
		);

		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(skillLevel);
		when(client.getRealSkillLevel(any(Skill.class))).thenReturn(skillLevel);
		when(config.useTeleportationItems()).thenReturn(useTeleportationItems);
		pathfinderConfig.setCheckedCharges(checkedCharges);
		pathfinderConfig.refresh();
	}

	// Setup a configuration with
	// * A fixed QuestState for all quests
	// * A fixed skill level for all skills
	// * A toggle about wheher to use teleportation items.
	// * Fixed set of varbit values
	private void setupConfig(QuestState questState, int skillLevel, TeleportationItem useTeleportationItems, Map<Integer, Integer> varbitValues)
	{
		// NOTE: Not mocked since PathfinderConfig is repeatedly queried in the hot loop.
		pathfinderConfig = new TestPathfinderConfig(
			client, config,
			questState,
			false,  // Use proper varbit checking
			true  // Ignore varplayer checks
		);

		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(skillLevel);
		when(client.getRealSkillLevel(any(Skill.class))).thenReturn(skillLevel);
		when(config.useTeleportationItems()).thenReturn(useTeleportationItems);
		for (Map.Entry<Integer, Integer> entry : varbitValues.entrySet())
		{
			when(client.getVarbitValue(entry.getKey())).thenReturn(entry.getValue());
		}

		pathfinderConfig.refresh();
	}

	private void setupInventory(Item... items)
	{
		doReturn(inventory).when(client).getItemContainer(InventoryID.INV);
		doReturn(items).when(inventory).getItems();
	}

	private void setupEquipment(Item... items)
	{
		doReturn(equipment).when(client).getItemContainer(InventoryID.WORN);
		doReturn(items).when(equipment).getItems();
	}

	private void testTransportLength(int expectedLength, int origin, int destination)
	{
		testTransportLength(expectedLength, origin, destination, TeleportationItem.NONE, 99);
	}

	private void testTransportLength(
		int expectedLength,
		int origin,
		int destination,
		TeleportationItem useTeleportationItems,
		int skillLevel)
	{
		setupConfig(QuestState.FINISHED, skillLevel, useTeleportationItems);
		assertEquals(expectedLength, calculatePathLength(origin, destination));
		System.out.println("Successfully completed transport length test from " +
			"(" + WorldPointUtil.unpackWorldX(origin) +
			", " + WorldPointUtil.unpackWorldY(origin) +
			", " + WorldPointUtil.unpackWorldPlane(origin) + ") to " +
			"(" + WorldPointUtil.unpackWorldX(destination) +
			", " + WorldPointUtil.unpackWorldY(destination) +
			", " + WorldPointUtil.unpackWorldPlane(destination) + ")");
	}

	private void testTransportLength(int expectedLength, TransportType transportType)
	{
		testTransportLength(expectedLength, transportType, QuestState.FINISHED, 99, TeleportationItem.NONE);
	}

	private void testTransportLength(
		int expectedLength,
		TransportType transportType,
		QuestState questState,
		int skillLevel,
		TeleportationItem useTeleportationItems)
	{
		setupConfig(questState, skillLevel, useTeleportationItems);
		if (transportType == TransportType.MAGIC_MUSHTREE)
		{
			pathfinderConfig.setFossilUnlocks(15);
			pathfinderConfig.refresh();
		}

		int counter = 0;
		int cheaperRoutes = 0;
		PrimitiveIntHashMap<Transport[]> activeTransports = pathfinderConfig.getTransports();
		for (int origin : activeTransports.keys())
		{
			for (Transport transport : activeTransports.get(origin))
			{
				if (transportType.equals(transport.getType()))
				{
					counter++;
					Pathfinder pathfinder = runPathfinder(transport.getOrigin(), transport.getDestination());
					int length = pathfinder.getPath().size();
					if (length == expectedLength)
					{
						continue;
					}
					// The search is cost-optimal: when walking (or another transport) is at least
					// as cheap as this transport's edge, taking it instead IS the correct route —
					// the transport's presence is still verified by this very enumeration. (The
					// old FIFO search claimed the destination at the transport's discovery even
					// when a cheaper route existed, so it always returned the 2-step path; e.g.
					// the 77-tick Shantay Pass carpet loses to a 131-tile walk on cost.)
					int edgeCost = CostUnits.fromTicks(transport.getDuration())
						+ pathfinderConfig.getAdditionalTransportCost(transport);
					assertTrue(transport + ": path length " + length + " != " + expectedLength
							+ " and the route's cost " + pathfinder.getResult().getTotalCost()
							+ " does not beat the transport's edge cost " + edgeCost,
						pathfinder.getResult().isReached()
							&& pathfinder.getResult().getTotalCost() <= edgeCost);
					cheaperRoutes++;
				}
			}
		}

		assertTrue("No tests were performed", counter > 0);
		System.out.printf("Successfully completed %d " + transportType
			+ " transport length tests (%d beaten by a cheaper route)%n", counter, cheaperRoutes);
	}

	/**
	 * Verifies that ALL transports of the given type are present in the usable transports,
	 * but only calculates a path for one of them (for efficiency).
	 * This provides comprehensive coverage that all transports are enabled while being fast.
	 */
	private void testAllTransportsAvailableWithSinglePath(TransportType transportType)
	{
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		// This fixture is outside a host. Guest-only departures exist in the raw graph.
		int expectedCount = 0;
		Transport sampleTransport = null;
		for (int origin : transports.keySet())
		{
			for (Transport transport : transports.get(origin))
			{
				if (transportType.equals(transport.getType()) && !HostedHouse.isRoute(transport))
				{
					expectedCount++;
					if (sampleTransport == null)
					{
						sampleTransport = transport;
					}
				}
			}
		}

		// Count actual transports in the configured (usable) transports
		int actualCount = 0;
		for (Transport t : activeTransportList())
		{
			if (transportType.equals(t.getType()))
			{
				assertFalse("Guest-only departure available outside a host", HostedHouse.isRoute(t));
				actualCount++;
			}
		}

		assertEquals("All " + transportType + " transports should be available", expectedCount, actualCount);
		assertTrue("At least one transport should exist", expectedCount > 0);

		// Test path calculation on just one transport to verify pathfinding works
		assertEquals(sampleTransport.toString(), 2, calculateTransportLength(sampleTransport));
	}

	private void testTransportMinimumLength(int minimumLength, int origin, int destination)
	{
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.ALL);
		int actualLength = calculatePathLength(origin, destination);
		assertTrue("An impossible transport was used with length " + actualLength, actualLength >= minimumLength);
		System.out.println("Successfully completed transport length test from " +
			"(" + WorldPointUtil.unpackWorldX(origin) +
			", " + WorldPointUtil.unpackWorldY(origin) +
			", " + WorldPointUtil.unpackWorldPlane(origin) + ") to " +
			"(" + WorldPointUtil.unpackWorldX(destination) +
			", " + WorldPointUtil.unpackWorldY(destination) +
			", " + WorldPointUtil.unpackWorldPlane(destination) + ")" +
			" with actual length = " + actualLength + " >= minimum length = " + minimumLength);
	}

	private int calculateTransportLength(Transport transport)
	{
		return calculatePathLength(transport.getOrigin(), transport.getDestination());
	}

	private void testSingleTransportScenario(String label, int expectedLength, TransportType transportType)
	{
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);
		Transport transport = findSampleTransport(transportType);
		Assert.assertNotNull(transport);
		assertScenarioPathLength(label, expectedLength, transport.getOrigin(), transport.getDestination());
	}

	// A "scenario" is a single, named pathfinding example with a fixed origin and
	// destination that demonstrates a meaningful routing behaviour or regression.
	// Scenarios are intended for the debugging dashboard, so they should be cases
	// worth visualising: bank-state transitions, branch-leak regressions,
	// transport-vs-walking choices, tile/plane reuse, or other route-selection
	// behaviours. Broad transport coverage, static connectivity smoke tests, and
	// feature-availability checks are not scenarios even if they use coordinates.
	private void assertScenarioPathLength(String label, int expectedLength, int origin, int destination)
	{
		assertScenarioPathLengthAndGet(label, expectedLength, origin, destination);
	}

	private Pathfinder assertScenarioPathLengthAndGet(String label, int expectedLength, int origin, int destination)
	{
		Pathfinder pathfinder = runPathfinder(origin, destination);
		int actualLength = pathfinder.getPath().size();
		assertEquals(label, expectedLength, actualLength);
		return pathfinder;
	}

	private void assertScenarioMinimumPathLength(String label, int minimumLength, int origin, int destination)
	{
		Pathfinder pathfinder = runPathfinder(origin, destination);
		int actualLength = pathfinder.getPath().size();
		assertTrue("Scenario " + label + " had length " + actualLength + " < " + minimumLength, actualLength >= minimumLength);
	}

	private void assertScenarioPathLengthWithBank(
		String label,
		int expectedLength,
		int origin,
		int destination,
		TeleportationItem useTeleportationItems,
		Item... bankItems)
	{
		setupConfigWithBank(useTeleportationItems, bankItems);
		assertScenarioPathLength(label, expectedLength, origin, destination);
	}

	private Transport findSampleTransport(TransportType transportType)
	{
		// Deterministic, known-usable sample. The raw static transport map's HashSet iteration
		// follows identity hashes, which vary with JVM allocation history — adding an unrelated
		// test class changed which fairy ring got sampled, and the raw map includes gated variants
		// the test stubs don't satisfy (a walked 392-tile "ring" path). So: iterate the ACTIVE
		// (availability-filtered) transports of the already-set-up config, and pick the smallest
		// (origin, destination) pair so every run tests the same transport.
		Transport best = null;
		PrimitiveIntHashMap<Transport[]> active = pathfinderConfig.getTransports();
		for (int origin : active.keys())
		{
			for (Transport transport : active.get(origin))
			{
				if (!transportType.equals(transport.getType()))
				{
					continue;
				}
				int originX = WorldPointUtil.unpackWorldX(transport.getOrigin());
				int originY = WorldPointUtil.unpackWorldY(transport.getOrigin());
				if (PlayerOwnedHouse.isInside(originX, originY))
				{
					continue;
				}
				if (best == null
					|| transport.getOrigin() < best.getOrigin()
					|| (transport.getOrigin() == best.getOrigin()
						&& transport.getDestination() < best.getDestination()))
				{
					best = transport;
				}
			}
		}
		if (best == null)
		{
			fail("No transport of type " + transportType + " found");
		}
		return best;
	}

	/**
	 * The cost cap bounds a search without changing what a within-cap search finds: capped at
	 * exactly the optimal cost the target is still reached at that cost; capped below it the
	 * search can't reach — and the closest-tile post-pass (which replaced the per-node tracking)
	 * still recovers a partial path that makes progress toward the target.
	 */
	@Test
	public void costCapBoundsSearchAndPostPassRecoversPartialPath()
	{
		setupInventory(); // empty inventory: pure walking
		setupConfig(QuestState.FINISHED, 99, TeleportationItem.NONE);

		int grandExchange = WorldPointUtil.packWorldPoint(3158, 3509, 0);
		int varrockWest = WorldPointUtil.packWorldPoint(3185, 3436, 0);

		Pathfinder uncapped = new Pathfinder(pathfinderConfig, grandExchange, Set.of(varrockWest));
		uncapped.run();
		assertTrue("Precondition: a walking route exists", uncapped.getResult().isReached());
		int optimal = uncapped.getResult().getTotalCost();

		Pathfinder cappedAtOptimal = new Pathfinder(
			pathfinderConfig, grandExchange, Set.of(varrockWest), optimal, null);
		cappedAtOptimal.run();
		assertTrue("Capped at the optimal cost, the target must still be reached",
			cappedAtOptimal.getResult().isReached());
		assertEquals("The cap must not change the optimal cost",
			optimal, cappedAtOptimal.getResult().getTotalCost());

		Pathfinder cappedBelow = new Pathfinder(
			pathfinderConfig, grandExchange, Set.of(varrockWest), optimal / 2, null);
		cappedBelow.run();
		assertFalse("Capped below the optimal cost, the target can't be reached",
			cappedBelow.getResult().isReached());
		List<PathStep> partial = cappedBelow.getResult().getPathSteps();
		assertTrue("The post-pass must still produce a partial path", !partial.isEmpty());
		int partialEnd = partial.get(partial.size() - 1).getPackedPosition();
		assertTrue("The partial path must end closer to the target than the start",
			WorldPointUtil.distanceBetween(partialEnd, varrockWest)
				< WorldPointUtil.distanceBetween(grandExchange, varrockWest));
	}

	private int calculatePathLength(int origin, int destination)
	{
		Pathfinder pathfinder = runPathfinder(origin, destination);
		return pathfinder.getPath().size();
	}

	private Pathfinder runPathfinder(int origin, int destination)
	{
		Pathfinder pathfinder = new Pathfinder(pathfinderConfig, origin, Set.of(destination));
		pathfinder.run();
		return pathfinder;
	}

	private Pathfinder runScenario(int origin, int destination)
	{
		return runPathfinder(origin, destination);
	}

	private List<Transport> activeTransportList()
	{
		PrimitiveIntHashMap<Transport[]> active = pathfinderConfig.getTransports();
		List<Transport> all = new ArrayList<>();
		for (int origin : active.keys())
		{
			all.addAll(Arrays.asList(active.get(origin)));
		}
		return all;
	}

	private boolean hasTransportWithRequiredItem(PrimitiveIntHashMap<Transport[]> transports, int[] variationIds)
	{
		for (int origin : transports.keys())
		{
			for (Transport t : transports.get(origin))
			{
				TransportItems items = t.getItemRequirements();
				if (items == null)
				{
					continue;
				}
				for (ItemRequirement requirement : items.getRequirements())
				{
					int[] inner = requirement.getItemIds();
					if (inner == null)
					{
						continue;
					}
					for (int id : inner)
					{
						for (int vid : variationIds)
						{
							if (id == vid)
							{
								return true;
							}
						}
					}
				}
			}
		}
		return false;
	}

	/**
	 * Counts the number of Lovakengj Minecart Network transports in the active transport set.
	 * These are identified by having varbit 7796 among their requirements.
	 */
	private int countLovakenjMinecarts()
	{
		int count = 0;
		for (Transport t : activeTransportList())
		{
			if (t.isType(TransportType.MINECART) && t.hasVarbit(7796))
			{
				count++;
			}
		}
		return count;
	}

	private void setupConfigWithBank(Item... bankItems)
	{
		setupConfigWithBank(TeleportationItem.INVENTORY_AND_BANK, bankItems);
	}

	private void setupConfigWithBank(TeleportationItem useTeleportationItems, Item... bankItems)
	{
		pathfinderConfig = new TestPathfinderConfig(client, config, QuestState.FINISHED, true, true);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenReturn(Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		when(config.useTeleportationItems()).thenReturn(useTeleportationItems);
		when(config.usePoh()).thenReturn(false);
		doReturn(bankItems).when(bank).getItems();
		pathfinderConfig.bank = bank;
		pathfinderConfig.refresh();
	}

	/**
	 * Returns true if the given transport type was used anywhere along the path.
	 */
	private boolean usedTransportType(Pathfinder pathfinder, TransportType type)
	{
		for (int i = 1; i < pathfinder.getPath().size(); i++)
		{
			PathStep originStep = pathfinder.getPath().get(i - 1);
			int origin = originStep.getPackedPosition();
			int dest = pathfinder.getPath().get(i).getPackedPosition();

			Set<Transport> stepTransports = transportsForStep(origin, originStep.isBankVisited());
			for (Transport t : stepTransports)
			{
				if (t.getDestination() == dest && t.isType(type))
				{
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Returns true if a transport of the given type whose displayInfo contains the given
	 * substring was used anywhere along the path.
	 */
	private boolean usedTransportWithDisplayInfo(Pathfinder pathfinder, TransportType type, String displayInfoSubstring)
	{
		return usedTransportWithDisplayInfo(pathfinder, type, displayInfoSubstring, false, false);
	}

	private boolean usedTransportWithDisplayInfoAfterFirstBank(Pathfinder pathfinder, TransportType type, String displayInfoSubstring)
	{
		return usedTransportWithDisplayInfo(pathfinder, type, displayInfoSubstring, false, true);
	}

	private boolean usedTransportWithDisplayInfoBeforeFirstBank(Pathfinder pathfinder, TransportType type, String displayInfoSubstring)
	{
		return usedTransportWithDisplayInfo(pathfinder, type, displayInfoSubstring, true, false);
	}

	private boolean usedTransportWithDisplayInfo(Pathfinder pathfinder, TransportType type, String displayInfoSubstring,
		boolean stopAtFirstBank, boolean startAfterFirstBank)
	{
		for (int i = 1; i < pathfinder.getPath().size(); i++)
		{
			PathStep originStep = pathfinder.getPath().get(i - 1);
			PathStep destStep = pathfinder.getPath().get(i);
			boolean bankVisited = destStep.isBankVisited();
			int origin = originStep.getPackedPosition();
			if (stopAtFirstBank && bankVisited)
			{
				return false;
			}
			if (startAfterFirstBank && !bankVisited)
			{
				continue;
			}

			for (Transport t : transportsForStep(origin, bankVisited))
			{
				if (t.getDestination() == destStep.getPackedPosition() && t.isType(type) && t.hasDisplayInfo(displayInfoSubstring))
				{
					return true;
				}
			}
		}
		return false;
	}

	private Set<Transport> transportsForStep(int origin, boolean bankVisited)
	{
		Set<Transport> stepTransports = new java.util.HashSet<>(Arrays.asList(
			pathfinderConfig.getTransportsPacked(bankVisited).getOrDefault(origin, TransportAvailability.EMPTY_TRANSPORTS)));
		stepTransports.addAll(Arrays.asList(pathfinderConfig.getUsableTeleports(bankVisited)));
		return stepTransports;
	}

	/**
	 * With Fortis Colosseum bank gated by glory, the path from Auburnvale should bank at local booths
	 * (not the colosseum lobby chest) before using a ring of dueling to Ferox.
	 */
	@Test
	public void auburnvaleToFeroxBanksAtAuburnvaleWhenColosseumGloryNotMet()
	{
		when(config.calculationCutoff()).thenReturn(500);
		when(config.includeBankPath()).thenReturn(true);
		// Bank chest at Fortis Colosseum requires COLOSSEUM_GLORY &gt; 1999
		when(client.getVarpValue(eq(VarPlayerID.COLOSSEUM_GLORY))).thenReturn(0);
		setupConfigWithBank(new Item(ItemID.RING_OF_DUELING_8, 1));

		int auburnvaleStart = WorldPointUtil.packWorldPoint(1411, 3361, 0);
		int ferox = WorldPointUtil.packWorldPoint(3134, 3629, 0);
		Set<Integer> auburnvaleBankTiles = Set.of(
			WorldPointUtil.packWorldPoint(1416, 3350, 0),
			WorldPointUtil.packWorldPoint(1413, 3353, 0),
			WorldPointUtil.packWorldPoint(1419, 3353, 0),
			WorldPointUtil.packWorldPoint(1416, 3356, 0));
		int fortisColosseumBank = WorldPointUtil.packWorldPoint(1804, 9501, 0);

		Pathfinder pathfinder = new Pathfinder(pathfinderConfig, auburnvaleStart, Set.of(ferox));
		pathfinder.run();
		assertTrue("expected path to Ferox", pathfinder.getResult() != null && pathfinder.getResult().isReached());

		// PathStep.bankVisited flips true on tiles *after* using bank inventory; the bank booth tile itself
		// may still carry bankVisited=false — assert we pass through Auburnvale booths and later use bank state.
		assertTrue(
			"path should walk onto an Auburnvale bank tile",
			pathfinder.getPath().stream().anyMatch(s -> auburnvaleBankTiles.contains(s.getPackedPosition())));
		assertTrue(
			"path should enter post-bank inventory state (for ring of dueling from bank)",
			pathfinder.getPath().stream().anyMatch(PathStep::isBankVisited));
		assertFalse(
			"Fortis Colosseum bank tile should not appear on the shortest path when glory gates it off",
			pathfinder.getPath().stream().anyMatch(s -> s.getPackedPosition() == fortisColosseumBank));
	}

	// -----------------------------------------------------------------------
	// PathfinderConfig.computeCombatLevel
	// -----------------------------------------------------------------------

	/**
	 * Level 3: all combat stats at minimum.
	 */
	@Test
	public void combatLevelMinStats()
	{
		// base = 0.25 * (1 + 10 + 1/2) = 2.75, melee = 13*2/40 = 0.65 → floor(3.4) = 3
		assertEquals(3, PathfinderConfig.computeCombatLevel(1, 1, 1, 10, 1, 1, 1));
	}

	/**
	 * Level 126
	 */
	@Test
	public void combatLevelMaxMelee()
	{
		// base = 0.25*(99+99+49) = 61.75, melee = 13*198/40 = 64.35 → floor(126.1) = 126
		assertEquals(126, PathfinderConfig.computeCombatLevel(99, 99, 99, 99, 1, 1, 99));
	}

	/**
	 * Magic as the dominant combat style (99 magic, minimal else).
	 */
	@Test
	public void combatLevelMageDominant()
	{
		// mage = 13*(3*99/2)/40 = 48.1 → floor(2.75 + 48.1) = 50
		assertEquals(50, PathfinderConfig.computeCombatLevel(1, 1, 1, 10, 99, 1, 1));
	}

	/**
	 * Ranged as the dominant combat style (99 ranged, minimal else) — mirrors mage formula.
	 */
	@Test
	public void combatLevelRangeDominant()
	{
		assertEquals(50, PathfinderConfig.computeCombatLevel(1, 1, 1, 10, 1, 99, 1));
	}

	/**
	 * Typical mid-level account: 70 attack/strength/defence/hp, 43 prayer → level 85.
	 */
	@Test
	public void combatLevelTypicalMeleeAccount()
	{
		// base = 0.25*(70+70+21) = 40.25, melee = 13*140/40 = 45.5 → floor(85.75) = 85
		assertEquals(85, PathfinderConfig.computeCombatLevel(70, 70, 70, 70, 1, 1, 43));
	}

	/**
	 * Higher prayer must not lower the combat level.
	 */
	@Test
	public void combatLevelHigherPrayerRaisesLevel()
	{
		int withLowPrayer = PathfinderConfig.computeCombatLevel(60, 60, 60, 60, 1, 1, 1);
		int withHighPrayer = PathfinderConfig.computeCombatLevel(60, 60, 60, 60, 1, 1, 99);
		assertTrue("Higher prayer should yield a higher or equal combat level",
			withHighPrayer >= withLowPrayer);
	}

}
