package gps;

import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;

import static gps.WorldPointUtil.*;
import static net.runelite.api.gameval.VarbitID.*;

/** Intermediate interactions, never substitutes for arriving at the quest goal.
 * Quest Helper's TheBloodMoonRises uses these template tiles for the lobby and hideout.
 * The portal's landing varies with progress, so wait for the actual player location. */
@RequiredArgsConstructor enum QuestStep {
    DONE(UNDEFINED, null),
    PORTAL(packWorldPoint(3161, 7710, 0), "Enter the red portal"),
    UP(packWorldPoint(3164, 7823, 0), "Climb upstairs"),
    DOWN(packWorldPoint(3171, 7823, 1), "Climb downstairs");

    final int tile;
    final String action;

    private static boolean palace(int tile) {
        int x = unpackWorldX(tile), y = unpackWorldY(tile);
        return unpackWorldPlane(tile) <= 1 && (y >= 7823 && y <= 7843 && x >= 3155 && x <= 3181
            || y >= 7844 && y <= 7863 && x >= 3159 && x <= 3177);
    }

    static QuestStep next(Client client, int here, int goal) {
        int stage = client.getVarbitValue(MYQ6);
        if (stage < 66 || stage > 124) return null;
        boolean inside = client.getVarbitValue(IN_VAMPYRIUM) != 0;
        // A request for the interaction itself expires on crossing. The next
        // Quest Helper message can arrive later, especially after a cutscene.
        if (goal == PORTAL.tile) return inside ? DONE : PORTAL;
        if (stage < 100 || !palace(goal)) return null;
        if (!palace(here)) return inside ? null : PORTAL;
        int floor = unpackWorldPlane(here);
        var stairs = floor == 0 ? UP : DOWN;
        if (goal == UP.tile || goal == DOWN.tile) return goal == stairs.tile ? stairs : DONE;
        return floor == unpackWorldPlane(goal) ? null : stairs;
    }
}
