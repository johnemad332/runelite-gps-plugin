package gps;

import gps.pathfinder.PathStep;
import gps.transport.Transport;
import java.util.*;
import org.junit.Test;
import static gps.transport.TransportType.*;
import static org.junit.Assert.*;

public class RouteCardGroupTest
{
	private static final int GE = WorldPointUtil.packWorldPoint(3165, 3479, 0);
	private static final TeleportMethod SPELL = new TeleportMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE", GE);
	private static final TeleportMethod TABLET = new TeleportMethod(TELEPORTATION_ITEM, "Varrock tablet: GE", GE);
	private static final TeleportMethod NEXUS = new TeleportMethod(TELEPORTATION_PORTAL_POH, "Portal Nexus: Grand Exchange", GE);
	private static final List<PathStep> PATH = List.of(new PathStep(PlayerOwnedHouse.LANDING, false, 0),
		new PathStep(GE, false, 8), new PathStep(GE + 1, false, 9, true, null));

	private static RouteOption trip(TeleportMethod method, List<PathStep> path, int ticks, Set<TeleportMethod> pickups)
	{
		return new RouteOption(path, List.of(method), List.of(1), List.of(ticks), 9, 9, true, pickups, List.of(0), 1);
	}

	private static RouteOption direct(TeleportMethod method)
	{
		return trip(method, PATH, 4, Set.of());
	}

	private static List<RouteCardGroup> groups(RouteOption... routes)
	{
		return RouteCardGroup.of(List.of(routes), Map.of(), r -> 0);
	}

	@Test
	public void packedGeAlternativesShareOneCardAndKeepTheirOriginalRoutes()
	{
		RouteOption spell = direct(SPELL), tablet = direct(TABLET);
		spell.markOncePacked();
		tablet.markOncePacked();
		var original = List.of(direct(NEXUS), tablet, direct(NEXUS), spell);
		var cards = RouteCardGroup.of(original,
			Map.of(SPELL, MethodAvailability.IN_BANK, TABLET, MethodAvailability.IN_BANK), r -> 0);
		assertEquals(3, cards.size());
		assertNull(cards.get(0).alternate);
		assertSame(tablet, cards.get(1).first);
		assertSame(spell, cards.get(1).alternate);
		assertEquals("Varrock teleport to GE", cards.get(1).label);
		assertSame(original.get(2), cards.get(2).first);
	}

	@Test
	public void ownershipAndPriorityDifferencesKeepSeparateCards()
	{
		RouteOption spell = direct(SPELL), tablet = direct(TABLET);
		var routes = List.of(spell, tablet);
		assertEquals(2, RouteCardGroup.of(routes, Map.of(SPELL, MethodAvailability.MISSING_LEVEL,
			TABLET, MethodAvailability.MISSING_ITEM), r -> 0).size());
		assertEquals(2, RouteCardGroup.of(routes, Map.of(), r -> r == tablet ? -5 : 0).size());
		tablet.markOncePacked();
		assertEquals(2, groups(spell, tablet).size());
		spell = direct(SPELL);
		spell.markUsableNow();
		assertEquals(2, groups(spell, direct(TABLET)).size());
	}

	@Test
	public void differentItineraryDurationWaitOrPickupKeepsItsOwnCard()
	{
		RouteOption spell = direct(SPELL);
		List<PathStep> differentWalk = List.of(PATH.get(0), PATH.get(1), new PathStep(GE + 2, false, 9, true, null));
		List<PathStep> waited = List.of(PATH.get(0), new PathStep(GE, false, 8, false, null, 1), PATH.get(2));
		assertEquals(2, groups(spell, trip(TABLET, differentWalk, 4, Set.of())).size());
		assertEquals(2, groups(spell, trip(TABLET, waited, 4, Set.of())).size());
		assertEquals(2, groups(spell, trip(TABLET, PATH, 9, Set.of())).size());
		assertEquals(2, groups(spell, trip(TABLET, PATH, 4, Set.of(TABLET))).size());
	}

	@Test
	public void separateMethodRowInstancesStillDescribeTheSameJourney()
	{
		var builder = new Transport.TransportBuilder().type(TELEPORTATION_SPELL).displayInfo(SPELL.getDisplayInfo()).destination(GE);
		Transport ownedRow = builder.build(), planningRow = builder.build();
		assertNotSame(ownedRow, planningRow);
		var owned = trip(SPELL, List.of(PATH.get(0), new PathStep(GE, false, 8, false, ownedRow), PATH.get(2)), 4, Set.of());
		var planning = trip(SPELL, List.of(PATH.get(0), new PathStep(GE, false, 8, false, planningRow), PATH.get(2)), 4, Set.of());
		assertTrue(owned.sameJourney(planning));
		assertEquals(1, groups(owned, direct(TABLET)).size());
	}

