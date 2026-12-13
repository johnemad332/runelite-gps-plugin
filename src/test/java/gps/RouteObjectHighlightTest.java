package gps;

import gps.pathfinder.PathStep;
import gps.transport.Transport;
import gps.transport.TransportType;
import java.awt.Polygon;
import java.util.*;
import net.runelite.api.*;
import net.runelite.api.coords.*;
import net.runelite.api.gameval.ObjectID;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static gps.transport.TransportType.*;

public class RouteObjectHighlightTest {
	private static final int START = WorldPointUtil.packWorldPoint(3204, 3204, 0);
	private final Client client = mock(Client.class);
	private final WorldView world = mock(WorldView.class);
	private final Scene scene = mock(Scene.class);
	private final Tile[][][] tiles = new Tile[2][12][12];

	private static Transport exit(TransportType type, int origin, String info, String display) {
		return new Transport.TransportBuilder().type(type).origin(origin).objectInfo(info).displayInfo(display).build();
	}

	@Test public void guestHouseExitHighlightsBothExitPortalStylesAndNamesTheOutsideTown() {
		var exit = exit(TELEPORTATION_PORTAL, HostedHouse.LANDING, "Enter Portal 4525", "Leave host house (Rimmington)");
		var match = PohScanner.exitObjects(exit, ObjectID.POH_EXIT_PORTAL, Map.of());
		assertTrue(match.test(ObjectID.POH_EXIT_PORTAL));
		assertTrue(match.test(ObjectID.POH_EXIT_PORTAL_WILDERNESS));
		assertFalse(match.test(ObjectID.POH_NEXUS_PORTAL_1));
		assertEquals("Leave host house (Rimmington)", RouteDirections.methodText(exit.method()));
	}

	@Test public void everyRespawnPortalMaterialHighlightsWhileTheLandingUsesTheVisitorsSpawn() {
		var row = exit(TELEPORTATION_PORTAL_POH, HostedHouse.LANDING, "Enter Respawn Portal 60798", "Host's Respawn Portal (Falador)");
		var portals = Map.of(60798, "Respawn Portal", 60818, "Respawn Portal", 13616, "Varrock Portal");
		var matches = PohScanner.exitObjects(row, 60798, portals);
		assertTrue(matches.test(60798));
		assertTrue(matches.test(60818));
		assertFalse(matches.test(13616));
	}

	@Test public void aGuestChamberOutlinesOnlyTheMatchingDestination() {
		var row = exit(TELEPORTATION_PORTAL_POH, HostedHouse.LANDING, "Enter Trollheim Portal 60790", "Host's Trollheim Portal");
		var matches = PohScanner.exitObjects(row, 60790, Map.of(60800, "Trollheim Portal", 13616, "Varrock Portal"));
		assertTrue(matches.test(60800));
		assertFalse(matches.test(13616));
		assertFalse(matches.test(12345));
	}

	@Test public void capeMustBeUsedBeforeNexusAndBankMustBeVisitedBeforeDeparture() {
		Transport cape = exit(TELEPORTATION_ITEM, -1, null, "Construction cape: Tele to POH");
		Transport nexus = exit(TELEPORTATION_PORTAL_POH, PlayerOwnedHouse.LANDING, "Teleport Portal Nexus 33408", "Portal Nexus: Seers' Village");
		List<PathStep> path = List.of(new PathStep(START, false),
			new PathStep(START, true), new PathStep(PlayerOwnedHouse.LANDING, true, 0, false, cape),
			new PathStep(42, true, 0, false, nexus));
		RouteOption route = new RouteOption(path, List.of(), List.of(), List.of(), 0, 0, true, Set.of(), List.of(), 0);
		assertNull(RouteObjectHighlight.nextDeparture(route, 0));
		assertSame(cape, RouteObjectHighlight.nextDeparture(route, 1));
		assertSame(nexus, RouteObjectHighlight.nextDeparture(route, 2));
		assertNull(RouteObjectHighlight.nextDeparture(route, 3));
		route = new RouteOption(path, List.of(), List.of(), List.of(), 0, 0, true, Set.of(), List.of(), List.of(), 0, 1);
		assertNull(RouteObjectHighlight.nextDeparture(route, 0));
	}

