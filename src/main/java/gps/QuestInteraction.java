package gps;

import gps.transport.Transport;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.client.util.Text;

import static gps.WorldPointUtil.*;

/**
 * Evidence for the next interaction, sampled on the client thread. Quest Helper
 * sends a tile without saying which action or object the step requires.
 * Never turn an arbitrary nearby portal into a shortcut to a quest target.
 */
@RequiredArgsConstructor final class QuestInteraction {
    static final String FOLLOW = "Follow Quest Helper here";
    private static final Pattern TRAVEL = Pattern.compile(
        "\\b(stairs?|staircases?|stairways?|ladders?|trapdoors?|doors?|gates?|portals?|entrances?|"
            + "exits?|passageways?|passages?|tunnels?|caves?|holes?|manholes?|hatches?|crevices?|gaps?)\\b");
    private static final Pattern STAIRS = Pattern.compile("\\b(stairs?|staircases?|stairways?|ladders?)\\b");
    private static final Pattern CROSSING = Pattern.compile("\\b(doors?|gates?|passages?|passageways?|gaps?|crevices?|tunnels?)\\b");
    private static final Set<String> ACTIONS = Set.of("enter", "exit", "leave", "open", "climb", "climb up",
        "climb down", "climb into", "climb through", "go up", "go down", "descend", "ascend", "pass",
        "pass through", "step through", "walk through", "go through", "squeeze through", "jump down",
        "walk up", "walk down", "exit through", "crawl through", "crawl", "top floor", "bottom floor", "teleport");

    final boolean direct;
    final int landing;
    final String hint;
    private final int objectId;
    private final String name;

    private QuestInteraction(boolean direct, int landing, String hint) {
        this(direct, landing, hint, -1, "");
    }

    private static String normalize(String text) {
        return text == null ? "" : Text.removeTags(text).strip().replace('-', ' ').toLowerCase(Locale.ROOT);
    }

    /** A route can disambiguate a two-way ladder. A single-point message cannot. */
    private static String instruction(String name, String[] actions, String planned) {
        name = normalize(name);
        if (!TRAVEL.matcher(name).find()) return null;
        Set<String> choices = new HashSet<>();
        if (actions != null) for (String action : actions) {
            String verb = normalize(action);
            if (!verb.isEmpty() && !"examine".equals(verb)) choices.add(verb);
        }
        String verb;
        if (planned != null) {
            verb = normalize(planned);
            if (!choices.contains(verb)) return FOLLOW;
        }
        else {
            if (Collections.disjoint(choices, ACTIONS)) return null;
            if (choices.size() != 1) return FOLLOW;
            verb = choices.iterator().next();
        }
        if (!ACTIONS.contains(verb)) return FOLLOW;
        String label = Character.toUpperCase(verb.charAt(0)) + verb.substring(1) + " " + name;
        return label.length() <= 36 ? label : FOLLOW;
    }

    static QuestInteraction find(Client client, int here, int goal, RouteOption route, int progress, int radius) {
        var view = client.getTopLevelWorldView();
        if (view == null || goal == UNDEFINED || view.isInstance() && view.getInstanceTemplateChunks() == null) return null;
        var floor = SceneObjects.floor(view, view.getPlane());
        if (floor == null) return null;
        // Follow the selected, reachable itinerary. Its departure and landing are
        // already subject to unlocks, item availability and route preferences.
        if (route != null && route.isReached()) {
            var row = RouteObjectHighlight.nextDeparture(route, progress);
            if (row != null && row.getOrigin() != UNDEFINED && distanceBetween(here, row.getOrigin()) <= 1) {
                var interaction = mapped(client, floor, row);
                if (interaction != null) return interaction;
            }
        }

        int distance = distanceBetween(here, goal);
        if (distance > Math.max(2, radius)) return null;
        // For a direct request only examine the original target's footprint,
        // never a neighbour in the expanded walkable ring.
        var points = toLocalInstance(client, goal);
        if (points.size() > 1) return new QuestInteraction(true, UNDEFINED, distance <= 1 ? FOLLOW : null);
        if (points.isEmpty()) return null;
        var point = toLocalPoint(client, points.get(0));
        if (point == null) return null;
        var tile = SceneObjects.tile(floor, point.getSceneX(), point.getSceneY());
        if (tile == null) return null;
        Map<TileObject, QuestInteraction> candidates = new IdentityHashMap<>();
        SceneObjects.visit(tile, object -> {
            var def = definition(client, object);
            if (def == null) return;
            String hint = instruction(def.getName(), def.getActions(), null);
            if (hint != null) candidates.put(object, new QuestInteraction(true, UNDEFINED,
                distance <= 1 ? hint : null, object.getId(), normalize(def.getName())));
        });
        if (candidates.isEmpty()) return null;
        if (candidates.size() != 1) return new QuestInteraction(true, UNDEFINED, distance <= 1 ? FOLLOW : null);
        if (distance <= 1 && view.npcs() != null) {
            for (var npc : view.npcs()) {
                var at = npc.getLocalLocation();
                if (at != null && at.getSceneX() == point.getSceneX() && at.getSceneY() == point.getSceneY())
                    return new QuestInteraction(true, UNDEFINED, FOLLOW);
            }
        }
        return candidates.values().iterator().next();
    }

