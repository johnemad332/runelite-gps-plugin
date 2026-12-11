package gps;

import java.util.*;
import java.util.stream.Collectors;
import net.runelite.api.Client;

import static gps.transport.parser.TsvParser.resourceRows;

/**
 * The game's boat-location registry: SAILING_BOAT_N_PORT varbit values joined to this
 * plugin's mooring tiles (shipped sailing-ports.tsv, ids adapted from the 'Dude, Where's
 * My Boat?' hub plugin). A port may span several moorings; the first is the primary
 * (teleport landing) berth. Special values: 254 = capsized, 255 = bottled — no mooring.
 */
public final class SailingPorts {
    public static final int PORT_CAPSIZED = 254;
    public static final int PORT_BOTTLED = 255;

    /** The per-boat fields used by both the berth display and the route planner. */
    public static final class BoatSlot {
        public static final List<BoatSlot> ALL = resourceRows("/sailing-boat-slots.tsv").stream()
            .map(BoatSlot::new).collect(Collectors.toUnmodifiableList());
        static final Set<Integer> TRACKED = ALL.stream().flatMapToInt(slot -> Arrays.stream(slot.fields))
            .boxed().collect(Collectors.toUnmodifiableSet());

        final int number;
        private final int[] fields;

        private BoatSlot(String[] row) {
            number = Integer.parseInt(row[0]);
            fields = Arrays.stream(row, 1, row.length).mapToInt(Integer::parseInt).toArray();
        }

        // A named boat still belongs to the player when the owned flag lags, even in port 0.
        public boolean owned(Client client) { return client.getVarbitValue(fields[0]) > 0 || namePart(client, 1) > 0; }

        public int port(Client client) { return client.getVarbitValue(fields[1]); }

        int namePart(Client client, int part) { return client.getVarbitValue(fields[2 + part]); }

        public int focus(Client client) { return client.getVarbitValue(fields[6]); }

        BoatHull hull(Client client) { return BoatHull.fromVarbit(client.getVarbitValue(fields[5])); }
    }

    private static final Map<Integer, String> names = new HashMap<>(Map.of(PORT_CAPSIZED, "capsized", PORT_BOTTLED, "in a bottle"));
    /** Packed mooring land tiles per port id; first entry is the primary berth. */
    private static final Map<Integer, List<Integer>> moorings = new HashMap<>();

    private SailingPorts() { }

    static {
        try {
            for (String[] fields : resourceRows("/sailing-ports.tsv")) {
                if (fields.length < 4) continue;
                int id = Integer.parseInt(fields[0]);
                names.putIfAbsent(id, fields[1].trim());
                moorings.computeIfAbsent(id, k -> new ArrayList<>()).add(WorldPointUtil.packWorldPoint(
                    Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), 0));
            }
        }
        catch (RuntimeException e) {
            // A missing registry only disables boat-location awareness, never routing.
        }
    }

    /** Packed mooring land tiles of the port, empty for capsized/bottled/unknown ids. */
    public static List<Integer> portMoorings(int portId) { return moorings.getOrDefault(portId, List.of()); }

    /** Display name for a port id; capsized/bottled and unknown ids get honest fallbacks. */
    public static String portName(int portId) {
        return names.getOrDefault(portId, "port " + portId);
    }
}
