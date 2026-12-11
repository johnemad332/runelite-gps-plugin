package gps;

import java.util.ResourceBundle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.api.ChatMessageType;

/** English game messages that establish stored supplies or charges. Patterns compile once. */
enum TravelMessage {
    AXE_STORED, AXE_WITHDRAWN, BALLOON_CHECK, BALLOON_STORED, BALLOON_LEFT, BALLOON_LAST, BALLOON_NEEDED,
    WHISTLE_CHARGES, BOOK_CHARGES, BOOK_ONE, BOOK_EMPTY;

    private final Pattern pattern = Pattern.compile(ResourceBundle.getBundle("gps.travel-messages").getString(name()));

    Matcher matcher(String text) { return pattern.matcher(text); }

    static boolean storageChannel(ChatMessageType type) {
        return type == ChatMessageType.GAMEMESSAGE || type == ChatMessageType.SPAM || type == ChatMessageType.MESBOX;
    }
}
