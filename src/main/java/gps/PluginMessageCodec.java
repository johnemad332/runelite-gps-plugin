package gps;

import static gps.WorldPointUtil.*;
import gps.pathfinder.*;
import gps.transport.*;
import java.util.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.coords.*;

/**
 * The plugin-message wire format (plan step L8, out of the plugin class): what other plugins
 * send GPS ("path" with a start, a target or targets, an optional config override and an optional
 * source; "clear") and what GPS publishes back (the displayed route's transports). Pure parsing
 * and encoding; the plugin keeps the actions. Both the current namespace and the pre-fork one
 * are honoured so older integrations keep working.
 */
final class PluginMessageCodec {
    static final String NAMESPACE = "gps";
    static final String NAMESPACE_LEGACY = "shortestpath";
    static final String ACTION_PATH = "path";
    static final String ACTION_CLEAR = "clear";
    static final String ACTION_TRANSPORTS = "transports";
    static final String KEY_START = "start";
    static final String KEY_TARGET = "target";
    static final String KEY_CONFIG_OVERRIDE = "config";
    static final String KEY_SOURCE = "source";
    /** PluginMessage does not identify its sender; this is all GPS can say without a "source". */
    static final String DEFAULT_SOURCE = "another plugin";

    /** A parsed "path" request. */
    @RequiredArgsConstructor static final class PathRequest {
        /** The packed start, or {@link WorldPointUtil#UNDEFINED} for "where the player stands". */
        final int start;
        /** The packed targets; empty means "keep the current destination". */
        final Set<Integer> targets;
        /** The attribution shown in the GPS header. */
        final String source;
    }

    static boolean isOurs(String namespace) {
        return NAMESPACE.equals(namespace) || NAMESPACE_LEGACY.equals(namespace);
    }

    /** The config override carried by the message, or an empty map when there is none. */
    @SuppressWarnings("unchecked") static Map<String, Object> configOverrideOf(Map<String, Object> data) {
        var override = data.get(KEY_CONFIG_OVERRIDE);
        return override instanceof Map<?, ?> ? (Map<String, Object>) override : Map.of();
    }

    /**
     * Parses a "path" request. Null when the message carries neither a start nor a target (an
     * override-only message), or a target that is not a world point (an integer that is the
     * undefined sentinel, or a set holding one): the request is dropped whole, never half-applied.
     * A target of an unknown type counts as no target.
     */
    static PathRequest parsePath(Map<String, Object> data) {
        var from = data.get(KEY_START);
        var end = data.get(KEY_TARGET);
        if (from == null && end == null) return null;
        int start = packed(from);

        var targets = new HashSet<Integer>();
        Collection<?> requested = end instanceof Set<?> ? (Set<?>) end
            : end instanceof Integer || end instanceof WorldPoint ? List.of(end) : List.of();
        for (var target : requested) {
            int tile = packed(target);
            if (tile == UNDEFINED) return null;
            targets.add(tile);
        }

        var name = data.get(KEY_SOURCE);
        String source = name instanceof String && !((String) name).isEmpty() ? (String) name : DEFAULT_SOURCE;
        return new PathRequest(start, targets, source);
    }

    private static int packed(Object value) {
        if (value instanceof Integer) return (Integer) value;
        if (value instanceof WorldPoint) return packWorldPoint((WorldPoint) value);
        return UNDEFINED;
    }

    /**
     * The "transports" payload for a displayed path: one entry per transport edge, as parallel
     * lists of origins, destinations, object infos and display infos (the shape older consumers
     * expect). {@code transportsForEdge} resolves the transports a path edge rides.
     */
    static Map<String, Object> encodeTransports(List<PathStep> path,
        BiFunction<PathStep, PathStep, ? extends Iterable<Transport>> transportsForEdge) {
        var origins = new ArrayList<WorldPoint>();
        var destinations = new ArrayList<WorldPoint>();
        var objectInfos = new ArrayList<String>();
        var displayInfos = new ArrayList<String>();
        for (int i = 1; i < path.size(); i++) {
            var from = path.get(i - 1);
            var to = path.get(i);
            for (var transport : transportsForEdge.apply(from, to)) {
                origins.add(unpackWorldPoint(from.getPackedPosition()));
                destinations.add(unpackWorldPoint(to.getPackedPosition()));
                objectInfos.add(transport.getObjectInfo());
                displayInfos.add(transport.getDisplayInfo());
            }
        }
        return Map.of("origin", origins, "destination", destinations, "objectInfo", objectInfos, "displayInfo", displayInfos);
    }
}
