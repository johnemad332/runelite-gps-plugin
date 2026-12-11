package gps;

import gps.pathfinder.Pathfinder;
import gps.pathfinder.PathfinderConfig;
import gps.pathfinder.TestPathfinderConfig;
import gps.transport.Transport;
import gps.transport.TransportType;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import net.runelite.client.callback.ClientThread;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * "Teleport portals & nexus" was a blanket switch: on, every portal chamber portal was offered
 * whatever stood in the house (a player with an empty chamber was routed through a Trollheim
 * portal, 2026-10-11). A chamber route requires its object id in the character's confirmed
 * house scan. The player can explicitly rescan their own house with passive detection on or off.
 * <p>
 * The portal nexus keeps its unlocked teleports in 45 slot varbits (POH_NEXUS_TELE_1..45,
 * each holding a teleport's key from the nexus enum: Trollheim is 32), with the left-click
 * teleport in POH_NEXUS_LEFT_CLICK (client script 2671, 2026-10-13). Its rows are gated on
 * the installed slots, and on the physical nexus once the house has been confirmed.
 */
public class PohPortalScanTest
{
	private static final int LUMBRIDGE_TEAK = 13616;
	private static final int TROLLHEIM = 32;
	private static final String NOT_BUILT = "Not built in your house (House section)";
	private static final String NO_NEXUS = "No portal nexus in your house (House section)";
	private static final String NOT_SCANNED = "Scan your house to confirm its portals";

	@Test
	public void inventoryRoutesSeparateTheLassarTabletChamberAndPersonalNexusSlots()
	{
		Map<Integer, Integer> varbits = new HashMap<>();
		// The menu of a visited house can contain a teleport this character has never installed.
		varbits.put(VarbitID.POH_NEXUS_TELE_1_TEMP, 34);
		// A stale shortcut cannot make a removed destination available.
		varbits.put(VarbitID.POH_NEXUS_LEFT_CLICK, 34);
		ItemContainer inventory = Mockito.mock(ItemContainer.class);
		Mockito.when(inventory.getItems()).thenReturn(new Item[]{new Item(12780, 1)});
		PathfinderConfig live = live(varbits, true, inventory);
		PathfinderConfig routes = live.copyForPlanning();
		routes.setPlanningMode(false);
		routes.setBypassItemPossession(false);
		live.setPohPortalScan(Set.of(), true);
		routes.refresh();

		assertLassarMethod(routes, "Lassar tablet", TransportType.TELEPORTATION_ITEM, MethodAvailability.AVAILABLE);
		assertLassarMethod(routes, "Lassar Portal", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.LOCKED);
		assertLassarMethod(routes, "Portal Nexus: Lassar", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.LOCKED);

		varbits.put(VarbitID.POH_NEXUS_TELE_45, 34);
		routes.refresh();
		assertLassarMethod(routes, "Portal Nexus: Lassar", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.AVAILABLE);
		assertLassarMethod(routes, "Lassar Portal", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.LOCKED);

		varbits.remove(VarbitID.POH_NEXUS_TELE_45);
		live.setPohPortalScan(Set.of(60802), true); // mahogany Lassar chamber portal
		Mockito.when(inventory.getItems()).thenReturn(new Item[0]);
		routes.refresh();
		assertLassarMethod(routes, "Lassar tablet", TransportType.TELEPORTATION_ITEM, MethodAvailability.MISSING_ITEM);
		assertLassarMethod(routes, "Lassar Portal", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.AVAILABLE);
		assertLassarMethod(routes, "Portal Nexus: Lassar", TransportType.TELEPORTATION_PORTAL_POH, MethodAvailability.LOCKED);
	}

	@Test
	public void inventorySearchSwitchesFromTheCarriedTabletToTheHouseWhenTheTabletIsGone()
	{
		ItemContainer inventory = Mockito.mock(ItemContainer.class);
		Mockito.when(inventory.getItems()).thenReturn(new Item[]{new Item(12780, 1)});
		Map<Integer, Integer> values = Map.of(VarbitID.POH_HOUSE_LOCATION, 1, VarbitID.POH_NEXUS_TELE_45, 34);
		PathfinderConfig live = live(values, true, inventory);
		live.setPohPortalScan(Set.of(), true);
		PathfinderConfig routes = live.copyForPlanning();
		routes.setPlanningMode(false);
		routes.setBypassItemPossession(false);
		int outside = WorldPointUtil.packWorldPoint(2953, 3224, 0);
		int lassar = WorldPointUtil.packWorldPoint(3004, 3470, 0);

		routes.refresh();
		Pathfinder direct = new Pathfinder(routes, outside, Set.of(lassar));
		direct.run();
		assertTrue(direct.getResult().isReached());
		assertTrue(direct.getPath().stream().noneMatch(step -> step.getPackedPosition() == PlayerOwnedHouse.LANDING));
		assertEquals(Set.of("Lassar tablet"), routes.teleportsOnEdge(lassar, "Lassar tablet").stream()
			.map(Transport::getDisplayInfo).collect(java.util.stream.Collectors.toSet()));

		Mockito.when(inventory.getItems()).thenReturn(new Item[0]);
		routes.refresh();
		Pathfinder throughHouse = new Pathfinder(routes, outside, Set.of(lassar));
		throughHouse.run();
		assertTrue(throughHouse.getResult().isReached());
		assertTrue(throughHouse.getPath().stream().anyMatch(step -> step.getPackedPosition() == PlayerOwnedHouse.LANDING));
		assertTrue(throughHouse.getResult().getTotalCost() > direct.getResult().getTotalCost());
	}

	@Test
	public void allRecommendsTheUsableJourneyBeforeFasterHypotheticalTeleports() throws Exception
	{
		ItemContainer inventory = Mockito.mock(ItemContainer.class);
		Mockito.when(inventory.getItems()).thenReturn(new Item[0]);
		Map<Integer, Integer> values = Map.of(VarbitID.POH_HOUSE_LOCATION, 1, VarbitID.POH_NEXUS_TELE_45, 34);
		PathfinderConfig live = live(values, true, inventory);
		live.setPohPortalScan(Set.of(), true);
		ClientThread clientThread = Mockito.mock(ClientThread.class);
		Mockito.doAnswer(call -> {
			((Runnable) call.getArgument(0)).run();
			return null;
		}).when(clientThread).invokeLater(Mockito.any(Runnable.class));
		AlternativeRoutesService service = new AlternativeRoutesService(clientThread, live.copyForPlanning());
		try
		{
			List<RouteOption> withoutTablet = allRoutesToLassar(service, 1, false);
			assertTrue(withoutTablet.get(0).isUsableNow());
			assertEquals("one slot is reserved for the usable journey", 1, withoutTablet.stream().filter(RouteOption::isUsableNow).count());
			assertTrue("the first route uses the installed nexus", uses(withoutTablet.get(0), "Portal Nexus: Lassar"));
			List<RouteOption> more = allRoutesToLassar(service, 10, false);
			assertTrue("widening keeps the usable route first", uses(more.get(0), "Portal Nexus: Lassar"));
			var unowned = more.stream().skip(1).filter(route -> uses(route, "Lassar tablet")).findFirst();
			assertTrue("the unowned direct tablet remains an alternative", unowned.isPresent());
			assertFalse(unowned.get().isUsableNow());
			assertTrue(more.get(0).getTotalCost() > unowned.get().getTotalCost());

			Mockito.when(inventory.getItems()).thenReturn(new Item[]{new Item(12780, 1)});
			List<RouteOption> withTablet = allRoutesToLassar(service, 3, false);
			assertTrue(withTablet.get(0).isUsableNow());
			assertTrue("refresh sees the new inventory", uses(withTablet.get(0), "Lassar tablet"));
			assertEquals("the same tablet path appears once", 1,
				withTablet.stream().filter(route -> uses(route, "Lassar tablet") && route.getMethods().size() == 1).count());

			List<RouteOption> loops = allRoutesToLassar(service, 3, true);
			assertTrue("the usable round trip comes first", loops.get(0).isUsableNow());
			assertTrue("every route includes its return", loops.stream().allMatch(RouteOption::isRoundTrip));
			List<gps.pathfinder.PathStep> path = loops.get(0).getPath();
			assertEquals(path.get(0).getPackedPosition(), path.get(path.size() - 1).getPackedPosition());
		}
		finally
		{
			service.shutdown();
		}
	}

	private static boolean uses(RouteOption route, String label)
	{
		return route.getMethods().stream().anyMatch(method -> label.equals(method.getDisplayInfo()));
	}

	private static List<RouteOption> allRoutesToLassar(AlternativeRoutesService service, int limit, boolean roundTrip) throws Exception
	{
		int rimmington = WorldPointUtil.packWorldPoint(2953, 3224, 0);
		int lassar = WorldPointUtil.packWorldPoint(3004, 3470, 0);
		return TestRoutePages.load(service, rimmington, Set.of(lassar), Set.of(), AlternativeRoutesMode.ALL_EVERYTHING,
			limit, roundTrip, 0, null);
	}

	private static void assertLassarMethod(PathfinderConfig routes, String label, TransportType type, MethodAvailability status)
	{
		TeleportMethod method = new TeleportMethod(type, label, WorldPointUtil.packWorldPoint(3004, 3470, 0));
		assertEquals(label + " in the catalog", status, routes.getMethodAvailability().get(method));
		Transport[] usable = type == TransportType.TELEPORTATION_ITEM ? routes.getUsableTeleports(false)
			: routes.getTransportsPacked(false).getOrDefault(WorldPointUtil.packWorldPoint(1923, 5709, 0), new Transport[0]);
		assertEquals(label + " in the route graph", status == MethodAvailability.AVAILABLE,
			Arrays.stream(usable).anyMatch(transport -> method.equals(transport.method())));
	}

	@Test
	public void allModeRoutesThroughTheConfirmedMenuWithTheActualClickTime()
	{
		Map<Integer, Integer> slots = new HashMap<>();
		slots.put(VarbitID.POH_NEXUS_TELE_1, 1); // Varrock
		slots.put(VarbitID.POH_NEXUS_TELE_1_TEMP, 34); // a host's Lassar
		slots.put(VarbitID.POH_NEXUS_LEFT_CLICK, 34); // previously selected
		PathfinderConfig all = catalog(Set.of(), true, slots);
		assertEquals(Set.of(3), houseEdgeTimes(all, "Portal Nexus: Varrock"));
		assertTrue(houseEdgeTimes(all, "Portal Nexus: Lassar").isEmpty());
		assertTrue(houseEdgeTimes(all, "Portal Nexus: Grand Exchange").isEmpty());
		assertTrue(houseEdgeTimes(all, "Lassar Portal").isEmpty());

		slots.put(VarbitID.POH_NEXUS_TELE_45, 34);
		slots.put(VarbitID.VARROCK_MEDIUM_REWARD, 1);
		all.refresh();
		assertEquals(Set.of(1, 3), houseEdgeTimes(all, "Portal Nexus: Lassar"));
		assertEquals(Set.of(3), houseEdgeTimes(all, "Portal Nexus: Grand Exchange"));
	}

	@Test
	public void allModeUsesTheConfirmedHouseLocationAndUpdatesAfterMoving()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(VarbitID.POH_HOUSE_LOCATION, 1);
		PathfinderConfig all = catalog(Set.of(), false, values);
		assertEquals(Set.of(2), houseEdgeTimes(all, "Exit house portal (Rimmington)"));
		assertTrue(houseEdgeTimes(all, "Exit house portal (Rellekka)").isEmpty());
		values.put(VarbitID.POH_HOUSE_LOCATION, 4);
		all.refresh();
		assertTrue(houseEdgeTimes(all, "Exit house portal (Rimmington)").isEmpty());
		assertEquals(Set.of(2), houseEdgeTimes(all, "Exit house portal (Rellekka)"));
	}

	private static Set<Integer> houseEdgeTimes(PathfinderConfig routes, String label)
	{
		Set<Integer> times = new java.util.HashSet<>();
		for (Transport edge : routes.getTransportsPacked(false).getOrDefault(PlayerOwnedHouse.LANDING, new Transport[0]))
		{
			if (label.equals(edge.getDisplayInfo())) times.add(edge.getDuration());
		}
		return times;
	}

	@Test
	public void onlyTheScannedPortalsRemain()
	{
		PathfinderConfig config = catalog(Set.of(LUMBRIDGE_TEAK), false, Map.of());
		assertEquals(MethodAvailability.AVAILABLE, availability(config, "Lumbridge Portal"));
		assertEquals(MethodAvailability.LOCKED, availability(config, "Trollheim Portal"));
		assertEquals(NOT_BUILT, detail(config, "Trollheim Portal"));
		assertNull(detail(config, "Lumbridge Portal"));
	}

	@Test
	public void anUnscannedHouseOffersNoChamberPortals()
	{
		PathfinderConfig config = catalog(null, false, Map.of());
		assertEquals(MethodAvailability.LOCKED, availability(config, "Trollheim Portal"));
		assertEquals(NOT_SCANNED, detail(config, "Trollheim Portal"));
	}

	@Test
	public void turningOffPassiveDetectionDoesNotUnlockUnbuiltChamberPortals()
	{
		PathfinderConfig config = live(Map.of(), false).copyForPlanning();
		config.setPlanningMode(false);
		config.setBypassItemPossession(false);
		config.refresh();
		assertEquals(MethodAvailability.LOCKED, availability(config, "Trollheim Portal"));
		assertEquals(NOT_SCANNED, detail(config, "Trollheim Portal"));
	}

	@Test
	public void theNexusOffersTheTeleportsInItsSlots()
	{
		PathfinderConfig config = catalog(Set.of(), true, Map.of(VarbitID.POH_NEXUS_TELE_7, TROLLHEIM));
		assertEquals(MethodAvailability.AVAILABLE, availability(config, "Portal Nexus: Trollheim"));
		assertEquals(MethodAvailability.LOCKED, availability(config, "Portal Nexus: Varrock"));
		assertEquals("the chamber has no Trollheim portal", MethodAvailability.LOCKED, availability(config, "Trollheim Portal"));
		assertEquals(3, duration(config, "Portal Nexus: Trollheim"));
	}

	@Test
	public void nexusMenuAlternatesNeedTheirOwnDiaryRewardAndAnInstalledPrimary()
	{
		Map<Integer, Integer> values = new HashMap<>();
		values.put(VarbitID.POH_NEXUS_TELE_1, 1); // Varrock
		values.put(VarbitID.POH_NEXUS_TELE_2, 4); // Camelot
		values.put(VarbitID.POH_NEXUS_TELE_3, 6); // Watchtower
		values.put(VarbitID.POH_NEXUS_LEFT_CLICK, 151);
		PathfinderConfig config = catalog(Set.of(), true, values);
		String ge = "Portal Nexus: Grand Exchange";
		String seers = "Portal Nexus: Seers' Village";
		String yanille = "Portal Nexus: Yanille";
		assertEquals(MethodAvailability.AVAILABLE, availability(config, "Portal Nexus: Varrock"));
		for (String extra : java.util.List.of(ge, seers, yanille))
			assertEquals(extra, MethodAvailability.LOCKED, availability(config, extra));
		values.put(VarbitID.VARROCK_MEDIUM_REWARD, 1);
		values.put(VarbitID.KANDARIN_HARD_REWARD, 1);
		values.put(VarbitID.ARDOUGNE_ELITE_REWARD, 1);
		config.refresh();
		assertEquals(1, duration(config, ge));
		assertEquals(3, duration(config, seers));
		assertEquals(3, duration(config, yanille));
		values.remove(VarbitID.POH_NEXUS_TELE_1);
		config.refresh();
		assertEquals(MethodAvailability.LOCKED, availability(config, ge));
	}

	@Test
	public void theLeftClickTeleportIsQuicker()
	{
		PathfinderConfig config = catalog(null, false,
			Map.of(VarbitID.POH_NEXUS_TELE_45, TROLLHEIM, VarbitID.POH_NEXUS_LEFT_CLICK, TROLLHEIM));
		assertEquals("unscanned: the varbits alone decide", MethodAvailability.AVAILABLE, availability(config, "Portal Nexus: Trollheim"));
		assertEquals(1, duration(config, "Portal Nexus: Trollheim"));
	}

	@Test
	public void aScannedHouseWithoutANexusLocksItsRows()
	{
		PathfinderConfig config = catalog(Set.of(), false, Map.of(VarbitID.POH_NEXUS_TELE_1, TROLLHEIM));
		assertEquals(MethodAvailability.LOCKED, availability(config, "Portal Nexus: Trollheim"));
		assertEquals(NO_NEXUS, detail(config, "Portal Nexus: Trollheim"));
	}

	/**
	 * The route service's planning copy is made at startup, before the saved scan is restored at
	 * login, and a rescan comes later still: the copy follows the live config at its next refresh
	 * (gps-capture-20261129-114301: ten portals scanned, the Fishing Guild portal still offered).
	 */
	@Test
	public void thePlanningCopyFollowsALaterScan()
	{
		PathfinderConfig live = live(Map.of(), true);
		PathfinderConfig config = live.copyForPlanning();
		config.refresh();
		live.setPohPortalScan(Set.of(LUMBRIDGE_TEAK), false);
		config.refresh();
		assertEquals(MethodAvailability.AVAILABLE, availability(config, "Lumbridge Portal"));
		assertEquals(MethodAvailability.LOCKED, availability(config, "Fishing Guild Portal"));
		assertEquals(NOT_BUILT, detail(config, "Fishing Guild Portal"));
	}

	@Test
	public void theScannerKnowsEveryPortalRowsObject()
	{
		Map<Integer, String> names = catalog(null, false, Map.of()).getPohPortalNames();
		assertEquals("Trollheim Portal", names.get(60790));
		assertEquals("Lumbridge Portal", names.get(LUMBRIDGE_TEAK));
		for (int objectId : List.of(60798, 60808, 60818, 60782))
		{
			assertEquals("Respawn Portal", names.get(objectId));
		}
		assertFalse("the nexus is not a chamber portal", names.containsKey(33408));
		assertEquals(130, names.size());
	}

	private static MethodAvailability availability(PathfinderConfig config, String portal)
	{
		return config.getMethodAvailability().get(method(config, portal));
	}

	private static String detail(PathfinderConfig config, String portal)
	{
		return config.getMethodAvailabilityDetail().get(method(config, portal));
	}

	/** The shortest usable row of the method, over every usable teleport and local transport. */
	private static int duration(PathfinderConfig config, String portal)
	{
		int best = Integer.MAX_VALUE;
		for (Transport transport : config.getUsableTeleports(false))
		{
			if (portal.equals(transport.getDisplayInfo()))
			{
				best = Math.min(best, transport.getDuration());
			}
		}
		for (Transport transport : config.getAllTransports())
		{
			if (portal.equals(transport.getDisplayInfo()) && !config.varbitChecks(transport))
			{
				best = Math.min(best, transport.getDuration());
			}
		}
		return best;
	}

	private static TeleportMethod method(PathfinderConfig config, String portal)
	{
		for (TeleportMethod method : config.getMethodAvailability().keySet())
		{
			if (TransportType.TELEPORTATION_PORTAL_POH.equals(method.getType()) && portal.equals(method.getDisplayInfo()))
			{
				return method;
			}
		}
		throw new AssertionError("no catalog entry for " + portal);
	}

	/** The planning catalog of a house whose scan found the given portals (null: never scanned), with the given varbits set. */
	private static PathfinderConfig catalog(Set<Integer> builtPortals, boolean nexus, Map<Integer, Integer> varbits)
	{
		PathfinderConfig base = live(varbits, true);
		base.setPohPortalScan(builtPortals, nexus);
		PathfinderConfig config = base.copyForPlanning();
		config.refresh();
		return config;
	}

	/** The live config of a player with the given varbits set, portals and the nexus switched on. */
	private static PathfinderConfig live(Map<Integer, Integer> varbits, boolean autoDetect)
	{
		return live(varbits, autoDetect, null);
	}

	private static PathfinderConfig live(Map<Integer, Integer> varbits, boolean autoDetect, ItemContainer inventory)
	{
		Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
			(proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getGameState":
						return GameState.LOGGED_IN;
					case "getClientThread":
						return Thread.currentThread();
					case "getBoostedSkillLevel":
						return 99;
					case "getVarbitValue":
						return varbits.getOrDefault((int) args[0], 0);
					case "getItemContainer":
						return Integer.valueOf(InventoryID.INV).equals(args[0]) ? inventory : null;
					default:
						return HybridPageFillTest.defaultValue(method.getReturnType());
				}
			});
		ShortestPathConfig cfg = Mockito.mock(ShortestPathConfig.class, Mockito.withSettings().stubOnly());
		Mockito.when(cfg.calculationCutoff()).thenReturn(120);
		Mockito.when(cfg.usePoh()).thenReturn(true);
		Mockito.when(cfg.useTeleportationPortalsPoh()).thenReturn(true);
		Mockito.when(cfg.pohSmartDetect()).thenReturn(autoDetect);
		Mockito.when(cfg.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY);
		return new TestPathfinderConfig(client, cfg, net.runelite.api.QuestState.FINISHED, false, true);
	}
}
