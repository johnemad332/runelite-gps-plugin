package gps.pathfinder;

import gps.RoundTripItems;
import gps.ShortestPathConfig;
import gps.WorldPointUtil;
import gps.transport.Transport;
import gps.transport.TransportType;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.QuestState;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class KeldagrimAccessTest
{
	private final Client client = mock(Client.class, withSettings().stubOnly());
	private final PathfinderConfig config = new TestPathfinderConfig(client, new ShortestPathConfig() { },
		QuestState.IN_PROGRESS, false, false);
	private static final int EXCHANGE = WorldPointUtil.packWorldPoint(3141, 3504, 0);
	private static final int STATION = WorldPointUtil.packWorldPoint(2909, 10174, 0);

	@Before
	public void logIn()
	{
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getClientThread()).thenAnswer(call -> Thread.currentThread());
	}

	@Test
	public void cartsOpenAfterVeldabanAndGroupingTeleportOnFirstVisit()
	{
		setStage(0);
		assertAccess(false);
		setStage(5);
		assertAccess(false);
		setStage(10);
		assertAccess(true);
		setStage(50);
		assertAccess(true);
	}

	@Test
	public void routesUseTheFreeCartBothWaysDuringTheQuest()
	{
		setStage(10);
		assertRoute(EXCHANGE, STATION);
		assertRoute(WorldPointUtil.packWorldPoint(2923, 10172, 0), EXCHANGE);
	}

	@Test
	public void iceMountainAcceptsTheFareOrAnUnusedTicketForThatDirection()
	{
		int ice = WorldPointUtil.packWorldPoint(2995, 9835, 0);
		int carts = WorldPointUtil.packWorldPoint(2923, 10176, 0);
		ItemContainer inventory = mock(ItemContainer.class);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.COINS, 150)});
		setStage(5);
		assertFalse(cartTo(ice, STATION).isPresent());
		setStage(10);
		assertTrue(cartTo(ice, STATION).isPresent());
		assertTrue(cartTo(carts, ice).isPresent());
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.COINS, 149)});
		config.refresh();
		assertFalse(cartTo(ice, STATION).isPresent());
		assertFalse(cartTo(carts, ice).isPresent());
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.DWARF_MINECART_TICKET_ICE_KELDA, 1)});
		config.refresh();
		Transport ticket = cartTo(ice, STATION).get();
		assertFalse(cartTo(carts, ice).isPresent());
		RoundTripItems supplies = config.playerSupplies(null);
		assertTrue(supplies.debit(ticket, false));
		assertFalse(supplies.debit(ticket, false));
	}

	@Test
	public void theRingOfCharosHalvesTheFare()
	{
		int ice = WorldPointUtil.packWorldPoint(2995, 9835, 0);
		ItemContainer inventory = mock(ItemContainer.class);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.COINS, 75), new Item(ItemID.RING_OF_CHAROS_UNLOCKED, 1)});
		setStage(10);
		assertTrue(cartTo(ice, STATION).filter(row -> row.hasDisplayInfo("(charm fare)")).isPresent());
	}

	@Test
	public void twoDiscountTicketsCost150AndPreserveTheRing()
	{
		int ice = WorldPointUtil.packWorldPoint(2995, 9835, 0);
		int carts = WorldPointUtil.packWorldPoint(2923, 10176, 0);
		ItemContainer inventory = mock(ItemContainer.class);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.COINS, 150), new Item(ItemID.RING_OF_CHAROS_UNLOCKED, 1)});
		setStage(10);
		Transport toIce = discountCart(carts, ice);
		Transport toKeldagrim = discountCart(ice, STATION);
		RoundTripItems supplies = config.playerSupplies(null);
		assertTrue(supplies.debit(toIce, false));
		assertTrue(supplies.debit(toKeldagrim, false));
		assertFalse(supplies.debit(toIce, false));
	}

	@Test
	public void aCoinFareDoesNotMakeOtherConsumablesReusable()
	{
		Transport spell = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_SPELL)
			.destination(EXCHANGE).itemRequirements("COINS=5&LAW_RUNE=1").build();
		RoundTripItems supplies = new RoundTripItems(Map.of(ItemID.COINS, 10, ItemID.LAWRUNE, 1), null, id -> 0);
		assertTrue(supplies.available(spell, false));
		assertTrue(supplies.debit(spell, false));
		assertFalse(supplies.available(spell, false));
		assertFalse(supplies.debit(spell, false));
	}

	@Test
	public void boardingWithAnOwnedTicketBeatsBuyingOne()
	{
		int ice = WorldPointUtil.packWorldPoint(2995, 9835, 0);
		ItemContainer inventory = mock(ItemContainer.class);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		when(inventory.getItems()).thenReturn(new Item[]{new Item(ItemID.COINS, 150),
			new Item(ItemID.RING_OF_CHAROS_UNLOCKED, 1), new Item(ItemID.DWARF_MINECART_TICKET_ICE_KELDA, 1)});
		setStage(10);
		Transport[] choices = config.getTransportsPacked(false).get(ice);
		assertEquals(3, Arrays.stream(choices).filter(row -> row.isType(TransportType.MINECART)
			&& row.getDestination() == STATION).count());
		for (Transport row : choices)
		{
			if (row.isType(TransportType.MINECART) && row.getDestination() == STATION)
				assertEquals(row.getDisplayInfo(), row.isConsumable() ? 21 : 23, row.getDuration());
		}
		Pathfinder search = new Pathfinder(config, ice, Set.of(STATION));
		search.run();
		Transport boarded = search.getPath().stream().map(PathStep::getTransport)
			.filter(row -> row != null && row.isType(TransportType.MINECART))
			.findFirst().orElseThrow(AssertionError::new);
		assertTrue(boarded.hasDisplayInfo("Keldagrim (with ticket)"));
		assertEquals(0, config.effectiveCoinFare(boarded));
	}

	private Transport discountCart(int start, int landing)
	{
		return Arrays.stream(config.getTransportsPacked(false).getOrDefault(start, TransportAvailability.EMPTY_TRANSPORTS))
			.filter(row -> row.isType(TransportType.MINECART) && row.getDestination() == landing && config.effectiveCoinFare(row) == 75)
			.findFirst().orElseThrow(AssertionError::new);
	}

	private java.util.Optional<Transport> cartTo(int start, int landing)
	{
		return Arrays.stream(config.getTransportsPacked(false).getOrDefault(start, TransportAvailability.EMPTY_TRANSPORTS))
			.filter(row -> row.isType(TransportType.MINECART) && row.getDestination() == landing).findFirst();
	}

	private void setStage(int stage)
	{
		when(client.getVarbitValue(VarbitID.GIANTDWARF_QUEST)).thenReturn(stage);
		config.refresh();
	}

	private void assertAccess(boolean expected)
	{
		for (int[] point : new int[][]{{3141, 3504}, {3140, 3503}, {3139, 3504}, {3140, 3505}, {2923, 10172}, {2923, 10170}})
		{
			int start = WorldPointUtil.packWorldPoint(point[0], point[1], 0);
			int landing = point[1] < 4000 ? STATION : EXCHANGE;
			Transport[] choices = config.getTransportsPacked(false).getOrDefault(start, TransportAvailability.EMPTY_TRANSPORTS);
			assertEquals("Cart at " + Arrays.toString(point), expected, Arrays.stream(choices)
				.anyMatch(edge -> edge.isType(TransportType.MINECART) && edge.getDestination() == landing));
		}
		assertEquals("Blast Furnace grouping teleport unlocks on first visiting Keldagrim", client.getVarbitValue(571) >= 5, Arrays.stream(config.getUsableTeleports(false))
			.anyMatch(edge -> edge.hasDisplayInfo("Blast Furnace Minigame Teleport")));
	}

	private void assertRoute(int start, int landing)
	{
		Pathfinder search = new Pathfinder(config, start, Set.of(landing));
		search.run();
		List<PathStep> path = search.getPath();
		assertEquals(start, path.get(0).getPackedPosition());
		assertEquals(landing, path.get(path.size() - 1).getPackedPosition());
		assertEquals("Only the cart changes location", 2L, path.stream().map(PathStep::getPackedPosition).distinct().count());
		assertTrue(path.stream().anyMatch(step -> step.getTransport() != null
			&& step.getTransport().isType(TransportType.MINECART) && step.getPackedPosition() == landing));
	}
}
