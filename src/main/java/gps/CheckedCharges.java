package gps;

import static gps.TravelMessage.*;

import java.util.*;
import java.util.regex.*;
import net.runelite.api.*;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.util.Text;
import static net.runelite.api.gameval.ItemID.*;

/** Session-local measurements. Each belongs to a particular carried copy, never to every copy of its item ID. */
public final class CheckedCharges {
    private final Map<Integer, Integer> slots = new HashMap<>();
    private Map<Integer, Integer> counts = Map.of();
    private int pendingId, deadline;

    public static boolean whistle(int id) {
        return id == HG_QUETZALWHISTLE_BASIC || id == HG_QUETZALWHISTLE_ENHANCED || id == HG_QUETZALWHISTLE_PERFECTED;
    }

    public static boolean tracked(int id) { return whistle(id) || id == CHRONICLE; }

    Map<Integer, Integer> counts() { return counts; }

    void reset() {
        counts = Map.of();
        slots.clear();
        pendingId = 0;
    }

    void operation(int id, String action, int tick) {
        if (!tracked(id)) return;
        pendingId = 0;
        if (id == CHRONICLE && action.equalsIgnoreCase("Teleport") && counts.getOrDefault(id, 0) > 0) set(id, -1);
        if (action.equalsIgnoreCase("Check") || action.equalsIgnoreCase("Check charges")
            || (id == CHRONICLE && action.equalsIgnoreCase("Teleport"))) {
            pendingId = id;
            deadline = tick + 6;
        }
    }

    void message(Client client, ChatMessage event) {
        if (pendingId == 0 || client.getTickCount() > deadline || (event.getType() != ChatMessageType.GAMEMESSAGE
            && event.getType() != ChatMessageType.SPAM)) return;
        String text = Text.removeTags(event.getMessage());
        int count = reported(pendingId, text);
        if (count < 0 || BankSnapshotService.isOpen(client)) return;
        int slot = slot(client, pendingId);
        if (slot < 0) return;
        slots.put(pendingId, slot);
        set(pendingId, count);
        pendingId = 0;
    }

    private static int reported(int id, String text) {
        if (id == CHRONICLE) {
            if (BOOK_ONE.matcher(text).matches()) return 1;
            if (BOOK_EMPTY.matcher(text).matches()) return 0;
        }
        Matcher match = (id == CHRONICLE ? BOOK_CHARGES : WHISTLE_CHARGES).matcher(text);
        if (!match.matches()) return -1;
        String value = match.group(1);
        return value.equals("no") ? 0 : value.equals("one") ? 1 : Integer.parseInt(value);
    }

    void itemsChanged(Client client) {
        pendingId = 0;
        for (int id : counts.keySet()) if (slot(client, id) != slots.get(id)) set(id, -1);
    }

    private static int slot(Client client, int id) {
        int found = -1;
        for (int containerId : new int[]{InventoryID.INV, InventoryID.WORN}) {
            ItemContainer container = client.getItemContainer(containerId);
            if (container == null) continue;
            Item[] items = container.getItems();
            for (int i = 0; i < items.length; i++) {
                Item item = items[i];
                if (item == null) continue;
                int itemId = item.getId();
                if (id == itemId) {
                    if (found >= 0 || item.getQuantity() != 1) return -1;
                    found = (containerId << 16) | i;
                }
                else if (whistle(id) && (whistle(itemId) || itemId == HG_QUETZALWHISTLE_PERFECTED_INFINITE)) return -1;
            }
        }
        return found;
    }

    void whistleUsed() {
        for (var entry : counts.entrySet()) {
            if (whistle(entry.getKey()) && entry.getValue() > 0) set(entry.getKey(), entry.getValue() - 1);
        }
    }

    private void set(int id, int count) {
        if (Objects.equals(counts.get(id), count)) return;
        var next = new HashMap<>(counts);
        if (count < 0) next.remove(id);
        else next.put(id, count);
        counts = Map.copyOf(next);
    }
}
