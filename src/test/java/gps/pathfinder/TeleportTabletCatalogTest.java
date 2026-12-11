package gps.pathfinder;

import gps.MethodAvailability;
import gps.ShortestPathConfig;
import gps.TeleportMethod;
import gps.transport.TransportType;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.QuestState;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

public class TeleportTabletCatalogTest
{
	@Test
	public void paddewwaUsesTheTabletLandingInEdgevilleDungeon()
	{
		var routes = new TestPathfinderConfig(mock(Client.class), new ShortestPathConfig() { });
		var tablet = java.util.Arrays.stream(routes.getAllTransports())
			.filter(row -> "Paddewwa tablet".equals(row.getDisplayInfo())).findFirst().orElseThrow();
		assertEquals(gps.WorldPointUtil.packWorldPoint(3100, 9883, 0), tablet.getDestination());
	}

	@Test
	public void tabletsCheckUnlocksWhenBrokenEvenAtLevelOneOnAnotherSpellbook()
	{
		Client client = mock(Client.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getBoostedSkillLevel(any())).thenReturn(1);
		when(client.getVarbitValue(VarbitID.SPELLBOOK)).thenReturn(2);
		ItemContainer inventory = mock(ItemContainer.class);
		when(inventory.getItems()).thenReturn(IntStream.of(8010, 28790, 30149, 24951, 19619, 19621, 19629)
			.mapToObj(id -> new Item(id, 1)).toArray(Item[]::new));
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		ShortestPathConfig config = new ShortestPathConfig() { };
		PathfinderConfig routes = new TestPathfinderConfig(client, config, QuestState.FINISHED, false, false).copyForPlanning();
		for (boolean unlocked : new boolean[]{false, true})
		{
			int flag = unlocked ? 1 : 0;
			when(client.getVarbitValue(VarbitID.RC_ZMI_LUNAR_SPELL)).thenReturn(flag);
			when(client.getVarbitValue(VarbitID.KANDARIN_HARD_REWARD)).thenReturn(flag);
			when(client.getVarbitValue(VarbitID.VARLAMORE_VISITED)).thenReturn(flag);
			when(client.getVarpValue(VarPlayerID.PRIESTPERIL)).thenReturn(unlocked ? 61 : 60);
			routes.refresh();
			var catalog = routes.getMethodAvailability();
			assertEquals(MethodAvailability.AVAILABLE, status(catalog, "Kourend Castle tablet"));
			assertEquals(MethodAvailability.AVAILABLE, status(catalog, "Camelot tablet"));
			for (String name : List.of("Aldarin", "Ourania", "Salve Graveyard", "Fenkenstrain's Castle", "Barrows"))
				assertEquals(name, unlocked ? MethodAvailability.AVAILABLE : MethodAvailability.LOCKED, status(catalog, name + " tablet"));
			assertEquals(unlocked ? MethodAvailability.AVAILABLE : MethodAvailability.LOCKED, status(catalog, "Camelot tablet: Seers'"));
		}
	}

	private static MethodAvailability status(Map<TeleportMethod, MethodAvailability> catalog, String name)
	{
		return catalog.entrySet().stream().filter(entry -> entry.getKey().getType() == TransportType.TELEPORTATION_ITEM
			&& name.equals(entry.getKey().getDisplayInfo())).map(Map.Entry::getValue).findFirst()
			.orElseThrow(() -> new AssertionError("Missing tablet in catalog: " + name));
	}
}
