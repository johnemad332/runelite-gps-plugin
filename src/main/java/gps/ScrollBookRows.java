package gps;

import java.util.*;
import static gps.transport.parser.TsvParser.resourceRows;
import java.util.regex.Pattern;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;

import static gps.transport.TransportType.TELEPORTATION_ITEM;

final class ScrollBookRows {
    private static final Map<String, Integer> BUTTONS = new HashMap<>();
    static final Set<Integer> COUNTERS = new HashSet<>();
    static {
        for (String[] row : resourceRows("/scroll-book.tsv")) {
            BUTTONS.put(row[0], Integer.parseInt(row[1]));
            COUNTERS.add(Integer.parseInt(row[2]));
        }
    }
    private static final Pattern POSITIVE_COUNT = Pattern.compile("[1-9][0-9]*");

    static Widget target(Client client, TeleportMethod method) {
        if (method == null || method.getType() != TELEPORTATION_ITEM) return null;
        Integer button = BUTTONS.get(method.getDisplayInfo());
        if (button == null) return null;
        Widget book = client.getWidget(InterfaceID.Bookofscrolls.CONTENTS);
        if (book == null || book.isHidden()) return null;
        for (Widget entry : book.getStaticChildren()) {
            if (entry.isHidden() || entry.getId() != button) continue;
            String[] actions = entry.getActions();
            if (actions == null || !Arrays.asList(actions).contains("Activate")) continue;
            // The game paints a numeric count even for the selected default and an empty slot.
            for (Widget child : entry.getStaticChildren()) {
                String text = child.getText();
                if (!child.isHidden() && text != null && POSITIVE_COUNT.matcher(text).matches()) return entry;
            }
        }
        return null;
    }
}
