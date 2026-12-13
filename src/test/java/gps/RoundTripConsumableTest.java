package gps;

import gps.pathfinder.CostUnits;

import gps.pathfinder.TestPathfinderConfig;
import gps.pathfinder.PathStep;
import gps.pathfinder.PathfinderConfig;
import gps.transport.Transport;
import gps.transport.parser.TsvParser;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import gps.transport.TransportType;
import java.util.List;
import java.util.Set;
import net.runelite.api.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import static net.runelite.api.gameval.ItemID.HG_QUETZALWHISTLE_BASIC;
import static net.runelite.api.gameval.ItemID.HG_QUETZALWHISTLE_PERFECTED_INFINITE;
import net.runelite.client.callback.ClientThread;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static gps.AlternativeRoutesMode.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class RoundTripConsumableTest
{
	private static final int CASTLE_WARS = WorldPointUtil.packWorldPoint(2440, 3090, 0);
	private static final int ARENA = WorldPointUtil.packWorldPoint(3315, 3235, 0);
	private static final int VARROCK = WorldPointUtil.packWorldPoint(3213, 3424, 0);
	private static final int EXCHANGE = WorldPointUtil.packWorldPoint(3165, 3479, 0);
	private static final int RING_ONE = 2566, RING_TWO = 2564, TABLET = 8007;
	private final ItemContainer bag = mock(ItemContainer.class);
	private final ItemContainer worn = mock(ItemContainer.class);
	private Client client;
	private TestPathfinderConfig live;
	private AlternativeRoutesService gps;

	@Before
	public void setUp()
	{
		client = mock(Client.class, withSettings().stubOnly());
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		when(client.getVarbitValue(4480)).thenReturn(1); // Varrock tablet can also land at the GE
		when(client.getItemContainer(InventoryID.INV)).thenReturn(bag);
		when(client.getItemContainer(InventoryID.WORN)).thenReturn(worn);
		when(bag.getItems()).thenReturn(new Item[0]);
		when(worn.getItems()).thenReturn(new Item[0]);
		ClientThread thread = mock(ClientThread.class);
		doAnswer(call -> {
			((Runnable) call.getArgument(0)).run();
			return null;
		}).when(thread).invokeLater(any(Runnable.class));
		TypeOverrides.only(TransportType.TELEPORTATION_ITEM);
		live = new TestPathfinderConfig(client, new ShortestPathConfig() { }, QuestState.FINISHED, false, false);
		gps = new AlternativeRoutesService(thread, live.copyForPlanning());
	}

	@After
	public void tearDown()
	{
		if (gps != null) gps.shutdown();
		TypeOverrides.clear();
	}

	@Test
	public void replanningPartwayToTheArenaKeepsTheOriginalCastleWarsTileAndRemainingCharge() throws Exception
	{
		when(bag.getItems()).thenReturn(items(RING_ONE));
		for (var mode : List.of(OWNED_WITH_BANK, ALL_EVERYTHING))
		{
			List<RouteOption> rows = TestRoutePages.load(gps, VARROCK, Set.of(ARENA), Set.of(), mode, 3, CASTLE_WARS, 0, null);
			assertFalse(rows.isEmpty());
			for (var row : rows)
			{
				assertEquals(VARROCK, row.getPath().get(0).getPackedPosition());
				assertEquals(ARENA, RouteVerdicts.arrivalTile(row));
				assertEquals(CASTLE_WARS, row.getPath().get(row.getPath().size() - 1).getPackedPosition());
				if (row.isUsableNow() || !mode.showsPlanningRoutes()) assertTrue(uses(row, "Ring of dueling") <= 1);
			}
		}
	}

	@Test
	public void oneChargeCannotFundBothLegsButTheLoopStillComesHome() throws Exception
	{
		when(bag.getItems()).thenReturn(items(RING_ONE));
		for (AlternativeRoutesMode mode : List.of(OWNED_INVENTORY, OWNED_WITH_BANK, ALL_EVERYTHING))
		{
			List<RouteOption> page = loops(CASTLE_WARS, ARENA, mode);
			RouteOption first = page.get(0);
			assertTrue(mode.toString(), first.isReached());
			assertTrue(first.isRoundTrip());
			assertEquals(CASTLE_WARS, first.getPath().get(first.getPath().size() - 1).getPackedPosition());
			assertEquals("The last ring charge can pay for one teleport", 1, uses(first, "Ring of dueling"));
			if (mode == ALL_EVERYTHING) assertTrue(first.isUsableNow());
			else assertTrue(page.stream().allMatch(route -> uses(route, "Ring of dueling") <= 1));
		}
	}

	@Test
	public void twoChargesOrTwoPhysicalRingsCanPayForBothLegs() throws Exception
	{
		when(worn.getItems()).thenReturn(items(RING_TWO));
		assertEquals(2, uses(loops(CASTLE_WARS, ARENA, ALL_EVERYTHING).get(0), "Ring of dueling"));
		when(worn.getItems()).thenReturn(items(RING_ONE));
		when(bag.getItems()).thenReturn(items(RING_ONE));
		assertEquals(2, uses(loops(CASTLE_WARS, ARENA, OWNED_INVENTORY).get(0), "Ring of dueling"));
		when(worn.getItems()).thenReturn(new Item[0]);
		when(bag.getItems()).thenReturn(new Item[]{new Item(RING_ONE, 1), new Item(RING_ONE, 1)});
		assertEquals(2, uses(loops(CASTLE_WARS, ARENA, OWNED_INVENTORY).get(0), "Ring of dueling"));
	}

	@Test
	public void varrockAndGeShareTheSameStackOfTablets() throws Exception
	{
		for (int quantity : new int[]{1, 2})
		{
			when(bag.getItems()).thenReturn(new Item[]{new Item(TABLET, quantity)});
			RouteOption first = loops(VARROCK, EXCHANGE, ALL_EVERYTHING).get(0);
			assertTrue(first.isUsableNow());
			assertEquals(quantity, uses(first, "Varrock tablet"));
			assertFalse(first.isViaBank());
		}
	}

	@Test
	public void aBankedSpareNeedsARealBankStop() throws Exception
	{
		when(bag.getItems()).thenReturn(items(TABLET));
		live.setBankSnapshot(items(TABLET));
		RouteOption first = loops(VARROCK, EXCHANGE, OWNED_WITH_BANK).get(0);
		assertEquals(2, uses(first, "Varrock tablet"));
		assertTrue("the second tablet is in the bank", first.isViaBank());
		assertTrue(first.getPath().stream().anyMatch(s -> s.isBankVisited()));
	}

	@Test
	public void aSingleBankVisitSuppliesBothLegsInTheRightQuantity() throws Exception
	{
		live.setBankSnapshot(new Item[]{new Item(TABLET, 2)});
		RouteOption tablets = loops(EXCHANGE, VARROCK, OWNED_WITH_BANK).get(0);
		assertEquals(2, uses(tablets, "Varrock tablet"));
		assertEquals(Map.of(TABLET, 2), tablets.getRoundTripPickups());
		ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
		when(plugin.getClient()).thenReturn(client);
		ItemComposition tab = mock(ItemComposition.class);
		when(tab.getName()).thenReturn("Varrock teleport");
		when(client.getItemDefinition(TABLET)).thenReturn(tab);
		assertEquals(List.of("2 × Varrock teleport"), RouteDirections.pickupLines(plugin, tablets));
		live.setBankSnapshot(items(RING_TWO));
		RouteOption charged = loops(CASTLE_WARS, ARENA, OWNED_WITH_BANK).get(0);
		assertEquals(2, uses(charged, "Ring of dueling"));
		assertEquals(Map.of(RING_TWO, 1), charged.getRoundTripPickups());
		live.setBankSnapshot(items(RING_ONE));
		assertEquals(1, uses(loops(CASTLE_WARS, ARENA, ALL_EVERYTHING).get(0), "Ring of dueling"));
	}

	@Test
	public void aReturnCastNeedsASecondLawRune() throws Exception
	{
		int falador = WorldPointUtil.packWorldPoint(2964, 3378, 0);
		TypeOverrides.only(TransportType.TELEPORTATION_SPELL);
		when(worn.getItems()).thenReturn(items(1381)); // staff of air
		when(bag.getItems()).thenReturn(new Item[]{new Item(554, 1), new Item(555, 1)});
		for (int count : new int[]{1, 2})
		{
			live.setBankSnapshot(new Item[]{new Item(563, count)});
			List<RouteOption> page = loops(falador, VARROCK, OWNED_PREPARED);
			assertTrue("Each cast must spend its own law rune", page.stream().allMatch(r -> castCount(r) <= count));
			assertEquals(count, castCount(page.get(0)));
			assertEquals(Map.of(563, count), page.get(0).getRoundTripPickups());
			assertTrue(page.stream().anyMatch(r -> r.isOncePacked() && castCount(r) == count));
		}
		when(bag.getItems()).thenReturn(new Item[]{new Item(554, 1), new Item(555, 1), new Item(563, 1)});
		live.setBankSnapshot(items(563));
		RouteOption split = loops(falador, VARROCK, OWNED_WITH_BANK).get(0);
		assertEquals(2, castCount(split));
		assertEquals(Map.of(563, 1), split.getRoundTripPickups());
		live.setBankSnapshot(new Item[0]);
		List<RouteOption> all = loops(falador, VARROCK, ALL_EVERYTHING);
		assertEquals(1, castCount(all.get(0)));
		assertTrue("Everything still includes faster trips with supplies this character lacks",
			all.stream().skip(1).anyMatch(r -> r.getTotalCost() < all.get(0).getTotalCost()));
	}

	@Test
	public void combinationRunesPayForBothElementsOncePerCast()
	{
		RoundTripItems items = new RoundTripItems(Map.of(563, 2), new Item[]{new Item(4695, 6)}, id -> 0);
		PathStep spell = cast("AIR_RUNE=3&&WATER_RUNE=1&&LAW_RUNE=1");
		assertNull(items.spend(List.of(spell, spell), true));
		assertFalse(items.available(spell.getTransport(), true));
		assertEquals(Map.of(4695, 6), items.pickups());
	}

	@Test
	public void varrockAndFaladorShareCombinationRunesWithoutWastingTheOtherCast()
	{
		PathStep varrock = cast("AIR_RUNE=3&&FIRE_RUNE=1&&LAW_RUNE=1");
		PathStep falador = cast("AIR_RUNE=3&&WATER_RUNE=1&&LAW_RUNE=1");
		for (List<PathStep> trip : List.of(List.of(varrock, falador), List.of(falador, varrock)))
		{
			RoundTripItems carried = new RoundTripItems(Map.of(4695, 3, 4697, 3, 563, 2), null, id -> 0);
			assertNull(carried.spend(trip));
			assertTrue(carried.pickups().isEmpty());
			RoundTripItems packed = new RoundTripItems(Map.of(563, 2), new Item[]{new Item(4695, 3), new Item(4697, 3)}, id -> 0);
			assertNull(packed.spend(trip, true));
			assertEquals(Map.of(4695, 3, 4697, 3), packed.pickups());
		}
	}

	@Test
	public void aBankedPouchAndStaffAreEachPackedOnce()
	{
		int pouch = net.runelite.api.gameval.ItemID.BH_RUNE_POUCH;
		EnumComposition types = mock(EnumComposition.class);
		when(client.getEnum(EnumID.RUNEPOUCH_RUNE)).thenReturn(types);
		when(types.getIntValue(1)).thenReturn(563);
		when(client.getVarbitValue(VarbitID.RUNE_POUCH_TYPE_1)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.RUNE_POUCH_QUANTITY_1)).thenReturn(2);
		RoundTripItems items = new RoundTripItems(client, new Item[]{new Item(pouch, 1), new Item(11998, 1)}, Map.of(), 100, Map.of());
		PathStep spell = cast("AIR_RUNE=3&&FIRE_RUNE=1&&LAW_RUNE=1");
		assertFalse(items.available(spell.getTransport(), false));
		assertNull(items.spend(List.of(spell, spell), true));
		assertFalse(items.available(spell.getTransport(), true));
		assertEquals(Map.of(pouch, 1, 11998, 1), items.pickups());
	}

	private static PathStep cast(String requirements)
	{
		Transport spell = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_SPELL)
			.destination(VARROCK).itemRequirements(requirements).build();
		return new PathStep(VARROCK, false, 4, false, spell);
	}

	private static long castCount(RouteOption route)
	{
		return route.getMethods().stream().filter(m -> m.getType() == TransportType.TELEPORTATION_SPELL).count();
	}

	@Test
	public void eachShipCrossingSpendsItsFare() throws Exception
	{
		TypeOverrides.only(TransportType.SHIP);
		int sarim = WorldPointUtil.packWorldPoint(3029, 3217, 0);
		int musa = WorldPointUtil.packWorldPoint(2956, 3146, 0);
		when(bag.getItems()).thenReturn(new Item[]{new Item(995, 30)});
		assertTrue("Only the outward crossing is funded", planLoops(sarim, musa, OWNED_INVENTORY).isEmpty());
		when(bag.getItems()).thenReturn(new Item[]{new Item(995, 60)});
		var route = loops(sarim, musa, OWNED_INVENTORY).get(0);
		assertEquals(60, route.getPath().stream().mapToInt(step -> live.effectiveCoinFare(step.getTransport())).sum());
	}

	@Test
	public void oneWayFerriesShareTheCoinPurseAndBankStopsCanFundTheRest() throws Exception
	{
		TypeOverrides.only(TransportType.SHIP);
		int departure = WorldPointUtil.packWorldPoint(3064, 3003, 0);
		int arrival = WorldPointUtil.packWorldPoint(2683, 3268, 1);
		for (int coins : new int[]{0, 30, 60})
		{
			when(bag.getItems()).thenReturn(new Item[]{new Item(995, coins)});
			for (AlternativeRoutesMode mode : AlternativeRoutesMode.values())
			{
				List<RouteOption> routes = plan(departure, arrival, mode, false);
				for (RouteOption route : routes)
					if (mode.isOwned() || route.isUsableNow() || route.isOncePacked())
						assertTrue(mode + " promised more than " + coins + " gp", fare(route) <= coins);
				if (coins == 30 && mode == OWNED_INVENTORY) assertTrue("Find a longer, affordable journey",
					routes.stream().anyMatch(r -> r.isReached() && fare(r) == 30));
				if (coins == 60) assertTrue(routes.stream().anyMatch(r -> r.isReached() && fare(r) == 60));
			}
		}
		when(bag.getItems()).thenReturn(new Item[]{new Item(995, 30)});
		live.setBankSnapshot(new Item[]{new Item(995, 30)});
		List<RouteOption> routes = plan(departure, arrival, OWNED_PREPARED, false);
		assertTrue(routes.stream().anyMatch(r -> !r.isOncePacked() && r.isViaBank() && fare(r) == 60
			&& r.getRoundTripPickups().equals(Map.of(995, 30))));
		assertTrue(routes.stream().anyMatch(r -> r.isOncePacked() && fare(r) == 60
			&& r.getRoundTripPickups().equals(Map.of(995, 30))));
	}

	private int fare(RouteOption route)
	{
		return route.getPath().stream().mapToInt(step -> live.effectiveCoinFare(step.getTransport())).sum();
	}

	@Test
	public void discountedCharterUsesTheCarriedCoinsAndWithdrawsTheDifference()
	{
		var row = new Transport.TransportBuilder().type(TransportType.CHARTER_SHIP).itemRequirements("COINS=400")
			.destination(ARENA).displayInfo("Musa Point").build();
		var atBank = new PathStep(ARENA, true, 0, false, row);
		when(bag.getItems()).thenReturn(new Item[]{new Item(995, 150)});
		var supplies = new RoundTripItems(client, new Item[]{new Item(995, 50)}, Map.of(), 25, Map.of());
		assertNull(supplies.spend(List.of(atBank.withBankVisited(false))));
		assertFalse(supplies.available(row, false));
		assertTrue(supplies.available(row, true));
		assertNull(supplies.spend(List.of(atBank)));
		assertEquals(Map.of(995, 50), supplies.pickups());
		assertFalse(supplies.available(row, true));
	}

	@Test
	public void taverleyAndEntranaSpendOneRegularLogPerFlight() throws Exception
	{
		TypeOverrides.only(TransportType.HOT_AIR_BALLOON);
		when(client.getVarbitValue(2867)).thenReturn(2);
		when(client.getVarbitValue(2868)).thenReturn(2);
		int taverley = WorldPointUtil.packWorldPoint(2941, 3420, 0);
		int entrana = WorldPointUtil.packWorldPoint(2808, 3354, 0);
		int logs = net.runelite.api.gameval.ItemID.LOGS;
		when(bag.getItems()).thenReturn(items(logs));
		live.setBalloonStoredLogs(Map.of(1519, 10)); // willow logs pay for Varrock
		for (var route : planLoops(taverley, entrana, OWNED_INVENTORY))
			assertTrue(route.getMethods().size() <= 1);
		live.setBalloonStoredLogs(Map.of(logs, 1));
		var first = loops(taverley, entrana, OWNED_INVENTORY).get(0);
		assertEquals(2, first.getMethods().size());
		assertFalse(first.isViaBank());
	}

	@Test
	public void balloonBankPickupIsOnlyTheShortfallAfterStoredAndCarriedLogs()
	{
		int logs = net.runelite.api.gameval.ItemID.LOGS;
		when(bag.getItems()).thenReturn(items(logs));
		var supplies = new RoundTripItems(client, items(logs), Map.of(), 100, Map.of(logs, 2));
		var flight = new Transport.TransportBuilder().type(TransportType.HOT_AIR_BALLOON).destination(ARENA)
			.itemRequirements("LOGS=1").build();
		var step = new PathStep(ARENA, false, 1, false, flight);
		assertNull(supplies.spend(Collections.nCopies(3, step)));
		assertTrue(supplies.pickups().isEmpty());
		assertFalse(supplies.available(flight, false));
		assertTrue(supplies.available(flight, true));
		assertNull(supplies.spend(List.of(step.withBankVisited(true).withCost(2))));
		assertEquals(Map.of(logs, 1), supplies.pickups());
		assertFalse(supplies.available(flight, true));
	}

	@Test
	public void packedRingsAreLimitedToTheChargesInTheKnownBank() throws Exception
	{
		for (int charges : new int[]{1, 2})
		{
			live.setBankSnapshot(items(charges == 1 ? RING_ONE : RING_TWO));
			List<RouteOption> page = loops(CASTLE_WARS, ARENA, OWNED_PREPARED);
			assertTrue(page.get(0).isUsableNow());
			assertTrue(page.stream().allMatch(route -> uses(route, "Ring of dueling") <= charges));
			assertTrue(page.stream().anyMatch(route -> route.isOncePacked() && !route.isViaBank()
				&& route.getRoundTripPickups().equals(Map.of(charges == 1 ? RING_ONE : RING_TWO, 1))
				&& uses(route, "Ring of dueling") == charges));
		}
	}

	@Test
	public void anEternalGloryCanBeUsedInBothDirections() throws Exception
	{
		when(worn.getItems()).thenReturn(items(19707));
		RouteOption route = loops(WorldPointUtil.packWorldPoint(3087, 3496, 0),
			WorldPointUtil.packWorldPoint(2918, 3176, 0), ALL_EVERYTHING).get(0);
		assertTrue(route.isUsableNow());
		assertEquals(2, uses(route, "Amulet of glory"));
	}

	@Test
	public void wikiTravelTabletsEachSpendOneCopy()
	{
		// Fixed destinations and the player's own home or boat. A PvP target has no fixed destination.
		int[] tabletIds = {
			8007, 8008, 8009, 8010, 8011, 8012, 8013, 28790, 28824, 31443, // standard
			11741, 11742, 11743, 11744, 11745, 11746, 11747, 19651, 23771, 30149, // redirected
			12775, 12776, 12777, 12778, 12779, 12780, 12781, 12782, // Ancient
			24949, 24951, 24953, 24955, 24957, 24959, 24961, 24963, // Lunar
			19613, 19615, 19617, 19619, 19621, 19623, 19625, 19627, 19629, 19631, 22949, // Arceuus
			21541, 24251 // Volcanic Mine and Wilderness crabs
		};
		for (int id : tabletIds)
		{
			var tablet = Arrays.stream(live.getAllTransports())
				.filter(row -> row.getType() == TransportType.TELEPORTATION_ITEM && row.isConsumable()
					&& row.getItemRequirements() != null && row.getItemRequirements().size() == 1)
				.filter(row -> Arrays.equals(row.getItemRequirements().getRequirements().get(0).getItemIds(), new int[]{id}))
				.findFirst().orElseThrow(() -> new AssertionError("Missing teleport tablet " + id));
			var step = new PathStep(tablet.getDestination(), false, 4, false, tablet);
			var stock = new RoundTripItems(Map.of(id, 2), null, v -> 0);
			assertNull("Two uses with two tablets: " + id, stock.spend(List.of(step, step)));
			assertFalse("Both tablets spent: " + id, stock.available(tablet, false));
		}
	}

	@Test
	public void registryMatchesRuneLiteItemIdsAndChargeLabels() throws Exception
	{
		Set<Integer> seen = new HashSet<>();
		for (String[] row : TsvParser.resourceRows("/teleport-charges.tsv"))
		{
			int id = Integer.parseInt(row[0]);
			int charges = Integer.parseInt(row[1]);
			assertTrue("Duplicate entry for " + row[2], seen.add(id));
			assertEquals(row[2], net.runelite.api.ItemID.class.getField(row[2]).getInt(null), id);
			assertTrue(row[2], charges > 0);
			char suffix = row[2].charAt(row[2].length() - 1);
			if (Character.isDigit(suffix)) assertEquals(row[2], Character.digit(suffix, 10), charges);
		}
	}

	@Test
	public void scrollBookUsesSeparateDestinationsAndStaysInTheBag()
	{
		RoundTripItems items = new RoundTripItems(Map.of(21389, 1), null, id -> id == 5672 ? 1 : id == 5673 ? 2 : 0);
		PathStep nardah = itemStep(21389, 5672, true);
		PathStep digsite = itemStep(21389, 5673, true);
		assertNull(items.spend(List.of(nardah, digsite, digsite)));
		assertFalse(items.available(nardah.getTransport(), false));
		assertFalse(items.available(digsite.getTransport(), false));
		assertTrue(items.pickups().isEmpty());
	}

	@Test
	public void watsonUsesBothCountFieldsInTheRouteGraphAndRoundTrip() {
		when(bag.getItems()).thenReturn(items(21389));
		String label = "Master scroll book: Watson teleport";
		PathfinderConfig routes = live.copyForPlanning();
		routes.setPlanningMode(false);
		routes.setBypassItemPossession(false);
		for (int count : new int[]{256, 257, 1, 0}) {
			when(client.getVarbitValue(VarbitID.BOOKOFSCROLLS_WATSON_HIGHBITS)).thenReturn(count / 256);
			when(client.getVarbitValue(VarbitID.BOOKOFSCROLLS_WATSON_LOWBITS)).thenReturn(count % 256);
			routes.refresh();
			Transport watson = Arrays.stream(routes.getUsableTeleports(false))
				.filter(row -> label.equals(row.getDisplayInfo())).findFirst().orElse(null);
			assertEquals("Route for " + count + " scrolls", count > 0, watson != null);
			if (watson != null) {
				RoundTripItems supply = new RoundTripItems(client, null, Map.of(), 100, Map.of());
				PathStep step = new PathStep(watson.getDestination(), false, 4, false, watson);
				assertNull(supply.spend(Collections.nCopies(count, step)));
				assertFalse(supply.available(watson, false));
			}
		}
	}

	@Test
	public void finiteAndImbuedQuetzalWhistlesHaveDifferentReturnAvailability() {
		Transport whistle = Arrays.stream(live.getAllTransports())
			.filter(row -> row.getType() == TransportType.QUETZAL_WHISTLE).findFirst().orElseThrow();
		PathStep step = new PathStep(whistle.getDestination(), false, 4, false, whistle);
		RoundTripItems finite = new RoundTripItems(Map.of(HG_QUETZALWHISTLE_BASIC, 1), null, id -> 0);
		assertNotNull(finite.spend(List.of(step)));
		assertFalse(finite.available(whistle, false));
		RoundTripItems upgraded = new RoundTripItems(Map.of(HG_QUETZALWHISTLE_BASIC, 1),
			items(HG_QUETZALWHISTLE_PERFECTED_INFINITE), id -> 0);
		assertNotNull(upgraded.spend(List.of(step)));
		assertNull(upgraded.spend(Collections.nCopies(3, step), true));
		assertEquals(Map.of(HG_QUETZALWHISTLE_PERFECTED_INFINITE, 1), upgraded.pickups());
		RoundTripItems banked = new RoundTripItems(Map.of(), new Item[]{new Item(HG_QUETZALWHISTLE_BASIC, 1),
			new Item(HG_QUETZALWHISTLE_PERFECTED_INFINITE, 1)}, id -> 0);
		assertNull(banked.spend(Collections.nCopies(3, step), true));
		assertEquals(upgraded.pickups(), banked.pickups());
	}

	@Test
	public void measuredWhistleFundsExactlyItsReportedUsesAndUnmeasuredCopiesStayInPlanning() {
		TypeOverrides.only(TransportType.QUETZAL_WHISTLE);
		when(bag.getItems()).thenReturn(items(HG_QUETZALWHISTLE_BASIC));
		PathfinderConfig routes = live.copyForPlanning();
		routes.setPlanningMode(false);
		routes.setBypassItemPossession(false);
		Transport whistle = Arrays.stream(live.getAllTransports())
			.filter(row -> "Quetzal whistle: Hunter Guild".equals(row.getDisplayInfo())).findFirst().orElseThrow();
		PathStep step = new PathStep(whistle.getDestination(), false, 4, false, whistle);
		for (int count : new int[]{-1, 0, 2, 1}) {
			Map<Integer, Integer> checked = count < 0 ? Map.of() : Map.of(HG_QUETZALWHISTLE_BASIC, count);
			live.setCheckedCharges(checked);
			routes.refresh();
			List<Transport> usable = Arrays.asList(routes.getUsableTeleports(false));
			assertEquals("Hunter Guild with " + count + " known charges", count > 0, usable.contains(whistle));
			assertFalse("Charges alone cannot unlock an unbuilt landing site", usable.stream()
				.anyMatch(row -> "Quetzal whistle: Cam Torum".equals(row.getDisplayInfo())));
			assertEquals(count > 0 ? MethodAvailability.AVAILABLE : MethodAvailability.LOCKED,
				routes.getMethodAvailability().get(whistle.method()));
			RoundTripItems supply = new RoundTripItems(client, items(HG_QUETZALWHISTLE_BASIC), checked, 100, Map.of());
			for (int use = 0; use < count; use++) assertNull(supply.spend(List.of(step)));
			assertFalse(supply.available(whistle, true));
			assertEquals(count > 0, supply.spentSupplies());
		}
		live.setCheckedCharges(Map.of(HG_QUETZALWHISTLE_BASIC, 0));
		Item[] alternatives = {new Item(HG_QUETZALWHISTLE_BASIC, 1), new Item(HG_QUETZALWHISTLE_PERFECTED_INFINITE, 1)};
		live.setBankSnapshot(alternatives);
		routes.setConsiderBank(true);
		routes.refresh();
		assertEquals(MethodAvailability.IN_BANK, routes.getMethodAvailability().get(whistle.method()));
		var pickup = new gps.transport.BankPickupRequirements(client, alternatives, routes);
		assertEquals(Map.of(HG_QUETZALWHISTLE_PERFECTED_INFINITE, 1), pickup.pickupsFor(whistle, 100));
		var unlimited = new RoundTripItems(client, alternatives, Map.of(), 100, Map.of());
		assertNull(unlimited.spend(List.of(step, step), true));
		assertFalse("An imbued whistle costs no charges, even when it is picked up", unlimited.spentSupplies());
		assertEquals(Map.of(HG_QUETZALWHISTLE_PERFECTED_INFINITE, 1), unlimited.pickups());

	}

	@Test
	public void camuletBalancesAndUnlimitedUpgradeUseTheSameAmulet()
	{
		PathStep temple = itemStep(6707, 1574, false);
		for (int balance : new int[]{0, 1, 2, 7})
		{
			RoundTripItems items = new RoundTripItems(Map.of(6707, 1), null, id -> id == 1574 ? balance : 0);
			int uses = balance == 7 ? 10 : balance;
			for (int i = 0; i < uses; i++) assertNull(items.spend(List.of(temple)));
			assertEquals(balance == 7, items.available(temple.getTransport(), false));
			assertEquals(balance == 1 || balance == 2, items.spentSupplies());
		}
	}

	@Test
	public void memoirsAndBookOfTheDeadShareOneBalance()
	{
		RoundTripItems items = new RoundTripItems(Map.of(21760, 1, 25818, 1), null, id -> id == 6035 ? 1 : 0);
		assertNull(items.spend(List.of(itemStep(21760, 6035, true))));
		assertFalse(items.available(itemStep(25818, 6035, true).getTransport(), false));
	}

	private static PathStep itemStep(int item, int counter, boolean consumable)
	{
		Transport row = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_ITEM)
			.destination(VARROCK).itemRequirements(item + "=1").varbits(counter + ">0").isConsumable(consumable).build();
		return new PathStep(VARROCK, false, 4, false, row);
	}

	private static Item[] items(int id)
	{
		return new Item[]{new Item(id, 1)};
	}

	@Test
	public void bankAwareRoundTripIncludesTheLiveHomeWaitInItsActualEta() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_SPELL, TransportType.TELEPORTATION_ITEM);
		long now = System.currentTimeMillis();
		int minute = (int) (now / 60000L);
		when(client.getVarpValue(net.runelite.api.gameval.VarPlayerID.AIDE_TELE_TIMER))
			.thenReturn(minute - 30 + (now % 60000 < 48000 ? 1 : 2));
		live.setBankSnapshot(items(RING_ONE));
		int lumbridge = WorldPointUtil.packWorldPoint(3221, 3218, 0);
		List<RouteOption> routes = loops(CASTLE_WARS, lumbridge, OWNED_WITH_BANK);
		RouteOption loop = routes.stream().filter(route -> uses(route, "Lumbridge Home Teleport") == 1
			&& uses(route, "Ring of dueling") == 1).findFirst().orElseThrow();
		assertTrue(loop.isViaBank());
		assertTrue(loop.isRoundTrip());
		assertTrue(loop.getPath().stream().mapToInt(PathStep::getWaitTicks).sum() > 0);
		int expected = 0;
		for (int i = 1; i < loop.getPath().size(); i++)
		{
			PathStep step = loop.getPath().get(i);
			expected += step.getTransport() == null ? WorldPointUtil.distanceBetween(loop.getPath().get(i - 1).getPackedPosition(), step.getPackedPosition())
				: 2 * (step.getTransport().getDuration() + step.getWaitTicks());
		}
		assertEquals("One withdrawal plus the walk, teleport and actual wait", expected + CostUnits.BANK_WITHDRAW, loop.getRawCost());
	}

	@Test
	public void differentMinigamesCannotSpendTheSameCooldownOnBothLegs() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_MINIGAME);
		int nightmareZone = WorldPointUtil.packWorldPoint(2609, 3114, 0);
		int castleWars = WorldPointUtil.packWorldPoint(2442, 3093, 0);
		for (AlternativeRoutesMode mode : AlternativeRoutesMode.values())
		{
			List<RouteOption> routes = loops(nightmareZone, castleWars, mode);
			for (RouteOption route : routes)
			{
				long uses = route.getMethods().stream().filter(m -> m.getType() == TransportType.TELEPORTATION_MINIGAME).count();
				assertTrue(mode + " used " + uses + " minigame teleports", uses <= 1);
			}
		}
	}

	@Test
	public void walkingOntoATeleportLandingDoesNotSpendAnItem() throws Exception
	{
		when(bag.getItems()).thenReturn(items(TABLET));
		RouteOption loop = loops(WorldPointUtil.packWorldPoint(3213, 3425, 0), VARROCK, OWNED_INVENTORY).get(0);
		assertEquals(2, loop.getTotalCost());
		assertEquals(0, uses(loop, "Varrock tablet"));
	}

	private static long uses(RouteOption route, String prefix)
	{
		return route.getMethods().stream().filter(m -> m.getDisplayInfo() != null && m.getDisplayInfo().startsWith(prefix)).count();
	}

	private List<RouteOption> loops(int start, int destination, AlternativeRoutesMode mode) throws Exception
	{
		List<RouteOption> routes = planLoops(start, destination, mode);
		assertFalse(routes.isEmpty());
		return routes;
	}

	private List<RouteOption> planLoops(int start, int destination, AlternativeRoutesMode mode) throws Exception
	{
		return plan(start, destination, mode, true);
	}

	private List<RouteOption> plan(int start, int destination, AlternativeRoutesMode mode, boolean loop) throws Exception
	{
		return TestRoutePages.load(gps, start, Set.of(destination), Set.of(), mode, 5, loop, 0, null);
	}
}
