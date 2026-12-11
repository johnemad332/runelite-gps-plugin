package gps;

import static gps.TravelMessage.*;

import com.google.gson.*;
import java.util.*;
import java.util.regex.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.config.*;
import net.runelite.client.util.Text;

import static gps.ShortestPathPlugin.CONFIG_GROUP;

/** The first station visit ends the setup reminder. Only game messages establish stored quantities. */
@RequiredArgsConstructor final class BalloonLogStorage {
    private static final String SNAPSHOT = "balloonLogSnapshot";
    private static final int[] UNKNOWN = {-1, -1, -1, -1, -1};
    private final ConfigManager profiles;
    private final Gson gson;
    private final Set<Integer> stations;
    private String profile;
    private volatile int[] stored;

    boolean visited() { return stored != null; }

    int[] counts() {
        int[] snapshot = stored;
        return snapshot == null ? UNKNOWN : snapshot;
    }

    Map<Integer, Integer> items() {
        int[] counts = counts();
        Map<Integer, Integer> items = new HashMap<>();
        for (int i = 0; i < counts.length; i++) if (counts[i] > 0) items.put(ITEM_IDS[i], counts[i]);
        return Map.copyOf(items);
    }

    /** Read the new character's snapshot before accepting a visit or a chat update. */
    void restore() {
        String current = profiles.getRSProfileKey();
        if (Objects.equals(profile, current)) return;
        profile = current;
        stored = null;
        if (current == null) return;
        String json = profiles.getRSProfileConfiguration(CONFIG_GROUP, SNAPSHOT);
        if (json != null) {
            try {
                int[] values = gson.fromJson(json, int[].class);
                if (values != null && values.length == TYPE_NAMES.length && Arrays.stream(values).allMatch(n -> n >= -1))
                    stored = values;
            }
            catch (JsonParseException ignored) {
                // The next station visit replaces a malformed snapshot.
            }
        }
        else if (Boolean.TRUE.equals(profiles.getConfiguration(CONFIG_GROUP, "balloonStorageSynced", Boolean.class))) {
            // Old counts were shared by all characters, and default zeroes were indistinguishable
            // from a complete crate report. Only positive counts from an unambiguous profile survive.
            var known = profiles.getRSProfiles();
            if (known.size() != 1 || !current.equals(known.get(0).getKey())) return;
            int[] values = UNKNOWN.clone();
            for (int i = 0; i < values.length; i++) {
                Integer count = profiles.getConfiguration(CONFIG_GROUP, CONFIG_KEYS[i], Integer.class);
                if (count != null && count > 0) values[i] = count;
            }
            save(values);
        }
    }

    void visit(int tile) {
        if (profile == null || visited()) return;
        for (int station : stations) {
            if (WorldPointUtil.distanceBetween(tile, station) <= 5) {
                save(UNKNOWN.clone());
                return;
            }
        }
    }

    private void save(int[] values) {
        stored = values;
        profiles.setRSProfileConfiguration(CONFIG_GROUP, SNAPSHOT, gson.toJson(values));
    }

    /** Config keys per log type, in {logs, oak, willow, yew, magic} order. */
    public static final String[] CONFIG_KEYS = {
        "balloonStoredLogs", "balloonStoredOakLogs", "balloonStoredWillowLogs",
        "balloonStoredYewLogs", "balloonStoredMagicLogs"};

    /** Display names per log type, in the same order as {@link #CONFIG_KEYS}. */
    public static final String[] TYPE_NAMES = {"normal", "oak", "willow", "yew", "magic"};

    /** Item ids per log type (for icons and requirement checks), in {@link #CONFIG_KEYS} order. */
    public static final int[] ITEM_IDS = {
        ItemID.LOGS, ItemID.OAK_LOGS, ItemID.WILLOW_LOGS, ItemID.YEW_LOGS, ItemID.MAGIC_LOGS};

    private static final TravelMessage[] CHANGES = {BALLOON_STORED, BALLOON_LEFT, BALLOON_LAST, BALLOON_NEEDED};

    /**
     * The stored-count updates a chat message implies: config key -> new count. Empty when the
     * message is not a balloon-storage message.
     */
    public static Map<String, Integer> parse(String message) {
        Map<String, Integer> updates = new LinkedHashMap<>();
        Matcher check = BALLOON_CHECK.matcher(message);
        if (check.find()) {
            for (int i = 0; i < CONFIG_KEYS.length; i++)
                updates.put(CONFIG_KEYS[i], Integer.parseInt(check.group(i + 1)));
            return updates;
        }
        for (TravelMessage change : CHANGES) {
            Matcher match = change.matcher(message);
            if (!match.find()) continue;
            String key = keyOf(match.group("type"));
            if (key != null) {
                String count = change == BALLOON_STORED || change == BALLOON_LEFT ? match.group("count") : "0";
                updates.put(key, count == null ? 1 : Integer.parseInt(count));
            }
            break;
        }
        return updates;
    }

    void track(ChatMessageType type, String message) {
        if (!storageChannel(type)) return;
        Map<String, Integer> updates = parse(Text.removeTags(message));
        if (updates.isEmpty()) return;
        restore();
        if (profile == null) return;
        int[] values = counts().clone();
        for (int i = 0; i < values.length; i++) values[i] = updates.getOrDefault(CONFIG_KEYS[i], values[i]);
        if (!Arrays.equals(stored, values)) save(values);
    }

    static boolean empty(int[] counts) { return Arrays.stream(counts).allMatch(count -> count == 0); }

    private static String keyOf(String type) {
        if (type.equals("Logs") || type.equals("regular")) return CONFIG_KEYS[0];
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            String name = TYPE_NAMES[i];
            if (name.equals(type) || (i > 0 && type.equals(Character.toUpperCase(name.charAt(0)) + name.substring(1) + " logs")))
                return CONFIG_KEYS[i];
        }
        return null;
    }
}
