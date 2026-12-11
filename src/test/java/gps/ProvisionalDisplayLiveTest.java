package gps;

import com.google.gson.Gson;
import gps.pathfinder.PathfinderConfig;
import gps.pathfinder.TestPathfinderConfig;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import org.junit.Test;
import org.mockito.Mockito;

import static org.junit.Assert.*;

/**
 * Inspect the HUD after each real client-thread callback. Streaming results must stay hidden until
 * generation settles. Both destinations use carried tablets so the fixture has usable routes.
 */
public class ProvisionalDisplayLiveTest
{
	private static final int LUMBRIDGE = WorldPointUtil.packWorldPoint(3221, 3219, 0);
	private static final int GRAND_EXCHANGE = WorldPointUtil.packWorldPoint(3164, 3487, 0);
	private static final int CIVITAS = WorldPointUtil.packWorldPoint(1687, 3141, 0);

	private static Client client()
	{
		final Thread ct = Thread.currentThread();
		ItemContainer inventory = Mockito.mock(ItemContainer.class);
		Mockito.when(inventory.getItems()).thenReturn(new Item[]{
			new Item(ItemID.POH_TABLET_VARROCKTELEPORT, 1), new Item(ItemID.POH_TABLET_FORTISTELEPORT, 1)});
		return (Client) Proxy.newProxyInstance(Client.class.getClassLoader(),
			new Class<?>[]{Client.class}, (proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getGameState": return GameState.LOGGED_IN;
					case "getClientThread": return ct;
					case "getBoostedSkillLevel": return 99;
					case "getItemContainer": return args[0].equals(InventoryID.INV) ? inventory : null;
					case "getVarbitValue": return args[0].equals(VarbitID.VARROCK_MEDIUM_REWARD) ? 1 : 0;
					default: return HybridPageFillTest.defaultValue(method.getReturnType());
				}
			});
	}

	private static void assertSettledDisplay(int start, int target, AlternativeRoutesMode mode) throws Exception
	{
		ShortestPathConfig cfg = Mockito.mock(ShortestPathConfig.class, Mockito.withSettings().stubOnly());
		Mockito.when(cfg.calculationCutoff()).thenReturn(new ShortestPathConfig() { }.calculationCutoff());
		Mockito.when(cfg.currencyThreshold()).thenReturn(10000000);
		Mockito.when(cfg.useTeleportationItems()).thenReturn(TeleportationItem.INVENTORY);
		Mockito.when(cfg.useSpiritTrees()).thenReturn(true);
		Mockito.when(cfg.useHotAirBalloons()).thenReturn(true);
		Mockito.when(cfg.useSailing()).thenReturn(true);
		Mockito.when(cfg.defaultRouteCount()).thenReturn(10);
		PathfinderConfig planning = new TestPathfinderConfig(client(), cfg).copyForPlanning();
		// RuneLite runs both refreshes and result delivery on its client thread. Pump that queue
		// on the test thread, which is also the thread identified by Client.getClientThread().
		BlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
		ClientThread ct = Mockito.mock(ClientThread.class, Mockito.withSettings().stubOnly());
		Mockito.doAnswer(i -> callbacks.add(i.getArgument(0))).when(ct).invokeLater(Mockito.any(Runnable.class));
		Mockito.doAnswer(i -> callbacks.add(i.getArgument(0))).when(ct).invoke(Mockito.any(Runnable.class));
		AlternativeRoutesService service = new AlternativeRoutesService(ct, planning);

		// The controller over a mocked plugin: the config, the destination and the identity order;
		// the saved mode comes through the choice store as at startup.
		Set<Integer> targets = Set.of(target);
		ShortestPathPlugin plugin = Mockito.mock(ShortestPathPlugin.class);
		Mockito.when(plugin.getGpsConfig()).thenReturn(cfg);
		Mockito.when(plugin.roundTripReturnTile()).thenReturn(WorldPointUtil.UNDEFINED);
		Mockito.when(plugin.getClientThread()).thenReturn(ct);
		Mockito.when(plugin.getPathTargets()).thenReturn(targets);
		Mockito.when(plugin.sortByEffectiveOrder(Mockito.any())).thenAnswer(i -> i.getArgument(0));
		ConfigManager configManager = Mockito.mock(ConfigManager.class);
		Mockito.when(configManager.getConfiguration("gps", ChoiceStore.CONFIG_KEY_MODE)).thenReturn(mode.name());
		ChoiceStore choices = new ChoiceStore(() -> configManager, Gson::new, "gps");
		RouteSession session = new RouteSession();
		RouteController routes = new RouteController(plugin, session, new MethodExclusions(choices, ProvisionalDisplayLiveTest::noop), choices,
			new PluginMessageBridge(plugin, () -> null));
		routes.start(service);

		try
		{
			routes.trigger(start, targets);
			assertTrue(session.isFinding(targets));
			long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
			boolean sawPartialRoutes = false;
			while (session.inFlight())
			{
				assertNull("A provisional route reached the overlay", session.displayed(targets));
				Runnable callback = callbacks.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
				assertNotNull("Route generation timed out waiting for the next client-thread callback", callback);
				callback.run();
				sawPartialRoutes |= session.inFlight() && !session.routes().isEmpty();
			}
			assertTrue("Expected a streamed route before settlement", sawPartialRoutes);
			assertFalse(session.isFinding(targets));
			assertNotNull("Expected a usable route on the overlay", session.displayed(targets));
			assertTrue(session.displayed(targets).isReached());
		}
		finally
		{
			routes.shutdown();
		}
	}

	@Test
	public void lumbridgeToGrandExchange() throws Exception
	{
		assertSettledDisplay(LUMBRIDGE, GRAND_EXCHANGE, AlternativeRoutesMode.OWNED_INVENTORY);
	}

	@Test
	public void lumbridgeToCivitasEverything() throws Exception
	{
		assertSettledDisplay(LUMBRIDGE, CIVITAS, AlternativeRoutesMode.ALL_EVERYTHING);
	}

	/** A no-op callback (checkstyle wants a block's braces on their own lines, so no inline lambda). */
	private static void noop()
	{
	}
}