    boolean stairs() { return STAIRS.matcher(name).find(); }

    boolean crossing() { return CROSSING.matcher(name).find(); }

    // Observe the player's own choice. A click by itself is never evidence of success.
    boolean clicked(Client client, int goal, MenuOptionClicked event) {
        if (!direct || objectId < 0 || event.getMenuEntry() == null || event.getMenuAction() == null
            || event.getId() != objectId || event.getMenuEntry().getWorldViewId() != WorldView.TOPLEVEL) return false;
        switch (event.getMenuAction()) {
            case GAME_OBJECT_FIRST_OPTION:
            case GAME_OBJECT_SECOND_OPTION:
            case GAME_OBJECT_THIRD_OPTION:
            case GAME_OBJECT_FOURTH_OPTION:
            case GAME_OBJECT_FIFTH_OPTION:
                break;
            default:
                return false;
        }
        String verb = normalize(event.getMenuOption());
        if (!ACTIONS.contains(verb) || hint != null && !FOLLOW.equals(hint) && !normalize(hint).equals(verb + " " + name))
            return false;
        var point = local(client, goal);
        return point != null && point.getSceneX() == event.getParam0() && point.getSceneY() == event.getParam1();
    }

    boolean opened(Client client, int goal) {
        if (!name.matches("(.* )?(door|gate)")) return false;
        var point = local(client, goal);
        if (point == null) return false;
        var view = client.getTopLevelWorldView();
        var tile = SceneObjects.tile(SceneObjects.floor(view, view.getPlane()), point.getSceneX(), point.getSceneY());
        var matches = new ArrayList<ObjectComposition>();
        SceneObjects.visit(tile, object -> {
            var def = definition(client, object);
            if (def != null && name.equals(normalize(def.getName()))) matches.add(def);
        });
        if (matches.size() != 1) return false;
        var actions = matches.get(0).getActions();
        if (actions == null) return false;
        boolean canClose = false;
        for (String action : actions) {
            String verb = normalize(action);
            if (ACTIONS.contains(verb)) return false;
            if ("close".equals(verb)) canClose = true;
        }
        return canClose;
    }

    private static ObjectComposition definition(Client client, TileObject object) {
        var def = client.getObjectDefinition(object.getId());
        return def != null && def.getImpostorIds() != null ? def.getImpostor() : def;
    }

    private static LocalPoint local(Client client, int tile) {
        var view = client.getTopLevelWorldView();
        if (view == null || view.isInstance() && view.getInstanceTemplateChunks() == null) return null;
        var points = toLocalInstance(client, tile);
        // Repeated template chunks may describe different copies of the room.
        return points.size() == 1 ? toLocalPoint(client, points.get(0)) : null;
    }

    private static QuestInteraction mapped(Client client, Tile[][] floor, Transport row) {
        var text = RouteDirections.objectText(row);
        if (text == null || !TRAVEL.matcher(normalize(text)).find()) return null;
        int separator = text.indexOf(' ');
        if (separator < 0) return null;
        String verb = text.substring(0, separator);
        if (!ACTIONS.contains(normalize(verb))) return null;
        var origin = local(client, row.getOrigin());
        if (origin == null) return new QuestInteraction(false, row.getDestination(), FOLLOW);
        String name = normalize(text.substring(separator + 1));
        Integer id = row.objectId();
        Map<TileObject, String> matches = new IdentityHashMap<>();
        // A multi-tile staircase can occur on several tiles. Count it once.
        int radius = id == null ? 1 : 2;
        for (int dx = -radius; dx <= radius; ++dx) {
            for (int dy = -radius; dy <= radius; ++dy) {
                var tile = SceneObjects.tile(floor, origin.getSceneX() + dx, origin.getSceneY() + dy);
                SceneObjects.visit(tile, object -> {
                    var def = definition(client, object);
                    if (def == null || id != null && id != object.getId() && id != def.getId()) return;
                    if (!name.equals(normalize(def.getName()))) return;
                    matches.put(object, instruction(name, def.getActions(), verb));
                });
            }
        }
        String hint = matches.size() == 1 ? matches.values().iterator().next() : FOLLOW;
        return new QuestInteraction(false, row.getDestination(), hint);
    }
}
