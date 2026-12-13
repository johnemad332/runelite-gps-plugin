package gps;

import gps.pathfinder.PathfinderConfig;
import gps.pathfinder.TestPathfinderConfig;
import java.lang.reflect.Proxy;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import org.mockito.Mockito;

/** Shared reachability model for destination imports and map probes, independent of the player's profile. */
final class RegularWorld
{
	private RegularWorld() { }

	static ShortestPathConfig config()
	{
		// Everything on: booleans true (minus the restricting toggles), items ALL, best jewellery box.
		var config = Mockito.mock(ShortestPathConfig.class, invocation ->
		{
			String name = invocation.getMethod().getName();
			Class<?> type = invocation.getMethod().getReturnType();
			if (type == boolean.class)
			{
				return true;
			}
			if (type == int.class)
			{
				return "calculationCutoff".equals(name) ? 120 : 0;
			}
			if (type == TeleportationItem.class)
			{
				return TeleportationItem.ALL;
			}
			if (type == JewelleryBoxTier.class)
			{
				return JewelleryBoxTier.ORNATE;
			}
			return HybridPageFillTest.defaultValue(type);
		});
		Mockito.doReturn(false).when(config).avoidWilderness();
		Mockito.doReturn(false).when(config).useSeasonalTransports();
		return config;
	}

	static PathfinderConfig planner()
	{
		final Thread clientThread = Thread.currentThread();
		Client client = (Client) Proxy.newProxyInstance(Client.class.getClassLoader(), new Class<?>[]{Client.class},
			(proxy, method, args) ->
			{
				switch (method.getName())
				{
					case "getGameState":
						return GameState.LOGGED_IN;
					case "getClientThread":
						return clientThread;
					case "getBoostedSkillLevel":
						return 99;
					default:
						return HybridPageFillTest.defaultValue(method.getReturnType());
				}
			});
		var planning = new TestPathfinderConfig(client, config()).copyForPlanning();
		planning.refresh();
		return planning;
	}
}
