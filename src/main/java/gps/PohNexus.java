package gps;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.util.Text;
import static gps.transport.parser.TsvParser.slotVarbits;

/** The personal slot order and destination names used by the game's nexus menu. */
final class PohNexus {
    private static final int DESTINATION_STRUCTS = 1377;
    private static final int DESTINATION_NAME = 660;
    private static final Pattern MENU_SHORTCUT = Pattern.compile("^[A-Za-z0-9]\\s*:\\s*");
    // Pairs in menu order: the player's permanent slot and the open house's temporary slot.
    private static final int[][] SLOTS = slotVarbits("/poh/nexus-slots.tsv");

    static boolean menuOpen(Client client) {
        var menu = client.getWidget(InterfaceID.TelenexusTeleport.UNIVERSE);
        return menu != null && !menu.isHidden();
    }

    /** The game renders installed and bonus menu rows in separate lists (client script 2674). */
    static List<String> visibleEntries(Client client, int component) {
        Widget group = client.getWidget(component);
        if (group == null || group.isHidden()) return List.of();
        Widget[] rows = group.getDynamicChildren();
        if (rows == null) return List.of();
        List<String> names = new ArrayList<>();
        for (Widget row : rows) {
            if (row == null || row.isHidden()) continue;
            String text = row.getText();
            if (text == null) continue;
            String name = menuName(text);
            if (!name.isEmpty()) names.add(name);
        }
        return List.copyOf(names);
    }

    static String menuName(String text) {
        String label = Text.removeTags(text).replace('\u00a0', ' ').trim();
        return MENU_SHORTCUT.matcher(label).replaceFirst("");
    }

    /** A different open teleport menu is positive evidence of a guest house. Closed menus can retain stale values. */
    static boolean differentOpenMenu(Client client) {
        if (!menuOpen(client)) return false;
        for (int[] slot : SLOTS)
            if (client.getVarbitValue(slot[0]) != client.getVarbitValue(slot[1])) return true;
        return false;
    }

    static java.util.Set<Integer> openHouseSlots(Client client) {
        var ids = new java.util.HashSet<Integer>();
        for (int[] slot : SLOTS) {
            int value = client.getVarbitValue(slot[1]);
            if (value > 0) ids.add(value);
        }
        return ids;
    }

    final List<String> destinations;
    final String shortcut;

    PohNexus(Client client) {
        var entries = client.getEnum(DESTINATION_STRUCTS);
        int selected = client.getVarbitValue(VarbitID.POH_NEXUS_LEFT_CLICK);
        int shortcutId = selected > 0 && entries != null ? entries.getIntValue(selected) : -1;
        String selectedName = null;
        List<String> names = new ArrayList<>();
        for (int[] slot : SLOTS) {
            int key = client.getVarbitValue(slot[0]);
            if (key == 0) continue;
            int id = entries == null ? -1 : entries.getIntValue(key);
            var entry = id > 0 ? client.getStructComposition(id) : null;
            String name = entry == null ? null : entry.getStringValue(DESTINATION_NAME);
            names.add(name == null || name.isEmpty() ? "Destination " + key : name);
            if (key == selected) selectedName = name;
            // Param 679 points from an installed destination to its alternate, e.g. Camelot to Seers'.
            else if (shortcutId > 0 && entry != null && entry.getIntValue(679) == shortcutId) {
                var alternate = client.getStructComposition(shortcutId);
                if (alternate != null) selectedName = alternate.getStringValue(DESTINATION_NAME);
            }
        }
        destinations = List.copyOf(names);
        shortcut = selectedName == null || selectedName.isEmpty() ? null : selectedName;
    }
}
