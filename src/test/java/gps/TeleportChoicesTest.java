package gps;

import gps.pathfinder.TestPathfinderConfig;
import gps.transport.Transport;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import net.runelite.api.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.callback.ClientThread;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static gps.AlternativeRoutesMode.*;
import static gps.WorldPointUtil.packWorldPoint;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TeleportChoicesTest
{
	private static final int START = packWorldPoint(3208, 3220, 2);
	private static final int GE = packWorldPoint(3165, 3487, 0);
	private static final int BRIMHAVEN = packWorldPoint(2918, 3176, 0);
	private static final String CAST = "Varrock Teleport: GE";
	private static final String BREAK = "Varrock tablet: GE";
	private static final String RING = "Ring of dueling: Castle Wars";
	private static final Item[] BOTH = {new Item(8007, 1), new Item(556, 20), new Item(554, 20), new Item(563, 20)};
	private final Client client = mock(Client.class, withSettings().stubOnly());
	private final Map<Integer, Integer> bits = new HashMap<>(Map.of(4480, 1, 2187, 1));
	private final ShortestPathConfig config = new ShortestPathConfig() { };
	private Item[] bag = BOTH;
	private TestPathfinderConfig live;
	private AlternativeRoutesService service;
	private Set<TeleportMethod> off;

	@Before
	public void setUp()
	{
		when(client.getWorld()).thenReturn(302);
		when(client.getWorldType()).thenReturn(EnumSet.of(WorldType.MEMBERS));
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getBoostedSkillLevel(any())).thenReturn(99);
		when(client.getRealSkillLevel(any())).thenReturn(99);
		when(client.getVarbitValue(anyInt())).thenAnswer(call -> bits.getOrDefault(call.getArgument(0), 0));
		ItemContainer inventory = mock(ItemContainer.class);
		when(inventory.getItems()).thenAnswer(call -> bag);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		ClientThread queue = mock(ClientThread.class);
		doAnswer(call -> {
			try
			{
				((Runnable) call.getArgument(0)).run();
			}
			catch (IllegalStateException ignored)
			{
				// The client queue catches exceptions.
			}
			return null;
		}).when(queue).invokeLater(any(Runnable.class));
		live = new TestPathfinderConfig(client, config, QuestState.FINISHED, false, false);
		live.setPohPortalScan(Set.of(), true);
		service = new AlternativeRoutesService(queue, live.copyForPlanning());
		only(CAST, BREAK);
	}

	@After
	public void tearDown()
	{
		if (service != null) service.shutdown();
	}

	private void only(String... names)
	{
		var allow = Set.of(names);
		off = Arrays.stream(live.getAllTransports()).map(Transport::method)
			.filter(m -> TeleportMethod.isMethodType(m.getType()) && (m.getDisplayInfo() == null || !allow.contains(m.label())))
			.collect(Collectors.toSet());
	}

	private List<RouteOption> page(int start, int end, AlternativeRoutesMode mode, int limit) throws Exception
	{
		return TestRoutePages.load(service, start, Set.of(end), off, mode, limit, false, 2, null);
	}

	private static List<RouteCardGroup> cards(List<RouteOption> routes)
	{
		return RouteCardGroup.of(routes, Map.of(), r -> 0);
	}

	@Test
	public void sharedBankApproachPreservesEachWithdrawal() throws Exception
	{
		only(RING, CAST, BREAK);
		bag = new Item[]{new Item(2566, 1)};
		live.setBankSnapshot(BOTH);
		var best = cards(page(BRIMHAVEN, GE, OWNED_WITH_BANK, 10)).get(0);
		assertEquals(46, best.first.getTotalCost());
		assertNotNull(best.alternate);
		assertEquals(1, best.methodIndex);
		for (var route : List.of(best.first, best.alternate))
		{
			assertEquals(RING, route.getMethods().get(0).label());
			assertEquals(14, route.etaSeconds());
			assertEquals(CAST.equals(route.getMethods().get(1).label()) ? Map.of(556, 3, 554, 1, 563, 1) : Map.of(8007, 1),
				route.getRoundTripPickups());
		}
	}

	@Test
	public void priceSelectedSuffixWithPermittedApproach() throws Exception
	{
		only(RING, CAST, BREAK);
		bag = new Item[]{new Item(2566, 1)};
		live.setBankSnapshot(BOTH);
		var tips = page(BRIMHAVEN, GE, OWNED_PREPARED, 10).stream().filter(RouteOption::isOncePacked).collect(Collectors.toList());
		assertEquals(2, tips.size());
		for (var tip : tips)
		{
			var priced = new CompletableFuture<RouteOption>();
			service.searchPackedTrip(BRIMHAVEN, tip, off, priced::complete);
			var route = priced.get(10, TimeUnit.SECONDS);
			assertNotNull(route);
			assertTrue(route.matchesPackingTip(tip));
			assertEquals(46, route.getTotalCost());
		}
	}

	@Test
	public void bothHouseEntriesSurviveForEachExit() throws Exception
	{
		only("Teleport to House (Inside)", "Teleport to House tablet (Inside)", "L: Grand Exchange", "4: Grand Exchange");
		bag = new Item[]{new Item(8013, 1), new Item(556, 1), new Item(557, 1), new Item(563, 1)};
		var groups = cards(page(START, GE, OWNED_INVENTORY, 10));
		for (int cost : List.of(25, 39))
			assertTrue("cost " + cost, groups.stream().anyMatch(g -> g.first.getTotalCost() == cost && g.alternate != null));
	}

	@Test
	public void limitCountsDistinctTrips() throws Exception
	{
		only(CAST, BREAK, "Varrock tablet", "Varrock Teleport");
		var groups = cards(page(START, GE, OWNED_INVENTORY, 2));
		assertEquals(2, groups.size());
		for (var group : groups) assertNotNull(group.alternate);
	}

	@Test
	public void chainDeadlineDoesNotSplitOneCard() throws Exception
	{
		var clock = new AtomicLong();
		service.setChainBudget(10, () -> clock.addAndGet(50));
		assertNotNull(cards(page(START, GE, OWNED_INVENTORY, 10)).get(0).alternate);
	}

	@Test
	public void wideningRechecksPouchAndRefill() throws Exception
	{
		bag = new Item[]{BOTH[0], BOTH[1], BOTH[2], new Item(12791, 1)};
		var runes = mock(EnumComposition.class);
		when(client.getEnum(EnumID.RUNEPOUCH_RUNE)).thenReturn(runes);
		when(runes.getIntValue(7)).thenReturn(563);
		bits.put(29, 7);
		bits.put(1624, 1);
		page(START, GE, OWNED_INVENTORY, 1);
		bits.put(1624, 0);
		var result = new CompletableFuture<List<RouteOption>>();
		service.generate(START, Set.of(GE), off, OWNED_INVENTORY, 2, 6, WorldPointUtil.UNDEFINED, 2,
			(routes, catalog, unavailable, done) -> { if (done) result.complete(routes); });
		var routes = result.get(10, TimeUnit.SECONDS);
		assertEquals(BREAK, routes.get(0).getMethods().get(0).label());
		assertTrue(routes.stream().flatMap(r -> r.getMethods().stream()).allMatch(m -> BREAK.equals(m.label())));
		bits.put(1624, 1);
		assertNotNull(cards(page(START, GE, OWNED_INVENTORY, 10)).get(0).alternate);
	}

	@Test
	public void failedRefreshCannotReusePreviousSupplies() throws Exception
	{
		page(START, GE, OWNED_INVENTORY, 10);
		bag = new Item[0];
		doThrow(new IllegalStateException("refresh failed")).when(client).getGameState();
		assertTrue(page(START, GE, OWNED_INVENTORY, 10).isEmpty());
	}

	@Test
	public void completedBankStopRetainsDeliberateChoice() throws Exception
	{
		bag = new Item[0];
		live.setBankSnapshot(BOTH);
		var banked = page(START, GE, OWNED_WITH_BANK, 10);
		var session = new RouteSession();
		var target = Set.of(GE);
		session.begin(START, target, OWNED_WITH_BANK, WorldPointUtil.UNDEFINED);
		session.settle(banked, true, 250, () -> 0);
		bag = BOTH;
		live.setBankSnapshot(new Item[0]);
		var carried = page(START, GE, OWNED_WITH_BANK, 10);
		var chosen = banked.stream().filter(r -> !r.getMethods().equals(carried.get(0).getMethods())).findFirst().orElseThrow();
		session.select(chosen, target);
		session.begin(START, target, OWNED_WITH_BANK, WorldPointUtil.UNDEFINED);
		session.settle(carried, true, 250, () -> 1);
		assertEquals(chosen.getMethods(), session.displayed(target).getMethods());
		assertFalse(session.isPickReplaced());
	}

	@Test
	public void boatPairRequiresSamePortAndFocus() throws Exception
	{
		only("Teleport to Boat — Port Sarim", "Teleport to Boat tablet — Port Sarim");
		bits.put(19258, 1);
		bits.put(19270, 2);
		bag = new Item[]{new Item(31443, 1), new Item(557, 2), new Item(555, 2), new Item(563, 2)};
		int port = packWorldPoint(3050, 3192, 0);
		var groups = cards(page(GE, port, OWNED_INVENTORY, 10));
		assertEquals(1, groups.size());
		assertNotNull(groups.get(0).alternate);
		bits.put(19260, 1);
		assertTrue(page(GE, port, OWNED_INVENTORY, 10).get(0).isWalkOnly());
	}

	private Transport row(String name)
	{
		return Arrays.stream(live.getAllTransports()).filter(t -> name.equals(t.getDisplayInfo()))
			.min(Comparator.comparingInt(Transport::getDuration)).orElseThrow();
	}

	private void check(QuestState quests, boolean available, String... labels)
	{
		var planner = new TestPathfinderConfig(client, config, quests, false, false).copyForPlanning();
		planner.setPlanningMode(false);
		planner.setBypassItemPossession(false);
		planner.refresh();
		for (var label : labels)
			assertEquals(label, available, planner.getMethodAvailability().get(row(label).method()) == MethodAvailability.AVAILABLE);
	}

	private Item[] runes(int... ids)
	{
		return Arrays.stream(ids).mapToObj(id -> new Item(id, 10)).toArray(Item[]::new);
	}

	@Test
	public void ouraniaRequiresTheConversationAndVolcanicMineRequiresTheQuest()
	{
		bag = runes(557, 563, 9075, 21541, 24951);
		bits.put(4070, 2);
		check(QuestState.FINISHED, false, "Ourania Teleport", "Ourania tablet");
		bits.put(5376, 1);
		check(QuestState.FINISHED, true, "Ourania Teleport", "Ourania tablet", "Volcanic Mine tablet");
		check(QuestState.NOT_STARTED, false, "Volcanic Mine tablet");
	}

	@Test
	public void drezelWarningAppliesToSpellsSwapsAndBothScrollForms()
	{
		bag = runes(563, 566, 565, 557, 564, 9075, 12406, 21389);
		bits.put(5676, 1);
		String[] labels = {"Salve Graveyard Teleport", "Fenkenstrain's Castle Teleport", "Barrows Teleport",
			"Mort'ton teleport", "Master scroll book: Mort'ton teleport"};
		for (int book : List.of(3, 2))
		{
			bits.put(4070, book);
			when(client.getVarpValue(302)).thenReturn(60);
			check(QuestState.FINISHED, false, labels);
			when(client.getVarpValue(302)).thenReturn(61);
			check(QuestState.FINISHED, true, labels);
			check(QuestState.NOT_STARTED, false, "Barrows Teleport");
		}
	}

	@Test
	public void aetherInPouchFundsTheSpellButSwapNeedsSeparateRunes() throws Exception
	{
		var runes = mock(EnumComposition.class);
		when(client.getEnum(EnumID.RUNEPOUCH_RUNE)).thenReturn(runes);
		when(runes.getIntValue(31)).thenReturn(30843);
		bits.put(29, 31);
		bits.put(1624, 1);
		bag = new Item[]{new Item(12791, 1), new Item(563, 3), new Item(9075, 3)};
		bits.put(4070, 1);
		String spell = "Senntisten Teleport";
		check(QuestState.FINISHED, true, spell);
		bits.put(4070, 2);
		bits.put(1624, 2);
		check(QuestState.FINISHED, false, spell);
		only(spell);
		live.setBankSnapshot(new Item[]{new Item(30843, 1)});
		int target = packWorldPoint(3320, 3337, 0);
		var route = page(START, target, OWNED_WITH_BANK, 10).get(0);
		assertEquals(Map.of(30843, 1), route.getRoundTripPickups());
		bits.put(1624, 3);
		check(QuestState.FINISHED, true, spell);
		bag = new Item[]{new Item(563, 3), new Item(9075, 3), new Item(566, 1), new Item(30843, 2)};
		check(QuestState.FINISHED, true, spell);
	}

	@Test
	public void oneCastSharesAetherButTwoCastsCannotReuseIt()
	{
		var dual = new Transport.TransportBuilder().type(gps.transport.TransportType.TELEPORTATION_SPELL)
			.itemRequirements("COSMIC_RUNE=1&&SOUL_RUNE=1").build();
		var stock = new RoundTripItems(Map.of(30843, 1), new Item[0], id -> 0);
		assertTrue(stock.debit(dual, false));
		assertFalse(stock.debit(dual, false));
	}

	@Test
	public void lastPouchRuneAndBookBalancesAreRoutingEvents()
	{
		for (int id : new int[]{29, 1624, 15374, 15376, 5676, 1574, 6035})
			assertTrue("varbit " + id, RoundTripItems.tracksVarbit(id));
		assertFalse(RoundTripItems.tracksVarbit(-1));
	}

	@Test
	public void commonApproachCannotSpendTheLastLawTwice() throws Exception
	{
		only(CAST, BREAK, "Camelot Teleport");
		live.setBankSnapshot(new Item[]{new Item(8007, 1), new Item(554, 1)});
		bag = new Item[]{new Item(556, 15), new Item(563, 1)};
		var best = cards(page(BRIMHAVEN, GE, OWNED_WITH_BANK, 10)).get(0);
		assertEquals("Camelot Teleport", best.first.getMethods().get(0).label());
		assertEquals(BREAK, best.first.getMethods().get(1).label());
		assertNull(best.alternate);
		bag[1] = new Item(563, 2);
		assertNotNull(cards(page(BRIMHAVEN, GE, OWNED_WITH_BANK, 10)).get(0).alternate);
	}

	@Test
	public void secondTabletAndThirdAetherChangeWhatCanBePaidFor()
	{
		var index = live.getRoutingItemDependencies();
		ItemContainer inventory = client.getItemContainer(InventoryID.INV);
		for (int id : new int[]{8007, 30843})
		{
			int count = id == 8007 ? 2 : 3;
			bag = new Item[]{new Item(id, count)};
			long before = index.fingerprint(inventory, null);
			bag = new Item[]{new Item(id, count - 1)};
			assertNotEquals("item " + id, before, index.fingerprint(inventory, null));
		}
	}

	@Test
	public void priceRequiresAnAllowedApproachAndAnAllowedTargetMethod() throws Exception
	{
		only(RING, CAST, BREAK);
		bag = new Item[]{new Item(2566, 1)};
		live.setBankSnapshot(BOTH);
		var tip = page(BRIMHAVEN, GE, OWNED_PREPARED, 10).stream().filter(RouteOption::isOncePacked).findFirst().orElseThrow();
		off.add(row(RING).method());
		var priced = new CompletableFuture<RouteOption>();
		service.searchPackedTrip(BRIMHAVEN, tip, off, priced::complete);
		var viaWalk = priced.get(10, TimeUnit.SECONDS);
		assertTrue(viaWalk.matchesPackingTip(tip));
		assertFalse(viaWalk.getMethods().contains(row(RING).method()));
		off.addAll(tip.getMethods());
		var excluded = new CompletableFuture<RouteOption>();
		service.searchPackedTrip(BRIMHAVEN, tip, off, excluded::complete);
		assertNull(excluded.get(10, TimeUnit.SECONDS));
	}

	@Test
	public void registeredPairsUseExactCatalogLabelsIncludingPorts()
	{
		var rows = gps.transport.parser.TsvParser.resourceRows("/teleport-pairs.tsv");
		assertEquals(108, rows.size());
		assertEquals(59, rows.stream().filter(r -> r[1].startsWith("Teleport to Boat — ")).count());
		var tablets = new HashSet<String>();
		for (var pair : rows)
		{
			assertTrue(pair[0], tablets.add(pair[0]));
			assertEquals(gps.transport.TransportType.TELEPORTATION_ITEM, row(pair[0]).getType());
			assertEquals(gps.transport.TransportType.TELEPORTATION_SPELL, row(pair[1]).getType());
		}
		var port = row("Teleport to Boat tablet — Port Sarim").method();
		var different = new TeleportMethod(gps.transport.TransportType.TELEPORTATION_SPELL,
			"Teleport to Boat — Catherby", port.getDestination());
		assertNull(RouteCardGroup.commonLabel(port, different, 4, 4));
		assertNull(RouteCardGroup.commonLabel(row(BREAK).method(), row(CAST).method(), 4, 5));
		assertEquals(7, rows.stream().filter(pair -> pair.length == 4).count());
		assertEquals(4, rows.stream().filter(pair -> pair.length > 4).count());
	}

	@Test
	public void ancientPairsRetainTheirOwnTimingOnOneCardInEitherOrder() throws Exception
	{
		bits.put(4070, 1);
		for (String city : List.of("Senntisten", "Kharyrll", "Lassar", "Dareeyak", "Carrallanger", "Annakarl", "Ghorrock"))
		{
			String tablet = city + " tablet", spell = city + " Teleport";
			only(tablet, spell);
			int tile = row(spell).getDestination();
			assertEquals(city, row(tablet).getDestination(), tile);
			bag = runes(12775, 12776, 12777, 12778, 12779, 12780, 12782, 554, 555, 556, 563, 565, 566);
			var routes = page(START, tile, OWNED_INVENTORY, 1);
			assertEquals(city, 2, routes.size());
			var fast = routes.get(0);
			var slow = routes.get(1);
			assertEquals(tablet, fast.getMethods().get(0).label());
			assertEquals(spell, slow.getMethods().get(0).label());
			assertEquals(8, fast.getRawCost());
			assertEquals(10, slow.getRawCost());
			assertEquals(10, slow.getTotalCost());
			assertEquals(List.of(5), slow.getMethodDurations());
			assertSame(slow, cards(routes).get(0).alternate);
			assertSame(fast, cards(List.of(slow, fast)).get(0).alternate);
			only(spell);
			assertTrue(city, slow.sameJourney(page(START, tile, OWNED_INVENTORY, 1).get(0)));
			only(tablet);
			assertTrue(city, fast.sameJourney(page(START, tile, OWNED_INVENTORY, 1).get(0)));
		}
	}

	@Test
	public void ancientChoicePricesTheWholeBankAndWalkAndCannotSubstituteSwap() throws Exception
	{
		String spell = "Lassar Teleport", tablet = "Lassar tablet";
		only(spell, tablet);
		bits.put(4070, 1);
		bag = new Item[0];
		live.setBankSnapshot(runes(12780, 555, 563));
		int tile = row(spell).getDestination();
		var card = cards(page(START, tile, OWNED_WITH_BANK, 1)).get(0);
		assertNotNull(card.alternate);
		assertEquals(23, card.first.getRawCost());
		assertEquals(25, card.alternate.getRawCost());
		assertEquals(Map.of(12780, 1), card.first.getRoundTripPickups());
		assertEquals(Map.of(563, 2, 555, 4), card.alternate.getRoundTripPickups());
		var packed = page(START, tile, OWNED_PREPARED, 10).stream().filter(RouteOption::isOncePacked).collect(Collectors.toList());
		assertEquals(2, packed.size());
		assertEquals(1, cards(packed).size());
		bag = runes(12780, 555, 563, 9075, 564);
		int walk = packWorldPoint(3006, 3472, 0);
		var onward = cards(page(START, walk, OWNED_INVENTORY, 1)).get(0);
		assertTrue(onward.first.getTrailingWalkSteps() > 0);
		assertNotNull(onward.alternate);
		only(spell);
		assertTrue(onward.alternate.sameJourney(page(START, walk, OWNED_INVENTORY, 1).get(0)));
		only(spell, tablet);
		bits.put(4070, 2);
		var swap = page(START, tile, OWNED_INVENTORY, 10);
		assertEquals(2, swap.size());
		assertEquals(2, cards(swap).size());
	}

	@Test
	public void aShorterWalkFromHereDoesNotEraseTheSecondMethodOnATeleportCard() throws Exception
	{
		bits.put(4070, 1);
		only("Lassar tablet", "Lassar Teleport");
		bag = runes(12780, 555, 563);
		var choices = page(packWorldPoint(2995, 3470, 0), packWorldPoint(3004, 3470, 0), OWNED_INVENTORY, 1);
		assertEquals(2, choices.size());
		assertEquals(1, cards(choices).size());
		assertEquals(List.of(8, 10), choices.stream().map(RouteOption::getRawCost).collect(Collectors.toList()));
	}

	@Test
	public void differentLandingsShareACardButKeepBothIndependentPaths() throws Exception
	{
		when(client.getVarpValue(302)).thenReturn(61);
		checkLandings("Civitas illa Fortis", 0, 1681, 3134, 28824);
		checkLandings("Paddewwa", 1, 3098, 9882, 12781);
		checkLandings("Salve Graveyard", 3, 3432, 3461, 19619);
		checkLandings("Cemetery", 3, 2980, 3763, 19627);
	}

	private void checkLandings(String city, int book, int x, int y, int id) throws Exception
	{
		bits.put(4070, book);
		String tablet = city + " tablet", spell = city + " Teleport";
		only(tablet, spell);
		var supplies = runes(id, 554, 556, 557, 563, 565, 566);
		bag = supplies;
		live.setBankSnapshot(new Item[0]);
		for (String method : List.of(tablet, spell))
		{
			int pin = row(method).getDestination();
			var targets = Destinations.walkableTargets(live.getMap(), pin, live::isTransportOrigin);
			var status = new HashMap<TeleportMethod, MethodAvailability>();
			var choices = TestRoutePages.load(service, START, targets, off, OWNED_INVENTORY, 1, false, 2,
				(rs, catalog, unavailable, done) -> { if (done) status.putAll(unavailable); });
			assertEquals(method, 2, choices.size());
			var groups = RouteCardGroup.of(choices, status, r -> 0);
			assertEquals(method, 1, groups.size());
			if (city.equals("Cemetery"))
			{
				// Even though both times round up to three seconds, keep the 0.3 second difference.
				assertTrue(groups.get(0).separateTimes);
				assertEquals("2.4s", groups.get(0).time(choices.get(0)));
				assertEquals("2.7s", groups.get(0).time(choices.get(1)));
			}
			for (var choice : choices)
			{
				assertTrue(method, choice.isReached());
				assertTrue(method, targets.contains(RouteVerdicts.arrivalTile(choice)));
			}
		}
		int target = packWorldPoint(x, y, 0);
		var routes = page(START, target, OWNED_INVENTORY, 1);
		assertEquals(city, 2, routes.size());
		assertEquals(city, 1, cards(routes).size());
		if (city.equals("Cemetery"))
		{
			// This midpoint is exactly one step from each of the two distinct landing tiles.
			assertEquals(9, routes.get(0).getRawCost());
			assertEquals(9, routes.get(1).getRawCost());
			assertFalse(cards(routes).get(0).separateTimes);
		}
		else assertTrue(city, cards(routes).get(0).separateTimes);
		assertEquals(city, 1, cards(List.of(routes.get(1), routes.get(0))).size());
		assertTrue(routes.stream().allMatch(RouteOption::isReached));
		assertEquals(Set.of(row(tablet).getDestination(), row(spell).getDestination()), routes.stream()
			.map(r -> r.getPath().get(r.methodEdgeAt(0)).getPackedPosition()).collect(Collectors.toSet()));
		for (var option : routes)
		{
			only(option.getMethods().get(0).label());
			assertTrue(city, option.sameJourney(page(START, target, OWNED_INVENTORY, 1).get(0)));
		}
		only(tablet, spell);
		bag = new Item[0];
		live.setBankSnapshot(supplies);
		var options = page(START, target, OWNED_PREPARED, 1);
		assertEquals(city, 4, options.size());
		assertEquals(city, 2, cards(options).size());
		for (var tip : options)
		{
			if (!tip.isOncePacked()) continue;
			var result = new CompletableFuture<RouteOption>();
			service.searchPackedTrip(START, tip, off, result::complete);
			var priced = result.get(10, TimeUnit.SECONDS);
			assertTrue(city, priced.matchesPackingTip(tip));
			assertTrue(city, options.stream().anyMatch(r -> r.isViaBank() && r.sameJourney(priced)));
			assertEquals(city, tablet.equals(tip.getMethods().get(0).label()), priced.getRoundTripPickups().containsKey(id));
		}
	}

	@Test
	public void paddewwaFastestChoiceDependsOnTargetAndAvailability() throws Exception
	{
		String tablet = "Paddewwa tablet", spell = "Paddewwa Teleport";
		only(tablet, spell);
		bits.put(4070, 1);
		bag = runes(12781, 554, 556, 563);
		for (String chosen : List.of(tablet, spell))
		{
			int target = row(chosen).getDestination();
			var options = page(START, target, OWNED_INVENTORY, 1);
			assertEquals(2, options.size());
			assertEquals(chosen, options.get(0).getMethods().get(0).label());
			assertEquals(0, options.get(0).getTrailingWalkSteps());
			assertEquals(3, options.get(1).getTrailingWalkSteps());
			assertEquals(1, cards(options).size());
		}
		int target = row(tablet).getDestination();
		only(tablet);
		assertEquals(1, page(START, target, OWNED_INVENTORY, 1).size());
		only(spell, tablet);
		bag = runes(12781);
		assertEquals(1, page(START, target, OWNED_INVENTORY, 1).size());
		live.setBankSnapshot(runes(554, 556, 563));
		assertTrue(cards(page(START, target, OWNED_PREPARED, 10)).stream().noneMatch(c -> c.alternate != null));
		bits.put(4070, 2);
		bag = runes(12781, 554, 556, 563, 9075, 564);
		assertEquals(2, cards(page(START, target, OWNED_INVENTORY, 10)).size());
	}

	@Test
	public void exactBlockedCemeteryTileCannotBorrowTheOtherMethodsArrival() throws Exception
	{
		only("Cemetery tablet", "Cemetery Teleport");
		bits.put(4070, 3);
		bag = runes(19627, 563, 565, 566);
		for (String choice : List.of("Cemetery tablet", "Cemetery Teleport"))
		{
			var routes = page(START, row(choice).getDestination(), OWNED_INVENTORY, 1);
			assertEquals(1, routes.size());
			assertEquals(choice, routes.get(0).getMethods().get(0).label());
			assertTrue(routes.get(0).isReached());
		}
	}

	@Test
	public void bankAndPackedKeepBothCivitasLandingsThroughTheSameQuetzal() throws Exception
	{
		int start = packWorldPoint(3158, 3486, 0);
		int destination = packWorldPoint(1450, 3190, 0);
		String tablet = "Civitas illa Fortis tablet", spell = "Civitas illa Fortis Teleport";
		bag = new Item[0];
		live.setBankSnapshot(new Item[]{new Item(28824, 1), new Item(3053, 1), new Item(563, 2)});
		when(client.getVarpValue(302)).thenReturn(61);
		off = Set.of();
		for (int limit : List.of(1, 10))
		{
			var status = new HashMap<TeleportMethod, MethodAvailability>();
			var routes = TestRoutePages.load(service, start, Destinations.walkableTargets(live.getMap(), destination,
				live::isTransportOrigin), off, ALL_EVERYTHING, limit, false, 2,
				(rs, catalog, unavailable, done) -> { if (done) status.putAll(unavailable); });
			var groups = RouteCardGroup.of(routes, status, r -> 0).stream()
				.filter(g -> g.first.getMethods().size() == 2 && Set.of(spell, tablet).contains(g.first.getMethods().get(0).label())
					&& "The Teomat".equals(g.first.getMethods().get(1).label())).collect(Collectors.toList());
			assertEquals(2, groups.size());
			assertTrue(groups.get(0).first.isUsableNow());
			assertTrue(groups.get(1).first.isOncePacked());
			for (var group : groups)
			{
				assertNotNull("the second method must survive the card limit " + limit, group.alternate);
				assertEquals(group.first.isOncePacked() ? "21s" : "27s", group.time(group.first));
				assertEquals(group.alternate.isOncePacked() ? "21s" : "27s", group.time(group.alternate));
				var choices = new ArrayList<>(group.variants());
				for (int order = 0; order < 2; order++)
				{
					assertEquals("With equal time and priority, withdraw one item instead of two",
						tablet, new RoutePreferences(Set.of(), () -> false, null).sorted(choices).get(0).getMethods().get(0).label());
					Collections.reverse(choices);
				}
				for (var route : group.variants())
				{
					boolean tab = tablet.equals(route.getMethods().get(0).label());
					boolean packed = route.isOncePacked();
					var path = route.getPath();
					assertEquals(packWorldPoint(1681, tab ? 3133 : 3136, 0), path.get(route.methodEdgeAt(0)).getPackedPosition());
					assertEquals(packWorldPoint(1697, 3140, 0), path.get(route.methodEdgeAt(1) - 1).getPackedPosition());
					assertEquals(packWorldPoint(1437, 3171, 0), path.get(route.methodEdgeAt(1)).getPackedPosition());
					assertEquals(destination, RouteVerdicts.arrivalTile(route));
					assertEquals(List.of(packed ? 0 : 4, 16), route.getWalkBeforeSteps());
					assertEquals(25, route.getTrailingWalkSteps());
					assertEquals(packed ? 69 : 88, route.getRawCost());
					assertEquals(packed ? 21 : 27, route.etaSeconds());
					assertEquals(tab ? Map.of(28824, 1) : Map.of(3053, 1, 563, 2), route.getRoundTripPickups());
					if (packed)
					{
						var result = new CompletableFuture<RouteOption>();
						service.searchPackedTrip(start, route, off, result::complete);
						var bank = result.get(10, TimeUnit.SECONDS);
						assertTrue(bank.matchesPackingTip(route));
						assertEquals(route.getRoundTripPickups(), bank.getRoundTripPickups());
						assertTrue(groups.get(0).variants().stream().anyMatch(bank::sameJourney));
					}
				}
			}
		}
	}
}