	@Test
	public void matchingCoordinatesAloneNeverGroupUnrelatedMethodsOrAnotherLanding()
	{
		RouteOption tablet = direct(TABLET);
		assertEquals(2, groups(direct(NEXUS), tablet).size());
		assertEquals(2, groups(direct(new TeleportMethod(TELEPORTATION_SPELL, "Varrock Teleport: GE", GE + 1)), tablet).size());
		assertEquals(2, groups(direct(new TeleportMethod(TELEPORTATION_SPELL, "Lumbridge Home Teleport", GE)),
			direct(new TeleportMethod(TELEPORTATION_ITEM, "Lumbridge tablet", GE))).size());
	}

	private static final int HOUSE = PlayerOwnedHouse.LANDING;
	private static final int EDGEVILLE = WorldPointUtil.packWorldPoint(3087, 3496, 0);
	private static final TeleportMethod HOUSE_SPELL = new TeleportMethod(TELEPORTATION_SPELL, "Teleport to House (Inside)", HOUSE);
	private static final TeleportMethod HOUSE_TAB = new TeleportMethod(TELEPORTATION_ITEM, "Teleport to House tablet (Inside)", HOUSE);
	private static final TeleportMethod BOX = new TeleportMethod(TELEPORTATION_BOX, "O: Edgeville", EDGEVILLE);

	private static RouteOption viaHouse(TeleportMethod entry, TeleportMethod exit, Set<TeleportMethod> withdrawals, boolean roundTrip)
	{
		var path = List.of(new PathStep(GE, false, 0), new PathStep(GE, true, 5, true, null),
			new PathStep(HOUSE, true, 13), new PathStep(EDGEVILLE, true, 21), new PathStep(EDGEVILLE + 1, true, 22, true, null));
		return new RouteOption(path, List.of(entry, exit), List.of(2, 3), List.of(4, 4),
			22, 22, true, withdrawals, List.of(), List.of(0, 0), 1, roundTrip ? 3 : -1);
	}

	@Test
	public void bankStopAtGeThenSharedHouseExitToEdgevilleKeepsBothWithdrawalsSelectable()
	{
		var spell = viaHouse(HOUSE_SPELL, BOX, Set.of(HOUSE_SPELL), false);
		var tablet = viaHouse(HOUSE_TAB, BOX, Set.of(HOUSE_TAB), false);
		for (var first : List.of(spell, tablet))
		{
			var second = first == spell ? tablet : spell;
			var cards = groups(first, second);
			assertEquals(1, cards.size());
			assertSame(first, cards.get(0).first);
			assertSame(second, cards.get(0).alternate);
			assertEquals("Teleport to House (Inside)", cards.get(0).label);
			assertEquals(0, cards.get(0).methodIndex);
			assertTrue(cards.get(0).contains(first));
			assertTrue(cards.get(0).contains(second));
			assertFalse(cards.get(0).contains(null));
			assertEquals(Set.of(first.getMethods().get(0)), first.getBankMethods());
			assertEquals(Set.of(second.getMethods().get(0)), second.getBankMethods());
		}
	}

	@Test
	public void similarBankRoutesKeepDifferentHouseExitsPickupsOrRoundTripsSeparate()
	{
		var spell = viaHouse(HOUSE_SPELL, BOX, Set.of(HOUSE_SPELL), false);
		assertEquals(2, groups(spell, viaHouse(HOUSE_TAB, NEXUS, Set.of(HOUSE_TAB), false)).size());
		assertEquals(2, groups(spell, viaHouse(HOUSE_TAB, BOX, Set.of(HOUSE_TAB, BOX), false)).size());
		assertEquals(2, groups(spell, viaHouse(HOUSE_TAB, BOX, Set.of(BOX), false)).size());
		assertEquals(2, groups(spell, viaHouse(HOUSE_TAB, BOX, Set.of(HOUSE_TAB), true)).size());
		assertEquals(2, groups(spell, viaHouse(HOUSE_SPELL, BOX, Set.of(HOUSE_SPELL), false)).size());
	}

