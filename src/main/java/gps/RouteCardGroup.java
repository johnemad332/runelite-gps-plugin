package gps;

import java.util.*;
import java.util.function.ToIntFunction;
import lombok.RequiredArgsConstructor;
import static gps.transport.TransportType.*;

/** One sidebar card. Both original routes remain selectable when a spell and tablet share the trip. */
@RequiredArgsConstructor final class RouteCardGroup {
    final RouteOption first;
    String label;
    RouteOption alternate;
    int methodIndex;

    boolean contains(RouteOption route) { return route != null && (route == first || route == alternate); }

    static List<RouteCardGroup> of(List<RouteOption> routes, Map<TeleportMethod, MethodAvailability> unavailable,
        ToIntFunction<RouteOption> preference) {
        List<RouteCardGroup> cards = new ArrayList<>();
        nextRoute: for (var next : routes) {
            for (var card : cards) if (card.pair(next, unavailable, preference)) continue nextRoute;
            cards.add(new RouteCardGroup(next));
        }
        return cards;
    }

    // Keep method IDs (including redirects, side of the house and port) unchanged in saved choices.
    private static final Map<String, String[]> PAIRS = new HashMap<>();
    static {
        for (var row : gps.transport.parser.TsvParser.resourceRows("/teleport-pairs.tsv")) PAIRS.put(row[0], row);
    }

    static String commonLabel(TeleportMethod a, TeleportMethod b) {
        if (a.getDestination() != b.getDestination()) return null;
        if (a.getType() == TELEPORTATION_SPELL && b.getType() == TELEPORTATION_ITEM) return commonLabel(b, a);
        if (a.getType() != TELEPORTATION_ITEM || b.getType() != TELEPORTATION_SPELL) return null;
        var row = PAIRS.get(a.getDisplayInfo());
        return row != null && row[1].equals(b.getDisplayInfo()) ? row[2] : null;
    }

    boolean pair(RouteOption next, Map<TeleportMethod, MethodAvailability> unavailable, ToIntFunction<RouteOption> preference) {
        var methods = first.getMethods();
        if (alternate != null || first.isRoundTrip() || next.isRoundTrip() || methods.size() != next.getMethods().size()
            || first.isViaBank() != next.isViaBank() || first.isUsableNow() != next.isUsableNow() || first.isOncePacked() != next.isOncePacked()
            || !first.getBankTransports().equals(next.getBankTransports())) return false;
        String name = null;
        int index = -1;
        for (int i = 0; i < methods.size(); i++) {
            var a = methods.get(i);
            var b = next.getMethods().get(i);
            int edge = first.methodEdgeAt(i);
            if (edge < 0 || edge != next.methodEdgeAt(i) || first.getBankMethods().contains(a) != next.getBankMethods().contains(b)) return false;
            if (a.equals(b)) {
                // Keep the exact transport variant (charges, requirements, note) on every shared leg.
                if (first.getPath().get(edge).getTransport() != next.getPath().get(edge).getTransport()) return false;
            }
            else {
                name = commonLabel(a, b);
                if (index >= 0 || name == null || unavailable.get(a) != unavailable.get(b)) return false;
                index = i;
            }
        }
        if (index < 0 || preference.applyAsInt(first) != preference.applyAsInt(next) || !first.sameItinerary(next)) return false;
        alternate = next;
        methodIndex = index;
        label = name;
        return true;
    }
}
