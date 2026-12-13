package gps;

import java.util.*;
import java.util.function.ToIntFunction;
import lombok.RequiredArgsConstructor;
import static gps.transport.TransportType.*;
import static gps.transport.parser.FieldParser.POINT;

/** One sidebar card. Both original routes remain selectable when a spell and tablet share the trip. */
@RequiredArgsConstructor final class RouteCardGroup {
    final RouteOption first;
    String label;
    RouteOption alternate;
    int methodIndex;
    boolean separateTimes;

    boolean contains(RouteOption route) { return route != null && (route == first || route == alternate); }

    static List<RouteCardGroup> of(List<RouteOption> routes, Map<TeleportMethod, MethodAvailability> unavailable,
        ToIntFunction<RouteOption> preference) {
        var cards = new ArrayList<RouteCardGroup>();
        nextRoute: for (var next : routes) {
            for (var card : cards) if (card.pair(next, unavailable, preference)) continue nextRoute;
            cards.add(new RouteCardGroup(next));
        }
        return cards;
    }

    // Keep method IDs (including redirects, side of the house and port) unchanged in saved choices.
    private static final Map<String, String[]> PAIRS = gps.transport.parser.TsvParser.resourceIndex("/teleport-pairs.tsv", row -> row);

    static String commonLabel(TeleportMethod a, TeleportMethod b, int left, int right) {
        if (a.getType() == TELEPORTATION_SPELL && b.getType() == TELEPORTATION_ITEM) return commonLabel(b, a, right, left);
        if (a.getType() != TELEPORTATION_ITEM || b.getType() != TELEPORTATION_SPELL) return null;
        var row = PAIRS.get(a.getDisplayInfo());
        if (row == null || !row[1].equals(b.getDisplayInfo())) return null;
        if (row.length > 3 ? left != 4 || !row[3].equals(String.valueOf(right)) : left != right) return null;
        return (row.length > 4 ? a.getDestination() == POINT.parse(row[4]) && b.getDestination() == POINT.parse(row[5])
            : a.getDestination() == b.getDestination()) ? row[2] : null;
    }

    List<RouteOption> variants() { return alternate == null ? List.of(first) : List.of(first, alternate); }

    String time(RouteOption route) {
        return separateTimes ? String.format(Locale.ROOT, "%.1fs", route.getRawCost() * gps.pathfinder.CostUnits.SECONDS_PER_UNIT)
            : RouteDirections.formatDuration(route.etaSeconds());
    }

    boolean pair(RouteOption next, Map<TeleportMethod, MethodAvailability> unavailable, ToIntFunction<RouteOption> preference) {
        var methods = first.getMethods();
        if (alternate != null || first.isRoundTrip() || methods.size() != next.getMethods().size()
            || methods.size() != first.getMethodDurations().size() || methods.size() != next.getMethodDurations().size()
            || first.isViaBank() != next.isViaBank() || first.isUsableNow() != next.isUsableNow() || first.isOncePacked() != next.isOncePacked()
            || !first.getBankTransports().equals(next.getBankTransports())) return false;
        String name = null;
        int index = -1, delta = 0;
        for (int i = 0; i < methods.size(); i++) {
            var a = methods.get(i);
            var b = next.getMethods().get(i);
            int edge = first.methodEdgeAt(i);
            int other = next.methodEdgeAt(i);
            if (edge < 0 || other < 0 || other - edge != (index < 0 ? 0 : next.getPath().size() - first.getPath().size())
                || first.getBankMethods().contains(a) != next.getBankMethods().contains(b)) return false;
            int left = first.getMethodDurations().get(i), right = next.getMethodDurations().get(i);
            if (a.equals(b)) {
                if (left != right) return false;
            }
            else {
                name = commonLabel(a, b, left, right);
                if (index >= 0 || name == null || unavailable.get(a) != unavailable.get(b)) return false;
                delta = gps.pathfinder.CostUnits.fromTicks(right - left);
                index = i;
            }
        }
        if (index < 0 || preference.applyAsInt(first) != preference.applyAsInt(next)
            || !first.sameItinerary(next, index, delta)) return false;
        alternate = next;
        methodIndex = index;
        separateTimes = first.getRawCost() != next.getRawCost();
        label = name;
        return true;
    }
}