	@Test
	public void outsideHouseCatalogIncludesLocationOnTabletOnlyAndStillRequiresSameSideAndTile()
	{
		var outside = new TeleportMethod(TELEPORTATION_SPELL, "Teleport to House (Outside)", GE);
		var tab = new TeleportMethod(TELEPORTATION_ITEM, "Teleport to House tablet (Outside Rimmington)", GE);
		assertEquals(1, groups(direct(outside), direct(tab)).size());
		assertEquals(2, groups(direct(new TeleportMethod(TELEPORTATION_SPELL, "Teleport to House (Inside)", GE)), direct(tab)).size());
		assertEquals(2, groups(direct(new TeleportMethod(TELEPORTATION_SPELL, "Teleport to House (Outside)", GE + 1)), direct(tab)).size());
	}

	private static RouteOption sharedBankApproach(TeleportMethod entry, int bankTile, Transport exit)
	{
		var path = List.of(new PathStep(0, false, 0), new PathStep(GE, false, 4), new PathStep(bankTile, true, 10, true, null),
			new PathStep(HOUSE, true, 18), new PathStep(EDGEVILLE, true, 26, false, exit));
		return new RouteOption(path, List.of(NEXUS, entry, BOX), List.of(1, 3, 4), List.of(2, 4, 4),
			26, 26, true, Set.of(entry), List.of(0, 1, 0), 0);
	}

	@Test
	public void commonApproachToBankCanPrecedeTheChoiceButSharedLegAndBankMustMatch()
	{
		var builder = new Transport.TransportBuilder().type(TELEPORTATION_BOX).destination(EDGEVILLE).displayInfo("O: Edgeville");
		var exit = builder.build();
		var tablet = sharedBankApproach(HOUSE_TAB, GE + 1, exit);
		var spell = sharedBankApproach(HOUSE_SPELL, GE + 1, exit);
		var cards = groups(tablet, spell);
		assertEquals(1, cards.size());
		assertEquals(1, cards.get(0).methodIndex);
		assertEquals(2, groups(tablet, sharedBankApproach(HOUSE_SPELL, GE + 2, exit)).size());
		assertEquals(2, groups(tablet, sharedBankApproach(HOUSE_SPELL, GE + 1, builder.itemRequirements("8007=1").build())).size());
	}

	@Test
	public void differentLandingsRequireTheCatalogTilesSharedApproachAndTwoCompleteWalks()
	{
		int tabletTile = WorldPointUtil.packWorldPoint(3433, 3461, 0);
		int spellTile = WorldPointUtil.packWorldPoint(3433, 3459, 0);
		int target = WorldPointUtil.packWorldPoint(3433, 3460, 0);
		var tablet = new TeleportMethod(TELEPORTATION_ITEM, "Salve Graveyard tablet", tabletTile);
		var spell = new TeleportMethod(TELEPORTATION_SPELL, "Salve Graveyard Teleport", spellTile);
		var start = new PathStep(GE, false, 0);
		var land = new PathStep(spellTile, false, 8);
		var finish = new PathStep(target, false, 9, true, null);
		var viaTablet = List.of(start, new PathStep(tabletTile, false, 8), finish);
		var viaSpell = List.of(start, land, finish);
		var first = trip(tablet, viaTablet, 4, Set.of());
		assertEquals(1, groups(first, trip(spell, viaSpell, 4, Set.of())).size());
		assertEquals(2, groups(first, trip(spell, viaTablet, 4, Set.of())).size());
		assertEquals(2, groups(first, trip(spell, viaSpell, 5, Set.of())).size());
		assertEquals(2, groups(first, trip(new TeleportMethod(TELEPORTATION_SPELL, "Salve Graveyard Teleport", spellTile + 1),
			viaSpell, 4, Set.of())).size());
		for (var invalid : List.of(
			List.of(new PathStep(GE + 1, false, 0), land, finish),
			List.of(start, new PathStep(spellTile, false, 8, false, null, 2), finish),
			List.of(start, land, new PathStep(target, false, 9, false, new Transport.TransportBuilder().destination(target).build())),
			List.of(start, land, new PathStep(target, true, 9, true, null))))
		{
			assertEquals(2, groups(first, trip(spell, invalid, 4, Set.of())).size());
		}
		var partial = new RouteOption(viaSpell, List.of(spell), List.of(1), List.of(4), 9, 9, false, Set.of(), List.of(0), 1);
		assertEquals(2, groups(first, partial).size());
	}
}
