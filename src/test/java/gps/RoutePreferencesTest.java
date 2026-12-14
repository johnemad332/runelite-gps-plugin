package gps;

import com.google.gson.Gson;
import gps.transport.TransportType;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.events.ProfileChanged;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Plan step L14: the ranking preferences, out of the plugin class. Tiers shift a route's
 * EFFECTIVE rank (cost plus seconds-based adjustments) without touching the search; the walk
 * preference gives the plain walking route slack; the bank bias shifts via-bank routes; reached
 * routes always outrank unreached ones; at the helm pure-sail routes lead; excluded methods read
 * back as the EXCLUDED tier, a mask over the stored tier; tiers and biases persist and reload.
 */
@RunWith(MockitoJUnitRunner.class)
public class RoutePreferencesTest
{
	private static final String GROUP = "gps";

	@Mock
	ConfigManager configManager;
	@Mock
	ShortestPathConfig config;
	@Mock
	ClientThread clientThread;
	@InjectMocks
	ShortestPathPlugin plugin;

	private final Set<TeleportMethod> exclusions = new HashSet<>();
	private boolean keepSailing;

	private static RouteOption route(int cost, TeleportMethod... methods)
	{
		return new RouteOption(List.of(), List.of(methods), List.of(), List.of(),
			cost, cost, true, Set.of(), List.of(), 0);
	}

	private RoutePreferences preferences(Map<TeleportMethod, MethodPriority> priorities, int walkPreferenceSeconds)
	{
		RoutePreferences preferences = new RoutePreferences(exclusions, () -> keepSailing,
			new ChoiceStore(() -> configManager, Gson::new, GROUP));
		priorities.forEach(preferences::setTier);
		preferences.setWalkPreferenceSeconds(walkPreferenceSeconds);
		return preferences;
	}

	@Test
	public void equalTripsPreferSavingSuppliesAfterBankStopsAndMethodCount()
	{
		var box = new TeleportMethod(TransportType.TELEPORTATION_BOX, "Grand Exchange", 1);
		var tablet = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Varrock tablet", 1, true);
		var reusable = route(10, box);
		var paid = route(10, tablet);
		var twoStops = route(10, box, box);
		var ferry = new gps.transport.Transport.TransportBuilder().type(TransportType.SHIP)
			.destination(2).displayInfo("Paid crossing").itemRequirements("COINS=30").build();
		var viaFerry = new RouteOption(List.of(new gps.pathfinder.PathStep(2, false, 10, false, ferry)),
			List.of(ferry.method()), List.of(), List.of(), 10, 10, true, Set.of(), List.of(), 0);
		var options = List.of(paid, viaFerry, twoStops, reusable);
		var neutral = preferences(Map.of(), 0);
		assertSame(reusable, TestRoutePages.fastestUsable(options, r -> true));
		assertEquals(List.of(reusable, paid, viaFerry, twoStops), neutral.sorted(options));
		assertSame(paid, preferences(Map.of(tablet, MethodPriority.PREFER_2), 0).sorted(options).get(0));
		assertSame(paid, TestRoutePages.fastestUsable(List.of(twoStops, paid), r -> true));
		assertSame(paid, neutral.sorted(List.of(route(12, box), paid)).get(0));
	}

	@Test
	public void preferredMethodOutranksARawFasterRoute()
	{
		TeleportMethod cloak = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Ardougne cloak", 1);
		TeleportMethod minigame = new TeleportMethod(TransportType.TELEPORTATION_MINIGAME, "Rat Pits", 2);
		RoutePreferences preferences = preferences(Map.of(cloak, MethodPriority.PREFER_2), 0);

		RouteOption cloakRoute = route(300, cloak);      // effective 300 - 33 = 267
		RouteOption minigameRoute = route(280, minigame); // effective 280
		List<RouteOption> sorted = preferences.sorted(List.of(minigameRoute, cloakRoute));

		assertEquals(cloakRoute, sorted.get(0));
		assertEquals(-10, preferences.adjustmentSeconds(cloakRoute));
		assertEquals(0, preferences.adjustmentSeconds(minigameRoute));
	}