	@Test public void houseFindsPhysicalNexusOnItsFloorAndNeverSelectsNearbyChamberPortal() {
		baseScene();
		int nexusId = ObjectID.POH_NEXUS_PORTAL_3;
		when(world.isInstance()).thenReturn(true);
		when(world.getMapRegions()).thenReturn(new int[]{7534});
		Player me = mock(Player.class);
		when(client.getLocalPlayer()).thenReturn(me);
		doReturn(LocalPoint.fromScene(5, 5, world)).when(me).getLocalLocation();
		gameObject(0, 5, 4, 33094);
		GameObject actual = gameObject(0, 9, 9, nexusId);
		gameObject(1, 5, 5, nexusId);
		ShortestPathPlugin plugin = mock(ShortestPathPlugin.class, RETURNS_DEEP_STUBS);
		Transport nexus = exit(TELEPORTATION_PORTAL_POH, PlayerOwnedHouse.LANDING, "Teleport Portal Nexus 33408", "Portal Nexus: Seers' Village");
		assertSame(actual.getClickbox(), RouteObjectHighlight.find(client, world, nexus, plugin).get());
		Transport guest = exit(TELEPORTATION_PORTAL_POH, HostedHouse.LANDING, "Teleport Portal Nexus 33408", "Host's Portal Nexus: Seers' Village");
		assertNull(RouteObjectHighlight.find(client, world, guest, plugin));
		var visit = new HostedHouseVisit();
		visit.expect(HostedHouseVisit.Kind.HOST, 1);
		visit.locate(true, false, false, 2);
		when(plugin.hostedHouseVisit()).thenReturn(visit);
		assertSame(actual.getClickbox(), RouteObjectHighlight.find(client, world, guest, plugin).get());
		assertNull(RouteObjectHighlight.find(client, world, nexus, plugin));
		visit.leave();
		tiles[0][9][9] = null;
		assertNull(RouteObjectHighlight.find(client, world, nexus, plugin));
	}

	@Test public void outsideMatchesTheMappedSpiritTreeByNameAndDepartureLocation() {
		baseScene();
		int tree = 26261;
		var transport = exit(SPIRIT_TREE, START, "Travel Spirit tree 26261", "4: Grand Exchange");
		GameObject local = gameObject(0, 5, 5, tree);
		gameObject(0, 10, 9, tree);
		ObjectComposition def = mock(ObjectComposition.class);
		when(client.getObjectDefinition(tree)).thenReturn(def);
		when(def.getName()).thenReturn("Spirit Tree");
		assertSame(local.getClickbox(), RouteObjectHighlight.find(client, world, transport, null).get());
		when(def.getName()).thenReturn("Crate");
		assertNull(RouteObjectHighlight.find(client, world, transport, null));
		tiles[0][5][5] = null;
		when(def.getName()).thenReturn("Spirit Tree");
		assertNull(RouteObjectHighlight.find(client, world, transport, null));
	}

	@Test public void supportsCombinedHouseTreeAndMountedVariantsWithoutSelectingTheWrongMount() {
		var ring = exit(FAIRY_RING, PlayerOwnedHouse.LANDING, "Configure Fairy ring 29228", "CKR");
		assertTrue(PohScanner.exitObjects(ring, 29228, Map.of()).test(ObjectID.POH_SPIRIT_RING));
		var mount = exit(TELEPORTATION_BOX, PlayerOwnedHouse.LANDING, "Teleport Xeric's Talisman 33300", "Glade");
		var targets = PohScanner.exitObjects(mount, 33300, Map.of());
		assertTrue(targets.test(ObjectID.POH_AMULET_XERIC_HEART));
		assertFalse(targets.test(ObjectID.POH_AMULET_DIGSITE));
		assertFalse(targets.test(ObjectID.POH_JEWELLERY_BOX_3));
	}

	@Test public void aMappedStaircaseWithoutAnIdNeedsItsActionAndAnUnambiguousMatch() {
		baseScene();
		var stairs = exit(TRANSPORT, START, "Climb-up Staircase", null);
		GameObject up = gameObject(0, 5, 4, 100);
		ObjectComposition def = mock(ObjectComposition.class);
		when(client.getObjectDefinition(100)).thenReturn(def);
		when(def.getName()).thenReturn("Staircase");
		when(def.getActions()).thenReturn(new String[]{"Climb-down"});
		assertNull(RouteObjectHighlight.find(client, world, stairs, null));
		when(def.getActions()).thenReturn(new String[]{"Climb-up"});
		assertSame(up.getClickbox(), RouteObjectHighlight.find(client, world, stairs, null).get());
		gameObject(0, 3, 4, 100);
		assertNull(RouteObjectHighlight.find(client, world, stairs, null));
	}

