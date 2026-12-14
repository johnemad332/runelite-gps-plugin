package gps;

import com.google.gson.Gson;
import gps.pathfinder.TestPathfinderConfig;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Plan step L35: the generation controller, out of the plugin class. A mode change saves the
 * mode and regenerates once with the last inputs (the same mode again does nothing); opening the
 * panel re-checks the auto-compute decision, which fires once per target set and never before the
 * generator exists; show more widens both the route budget and the cost band before regenerating.
 */
@RunWith(MockitoJUnitRunner.class)
public class RouteControllerTest
{
	private static final int START = WorldPointUtil.packWorldPoint(3200, 3200, 0);
	private static final int TARGET = WorldPointUtil.packWorldPoint(3210, 3205, 0);

	@Mock
	ShortestPathPlugin plugin;
	@Mock
	ClientThread clientThread;
	@Mock
	ShortestPathConfig config;
	@Mock
	ConfigManager configManager;
	@Mock
	AlternativeRoutesService service;

	private RouteSession session;
	private RouteController controller;

	@Before
	public void setUp()
	{
		// The client thread runs inline: the controller hops to it from the panel's entry points.
		lenient().doAnswer(i ->
		{
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(clientThread).invoke(any(Runnable.class));
		lenient().doAnswer(i ->
		{
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(clientThread).invokeLater(any(Runnable.class));
		when(plugin.getClientThread()).thenReturn(clientThread);
		lenient().when(plugin.roundTripReturnTile()).thenReturn(WorldPointUtil.UNDEFINED);
		when(plugin.getGpsConfig()).thenReturn(config);
		when(config.defaultRouteCount()).thenReturn(10);

		ChoiceStore choices = new ChoiceStore(() -> configManager, Gson::new, "gps");
		MethodExclusions exclusions = new MethodExclusions(choices, RouteControllerTest::noop);
		session = new RouteSession();
		controller = new RouteController(plugin, session, exclusions, choices,
			new PluginMessageBridge(plugin, () -> null));
	}

	private static RouteOption liveOption(String name)
	{
		var item = new TeleportMethod(gps.transport.TransportType.TELEPORTATION_ITEM, name, TARGET);
		var path = List.of(new gps.pathfinder.PathStep(START, false), new gps.pathfinder.PathStep(TARGET, false, 8));
		var option = new RouteOption(path, List.of(item), List.of(1), List.of(4), 8, 8, true, Set.of(), List.of(0), 0);
		option.markUsableNow();
		return option;
	}

	private void startRoutes()
	{
		controller.start(service);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.sortByEffectiveOrder(any())).thenAnswer(i -> i.getArgument(0));
		controller.trigger(START, Set.of(TARGET));
	}

	@Test
	public void queuedClickFollowsAnIdenticalReplacementEvenAfterReordering()
	{
		startRoutes();
		var old = liveOption("Varrock tablet");
		var other = liveOption("Varrock tablet: GE");
		controller.onUpdate(List.of(old, other), List.of(), Map.of(), true);
		var queue = new java.util.ArrayDeque<Runnable>();
		org.mockito.Mockito.doAnswer(i -> queue.add(i.getArgument(0))).when(clientThread).invoke(any(Runnable.class));
		controller.select(old, Set.of(TARGET));
		var fresh = liveOption("Varrock tablet");
		controller.onUpdate(List.of(other, fresh), List.of(), Map.of(), true);
		queue.remove().run();
		assertSame(fresh, session.selected());
		assertSame(fresh, session.displayed(Set.of(TARGET)));
		controller.select(old, Set.of(TARGET));
		queue.remove().run();
		assertSame("a delayed duplicate must not toggle off the new selection", fresh, session.selected());
		verify(plugin).armJourney();
	}

	@Test
	public void clickDuringRefreshWaitsForTheFinalPageAndANewerPickWins()
	{
		startRoutes();
		var old = liveOption("Varrock tablet");
		var ge = liveOption("Varrock tablet: GE");
		controller.onUpdate(List.of(ge, old), List.of(), Map.of(), true);
		controller.recompute();
		controller.select(old, Set.of(TARGET));
		controller.onUpdate(List.of(ge), List.of(), Map.of(), false);
		assertSame(ge, session.displayed(Set.of(TARGET)));
		var fresh = liveOption("Varrock tablet");
		controller.onUpdate(List.of(ge, fresh), List.of(), Map.of(), true);
		assertSame(fresh, session.selected());
		verify(plugin).armJourney();

		controller.recompute();
		controller.select(old, Set.of(TARGET));
		controller.onUpdate(List.of(ge), List.of(), Map.of(), false);
		controller.select(ge, Set.of(TARGET));
		controller.onUpdate(List.of(ge, fresh), List.of(), Map.of(), true);
		assertSame(ge, session.selected());
	}

	@Test
	public void refreshKeepsALargerSearchForAnExplicitChoiceOnlyAtTheSameDestination()
	{
		startRoutes();
		var tablet = liveOption("Varrock tablet");
		session.settle(List.of(tablet), true, 250, () -> 0);
		controller.loadMore();
		controller.onUpdate(List.of(tablet), List.of(), Map.of(), true);
		controller.select(tablet, Set.of(TARGET));
		controller.recompute();
		assertEquals(20, session.lastLimit());
		assertEquals(6, session.costMultiple());

		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET + 1));
		controller.maybeAutoCompute();
		assertEquals(10, session.lastLimit());
		assertEquals(RouteSession.DEFAULT_COST_MULTIPLE, session.costMultiple());
		assertNull(session.selected());
	}

	@Test
	public void aClickCannotSubstituteADifferentWalkOrAnUnavailablePreview()
	{
		startRoutes();
		var old = liveOption("Varrock tablet");
		var other = liveOption("Varrock tablet: GE");
		var path = List.of(new gps.pathfinder.PathStep(START + 1, false), new gps.pathfinder.PathStep(TARGET, false, 8));
		var changed = new RouteOption(path, old.getMethods(), List.of(1), List.of(4), 8, 8, true, Set.of(), List.of(0), 0);
		changed.markUsableNow();
		var preview = liveOption("Varrock tablet");
		preview.markOncePacked();
		controller.onUpdate(List.of(other, changed, preview), List.of(), Map.of(), true);
		controller.select(old, Set.of(TARGET));
		assertSame(other, session.displayed(Set.of(TARGET)));
		assertNull(session.selected());
		verify(plugin, never()).armJourney();
	}

	@Test
	public void aDelayedClickCannotCrossTargetsOrPickAnAmbiguousOrChangedTrip()
	{
		startRoutes();
		var goal = Set.of(TARGET);
		var old = liveOption("Varrock tablet");
		var fresh = liveOption("Varrock tablet");
		var other = liveOption("Varrock tablet: GE");
		controller.onUpdate(List.of(other, fresh, liveOption("Varrock tablet")), List.of(), Map.of(), true);
		controller.select(old, goal);
		assertNull(session.selected());
		fresh.setRoundTripPickups(Map.of(8007, 1));
		controller.onUpdate(List.of(other, fresh), List.of(), Map.of(), true);
		controller.select(old, goal);
		assertNull(session.selected());
		controller.recompute();
		controller.select(old, goal);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET + 1));
		controller.trigger(START, Set.of(TARGET + 1));
		controller.onUpdate(List.of(other, liveOption("Varrock tablet")), List.of(), Map.of(), true);
		controller.select(old, goal);
		assertSame(other, session.displayed(Set.of(TARGET + 1)));
		verify(plugin, never()).armJourney();
	}

	@Test
	public void choosingAPackingTipUsesItsCompleteBankJourneyOnThePage()
	{
		controller.start(service);
		var method = new TeleportMethod(gps.transport.TransportType.TELEPORTATION_ITEM, "Varrock tablet", TARGET);
		var tip = new RouteOption(List.of(new gps.pathfinder.PathStep(START, false), new gps.pathfinder.PathStep(TARGET, false)),
			List.of(method), List.of(1), List.of(4), 8, 8, true, Set.of(method), List.of(), 0);
		tip.markOncePacked();
		var trip = new RouteOption(List.of(new gps.pathfinder.PathStep(START, false), new gps.pathfinder.PathStep(START, true),
			new gps.pathfinder.PathStep(TARGET, true)), List.of(method), List.of(2), List.of(4), 23, 16, true, Set.of(method), List.of(), 0);
		trip.markUsableNow();
		session.begin(START, Set.of(TARGET), AlternativeRoutesMode.OWNED_PREPARED, WorldPointUtil.UNDEFINED);
		session.settle(List.of(trip, tip), false, 25, () -> 0);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		controller.select(tip, Set.of(TARGET));
		assertSame(trip, session.selected());
		assertEquals(16, session.displayed(Set.of(TARGET)).getRawCost());
		controller.select(tip, Set.of(TARGET));
		assertSame(trip, session.selected());
		verify(plugin, never()).bankForRoute(any());
	}

	@Test
	public void packedClickFallsBackOnlyWhileThePlayerStillWantsThatTip()
	{
		controller.start(service);
		var tip = new RouteOption(List.of(), List.of(), List.of(), List.of(), 8, 8, true, Set.of(), List.of(), 0);
		tip.markOncePacked();
		session.begin(START, Set.of(TARGET), AlternativeRoutesMode.OWNED_PREPARED, WorldPointUtil.UNDEFINED);
		session.settle(List.of(tip), false, 25, () -> 0);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		java.util.List<java.util.function.Consumer<RouteOption>> replies = new java.util.ArrayList<>();
		org.mockito.Mockito.doAnswer(i -> replies.add(i.getArgument(3))).when(service)
			.searchPackedTrip(eq(START), eq(tip), any(), any());
		controller.select(tip, Set.of(TARGET));
		controller.select(tip, Set.of(TARGET));
		replies.get(0).accept(null);
		verify(plugin, never()).bankForRoute(any());
		replies.get(1).accept(null);
		verify(plugin).bankForRoute(tip);

		controller.select(tip, Set.of(TARGET));
		controller.availabilityChanged();
		replies.get(2).accept(null);
		controller.select(tip, Set.of(TARGET));
		assertEquals("stale cards cannot start another price request", 3, replies.size());
		verify(plugin, times(1)).bankForRoute(tip);
	}

	@Test
	public void newProfilesStartWithBankAndPreviousPlanningChoicesStillOpen()
	{
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn(null, "AVAILABLE", "OWNED_WITH_BANK", "ALL_EVERYTHING", "OWNED_PREPARED");
		for (AlternativeRoutesMode expected : List.of(AlternativeRoutesMode.OWNED_PREPARED, AlternativeRoutesMode.OWNED_INVENTORY,
			AlternativeRoutesMode.OWNED_WITH_BANK, AlternativeRoutesMode.ALL_EVERYTHING, AlternativeRoutesMode.OWNED_PREPARED))
		{
			controller.start(service);
			assertEquals(expected, controller.mode());
			controller.shutdown();
		}
		verify(configManager, never()).setConfiguration(eq("gps"), eq(ChoiceStore.CONFIG_KEY_MODE), any(String.class));
	}

	@Test
	public void inventoryRemembersThePreviousPlanningChoiceForThisProfile()
	{
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("ALL_EVERYTHING", "OWNED_INVENTORY");
		controller.start(service);
		controller.setMode(AlternativeRoutesMode.OWNED_INVENTORY);
		verify(configManager).setConfiguration("gps", ChoiceStore.CONFIG_KEY_BANK_MODE, "ALL_EVERYTHING");

		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_BANK_MODE)).thenReturn("ALL_EVERYTHING");
		controller.restoreMode();
		assertEquals(AlternativeRoutesMode.ALL_EVERYTHING, controller.bankMode());
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_BANK_MODE)).thenReturn(null);
		assertEquals(AlternativeRoutesMode.OWNED_PREPARED, controller.bankMode());
	}

	@Test
	public void aLegacyEverythingProfileKeepsItsCheckboxAfterClosingAndSwitchingToInventory()
	{
		Map<String, String> settings = new java.util.HashMap<>();
		settings.put(ChoiceStore.CONFIG_KEY_MODE, "AVAILABLE");
		settings.put(ChoiceStore.CONFIG_KEY_BANK_MODE, "ALL_TELEPORTS");
		when(configManager.getConfiguration(eq("gps"), any(String.class))).thenAnswer(call -> settings.get(call.getArgument(1)));
		org.mockito.Mockito.doAnswer(call -> {
			settings.put(call.getArgument(1), call.getArgument(2));
			return null;
		}).when(configManager).setConfiguration(eq("gps"), any(String.class), any(String.class));
		controller.start(service);
		assertEquals(AlternativeRoutesMode.OWNED_INVENTORY, controller.mode());
		assertTrue(controller.isMissingGearIncluded());
		controller.setMode(controller.bankMode());
		assertTrue(controller.mode().showsPlanningRoutes());
		controller.setGearPlanningOpen(false);
		controller.setMode(AlternativeRoutesMode.OWNED_INVENTORY);
		controller.shutdown();
		controller.start(service);
		controller.setMode(controller.bankMode());
		assertFalse(controller.mode().showsPlanningRoutes());
		controller.setGearPlanningOpen(true);
		assertEquals(AlternativeRoutesMode.ALL_EVERYTHING, controller.mode());
		controller.setMissingGearIncluded(false);
		controller.shutdown();
		controller.start(service);
		assertEquals(AlternativeRoutesMode.OWNED_PREPARED, controller.mode());
		assertFalse(controller.isMissingGearIncluded());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void aModeChangeSavesAndRegeneratesOnceWithTheLastInputs()
	{
		controller.start(service);
		controller.trigger(START, Set.of(TARGET));
		controller.setMode(AlternativeRoutesMode.OWNED_INVENTORY);
		controller.setMode(AlternativeRoutesMode.OWNED_INVENTORY);
		controller.setMode(null);

		verify(configManager).setConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE, "OWNED_INVENTORY");
		ArgumentCaptor<Set<Integer>> targets = ArgumentCaptor.forClass(Set.class);
		ArgumentCaptor<AlternativeRoutesMode> modes = ArgumentCaptor.forClass(AlternativeRoutesMode.class);
		verify(service, times(2)).generate(eq(START), targets.capture(), any(), modes.capture(), anyInt(), anyInt(),
			anyInt(), anyInt(), any());
		assertEquals(List.of(AlternativeRoutesMode.OWNED_WITH_BANK, AlternativeRoutesMode.OWNED_INVENTORY), modes.getAllValues());
		assertEquals("the same destination, regenerated under the new mode", Set.of(TARGET), targets.getAllValues().get(1));
		assertEquals(AlternativeRoutesMode.OWNED_INVENTORY, controller.mode());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void gearControlsOnlyChangeSuggestionsAndKeepTheActiveRoute()
	{
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("OWNED_WITH_BANK");
		var gear = mock(AlternativeRoutesService.class);
		when(plugin.createRouteGenerator()).thenReturn(gear);
		controller.start(service);
		controller.setPanelVisible(true);
		controller.trigger(START, Set.of(TARGET));
		var active = new RouteOption(List.of(), List.of(), List.of(), List.of(), 30, 30, true, Set.of(), List.of(), 0);
		var packed = new RouteOption(List.of(), List.of(), List.of(), List.of(), 10, 10, true, Set.of(), List.of(), 0);
		packed.markOncePacked();
		session.settle(List.of(active), false, 25, () -> 0);
		session.select(active, Set.of(TARGET));
		assertFalse(controller.mode().showsPlanningRoutes());
		controller.setGearPlanningOpen(true);
		controller.setMissingGearIncluded(true);
		assertTrue(controller.isMissingGearIncluded());
		ArgumentCaptor<AlternativeRoutesService.ResultListener> listeners = ArgumentCaptor.forClass(AlternativeRoutesService.ResultListener.class);
		verify(gear, times(2)).generateGear(eq(START), eq(Set.of(TARGET)), any(), anyBoolean(), anyInt(), anyInt(), anyInt(), anyInt(), listeners.capture());
		listeners.getAllValues().get(0).onUpdate(List.of(packed), List.of(), Map.of(), true);
		assertEquals(List.of(active), controller.panelRoutes());
		listeners.getValue().onUpdate(List.of(packed), List.of(), Map.of(), true);
		assertEquals(List.of(active, packed), controller.panelRoutes());
		assertEquals(List.of(active), session.routes());
		controller.setGearPlanningOpen(false);
		listeners.getValue().onUpdate(List.of(packed), List.of(), Map.of(), true);
		assertTrue(controller.isMissingGearIncluded());
		assertEquals(List.of(active), controller.panelRoutes());
		assertSame(active, session.displayed(Set.of(TARGET)));
		assertSame(active, session.selected());
		verify(service).generate(eq(START), eq(Set.of(TARGET)), any(), eq(AlternativeRoutesMode.OWNED_WITH_BANK), anyInt(), anyInt(), anyInt(), anyInt(), any());
		verify(plugin, never()).armJourney();
		controller.setPanelVisible(false);
		controller.setGearPlanningOpen(true);
		assertFalse(controller.isGearPlanningBusy());
		verify(gear, times(2)).generateGear(anyInt(), any(), any(), anyBoolean(), anyInt(), anyInt(), anyInt(), anyInt(), any());
		controller.setPanelVisible(true);
		assertTrue(controller.isGearPlanningBusy());
		verify(gear, times(3)).generateGear(anyInt(), any(), any(), anyBoolean(), anyInt(), anyInt(), anyInt(), anyInt(), any());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void closingSuggestionsDoesNotCancelABankTripThePlayerAlreadyRequested()
	{
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("OWNED_WITH_BANK");
		var gear = mock(AlternativeRoutesService.class);
		when(plugin.createRouteGenerator()).thenReturn(gear);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		controller.start(service);
		controller.setPanelVisible(true);
		var walk = new RouteOption(List.of(), List.of(), List.of(), List.of(), 100, 100, true, Set.of(), List.of(), 0);
		session.settle(List.of(walk), false, 25, () -> 0);
		controller.setGearPlanningOpen(true);
		// The exact object tile is blocked; an adjacent endpoint is an actionable gear suggestion.
		when(plugin.routeEndpointTolerance()).thenReturn(1);
		int adjacent = WorldPointUtil.packWorldPoint(3211, 3205, 0);
		var packed = new RouteOption(List.of(new gps.pathfinder.PathStep(adjacent, false)), List.of(), List.of(),
			List.of(), 10, 10, false, Set.of(), List.of(), 0);
		packed.markOncePacked();
		ArgumentCaptor<AlternativeRoutesService.ResultListener> callback = ArgumentCaptor.forClass(AlternativeRoutesService.ResultListener.class);
		verify(gear).generateGear(eq(START), eq(Set.of(TARGET)), any(), eq(false), anyInt(), anyInt(), anyInt(), anyInt(), callback.capture());
		callback.getValue().onUpdate(List.of(packed), List.of(), Map.of(), true);
		controller.select(packed, Set.of(TARGET));
		controller.setMissingGearIncluded(true);
		controller.setGearPlanningOpen(false);
		ArgumentCaptor<java.util.function.Consumer<RouteOption>> bank = ArgumentCaptor.forClass(java.util.function.Consumer.class);
		verify(service).searchPackedTrip(eq(START), eq(packed), any(), bank.capture());
		var trip = new RouteOption(List.of(), List.of(), List.of(), List.of(), 30, 30, true, Set.of(), List.of(), 0);
		trip.markUsableNow();
		when(plugin.sortByEffectiveOrder(List.of(walk, trip))).thenReturn(List.of(trip, walk));
		bank.getValue().accept(trip);
		assertEquals(List.of(trip, walk), session.routes());
		assertSame(trip, session.selected());
		verify(plugin).armJourney();
	}

	@Test
	public void aPreviousDestinationCannotPublishAfterTheNextSearchOrShutdown()
	{
		controller.start(service);
		var pending = new java.util.ArrayDeque<Runnable>();
		org.mockito.Mockito.doAnswer(i -> pending.add(i.getArgument(0))).when(clientThread).invoke(any(Runnable.class));
		controller.trigger(START, Set.of(TARGET));
		controller.trigger(START, Set.of(START));
		ArgumentCaptor<AlternativeRoutesService.ResultListener> callbacks = ArgumentCaptor.forClass(AlternativeRoutesService.ResultListener.class);
		verify(service, times(2)).generate(eq(START), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), callbacks.capture());
		var route = new RouteOption(List.of(), List.of(), List.of(), List.of(), 8, 8, true, Set.of(), List.of(), 0);
		callbacks.getAllValues().get(0).onUpdate(List.of(route), List.of(), Map.of(), true);
		callbacks.getValue().onUpdate(List.of(route), List.of(), Map.of(), true);
		pending.remove().run();
		assertTrue(session.inFlight());
		assertTrue(session.routes().isEmpty());
		controller.shutdown();
		pending.remove().run();
		verify(plugin, never()).sortByEffectiveOrder(any());
	}

	@Test
	public void aRecomputeWithoutATargetOnlyDirtiesTheCatalog()
	{
		// Every bank close asks for a recompute; with no destination there is nothing to route, so
		// the catalog is marked for its debounced re-classification instead of a full generation.
		controller.start(service);
		when(plugin.getPathTargets()).thenReturn(Set.of());
		controller.recompute();
		verify(service, never()).generate(anyInt(), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), any());
		assertTrue(controller.isCatalogDirty());
	}

	@Test
	public void aTravelSupplyChangePreservesTheRoundTripReturnPoint()
	{
		Client client = org.mockito.Mockito.mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.roundTripReturnTile()).thenReturn(START);
		when(plugin.altStart()).thenReturn(START + 1);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		controller.start(service);
		controller.availabilityChanged();
		controller.refreshCatalogIfDue();
		assertFalse(controller.isCatalogDirty());
		verify(service).generate(eq(START + 1), eq(Set.of(TARGET)), any(), any(), anyInt(), anyInt(), eq(START), anyInt(), any());
	}

	@Test
	public void anItemChangeRefreshesTheBankRouteEvenWithTheSidebarClosed()
	{
		Client client = org.mockito.Mockito.mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("OWNED_WITH_BANK");
		controller.start(service);
		controller.itemsChanged(null, null, null);
		controller.refreshCatalogIfDue();
		controller.refreshCatalogIfDue();
		verify(service).generate(eq(START), eq(Set.of(TARGET)), any(), eq(AlternativeRoutesMode.OWNED_WITH_BANK),
			eq(10), anyInt(), eq(WorldPointUtil.UNDEFINED), anyInt(), any());
	}

	@Test
	public void losingTheLastCarriedRingRefreshesTheInventoryRouteWithTheSidebarClosed()
	{
		Client client = mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("OWNED_INVENTORY");
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		controller.start(service);

		TestPathfinderConfig planning = new TestPathfinderConfig(client, config);
		ItemContainer inventory = mock(ItemContainer.class);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.RING_OF_DUELING_1, 1)}, new Item[0]);
		assertTrue(controller.itemsChanged(planning, inventory, null));
		assertTrue("the last ring disappeared", controller.itemsChanged(planning, inventory, null));
		assertFalse("an unchanged empty inventory can be ignored", controller.itemsChanged(planning, inventory, null));
		controller.refreshCatalogIfDue();
		controller.refreshCatalogIfDue();

		verify(service).generate(eq(START), eq(Set.of(TARGET)), any(), eq(AlternativeRoutesMode.OWNED_INVENTORY),
			eq(10), anyInt(), eq(WorldPointUtil.UNDEFINED), anyInt(), any());
	}

	@Test
	public void anInventoryChangeRechecksAManualPickWithoutDroppingItDuringTheSearch()
	{
		Client client = mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn("OWNED_INVENTORY");
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		controller.start(service);
		session.begin(START, Set.of(TARGET), AlternativeRoutesMode.OWNED_INVENTORY, WorldPointUtil.UNDEFINED);
		RouteOption chosen = new RouteOption(List.of(), List.of(), List.of(), List.of(), 10, 10, true, Set.of(), List.of(), 0);
		session.settle(List.of(chosen), false, 25, () -> 0);
		assertTrue(session.select(chosen, Set.of(TARGET)));

		controller.itemsChanged(null, null, null);
		controller.refreshCatalogIfDue();
		assertSame(chosen, session.selected());
		verify(service).generate(eq(START), eq(Set.of(TARGET)), any(), eq(AlternativeRoutesMode.OWNED_INVENTORY),
			eq(10), anyInt(), eq(WorldPointUtil.UNDEFINED), anyInt(), any());
	}

	@Test
	public void anOutboundItemChangeKeepsTheOriginalReturnTile()
	{
		Client client = org.mockito.Mockito.mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.roundTripReturnTile()).thenReturn(START);
		when(plugin.altStart()).thenReturn(START + 1);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		controller.start(service);
		controller.itemsChanged(null, null, null);
		controller.refreshCatalogIfDue();
		verify(service).generate(eq(START + 1), eq(Set.of(TARGET)), any(), any(), anyInt(), anyInt(), eq(START), anyInt(), any());
	}

	@Test
	public void openingThePanelRechecksTheAutoComputeDecisionOncePerTargetSet()
	{
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		controller.maybeAutoCompute();
		verify(service, never()).generate(anyInt(), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), any());

		when(plugin.altStart()).thenReturn(START);
		controller.start(service);
		controller.setPanelVisible(true);
		controller.setPanelVisible(true);
		controller.maybeAutoCompute();
		verify(service, times(1)).generate(eq(START), eq(Set.of(TARGET)), any(), any(), eq(10), anyInt(),
			anyInt(), anyInt(), any());
	}

	@Test
	public void showMoreWidensTheBudgetAndTheBandThenRegenerates()
	{
		controller.start(service);
		controller.trigger(START, Set.of(TARGET));
		// More routes are likely only once a non-empty page settled under a budget below the cap.
		when(service.wasMoreLikely()).thenReturn(true);
		when(plugin.sortByEffectiveOrder(any())).thenAnswer(i -> i.getArgument(0));
		RouteOption route = new RouteOption(List.of(), List.of(), List.of(), List.of(), 10, 10, true, Set.of(), List.of(), 0);
		controller.onUpdate(List.of(route), List.of(), Map.of(), true);
		assertTrue(controller.canLoadMore());
		controller.loadMore();

		ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
		ArgumentCaptor<Integer> multiples = ArgumentCaptor.forClass(Integer.class);
		verify(service, times(2)).generate(eq(START), eq(Set.of(TARGET)), any(), any(), limits.capture(),
			multiples.capture(), anyInt(), anyInt(), any());
		assertTrue("the route budget grew", limits.getAllValues().get(1) > limits.getAllValues().get(0));
		assertTrue("the cost band grew", multiples.getAllValues().get(1) > multiples.getAllValues().get(0));
	}

	/** A no-op callback (checkstyle wants a block's braces on their own lines, so no inline lambda). */
	private static void noop()
	{
	}

	@Test
	public void anItemChangeRejectsLateSearchResultsAndAllowsOneReplacement()
	{
		Client client = mock(Client.class);
		when(plugin.getClient()).thenReturn(client);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(plugin.hasPathTargets()).thenReturn(true);
		when(plugin.getPathTargets()).thenReturn(Set.of(TARGET));
		when(plugin.altStart()).thenReturn(START);
		controller.start(service);
		controller.trigger(START, Set.of(TARGET));
		var result = ArgumentCaptor.forClass(AlternativeRoutesService.ResultListener.class);
		verify(service).generate(anyInt(), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), result.capture());
		controller.itemsChanged(null, null, null);
		result.getValue().onUpdate(List.of(), List.of(), Map.of(), true);
		verify(plugin, never()).sortByEffectiveOrder(any());
		controller.refreshCatalogIfDue();
		controller.refreshCatalogIfDue();
		verify(service, times(2)).generate(anyInt(), any(), any(), any(), anyInt(), anyInt(), anyInt(), anyInt(), any());
	}
}
