package gps.pathfinder;

import gps.HostedHouse;
import gps.PlayerOwnedHouse;
import gps.PrimitiveIntHashMap;
import net.runelite.api.coords.WorldArea;

import static gps.WorldPointUtil.*;
import static gps.transport.parser.TsvParser.resourceRows;

@lombok.RequiredArgsConstructor public enum AbstractNodeKind {
    // Keep origins with different legal teleports distinct when the search visits them.
    GLOBAL_TELEPORTS_OVER_30(31),
    GLOBAL_TELEPORTS_OVER_20(30),
    GLOBAL_TELEPORTS_OVER_0(20),
    GLOBAL_TELEPORTS_NORMAL(0),
    NO_MINIGAME_TELEPORTS(0);

    // Each restricted rectangle occupies a distinct map square and plane (checked in MinigameOriginTest).
    private static final int SQUARE_MASK = ~packWorldPoint(63, 63, 0);
    private static final PrimitiveIntHashMap<WorldArea> BLOCKED = new PrimitiveIntHashMap<>(16);
    static {
        for (var row : resourceRows("/minigame-origins.tsv")) {
            var area = surfaceArea(row);
            int origin = packWorldPoint(area.getX(), area.getY(), Integer.parseInt(row[5]));
            BLOCKED.put(origin & SQUARE_MASK, area);
        }
    }

    static boolean blocksMinigame(int tile) {
        if (tile == HostedHouse.LANDING || PlayerOwnedHouse.isInside(tile)) return true;
        var area = BLOCKED.get(tile & SQUARE_MASK);
        return area != null && distanceToArea2D(tile, area) == 0;
    }

    private final int maxWildernessLevel;

    public int maxWildernessLevel() { return maxWildernessLevel; }

    public static AbstractNodeKind fromWildernessLevel(int wildernessLevel) {
        if (wildernessLevel > 30) return GLOBAL_TELEPORTS_OVER_30;
        if (wildernessLevel > 20) return GLOBAL_TELEPORTS_OVER_20;
        if (wildernessLevel > 0) return GLOBAL_TELEPORTS_OVER_0;
        return GLOBAL_TELEPORTS_NORMAL;
    }

}
