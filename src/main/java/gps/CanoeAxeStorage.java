package gps;

import static gps.TravelMessage.*;

import net.runelite.api.*;
import net.runelite.client.config.*;

/**
 * Any canoe station stores one axe for the player, shared by every station, and a stored axe
 * works without being withdrawn (wiki, Canoe Station). The game shows the storage only in chat,
 * like the balloon log crates (see BalloonLogStorage), so the store and withdraw lines flip the
 * "Axe stored at a canoe station" config flag the canoe rows read; the player can also set it by
 * hand. The lines are provisional until confirmed from the field: an unmatched line changes nothing.
 */
final class CanoeAxeStorage {
    static final String CONFIG_KEY = "canoeAxeStored";

    /** TRUE when the line says an axe was stored, FALSE when withdrawn, null for any other line. */
    static Boolean parse(String message) {
        if (AXE_STORED.matcher(message).find()) return Boolean.TRUE;
        if (AXE_WITHDRAWN.matcher(message).find()) return Boolean.FALSE;
        return null;
    }

    /** Flips the flag from a game line (the game and dialog channels carry these). */
    static void track(ChatMessageType type, String message, ConfigManager configManager, String configGroup) {
        if (!storageChannel(type)) return;
        Boolean stored = parse(message);
        if (stored != null) configManager.setConfiguration(configGroup, CONFIG_KEY, stored);
    }
}
