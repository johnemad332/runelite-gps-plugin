package gps;

import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;
import net.runelite.api.coords.*;
import net.runelite.api.events.MenuOptionClicked;

import static gps.WorldPointUtil.*;

/** One Quest Helper request. Never replace the requested NPC with a guessed landing. */
@RequiredArgsConstructor final class QuestNavigation {
    enum Change { NONE, CROSSED, FINISHED }

    final int goal;
    private int previous = UNDEFINED;
    private boolean instanced;
    private volatile QuestInteraction interaction;
    private QuestInteraction clicked;
    private boolean opening;
    private int clickedAt, clickedFrom;

    // The engine uses template coordinates. Most requests already use those,
    // but a dynamically located target can be a tile in this copy of the room.
    static int template(Client client, int tile) {
        var view = client == null ? null : client.getTopLevelWorldView();
        if (view == null || !view.isInstance()) return tile;
        var point = LocalPoint.fromWorld(view, unpackWorldX(tile), unpackWorldY(tile));
        if (point == null) return tile;
        int plane = unpackWorldPlane(tile);
        var chunks = view.getInstanceTemplateChunks();
        int x = point.getSceneX() / 8, y = point.getSceneY() / 8;
        if (chunks == null || plane >= chunks.length || chunks[plane] == null || x >= chunks[plane].length
            || chunks[plane][x] == null || y >= chunks[plane][x].length || chunks[plane][x][y] == -1) return tile;
        return packWorldPoint(WorldPoint.fromLocalInstance(client, point, plane));
    }

    void observe(Client client, MenuOptionClicked event) {
        clicked = null;
        var current = interaction;
        if (current != null && current.clicked(client, goal, event)) {
            clicked = current;
            opening = "Open".equalsIgnoreCase(event.getMenuOption());
            clickedFrom = previous;
            clickedAt = client.getTickCount();
        }
    }

    private boolean movedAcross(int here) {
        if (!clicked.crossing() || distanceBetween(here, goal) > 1 || distanceBetween(clickedFrom, goal) > 1) return false;
        // A short crossing must end on the far side of the object.
        int dx = unpackWorldX(goal) - unpackWorldX(clickedFrom);
        int dy = unpackWorldY(goal) - unpackWorldY(clickedFrom);
        return dx * (unpackWorldX(here) - unpackWorldX(goal)) + dy * (unpackWorldY(here) - unpackWorldY(goal)) > 0;
    }

    String hint() {
        var current = interaction;
        return current == null ? null : current.hint;
    }

    boolean waiting() { return interaction != null || clicked != null; }

    Change update(ShortestPathPlugin plugin, int here) {
        Client client = plugin.getClient();
        var view = client.getTopLevelWorldView();
        if (view == null) return Change.NONE;
        boolean instance = view.isInstance();
        boolean floorChanged = previous != UNDEFINED && unpackWorldPlane(previous) != unpackWorldPlane(here);
        boolean sceneChanged = floorChanged || previous != UNDEFINED && instanced != instance;
        // Forget failed or cancelled clicks before a later movement could confirm them.
        if (clicked != null && client.getTickCount() - clickedAt > 6) clicked = null;
        var prior = interaction;
        boolean atAction = prior != null && prior.hint != null;
        boolean crossed = atAction && (distanceBetween(previous, here) > 2
            || here == prior.landing && here != previous);
        boolean near = previous != UNDEFINED && distanceBetween(previous, goal) <= 2;
        if (clicked != null && distanceBetween(clickedFrom, goal) > 1 && near) clickedFrom = previous;
        previous = here;
        instanced = instance;

        if (clicked != null && (near && (sceneChanged || crossed) || movedAcross(here)
            || opening && distanceBetween(here, goal) <= 1 && clicked.opened(client, goal))) return Change.FINISHED;
        // Direct stairs can be confirmed by the adjoining floor. A jump elsewhere,
        // even from beside a portal, is not proof that the requested object was used.
        if (floorChanged && atAction && prior.stairs() && distanceBetween2D(goal, here, 1) <= 4) return Change.FINISHED;

        // Check the landing for a second interaction before testing arrival. The
        // previous route is stale on this tick, even if the next search is quick.
        boolean replan = sceneChanged || crossed;
        if (replan) clicked = null;
        interaction = QuestInteraction.find(client, here, goal, replan ? null : plugin.getDisplayedRoute(),
            replan ? 0 : plugin.displayedRouteProgress(), plugin.getGpsConfig().reachedDistance());
        return replan ? Change.CROSSED : Change.NONE;
    }
}
