package gps;

import gps.pathfinder.PathStep;
import gps.transport.Transport;
import java.awt.*;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.util.Text;

/** Finds the active departure in the loaded scene. Only projection needs to run each frame. */
final class RouteObjectHighlight {
    private int tick = -1, progress = -1, plane = -1;
    private RouteOption route;
    private WorldView view;
    private Supplier<Shape> outline;

    void draw(Graphics2D graphics, Client client, ShortestPathPlugin plugin) {
        RouteOption current = plugin.getDisplayedRoute();
        WorldView world = client.getTopLevelWorldView();
        if (current == null || world == null || client.getGameState() != GameState.LOGGED_IN) {
            route = null;
            outline = null;
            return;
        }
        if (BankSnapshotService.isOpen(client) || QuestInteraction.FOLLOW.equals(plugin.questHint())) return;
        int reached = plugin.displayedRouteProgress();
        if (route != current || view != world || plane != world.getPlane() || progress != reached || tick != client.getTickCount()) {
            route = current;
            view = world;
            progress = reached;
            plane = world.getPlane();
            tick = client.getTickCount();
            Transport action = nextDeparture(current, reached);
            outline = action == null ? null : find(client, world, action, plugin);
        }
        Shape shape = outline == null ? null : outline.get();
        if (shape == null) return;
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(plugin.display().colourRouteItem);
            g.setStroke(new BasicStroke(2));
            g.draw(shape);
        }
        finally {
            g.dispose();
        }
    }

    static Transport nextDeparture(RouteOption route, int reached) {
        List<PathStep> path = route.getPath();
        int end = route.isRoundTrip() && reached < route.getTurnaroundIndex() ? route.getTurnaroundIndex() : path.size() - 1;
        for (int i = Math.max(1, reached + 1); i <= end; i++) {
            PathStep next = path.get(i);
            if (!path.get(i - 1).isBankVisited() && next.isBankVisited()) return null;
            Transport action = next.getTransport();
            if (action != null) return action;
            if (route.methodArrivingAt(i) != null) return null;
        }
        return null;
    }

    static Supplier<Shape> find(Client client, WorldView world, Transport action, ShortestPathPlugin plugin) {
        Integer id = action.objectId();
        String info = action.getObjectInfo();
        if (action.getOrigin() == Transport.UNDEFINED_ORIGIN || info == null || info.isBlank()) return null;
        int plane = world.getPlane();
        Tile[][] floor = SceneObjects.floor(world, plane);
        if (floor == null) return null;
        Best best = new Best();
        boolean hosted = action.getOrigin() == HostedHouse.LANDING;
        if (hosted || PlayerOwnedHouse.isInside(action.getOrigin())) {
            var visit = plugin == null ? null : plugin.hostedHouseVisit();
            if ((visit != null && visit.kind() == HostedHouseVisit.Kind.HOST) != hosted) return null;
            if (id == null || !PlayerOwnedHouse.isHouseScene(world) || client.getLocalPlayer() == null) return null;
            LocalPoint player = client.getLocalPlayer().getLocalLocation();
            Map<Integer, String> portals = plugin.getPathfinderConfig().getPohPortalNames();
            var matches = PohScanner.exitObjects(action, id, portals);
            SceneObjects.visitFloor(floor, object -> {
                if (matches.test(object.getId())) best.object(object, player);
            });
        }
        else {
            PrimitiveIntList origins = WorldPointUtil.toLocalInstance(client, action.getOrigin());
            for (int i = 0; i < origins.size(); i++) {
                LocalPoint origin = WorldPointUtil.toLocalPoint(client, origins.get(i));
                if (origin == null) continue;
                Consumer<TileObject> check = object -> {
                    ObjectComposition def = client.getObjectDefinition(object.getId());
                    if (def == null) return;
                    if (def.getImpostorIds() != null) def = def.getImpostor();
                    if (def == null) return;
                    if (id == null) {
                        // Some mapped stairs and gates carry only an action and a name.
                        String[] actions = def.getActions();
                        if (actions == null) return;
                        for (String verb : actions)
                            if (verb != null && info.equalsIgnoreCase(verb + " " + def.getName())) best.object(object, origin);
                    }
                    else if ((id == object.getId() || id == def.getId()) && named(action, def.getName()))
                        best.object(object, origin);
                };
                int x = origin.getSceneX(), y = origin.getSceneY();
                int radius = id == null ? 1 : 2;
                for (int col = x - radius; col <= x + radius; col++) {
                    for (int row = y - radius; row <= y + radius; row++)
                        SceneObjects.visit(SceneObjects.tile(floor, col, row), check);
                }
                if (id == null) continue;
                for (NPC npc : world.npcs()) {
                    if (npc.getId() != id) {
                        var base = npc.getComposition();
                        if (base == null || base.getId() != id) continue;
                    }
                    if (npc.getWorldLocation().getPlane() != plane || !named(action, npc.getName())) continue;
                    LocalPoint at = npc.getLocalLocation();
                    if (at != null && Math.max(Math.abs(at.getSceneX() - x), Math.abs(at.getSceneY() - y)) <= 3)
                        best.consider(npc, at, origin, npc::getConvexHull);
                }
            }
        }
        return best.shape;
    }

    private static boolean named(Transport action, String name) {
        if (name == null || name.isBlank() || "null".equalsIgnoreCase(name)) return false;
        String info = action.getObjectInfo();
        int end = info.lastIndexOf(' ');
        String expected = " " + Text.removeTags(name);
        return end >= expected.length() && info.regionMatches(true, end - expected.length(), expected, 0, expected.length());
    }

    private static final class Best {
        int distance = Integer.MAX_VALUE;
        Supplier<Shape> shape;
        Object target;

        void object(TileObject object, LocalPoint origin) {
            consider(object, object.getLocalLocation(), origin, () -> {
                Shape face = object.getClickbox();
                return face != null ? face : object.getCanvasTilePoly();
            });
        }

        void consider(Object source, LocalPoint location, LocalPoint origin, Supplier<Shape> candidate) {
            if (location == null || origin == null) return;
            int d = location.distanceTo(origin);
            if (d < distance) {
                distance = d;
                shape = candidate;
                target = source;
            }
            else if (d == distance && target != source) shape = null;
        }
    }
}
