package gps;

import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Template-only zones (destination-remaps.tsv): a target inside pure-scenery geometry — like
 * Iban's Temple's visible interior, whose real version is instanced — snaps to the zone's
 * anchor tile instead of erroring as unreachable. Clue steps and Quest Helper tiles land on
 * these regularly (gps-capture-20260724-212231 was a map pin on the temple's well platform).
 */
public class DestinationRemapTest
{
	private static final int TEMPLE_DOORS = WorldPointUtil.packWorldPoint(2145, 4647, 1);

	@Test
	public void templeInteriorSnapsToTheDoors()
	{
		int wellPlatform = WorldPointUtil.packWorldPoint(2139, 4647, 1);
		assertEquals(TEMPLE_DOORS, Destinations.remapTemplateOnlyZones(wellPlatform));
		// walkableTargets applies the remap before its ring logic, so every routing flow
		// (map pin, Quest Helper, panel search) gets the anchor as its target set.
		assertEquals(Set.of(TEMPLE_DOORS), Destinations.walkableTargets(null, wellPlatform));
	}

	/**
	 * The TzHaar Fight Cave's arena is instanced; its template lies south-west of Mor Ul Rek and
	 * the "Fight Cave" destination used to point into it, so a search for it walked "as close as
	 * possible" and stopped 33 tiles short (capture 2026-11-07). The zone snaps to the tile north
	 * of the cave entrance (object 11833 at 2437 5166).
	 */
	@Test
	public void fightCaveArenaSnapsToTheCaveEntrance()
	{
		int entrance = WorldPointUtil.packWorldPoint(2438, 5168, 0);
		assertEquals(entrance, Destinations.remapTemplateOnlyZones(WorldPointUtil.packWorldPoint(2400, 5092, 0)));
		assertEquals(entrance, Destinations.remapTemplateOnlyZones(entrance));
	}

	@Test
	public void boxEdgesAndOtherPlanesPassThrough()
	{
		int antechamber = WorldPointUtil.packWorldPoint(2145, 4647, 1);
		assertEquals(antechamber, Destinations.remapTemplateOnlyZones(antechamber));
		int belowTemple = WorldPointUtil.packWorldPoint(2139, 4647, 0);
		assertEquals(belowTemple, Destinations.remapTemplateOnlyZones(belowTemple));
	}

	@Test
	public void bothInfernoSearchesEndAtTheAccessibleRim()
	{
		int start = WorldPointUtil.packWorldPoint(3221, 3218, 0);
		int entrance = WorldPointUtil.packWorldPoint(2496, 5119, 0);
		var config = RegularWorld.planner();
		var places = Destinations.searchable(config.getTransportsPacked(true));
		for (String query : Set.of("Inferno", "The Inferno"))
		{
			var match = DestinationSearchView.rank(places, query, start).get(0);
			assertEquals(query, match.name);
			var targets = Destinations.walkableTargets(config.getMap(), match.packedPosition, config::isTransportOrigin);
			var finder = new gps.pathfinder.Pathfinder(config, start, targets);
			finder.run();
			org.junit.Assert.assertTrue(query, finder.getResult().isReached());
			assertEquals(Set.of(entrance), targets);
		}
		for (int pin : Set.of(WorldPointUtil.packWorldPoint(2272, 5337, 0), WorldPointUtil.packWorldPoint(2496, 5122, 0)))
		{
			assertEquals(entrance, Destinations.remapTemplateOnlyZones(pin));
			assertEquals(pin + 1, Destinations.remapTemplateOnlyZones(pin + 1));
		}
	}
}