	@Test public void aCaptainRequiresTheRecordedIdentityAndTheMappedDock() {
		baseScene();
		var crossing = exit(BOAT, START, "Travel Holgart 7789", "Fishing Platform");
		NPC captain = mock(NPC.class);
		when(captain.getId()).thenReturn(7789);
		when(captain.getName()).thenReturn("Holgart");
		when(captain.getWorldLocation()).thenReturn(new WorldPoint(3204, 3205, 0));
		doReturn(LocalPoint.fromScene(4, 5, world)).when(captain).getLocalLocation();
		when(captain.getConvexHull()).thenReturn(new Polygon());
		var actors = world.npcs();
		doAnswer(call -> List.of(captain).iterator()).when(actors).iterator();
		assertSame(captain.getConvexHull(), RouteObjectHighlight.find(client, world, crossing, null).get());
		// A morphing NPC reports its visible ID while the transport table can name its base ID.
		var base = mock(NPCComposition.class);
		when(captain.getComposition()).thenReturn(base);
		when(base.getId()).thenReturn(7789);
		when(captain.getId()).thenReturn(5070);
		assertSame(captain.getConvexHull(), RouteObjectHighlight.find(client, world, crossing, null).get());
		when(captain.getName()).thenReturn("Other sailor");
		assertNull(RouteObjectHighlight.find(client, world, crossing, null));
		when(captain.getName()).thenReturn("Holgart");
		doReturn(LocalPoint.fromScene(11, 11, world)).when(captain).getLocalLocation();
		assertNull(RouteObjectHighlight.find(client, world, crossing, null));
	}

	@Test public void fancyBoxDirectionsCanUseAnOrnateBoxButNeverABasicBox() {
		var box = exit(TELEPORTATION_BOX, PlayerOwnedHouse.LANDING, "Teleport Fancy Jewellery Box 37501", "Warriors' Guild");
		var match = PohScanner.exitObjects(box, 37501, Map.of());
		assertFalse(match.test(ObjectID.POH_JEWELLERY_BOX_1));
		assertTrue(match.test(ObjectID.POH_JEWELLERY_BOX_2));
		assertTrue(match.test(ObjectID.POH_JEWELLERY_BOX_3));
	}

	@Test public void chamberMaterialCanVaryButDestinationMustMatch() {
		var portal = exit(TELEPORTATION_PORTAL_POH, PlayerOwnedHouse.LANDING, "Enter Kharyrll Portal 100", "Kharyrll Portal");
		var match = PohScanner.exitObjects(portal, 100, Map.of(100, "Kharyrll Portal", 101, "Kharyrll Portal", 102, "Lassar Portal"));
		assertTrue(match.test(101));
		assertFalse(match.test(102));
		assertFalse(match.test(ObjectID.POH_NEXUS_PORTAL_3));
	}

	private GameObject gameObject(int plane, int x, int y, int id) {
		var tile = mock(Tile.class);
		GameObject object = mock(GameObject.class);
		when(object.getId()).thenReturn(id);
		doReturn(LocalPoint.fromScene(x, y, world)).when(object).getLocalLocation();
		when(object.getClickbox()).thenReturn(new Polygon());
		when(tile.getGameObjects()).thenReturn(new GameObject[]{object});
		tiles[plane][x][y] = tile;
		return object;
	}

	private void baseScene() {
		when(client.getTopLevelWorldView()).thenReturn(world);
		when(world.getBaseX()).thenReturn(3200);
		when(world.getBaseY()).thenReturn(3200);
		when(world.getSizeX()).thenReturn(12);
		when(world.getSizeY()).thenReturn(12);
		when(world.getScene()).thenReturn(scene);
		when(scene.getTiles()).thenReturn(tiles);
		IndexedObjectSet<NPC> npcs = mock(IndexedObjectSet.class);
		when(npcs.iterator()).thenAnswer(call -> Collections.emptyIterator());
		doReturn(npcs).when(world).npcs();
	}
}
