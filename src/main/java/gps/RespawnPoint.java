package gps;

import java.util.Map;
import java.util.function.IntUnaryOperator;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID.ChatLeft;
import net.runelite.client.util.Text;
import static gps.transport.parser.TsvParser.resourceIndex;

/** The six transmitted flags are selections. Prifddinas and Lumbridge both clear every flag. */
public final class RespawnPoint {
    public static final String PRIFDDINAS = "Prifddinas", LUMBRIDGE = "Lumbridge";
    private static final Map<String, Integer> FLAGS = resourceIndex("/respawn-points.tsv", row -> Integer.valueOf(row[1]));

    public static boolean isFlag(int varbit) { return FLAGS.containsValue(varbit); }

    public static String selected(IntUnaryOperator value, boolean prifUnlocked, String confirmed) {
        String selected = null;
        for (var flag : FLAGS.entrySet()) {
            if (value.applyAsInt(flag.getValue()) != 1) continue;
            if (selected != null) return null;
            selected = flag.getKey();
        }
        return selected != null ? selected : prifUnlocked ? confirmed : LUMBRIDGE;
    }

    /** Crefydd confirms the selected spawn, or offers to switch away from it. */
    static String dialogue(Client client) {
        var name = client.getWidget(ChatLeft.NAME);
        if (name == null || name.isHidden() || !"Crefydd".equals(name.getText())) return null;
        var message = client.getWidget(ChatLeft.TEXT);
        if (message == null || message.isHidden() || message.getText() == null) return null;
        String text = Text.removeTags(message.getText().replace("<br>", " "));
        if (text.endsWith("you will respawn in Prifddinas.") || text.endsWith("revert your respawn point to Lumbridge.")) return PRIFDDINAS;
        if (text.endsWith("you will respawn in Lumbridge.")) return LUMBRIDGE;
        return null;
    }
}
