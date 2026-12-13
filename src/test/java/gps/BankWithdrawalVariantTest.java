package gps;

import gps.pathfinder.PathStep;
import gps.pathfinder.PathfinderConfig;
import gps.transport.BankPickupRequirements;
import gps.transport.Transport;
import gps.transport.TransportType;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.EnumID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class BankWithdrawalVariantTest
{
	@Test
	public void oneWayDirectionsNameTheChargeThatIsInTheBank()
	{
		check(TransportType.TELEPORTATION_ITEM, "2566=1||2564=1", "Ring of dueling: Emir's Arena",
			new Item[0], new Item[]{new Item(2564, 1)}, 2564, 1);
	}

	@Test
	public void aSpellOnlyAsksForTheMissingRunes()
	{
		check(TransportType.TELEPORTATION_SPELL, "AIR_RUNE=3&&FIRE_RUNE=1&&LAW_RUNE=1", "Varrock Teleport",
			new Item[]{new Item(556, 2), new Item(554, 1), new Item(563, 1)}, new Item[]{new Item(556, 1)}, 556, 1);
	}

	@Test
	public void roundTripDirectionsListTheTotalLawRunesOnce()
	{
		Client client = mock(Client.class);
		ItemComposition law = mock(ItemComposition.class);
		when(client.getItemDefinition(563)).thenReturn(law);
		when(law.getName()).thenReturn("Law rune");
		ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
		when(plugin.getClient()).thenReturn(client);
		PathfinderConfig config = mock(PathfinderConfig.class);
		when(config.getBankSnapshot()).thenReturn(new Item[]{new Item(563, 2)});
		when(plugin.getPathfinderConfig()).thenReturn(config);
		Transport out = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_SPELL)
			.displayInfo("Varrock Teleport").destination(2).itemRequirements("LAW_RUNE=1").build();
		Transport back = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_SPELL)
			.displayInfo("Falador Teleport").destination(1).itemRequirements("LAW_RUNE=1").build();
		List<PathStep> path = List.of(new PathStep(1, true), new PathStep(2, true, 4, false, out),
			new PathStep(1, true, 8, false, back));
		RouteOption route = new RouteOption(path, List.of(out.method(), back.method()), List.of(1, 2), List.of(4, 4),
			8, 8, true, Set.of(out.method(), back.method()), List.of(), List.of(0, 0), 0, 1);
		route.setRoundTripPickups(Map.of(563, 2));
		assertEquals(List.of("2 × Law rune"), RouteDirections.pickupLines(plugin, route));
	}

	@Test
	public void aCombinationRuneCountsOnceAcrossBothElements()
	{
		check(TransportType.TELEPORTATION_SPELL, "AIR_RUNE=3&&FIRE_RUNE=1&&LAW_RUNE=1", "Varrock Teleport",
			new Item[]{new Item(563, 1)}, new Item[]{new Item(4697, 3)}, 4697, 3);
	}

	@Test
	public void onlyOneStaffCanSupplyBothElementsForTheSameCast()
	{
		check(TransportType.TELEPORTATION_SPELL, "AIR_RUNE=3&&FIRE_RUNE=1&&LAW_RUNE=1", "Varrock Teleport",
			new Item[]{new Item(563, 1)}, new Item[]{new Item(1381, 1), new Item(1387, 1), new Item(11998, 1)}, 11998, 1);
	}

	@Test
	public void aForbiddenCarriedItemCannotBeFixedByWithdrawingIt()
	{
		Transport row = new Transport.TransportBuilder().type(TransportType.TRANSPORT).destination(2)
			.itemRequirements("123=0").build();
		assertTrue(BankPickupRequirements.transportSatisfiedBy(row, Map.of()));
		assertFalse(BankPickupRequirements.transportSatisfiedBy(row, Map.of(123, 1)));
	}

	@Test
	public void aBankedPouchOnlySuppliesTheRunesItContains()
	{
		Client client = mock(Client.class);
		EnumComposition types = mock(EnumComposition.class);
		when(client.getEnum(EnumID.RUNEPOUCH_RUNE)).thenReturn(types);
		when(types.getIntValue(1)).thenReturn(556);
		when(client.getVarbitValue(VarbitID.RUNE_POUCH_TYPE_1)).thenReturn(1);
		when(client.getVarbitValue(VarbitID.RUNE_POUCH_QUANTITY_1)).thenReturn(2);
		Transport row = new Transport.TransportBuilder().type(TransportType.TELEPORTATION_SPELL)
			.destination(2).itemRequirements("AIR_RUNE=3").build();
		Item pouch = new Item(ItemID.BH_RUNE_POUCH, 1);
		assertNull(new BankPickupRequirements(client, new Item[]{pouch}).pickupsFor(row, 100));
		assertEquals(Map.of(ItemID.BH_RUNE_POUCH, 1, 556, 1),
			new BankPickupRequirements(client, new Item[]{pouch, new Item(556, 1)}).pickupsFor(row, 100));
	}

	private static void check(TransportType type, String requirements, String label, Item[] carried, Item[] bank,
		int expectedId, int expectedQuantity)
	{
		Client client = mock(Client.class);
		ItemContainer bag = mock(ItemContainer.class);
		when(bag.getItems()).thenReturn(carried);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(bag);
		when(client.getItemDefinition(anyInt())).thenAnswer(call -> {
			ItemComposition item = mock(ItemComposition.class);
			when(item.getName()).thenReturn("Item " + call.getArgument(0));
			return item;
		});
		PathfinderConfig config = mock(PathfinderConfig.class);
		when(config.getBankSnapshot()).thenReturn(bank);
		ShortestPathPlugin plugin = mock(ShortestPathPlugin.class);
		when(plugin.getPathfinderConfig()).thenReturn(config);
		when(plugin.getClient()).thenReturn(client);
		Transport row = new Transport.TransportBuilder().type(type).destination(2).itemRequirements(requirements).build();
		TeleportMethod method = new TeleportMethod(type, label, 2);
		List<PathStep> path = List.of(new PathStep(1, false), new PathStep(2, true, 4, false, row));
		RouteOption route = new RouteOption(path, List.of(method), List.of(1), List.of(4), 4, 4, true,
			Set.of(method), List.of(0), 0);

		String direction = "Item " + expectedId + (expectedQuantity == 1 ? "" : " (" + expectedQuantity + ")") + " — " + method.label();
		assertEquals(direction, RouteDirections.pickupLineFor(plugin, route, method));
		assertEquals(List.of(direction), RouteDirections.pickupLines(plugin, route));
		BankPickupRequirements.Pickup hint = BankPickupRequirements.compute(client, bank, config,
			(from, to) -> Set.of(row), Set.of(1), path, 0);
		assertEquals(List.of(expectedQuantity + " Item " + expectedId), hint.phrases);
		assertEquals(Set.of(expectedId), hint.itemIds);
	}
}
