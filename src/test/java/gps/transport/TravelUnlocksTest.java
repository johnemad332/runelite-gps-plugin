package gps.transport;

import gps.Destination;
import gps.HostedHouse;
import gps.PlayerOwnedHouse;
import gps.DestinationRequirements;
import gps.WorldPointUtil;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.runelite.api.Quest;
import net.runelite.api.Skill;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.gameval.VarPlayerID;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TravelUnlocksTest
{
	private List<Transport> itemAndHouseMethods(int x, int y, int plane)
	{
		int destination = WorldPointUtil.packWorldPoint(x, y, plane);
		List<Transport> methods = TransportLoader.loadAllFromResources().values().stream().flatMap(Set::stream)
			.filter(t -> t.getDestination() == destination)
			.filter(t -> t.getType() == TransportType.TELEPORTATION_ITEM || t.getType() == TransportType.TELEPORTATION_BOX)
			.collect(Collectors.toList());
		if (!methods.isEmpty()) {
			assertEquals(3, methods.size());
			assertTrue(methods.stream().anyMatch(t -> t.getType() == TransportType.TELEPORTATION_ITEM));
			assertTrue(methods.stream().anyMatch(t -> PlayerOwnedHouse.isInside(t.getOrigin())));
			assertTrue(methods.stream().anyMatch(HostedHouse::isRoute));
		}
		return methods;
	}

	@Test
	public void varlamoreFairyRingsRequireTheFirstVisitForEverySource()
	{
		Set<String> codes = Set.of("A I S", "A J P", "C K Q");
		Set<String> found = new java.util.HashSet<>();
		for (var group : TransportLoader.loadAllFromResources().values())
			for (Transport method : group)
			{
				String code = method.getDisplayInfo();
				if (method.getType() != TransportType.FAIRY_RING || code == null || !codes.contains(code)) continue;
				found.add(code);
				assertTrue(code, method.getQuests().contains(Quest.CHILDREN_OF_THE_SUN));
				var visit = method.getVarbits().stream().filter(r -> r.getId() == VarbitID.VARLAMORE_VISITED)
					.findFirst().orElseThrow(() -> new AssertionError(code));
				assertFalse(code, visit.checkValue(0));
				assertTrue(code, visit.checkValue(1));
			}
		assertEquals(codes, found);
	}

	@Test
	public void wildernessObeliskDirectionsRequireASelectableDestination()
	{
		int origin = WorldPointUtil.packWorldPoint(1888, 5717, 0);
		Set<Transport> exits = TransportLoader.loadAllFromResources().get(origin).stream()
			.filter(t -> t.getType() == TransportType.WILDERNESS_OBELISK).collect(Collectors.toSet());
		assertEquals(6, exits.size());
		for (Transport exit : exits)
		{
			assertFalse(exit.getVarbits().stream().allMatch(r -> r.checkWith(id -> 0)));
			assertTrue(exit.getVarbits().stream().allMatch(r -> r.check(Map.of(VarbitID.WILDERNESS_HARD_REWARD, 1))));
			assertEquals(0, exit.getSkillLevels()[Skill.CONSTRUCTION.ordinal()]);
		}
	}

	@Test
	public void colosseumTeleportsUnlockAtTwelveThousandGlory()
	{
		List<Transport> methods = itemAndHouseMethods(1793, 3107, 0);
		assertFalse(methods.isEmpty());
		for (Transport method : methods)
		{
			assertFalse(method.getVarPlayers().stream().allMatch(r -> r.check(Map.of(VarPlayerID.COLOSSEUM_GLORY, 11999))));
			assertTrue(method.getVarPlayers().stream().allMatch(r -> r.check(Map.of(VarPlayerID.COLOSSEUM_GLORY, 12000))));
			assertTrue(method.getVarbits().isEmpty());
		}
	}

	@Test
	public void lithkrenPendantsRequireActivatingTheMachine()
	{
		List<Transport> methods = itemAndHouseMethods(3549, 10456, 0);
		assertFalse(methods.isEmpty());
		for (Transport method : methods)
		{
			assertFalse(method.getVarbits().stream().allMatch(r -> r.checkWith(id -> 0)));
			assertTrue(method.getVarbits().stream().allMatch(r -> r.check(Map.of(VarbitID.LITHKREN_RUBY_NECKLACE_REDIRECT, 1))));
		}
	}

	@Test
	public void necklaceAndHouseBoxLandOnTheChasmOfTearsLedge()
	{
		assertFalse(itemAndHouseMethods(3245, 9500, 2).isEmpty());
		assertTrue(itemAndHouseMethods(3245, 9500, 0).isEmpty());
	}

	@Test
	public void aBankDetourRequiresTheMuseumCampChestToBeBuilt()
	{
		DestinationRequirements req = Destination.loadBankRequirementsFromResources().get(WorldPointUtil.packWorldPoint(3741, 3805, 0));
		assertFalse(req.getVarbits().stream().allMatch(r -> r.checkWith(id -> 0)));
		assertTrue(req.getVarbits().stream().allMatch(r -> r.check(Map.of(VarbitID.FOSSIL_BANK, 1))));
	}
}
