package gps;

import gps.pathfinder.TestPathfinderConfig;
import gps.transport.TransportType;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.callback.ClientThread;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static gps.AlternativeRoutesMode.ALL_EVERYTHING;
import static gps.AlternativeRoutesMode.OWNED_INVENTORY;
import static gps.AlternativeRoutesMode.OWNED_PREPARED;
import static gps.AlternativeRoutesMode.OWNED_WITH_BANK;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class AllBankRecommendationTest
{
	private static final int GE_BANK = WorldPointUtil.packWorldPoint(3162, 3489, 0);
	private static final int GE_TREE = WorldPointUtil.packWorldPoint(3185, 3508, 0);
	private static final int VARROCK_SQUARE = WorldPointUtil.packWorldPoint(3213, 3429, 0);
	private static final Item TABLET = new Item(8007, 1);
	private final Client client = mock(Client.class, withSettings().stubOnly());
	private final ItemContainer inventory = mock(ItemContainer.class);
	private final ShortestPathConfig config = spy(new ShortestPathConfig() { });
	private AlternativeRoutesService service;
	private TestPathfinderConfig live;
	private Map<TeleportMethod, MethodAvailability> lastAvailability;

	@Before
	public void setUp()
	{
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getBoostedSkillLevel(any(Skill.class))).thenReturn(99);
		when(client.getVarbitValue(VarbitID.POH_HOUSE_LOCATION)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.POH_NEXUS_TELE_6)).thenReturn(1); // Varrock, via the menu
		when(inventory.getItems()).thenReturn(new Item[0]);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		ClientThread clientThread = mock(ClientThread.class);
		doAnswer(call -> {
			((Runnable) call.getArgument(0)).run();
			return null;
		}).when(clientThread).invokeLater(any(Runnable.class));
		TypeOverrides.only(TransportType.SPIRIT_TREE, TransportType.TELEPORTATION_PORTAL_POH, TransportType.TELEPORTATION_ITEM);
		live = new TestPathfinderConfig(client, config, QuestState.FINISHED, false, false);
		live.setPohPortalScan(Set.of(), true);
		service = new AlternativeRoutesService(clientThread, live.copyForPlanning());
	}

	@After
	public void tearDown()
	{
		if (service != null) service.shutdown();
		TypeOverrides.clear();
	}

	@Test
	public void fromTheGeBankAllIncludesThePickupInTheWinningTabletRoute() throws Exception
	{
		live.setBankSnapshot(new Item[]{TABLET});
		List<RouteOption> page = routes(GE_BANK, ALL_EVERYTHING);
		RouteOption first = page.get(0);
		assertTrue(first.isUsableNow());
		assertTrue("the winning route withdraws the tablet", first.getBankMethods().stream()
			.anyMatch(method -> "Varrock tablet".equals(method.getDisplayInfo())));
		assertEquals(GE_BANK, first.getPath().stream().filter(step -> step.isBankVisited()).findFirst().orElseThrow().getPackedPosition());
		// Default pickup 15, tablet 4 game ticks (8 units), then 5 tiles to the square.
		assertEquals(28, first.getTotalCost());
		assertTrue("the carry-it-first planning alternative remains below", page.stream().skip(1)
			.anyMatch(route -> uses(route, "Varrock tablet") && !route.isViaBank() && route.getTotalCost() == 13));
		assertTrue(uses(routes(GE_BANK, OWNED_INVENTORY).get(0), "Portal Nexus: Varrock"));
		List<RouteOption> owned = routes(GE_BANK, OWNED_WITH_BANK);
		assertSameRecommendation(first, owned);
		assertTrue(owned.stream().noneMatch(route -> uses(route, "Varrock tablet") && !route.isViaBank()));
	}

	@Test
	public void bankingForAPackingTipPricesOneContinuousJourneyOnClick() throws Exception
	{
		live.setBankSnapshot(new Item[]{TABLET});
		var page = routes(GE_TREE, OWNED_PREPARED);
		RouteOption tip = page.stream().filter(r -> r.isOncePacked() && uses(r, "Varrock tablet")).findFirst().orElseThrow();
		CompletableFuture<RouteOption> result = new CompletableFuture<>();
		service.searchPackedTrip(GE_TREE, tip, Set.of(), result::complete);
		RouteOption complete = result.get(15, TimeUnit.SECONDS);
		assertNotNull(complete);
		assertTrue(complete.isUsableNow());
		assertTrue(complete.isViaBank());
		assertTrue(complete.matchesPackingTip(tip));
		assertEquals(GE_TREE, complete.getPath().get(0).getPackedPosition());
		assertTrue("Walk to an actual bank first", RouteItemCue.bankStep(complete) > 0);
		assertEquals(RouteVerdicts.arrivalTile(tip), RouteVerdicts.arrivalTile(complete));
		assertEquals(Map.of(TABLET.getId(), 1), complete.getRoundTripPickups());
		assertTrue(complete.getRawCost() > tip.getRawCost());
		CompletableFuture<RouteOption> excluded = new CompletableFuture<>();
		service.searchPackedTrip(GE_TREE, tip, Set.copyOf(tip.getMethods()), excluded::complete);
		assertNull(excluded.get(15, TimeUnit.SECONDS));
	}

	@Test
	public void bankStopAndJewelleryBoxShowOneHouseTripWithTwoActualPickups() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_BOX, TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_SPELL);
		int start = WorldPointUtil.packWorldPoint(3208, 3220, 2); // Lumbridge bank
		int target = WorldPointUtil.packWorldPoint(3093, 3491, 0); // near the Edgeville landing
		String spell = "Teleport to House (Inside)", tablet = "Teleport to House tablet (Inside)", box = "O: Edgeville";
		live.setBankSnapshot(new Item[]{new Item(8013, 1), new Item(556, 1), new Item(557, 1), new Item(563, 1)});
		var excluded = new HashSet<TeleportMethod>();
		for (var row : live.getAllTransports())
		{
			String name = row.getDisplayInfo();
			if (!spell.equals(name) && !tablet.equals(name) && !box.equals(name)) excluded.add(row.method());
		}
		var page = routes(start, Set.of(target), OWNED_PREPARED, excluded);
		var card = RouteCardGroup.of(page, lastAvailability, r -> 0).stream()
			.filter(c -> c.first.isViaBank() && uses(c.first, box) && c.alternate != null).findFirst().orElseThrow();
		assertEquals("Teleport to House (Inside)", card.label);
		for (var route : List.of(card.first, card.alternate))
		{
			assertTrue(route.isUsableNow());
			assertEquals(start, route.getPath().get(RouteItemCue.bankStep(route)).getPackedPosition());
			assertEquals(box, route.getMethods().get(1).getDisplayInfo());
			assertEquals(uses(route, tablet) ? Map.of(8013, 1) : Map.of(556, 1, 557, 1, 563, 1), route.getRoundTripPickups());
		}
	}

	@Test
	public void bankingForEitherGeChoiceUsesItsOwnSuppliesEvenWhenTheOtherIsInTheBank() throws Exception
	{
		int start = WorldPointUtil.packWorldPoint(3208, 3220, 2); // at the Lumbridge bank
		int target = WorldPointUtil.packWorldPoint(3165, 3487, 0);
		when(client.getVarbitValue(VarbitID.VARROCK_MEDIUM_REWARD)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE)).thenReturn(1);
		TypeOverrides.only(TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_SPELL);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(556, 2), new Item(554, 1)});
		live.setBankSnapshot(new Item[]{TABLET, new Item(556, 20), new Item(554, 20), new Item(563, 20)});
		var page = routes(start, target, OWNED_PREPARED);
		var card = RouteCardGroup.of(page, lastAvailability, r -> 0).stream()
			.filter(c -> c.first.isOncePacked() && "Varrock teleport to GE".equals(c.label) && c.alternate != null)
			.findFirst().orElseThrow();
		var pickups = Map.of("Varrock tablet: GE", Map.of(8007, 1), "Varrock Teleport: GE", Map.of(556, 1, 563, 1));
		for (var choice : List.of(card.first, card.alternate))
		{
			var result = new CompletableFuture<RouteOption>();
			service.searchPackedTrip(start, choice, Set.of(), result::complete);
			var bankTrip = result.get(15, TimeUnit.SECONDS);
			assertNotNull(bankTrip);
			assertEquals(choice.getMethods(), bankTrip.getMethods());
			assertTrue(bankTrip.matchesPackingTip(choice));
			assertFalse(bankTrip.matchesPackingTip(choice == card.first ? card.alternate : card.first));
			assertEquals(pickups.get(choice.getMethods().get(0).getDisplayInfo()), bankTrip.getRoundTripPickups());
		}
	}

	@Test
	public void fromTheGeTreeAllSkipsTheSlowerBankTrip() throws Exception
	{
		live.setBankSnapshot(new Item[]{TABLET});
		RouteOption first = routes(GE_TREE, ALL_EVERYTHING).get(0);
		assertTrue(first.isUsableNow());
		assertFalse(first.isViaBank());
		assertTrue(uses(first, "Portal Nexus: Varrock"));
		assertEquals(17, first.getTotalCost());
		assertSameRecommendation(first, routes(GE_TREE, OWNED_WITH_BANK));
	}

	@Test
	public void carriedTabletsDoNotRequireAnotherCopyFromTheBank() throws Exception
	{
		live.setBankSnapshot(new Item[]{TABLET});
		when(inventory.getItems()).thenReturn(new Item[]{TABLET});
		RouteOption first = routes(GE_BANK, ALL_EVERYTHING).get(0);
		assertTrue(uses(first, "Varrock tablet"));
		assertFalse(first.isViaBank());
		assertEquals(13, first.getTotalCost());
		assertSameRecommendation(first, routes(GE_BANK, OWNED_WITH_BANK));
	}

	@Test
	public void anUnknownOrNewlyEmptiedBankSuppliesNoTablet() throws Exception
	{
		assertTrue(uses(routes(GE_BANK, ALL_EVERYTHING).get(0), "Portal Nexus: Varrock"));
		live.setBankSnapshot(new Item[]{TABLET});
		assertTrue(routes(GE_BANK, ALL_EVERYTHING).get(0).isViaBank());
		live.setBankSnapshot(new Item[0]);
		assertTrue(uses(routes(GE_BANK, ALL_EVERYTHING).get(0), "Portal Nexus: Varrock"));
	}

	@Test
	public void equallyFastRoutesSkipTheBank() throws Exception
	{
		// At this tile both routes cost 42 units with a 29-unit bank pickup.
		doReturn(29).when(config).costBankPickup();
		live.setBankSnapshot(new Item[]{TABLET});
		RouteOption first = routes(GE_BANK, ALL_EVERYTHING).get(0);
		assertEquals(42, first.getTotalCost());
		assertFalse(first.isViaBank());
		assertTrue(uses(first, "Portal Nexus: Varrock"));
	}

	@Test
	public void faladorFromTheEctofuntusShowsOnlyKnownSuppliesAfterTheRealRecommendation() throws Exception
	{
		int start = WorldPointUtil.packWorldPoint(3660, 3522, 0);
		int falador = WorldPointUtil.packWorldPoint(2964, 3380, 0);
		Item tablet = new Item(8009, 1);
		Item cape = new Item(9789, 1);
		when(inventory.getItems()).thenReturn(new Item[]{cape});
		when(client.getVarbitValue(VarbitID.POH_NEXUS_TELE_6)).thenReturn(3); // Falador
		TypeOverrides.only(TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_PORTAL_POH, TransportType.TELEPORTATION_SPELL);
		assertTrue(routes(start, falador, OWNED_PREPARED).stream().noneMatch(r -> uses(r, "Falador tablet")));
		live.setBankSnapshot(new Item[]{tablet});
		List<RouteOption> page = routes(start, falador, OWNED_PREPARED);
		assertTrue(page.get(0).isUsableNow());
		assertTrue(uses(page.get(0), "Portal Nexus: Falador"));
		assertFalse(page.get(0).isOncePacked());
		RouteOption preview = page.stream().filter(r -> r.isOncePacked() && uses(r, "Falador tablet")).findFirst().orElseThrow();
		assertTrue(preview.isOncePacked());
		assertFalse(preview.isViaBank());
		assertFalse(preview.getPath().stream().anyMatch(step -> step.isBankVisited()));
		assertEquals(10, preview.getTotalCost()); // Four game ticks to teleport and two tiles to run.
		assertTrue(page.stream().noneMatch(r -> uses(r, "Max cape: Tele to POH") || uses(r, "Falador Teleport")));
		// Banked runes count only if this character can actually cast the spell.
		live.setBankSnapshot(new Item[]{tablet, new Item(556, 3), new Item(555, 1), new Item(563, 1)});
		assertTrue(routes(start, falador, OWNED_PREPARED).stream().anyMatch(r -> uses(r, "Falador Teleport") && r.isOncePacked()));
		when(client.getVarbitValue(VarbitID.SPELLBOOK)).thenReturn(1); // Ancients
		assertTrue(routes(start, falador, OWNED_PREPARED).stream().noneMatch(r -> uses(r, "Falador Teleport")));
		live.setBankSnapshot(new Item[]{tablet});
		when(inventory.getItems()).thenReturn(new Item[]{cape, tablet});
		page = routes(start, falador, OWNED_PREPARED);
		assertTrue(page.get(0).isUsableNow());
		assertTrue(uses(page.get(0), "Falador tablet"));
		assertEquals(1, page.stream().filter(r -> uses(r, "Falador tablet")).count());
		assertFalse(page.stream().anyMatch(RouteOption::isOncePacked));
	}

	@Test
	public void fromTheHouseGrandExchangeKeepsTheReadyJewelleryBoxAboveTiedPackedTeleports() throws Exception
	{
		int target = WorldPointUtil.packWorldPoint(3165, 3487, 0);
		when(client.getVarbitValue(VarbitID.VARROCK_MEDIUM_REWARD)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE)).thenReturn(1);
		TypeOverrides.only(TransportType.TELEPORTATION_BOX, TransportType.TELEPORTATION_PORTAL_POH,
			TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_SPELL);
		live.setBankSnapshot(new Item[]{TABLET, new Item(556, 3), new Item(554, 1), new Item(563, 1)});
		List<RouteOption> page = routes(PlayerOwnedHouse.LANDING, target, OWNED_PREPARED);
		RouteOption nexus = page.get(0);
		assertTrue(uses(nexus, "Portal Nexus: Grand Exchange"));
		RouteOption box = page.stream().filter(r -> uses(r, "L: Grand Exchange")).findFirst().orElseThrow();
		assertTrue(box.isUsableNow());
		for (String method : List.of("Varrock tablet: GE", "Varrock Teleport: GE"))
		{
			RouteOption preview = page.stream().filter(r -> r.isOncePacked() && uses(r, method)).findFirst().orElseThrow();
			assertTrue(preview.isOncePacked());
			assertFalse(preview.isUsableNow());
			assertEquals(nexus.etaSeconds(), preview.etaSeconds());
			assertTrue(page.indexOf(box) < page.indexOf(preview));
		}
		assertEquals(1, page.stream().filter(r -> r.getMethods().equals(nexus.getMethods())).count());
		var cards = RouteCardGroup.of(page, lastAvailability, r -> 0);
		var shared = cards.stream().filter(card -> card.first.isOncePacked() && card.alternate != null
			&& "Varrock teleport to GE".equals(card.label)).findFirst().orElseThrow();
		assertEquals(Set.of("Varrock tablet: GE", "Varrock Teleport: GE"), Set.of(
			shared.first.getMethods().get(0).getDisplayInfo(),
			shared.alternate.getMethods().get(0).getDisplayInfo()));
	}

	@Test
	public void outsideRimmingtonOffersBothGrandExchangeExitsThroughTheSameHomePortal() throws Exception
	{
		int start = WorldPointUtil.packWorldPoint(2954, 3224, 0);
		int ge = WorldPointUtil.packWorldPoint(3165, 3487, 0);
		when(client.getVarbitValue(VarbitID.VARROCK_MEDIUM_REWARD)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.VARROCK_DIARY_MEDIUM_COMPLETE)).thenReturn(1);
		TypeOverrides.only(TransportType.TELEPORTATION_PORTAL, TransportType.TELEPORTATION_PORTAL_POH,
			TransportType.TELEPORTATION_BOX, TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_SPELL);
		// Empty inventory, with the cape, tablet and runes still in the bank.
		live.setBankSnapshot(new Item[]{new Item(9789, 1), TABLET, new Item(556, 3), new Item(554, 1), new Item(563, 1)});
		for (var mode : List.of(OWNED_PREPARED, OWNED_INVENTORY, OWNED_WITH_BANK))
		{
			List<RouteOption> page = routes(start, ge, mode);
			RouteOption nexus = page.get(0);
			assertTrue(uses(nexus, "Home Portal") && uses(nexus, "Portal Nexus: Grand Exchange"));
			assertEquals(7, nexus.etaSeconds());
			if (mode == OWNED_PREPARED)
			{
				assertTrue(nexus.isUsableNow());
				RouteOption shortcut = page.stream().filter(RouteOption::isOncePacked).findFirst().orElseThrow();
				assertTrue(uses(shortcut, "Varrock tablet: GE") || uses(shortcut, "Varrock Teleport: GE"));
				assertTrue(shortcut.isOncePacked());
				assertEquals(5, shortcut.etaSeconds());
			}
			RouteOption box = page.stream().filter(r -> uses(r, "Home Portal") && uses(r, "L: Grand Exchange"))
				.findFirst().orElseThrow(() -> new AssertionError(mode + " omitted the physical portal's jewellery box exit"));
			assertEquals(8, box.etaSeconds());
			assertFalse(box.isViaBank());
			assertFalse(box.isOncePacked());
			if (mode == OWNED_PREPARED)
			{
				assertTrue(box.isUsableNow());
				assertTrue(page.subList(0, page.indexOf(box)).stream().allMatch(RouteOption::isUsableNow));
			}
		}
		doReturn(JewelleryBoxTier.NONE).when(config).pohJewelleryBoxTier();
		assertFalse(routes(start, ge, OWNED_PREPARED).stream().anyMatch(r -> uses(r, "L: Grand Exchange")));
	}

	@Test
	public void dwarvenMineKeepsTheLiveBoxRecommendationWhenMissingGearIsIncluded() throws Exception
	{
		int mine = WorldPointUtil.packWorldPoint(3016, 3441, 0);
		Set<Integer> entrance = Destinations.walkableTargets(live.getMap(), mine, live::isTransportOrigin);
		TypeOverrides.only(TransportType.TELEPORTATION_BOX, TransportType.TELEPORTATION_PORTAL_POH, TransportType.TELEPORTATION_ITEM);
		live.setBankSnapshot(new Item[]{new Item(12780, 1)});
		List<RouteOption> page = routes(PlayerOwnedHouse.LANDING, entrance, OWNED_PREPARED);
		RouteOption first = page.get(0);
		RouteOption shortcut = page.stream().filter(RouteOption::isOncePacked).findFirst().orElseThrow();
		assertTrue(first.isUsableNow());
		assertTrue(uses(first, "C: Edgeville Monastery"));
		assertEquals(24, first.etaSeconds());
		assertTrue(uses(shortcut, "Lassar tablet"));
		assertEquals(21, shortcut.etaSeconds());
		assertTrue(shortcut.isOncePacked());
		assertFalse(shortcut.isViaBank());
		assertTrue(shortcut.etaSeconds() < first.etaSeconds());
		var expanded = routes(PlayerOwnedHouse.LANDING, entrance, ALL_EVERYTHING);
		assertEquals(first.getMethods(), expanded.get(0).getMethods());
		assertTrue(expanded.stream().anyMatch(r -> r.isOncePacked() && uses(r, "Lassar tablet")));
		assertTrue(expanded.stream().anyMatch(r -> !r.isUsableNow() && !r.isOncePacked()));
	}

	@Test
	public void carriedLassarTabletIsTheReadyRouteToDwarvenMine() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_BOX, TransportType.TELEPORTATION_PORTAL_POH, TransportType.TELEPORTATION_ITEM);
		int mine = WorldPointUtil.packWorldPoint(3016, 3441, 0);
		var entrance = Destinations.walkableTargets(live.getMap(), mine, live::isTransportOrigin);
		live.setBankSnapshot(new Item[0]);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(12780, 1)});
		var best = routes(PlayerOwnedHouse.LANDING, entrance, OWNED_PREPARED).get(0);
		assertTrue(uses(best, "Lassar tablet"));
		assertTrue(best.isUsableNow());
		assertFalse(best.isViaBank());
		assertFalse(best.isOncePacked());
	}

	@Test
	public void carriedCivitasTabletBeatsBankingForTheSpellOnTheWayToTheTeomat() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_ITEM, TransportType.TELEPORTATION_SPELL, TransportType.QUETZAL);
		int teomat = WorldPointUtil.packWorldPoint(1437, 3171, 0);
		live.setBankSnapshot(new Item[]{new Item(ItemID.LAVA_BATTLESTAFF, 1), new Item(ItemID.LAWRUNE, 2)});
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.POH_TABLET_FORTISTELEPORT, 1)});
		var best = routes(GE_BANK, teomat, OWNED_PREPARED).get(0);
		assertTrue("Use the carried tablet and then Renu: " + best.getMethods(),
			uses(best, "Civitas illa Fortis tablet") && uses(best, "The Teomat"));
		assertTrue(best.isUsableNow());
		assertFalse(best.isViaBank());
		assertFalse(best.isOncePacked());
	}

	@Test
	public void bankedCivitasTabletNeedsOneTabletAndAConsumedTabletCannotStartARoute() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_ITEM, TransportType.QUETZAL);
		int teomat = WorldPointUtil.packWorldPoint(1437, 3171, 0);
		var tablet = new Item(ItemID.POH_TABLET_FORTISTELEPORT, 1);
		live.setBankSnapshot(new Item[]{tablet});
		var best = routes(GE_BANK, teomat, OWNED_WITH_BANK).get(0);
		assertTrue(uses(best, "Civitas illa Fortis tablet"));
		assertTrue(best.isViaBank());
		assertEquals(Map.of(tablet.getId(), 1), best.getRoundTripPickups());
		live.setBankSnapshot(new Item[0]);
		assertFalse(routes(GE_BANK, teomat, OWNED_WITH_BANK).stream().anyMatch(r -> uses(r, "Civitas illa Fortis tablet")));
	}

	@Test
	public void everythingOnlyCertifiesTheHomeTeleportWithItsWaitIncluded() throws Exception
	{
		TypeOverrides.only(TransportType.TELEPORTATION_SPELL);
		int lumbridge = WorldPointUtil.packWorldPoint(3221, 3218, 0);
		Set<TeleportMethod> excluded = new HashSet<>();
		for (var row : live.getAllTransports())
		{
			if (!"Lumbridge Home Teleport".equals(row.getDisplayInfo())) excluded.add(row.method());
		}
		// With other exits excluded, the house cannot be left on foot. Everything may still
		// find a faster Home animation inaccessible to this character. Only the real one is usable.
		int previousWait = 0;
		for (int minutesLeft : List.of(2, 15, 29))
		{
			int lastUse = (int) (System.currentTimeMillis() / 60000) - 30 + minutesLeft;
			when(client.getVarpValue(VarPlayerID.AIDE_TELE_TIMER)).thenReturn(lastUse);
			var page = routes(PlayerOwnedHouse.LANDING, Set.of(lumbridge), ALL_EVERYTHING, excluded);
			RouteOption home = page.get(0);
			assertTrue(home.isUsableNow());
			assertTrue(uses(home, "Lumbridge Home Teleport"));
			assertEquals(List.of(23), home.getMethodDurations());
			int wait = home.getPath().stream().mapToInt(gps.pathfinder.PathStep::getWaitTicks).sum();
			assertTrue(wait > previousWait);
			previousWait = wait;
			assertTrue(home.getTotalCost() >= 2 * (23 + wait));
			assertTrue(page.stream().filter(RouteOption::isUsableNow).allMatch(r -> r.getMethodDurations().equals(List.of(23))));
		}
	}

	@Test
	public void anUnconfirmedPublicHostCannotReplaceTheRouteYouCanTakeNow() throws Exception
	{
		when(client.getWorld()).thenReturn(330);
		when(client.getWorldType()).thenReturn(java.util.EnumSet.of(net.runelite.api.WorldType.MEMBERS));
		when(client.getAccountType()).thenReturn(net.runelite.api.vars.AccountType.NORMAL);
		live.setHostedVisit(new HostedHouse(true, false, null, Set.of(), WorldPointUtil.UNDEFINED));
		var page = routes(HostedHouse.BOARD, WorldPointUtil.packWorldPoint(2440, 3090, 0), OWNED_PREPARED);
		assertTrue(page.get(0).isUsableNow());
		assertFalse(page.get(0).needsHost());
		assertTrue(page.stream().anyMatch(RouteOption::needsHost));
		var one = TestRoutePages.load(service, HostedHouse.BOARD, Set.of(WorldPointUtil.packWorldPoint(2440, 3090, 0)),
			Set.of(), OWNED_INVENTORY, 1, false, 2, null);
		assertTrue(one.get(0).isUsableNow());
		assertTrue(one.stream().anyMatch(r -> r.needsHost() && !r.isUsableNow()));
	}

	private static void assertSameRecommendation(RouteOption planning, List<RouteOption> usable)
	{
		RouteOption first = TestRoutePages.fastestUsable(usable, r -> RouteVerdicts.reachesTarget(r, Set.of(VARROCK_SQUARE), 2));
		assertNotNull(first);
		assertEquals(planning.getTotalCost(), first.getTotalCost());
		assertEquals(planning.getMethods(), first.getMethods());
		assertEquals(planning.isViaBank(), first.isViaBank());
	}

	private List<RouteOption> routes(int start, AlternativeRoutesMode mode) throws Exception
	{
		return routes(start, VARROCK_SQUARE, mode);
	}

	private List<RouteOption> routes(int start, int target, AlternativeRoutesMode mode) throws Exception
	{
		return routes(start, Set.of(target), mode);
	}

	private List<RouteOption> routes(int start, Set<Integer> targets, AlternativeRoutesMode mode) throws Exception
	{
		return routes(start, targets, mode, Set.of());
	}

	private List<RouteOption> routes(int start, Set<Integer> targets, AlternativeRoutesMode mode, Set<TeleportMethod> excluded) throws Exception
	{
		return TestRoutePages.load(service, start, targets, excluded, mode, 10, false, 2,
			(page, catalog, unavailable, done) -> { if (done) lastAvailability = unavailable; });
	}

	private static boolean uses(RouteOption route, String label)
	{
		return route.getMethods().stream().anyMatch(method -> label.equals(method.getDisplayInfo()));
	}
}
