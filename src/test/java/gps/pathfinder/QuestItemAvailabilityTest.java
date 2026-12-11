package gps.pathfinder;

import gps.MethodAvailability;
import gps.RoundTripItems;
import gps.ShortestPathConfig;
import gps.transport.Transport;
import java.util.Arrays;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.QuestState;
import net.runelite.api.gameval.InventoryID;
import static net.runelite.api.gameval.ItemID.*;
import static net.runelite.api.gameval.VarbitID.*;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class QuestItemAvailabilityTest
{
	private final Client client = mock(Client.class);
	private final ItemContainer bag = mock(ItemContainer.class);
	private final ItemContainer worn = mock(ItemContainer.class);
	private PathfinderConfig routes;

	@Before
	public void setUp()
	{
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
		when(client.getItemContainer(InventoryID.INV)).thenReturn(bag);
		when(client.getItemContainer(InventoryID.WORN)).thenReturn(worn);
		when(worn.getItems()).thenReturn(new Item[0]);
		routes = new TestPathfinderConfig(client, new ShortestPathConfig() { }, QuestState.FINISHED, false, false).copyForPlanning();
		routes.setPlanningMode(false);
		routes.setBypassItemPossession(false);
	}

	private void carry(int... ids)
	{
		when(bag.getItems()).thenReturn(Arrays.stream(ids).mapToObj(id -> new Item(id, 1)).toArray(Item[]::new));
		routes.refresh();
	}

	private Transport row(String name)
	{
		return Arrays.stream(routes.getAllTransports()).filter(t -> name.equals(t.getDisplayInfo())).findFirst().orElseThrow();
	}

	private void expect(String name, MethodAvailability expected)
	{
		Transport method = row(name);
		assertEquals(name, expected, routes.getMethodAvailability().get(method.method()));
		assertEquals(name, expected == MethodAvailability.AVAILABLE, Arrays.asList(routes.getUsableTeleports(false)).contains(method));
	}

	@Test
	public void anEmptyEctophialCannotTeleport()
	{
		carry(ECTOPHIAL_EMPTY);
		expect("Ectophial", MethodAvailability.MISSING_ITEM);
		carry(ECTOPHIAL);
		expect("Ectophial", MethodAvailability.AVAILABLE);
	}

	@Test
	public void eachBossTabletAndMedallionUnlockWorksIndependently()
	{
		var unlocks = Map.of("Ring of shadows: Ghorrock Dungeon", DT2_GHORROCK_TELEPORT,
			"Ring of shadows: The Scar", DT2_SCAR_TELEPORT, "Ring of shadows: Lassar Undercity", DT2_LASSAR_TELEPORT,
			"Ring of shadows: The Stranglewood", DT2_STRANGLEWOOD_TELEPORT, "Drakan's medallion: Slepe", SLEPE_TELEPORT_UNLOCKED,
			"Drakan's medallion: Castle Drakan", CASTLE_DRAKAN_TELEPORT);
		for (int flag : unlocks.values())
		{
			when(client.getVarbitValue(flag)).thenReturn(1);
			carry(RING_OF_SHADOWS, DRAKANS_MEDALLION);
			expect("Ring of shadows: Ancient Vault", MethodAvailability.AVAILABLE);
			expect("Drakan's medallion: Ver Sinhaza", MethodAvailability.AVAILABLE);
			unlocks.forEach((name, gate) -> expect(name, gate == flag ? MethodAvailability.AVAILABLE : MethodAvailability.LOCKED));
			when(client.getVarbitValue(flag)).thenReturn(0);
		}
		when(client.getVarbitValue(DT2_SCAR_TELEPORT)).thenReturn(1);
		carry(RING_OF_SHADOWS_UNCHARGED);
		expect("Ring of shadows: The Scar", MethodAvailability.MISSING_ITEM);
	}

	@Test
	public void wornRingNeedsSpaceToUnequipForLassar()
	{
		when(client.getVarbitValue(DT2_LASSAR_TELEPORT)).thenReturn(1);
		when(worn.contains(RING_OF_SHADOWS)).thenReturn(true);
		when(worn.getItems()).thenReturn(new Item[]{new Item(RING_OF_SHADOWS, 1)});
		when(bag.count()).thenReturn(28);
		carry();
		expect("Ring of shadows: Lassar Undercity", MethodAvailability.LOCKED);
		expect("Ring of shadows: Ancient Vault", MethodAvailability.AVAILABLE);
		when(bag.count()).thenReturn(27);
		routes.refresh();
		expect("Ring of shadows: Lassar Undercity", MethodAvailability.AVAILABLE);
		when(worn.getItems()).thenReturn(new Item[0]);
		when(worn.contains(RING_OF_SHADOWS)).thenReturn(false);
		when(bag.count()).thenReturn(28);
		carry(RING_OF_SHADOWS);
		expect("Ring of shadows: Lassar Undercity", MethodAvailability.AVAILABLE);
	}

	@Test
	public void desertMediumAndHardShareOneDailyTeleportAcrossCopies()
	{
		when(client.getVarbitValue(DESERT_DIARY_MEDIUM_COMPLETE)).thenReturn(1);
		carry(DESERT_AMULET_MEDIUM);
		String nardah = "Desert amulet: Nardah";
		expect(nardah, MethodAvailability.AVAILABLE);
		Transport amulet = row(nardah);
		var budget = new RoundTripItems(Map.of(DESERT_AMULET_MEDIUM, 2), new Item[]{new Item(DESERT_AMULET_HARD, 1)}, id -> 0);
		assertTrue(budget.debit(amulet, false));
		assertFalse(budget.available(amulet, true));
		assertFalse(budget.debit(amulet, true));
		when(client.getVarbitValue(DESERT_NARDAH_TELEPORT)).thenReturn(1);
		carry(DESERT_AMULET_HARD);
		expect(nardah, MethodAvailability.LOCKED);
		var exhausted = new RoundTripItems(Map.of(DESERT_AMULET_HARD, 1), null, id -> id == DESERT_NARDAH_TELEPORT ? 1 : 0);
		assertFalse(exhausted.available(amulet, false));
		when(client.getVarbitValue(DESERT_DIARY_ELITE_COMPLETE)).thenReturn(1);
		carry(DESERT_AMULET_ELITE);
		expect("Desert amulet 4: Nardah", MethodAvailability.AVAILABLE);
	}
}