	@Test
	public void avoidedMethodSinksBelowASlowerRoute()
	{
		TeleportMethod fairy = new TeleportMethod(TransportType.FAIRY_RING, "C L S", 3);
		TeleportMethod tree = new TeleportMethod(TransportType.SPIRIT_TREE, "Tree", 4);
		RoutePreferences preferences = preferences(Map.of(fairy, MethodPriority.AVOID_3), 0);

		RouteOption fairyRoute = route(250, fairy); // effective 250 + 67 = 317
		RouteOption treeRoute = route(300, tree);   // effective 300
		List<RouteOption> sorted = preferences.sorted(List.of(fairyRoute, treeRoute));

		assertEquals(treeRoute, sorted.get(0));
		assertEquals(20, preferences.adjustmentSeconds(fairyRoute));
	}

	@Test
	public void walkPreferenceGivesThePureWalkRouteSlack()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 5);
		RoutePreferences preferences = preferences(Map.of(), 15);

		RouteOption walk = route(320);          // effective 320 - 50 = 270
		RouteOption teleport = route(280, tab); // effective 280
		List<RouteOption> sorted = preferences.sorted(List.of(teleport, walk));

		assertEquals("walking wins: the method is not 15s better", walk, sorted.get(0));
		assertEquals(-15, preferences.adjustmentSeconds(walk));

		RouteOption fastTeleport = route(240, tab); // effective 240 beats 270
		assertEquals(fastTeleport, preferences.sorted(List.of(walk, fastTeleport)).get(0));
	}

	@Test
	public void bankBiasShiftsViaBankRoutes()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 10);
		RoutePreferences preferences = preferences(Map.of(), 0);
		preferences.setBankPreferenceSeconds(10); // prefer bank routes by 10s

		RouteOption viaBank = new RouteOption(List.of(), List.of(tab), List.of(), List.of(),
			300, 300, true, Set.of(tab), List.of(), 0);
		RouteOption direct = route(280, tab);
		assertEquals(-10, preferences.adjustmentSeconds(viaBank));
		assertEquals("bank route effective 267 beats direct 280",
			viaBank, preferences.sorted(List.of(direct, viaBank)).get(0));

		preferences.setBankPreferenceSeconds(-10); // avoid bank routes
		assertEquals(10, preferences.adjustmentSeconds(viaBank));
		assertEquals(direct, preferences.sorted(List.of(viaBank, direct)).get(0));
	}

	private void runClientThreadCallsInline()
	{
		doAnswer(call -> {
			((Runnable) call.getArgument(0)).run();
			return null;
		}).when(clientThread).invoke(any(Runnable.class));
	}

	@Test
	public void switchingRuneLiteProfilesRestoresEachChoiceWithoutSavingOverIt()
	{
		runClientThreadCallsInline();
		when(configManager.getConfiguration(GROUP, ChoiceStore.CONFIG_KEY_MODE))
			.thenReturn(null, "OWNED_WITH_BANK", "OWNED_INVENTORY");
		when(configManager.getConfiguration(GROUP, ChoiceStore.CONFIG_KEY_FAVORITES))
			.thenReturn("favorite\tMy tree\t123", null, null);
		when(configManager.getConfiguration(GROUP, RoutePreferences.CONFIG_KEY_BANK_PREFERENCE, Integer.class))
			.thenReturn(15, null, null);
		EventBus events = new EventBus();
		events.register(plugin);
		plugin.setRoutesMode(AlternativeRoutesMode.OWNED_WITH_BANK);
		int profile = 0;
		for (AlternativeRoutesMode expected : List.of(AlternativeRoutesMode.OWNED_PREPARED,
			AlternativeRoutesMode.OWNED_WITH_BANK, AlternativeRoutesMode.OWNED_INVENTORY))
		{
			events.post(new ProfileChanged());
			assertEquals(expected, plugin.getRoutesMode());
			boolean firstProfile = profile++ == 0;
			assertEquals(firstProfile ? 1 : 0, plugin.getFavoriteDestinations().size());
			assertEquals(firstProfile ? 15 : 0, plugin.getBankPreferenceSeconds());
		}
		verify(configManager).setConfiguration(GROUP, ChoiceStore.CONFIG_KEY_MODE, "OWNED_WITH_BANK");
		verify(configManager).setConfiguration(eq(GROUP), eq(ChoiceStore.CONFIG_KEY_MODE), any(String.class));
	}

	@Test
	public void changingBankPreferenceKeepsTheFastestRecommendationAndManualPick()
	{
		runClientThreadCallsInline();
		plugin.setRoutesMode(AlternativeRoutesMode.OWNED_WITH_BANK);
		plugin.clearConfigOverrides();
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Varrock tablet", 10);
		RouteOption walk = route(100);
		RouteOption viaBank = new RouteOption(List.of(), List.of(tab), List.of(), List.of(),
			120, 120, true, Set.of(tab), List.of(), 0);
		Set<Integer> targets = Set.of(10);
		RouteSession session = plugin.session();
		session.begin(1, targets);
		session.settle(List.of(walk, viaBank), false, 10, () -> 0);
		session.select(viaBank, targets);

		plugin.setBankPreferenceSeconds(30);
		assertEquals(List.of(viaBank, walk), session.routes());
		assertSame(viaBank, session.displayed(targets));
		session.select(walk, targets);
		assertSame(walk, session.displayed(targets));
	}

	@Test
	public void adjustmentsNeverPromoteAnUnreachedRoute()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 6);
		RoutePreferences preferences = preferences(Map.of(tab, MethodPriority.PREFER_3), 0);

		RouteOption unreachedPreferred = new RouteOption(List.of(), List.of(tab), List.of(),
			List.of(), 100, 100, false, Set.of(), List.of(), 0);
		RouteOption reachedPlain = route(500);
		assertEquals(reachedPlain, preferences.sorted(List.of(unreachedPreferred, reachedPlain)).get(0));
	}

	@Test
	public void aConfirmedAlternativeCanWinWhenThePlayerPrefersItsMethod()
	{
		TeleportMethod cape = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Cape", 6);
		RouteOption baseline = route(100);
		baseline.markUsableNow();
		RouteOption preferred = route(110, cape);
		preferred.markUsableNow();
		assertEquals(preferred, preferences(Map.of(cape, MethodPriority.PREFER_3), 0)
			.sorted(List.of(baseline, preferred)).get(0));
	}

	@Test
	public void anAvailableRecommendationStaysFirstAfterSidebarPriorities()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 6);
		RoutePreferences preferences = preferences(Map.of(tab, MethodPriority.PREFER_3), 0);
		RouteOption planned = route(4, tab);
		RouteOption usable = route(100);
		usable.markUsableNow();
		assertEquals(List.of(usable, planned), preferences.sorted(List.of(planned, usable)));
	}

	@Test
	public void atTheHelmPureSailRanksFirstDespiteCost()
	{
		TeleportMethod sail = new TeleportMethod(TransportType.SAILING,
			"Disembark at Corsair Cove", WorldPointUtil.packWorldPoint(2589, 2851, 0));
		TeleportMethod glory = new TeleportMethod(TransportType.TELEPORTATION_ITEM,
			"Amulet of glory: Al Kharid", WorldPointUtil.packWorldPoint(3087, 3496, 0));
		RouteOption sailRoute = sailingRoute(666, sail);
		RouteOption chain = sailingRoute(182, sail, glory);
		RoutePreferences preferences = preferences(Map.of(), 0);

		keepSailing = true;
		assertSame("at the helm the pure-sail route leads even at 3x the cost",
			sailRoute, preferences.sorted(List.of(chain, sailRoute)).get(0));
		keepSailing = false;
		assertSame("ashore the cheaper chain leads", chain, preferences.sorted(List.of(sailRoute, chain)).get(0));
	}

	private static RouteOption sailingRoute(int cost, TeleportMethod... methods)
	{
		List<TeleportMethod> list = List.of(methods);
		List<Integer> edges = new java.util.ArrayList<>();
		List<Integer> durations = new java.util.ArrayList<>();
		for (int i = 0; i < list.size(); i++)
		{
			edges.add(i + 1);
			durations.add(1);
		}
		List<gps.pathfinder.PathStep> path = List.of(
			new gps.pathfinder.PathStep(WorldPointUtil.packWorldPoint(2746, 3216, 0), false),
			new gps.pathfinder.PathStep(WorldPointUtil.packWorldPoint(2638, 3009, 0), false));
		return new RouteOption(path, list, edges, durations, cost, cost, true, Set.of(), List.of(0), 0);
	}

	@Test
	public void excludedMethodsReadBackAsTheExcludedTier()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 7);
		exclusions.add(tab);
		RoutePreferences preferences = preferences(Map.of(), 0);
		assertEquals(MethodPriority.EXCLUDED, preferences.priorityOf(tab));
		assertEquals(MethodPriority.NORMAL, preferences.priorityOf(
			new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Other", 8)));
	}

	@Test
	public void exclusionMasksButDoesNotEraseTheTier()
	{
		// Set a tier, then exclude (as the category toggle or the menu would): the tier is
		// shadowed while excluded and restored the moment the exclusion lifts.
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 9);
		RoutePreferences preferences = preferences(Map.of(tab, MethodPriority.PREFER_2), 0);
		assertEquals(MethodPriority.PREFER_2, preferences.priorityOf(tab));

		exclusions.add(tab);
		assertEquals(MethodPriority.EXCLUDED, preferences.priorityOf(tab));

		exclusions.remove(tab);
		assertEquals("re-inclusion must restore the stored tier", MethodPriority.PREFER_2, preferences.priorityOf(tab));
	}

	@Test
	public void tiersAndBiasesPersistAndReload()
	{
		TeleportMethod tab = new TeleportMethod(TransportType.TELEPORTATION_ITEM, "Tablet", 11);
		TeleportMethod fairy = new TeleportMethod(TransportType.FAIRY_RING, "C L S", 12);
		RoutePreferences saved = preferences(Map.of(tab, MethodPriority.PREFER_1, fairy, MethodPriority.AVOID_2), 15);
		saved.setBankPreferenceSeconds(-5);
		// NORMAL is the absence of a tier: setting it removes the entry.
		saved.setTier(fairy, MethodPriority.NORMAL);

		ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
		verify(configManager, atLeastOnce()).setConfiguration(eq(GROUP), eq(RoutePreferences.CONFIG_KEY_PRIORITIES), json.capture());
		verify(configManager).setConfiguration(GROUP, RoutePreferences.CONFIG_KEY_WALK_PREFERENCE, 15);
		verify(configManager).setConfiguration(GROUP, RoutePreferences.CONFIG_KEY_BANK_PREFERENCE, -5);

		when(configManager.getConfiguration(GROUP, RoutePreferences.CONFIG_KEY_PRIORITIES)).thenReturn(json.getValue());
		when(configManager.getConfiguration(GROUP, RoutePreferences.CONFIG_KEY_WALK_PREFERENCE, Integer.class)).thenReturn(15);
		when(configManager.getConfiguration(GROUP, RoutePreferences.CONFIG_KEY_BANK_PREFERENCE, Integer.class)).thenReturn(-5);
		RoutePreferences loaded = new RoutePreferences(exclusions, () -> keepSailing, new ChoiceStore(() -> configManager, Gson::new, GROUP));
		loaded.load();
		assertEquals(MethodPriority.PREFER_1, loaded.priorityOf(tab));
		assertEquals("the removed tier did not persist", MethodPriority.NORMAL, loaded.priorityOf(fairy));
		assertEquals(15, loaded.walkPreferenceSeconds());
		assertEquals(-5, loaded.bankPreferenceSeconds());
		when(configManager.getConfiguration(GROUP, RoutePreferences.CONFIG_KEY_PRIORITIES)).thenReturn(null);
		loaded.load();
		assertEquals(MethodPriority.NORMAL, loaded.priorityOf(tab));
	}
}
