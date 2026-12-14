package gps;

import com.google.inject.*;
import java.awt.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import net.runelite.api.*;
import net.runelite.api.Point;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.tooltip.*;
import gps.pathfinder.*;

import static gps.WorldPointUtil.distanceBetween;

public class PathMapOverlay extends GpsOverlay {
    private static final int[] MAP_CONTROLS = {InterfaceID.Worldmap.OVERVIEW_CONTAINER, InterfaceID.Worldmap.MAPLIST_BOX_GRAPHIC0};
    private static final Stroke WALK = new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final Stroke JUMP = new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 0, new float[]{9}, 0);
    @Inject private TooltipManager tooltips;

    @Inject private PathMapOverlay(Client client, ShortestPathPlugin plugin) {
        super(client, plugin, OverlayLayer.MANUAL, PRIORITY_LOW);
        drawAfterLayer(InterfaceID.Worldmap.MAP_CONTAINER);
    }

    @Override public Dimension render(Graphics2D graphics) {
        if (plugin.isInCutscene() || !plugin.display().drawMap) return null;

        WorldMapProjection.View map = plugin.worldMap().view();
        if (map == null) return null;
        graphics.setClip(getWorldMapClipArea(map.bounds));

        if (plugin.hasPathTargets()) {
            List<PathStep> path = plugin.getDisplayPath();
            graphics.setColor(plugin.getPathColor());
            drawArrowPath(graphics, map, path, plugin.getDisplaySailingEdges());
            Point cursor = client.getMouseCanvasPosition();
            boolean showTooltip = cursor != null && graphics.getClip().contains(cursor.getX(), cursor.getY());
            boolean tooltipShown = showTooltip && showStepTooltip(path, map, cursor);
            for (int target : plugin.getPathTargets()) {
                if (unusedTarget(path, target)) {
                    Rectangle tile = map.tileBounds(target);
                    boolean hovered = showTooltip && tile.contains(cursor.getX(), cursor.getY());
                    if (hovered && !tooltipShown) {
                        tooltips.add(new Tooltip("GPS route:<br>Unused target"));
                        tooltipShown = true;
                    }
                    Color targetColour = plugin.display().colourPathCalculating;
                    graphics.setColor(hovered ? targetColour.darker() : targetColour);
                    graphics.fill(tile);
                }
            }
        }

        return null;
    }

    /** RuneLite positions and draws the hovered step with the player's other map tooltips. */
    private boolean showStepTooltip(List<PathStep> path, WorldMapProjection.View map, Point cursor) {
        for (int i = 0; i < path.size(); i++) {
            int point = path.get(i).getPackedPosition();
            if (point == HostedHouse.LANDING || !map.tileBounds(point).contains(cursor.getX(), cursor.getY())) continue;
            String label = "GPS route:<br>Step " + (i + 1) + " of " + path.size();
            PathStep next = EdgeTransports.nextStep(path, i);
            if (next != null && next.getPackedPosition() != WorldPointUtil.UNDEFINED) {
                String exit = PlayerOwnedHouse.exitInfo(next.getPackedPosition(), path, i, plugin::transportsForEdge);
                String hint = transportHint(plugin.transportsForEdge(path.get(i), next), exit);
                if (hint != null) label += "<br>" + hint;
            }
            tooltips.add(new Tooltip(label));
            return true;
        }
        return false;
    }

    /**
     * Draws the path as a directed polyline: consecutive same-direction walking steps are compressed
     * into one straight segment, each segment ends in a small arrowhead showing travel direction, and
     * teleport/transport jumps are dashed. (Arrowhead technique adapted from Quest Helper's
     * DirectionArrow, see {@link ArrowHead}.)
     */
    private void drawArrowPath(Graphics2D graphics, WorldMapProjection.View map, List<PathStep> path, Set<Integer> sailingEdges) {
        int i = 0;
        while (i < path.size() - 1) {
            int from = path.get(i).getPackedPosition();
            int next = path.get(i + 1).getPackedPosition();
            if (next == HostedHouse.LANDING || from == HostedHouse.LANDING) {
                // A route starting inside a friend's house has no known outdoor portal.
                if (i == 0 || path.get(i - 1).getPackedPosition() != HostedHouse.BOARD) {
                    i++;
                    continue;
                }
                from = HostedHouse.BOARD;
            }

            if (distanceBetween(from, next) > 1) {
                // Sailing leg: draw the actual sea track (bounded Dijkstra over the shipped
                // ocean, cached per leg) as a solid line; anything else — and any sailing leg
                // whose track cannot be computed — stays the dashed jump hint.
                // sailingEdges holds DEPARTURE indexes (RouteOption.sailingJumpDepartures
                // owns the arrival->departure arithmetic, pinned by its unit test).
                int[] track = sailingEdges.contains(i) ? SailingSea.seaPath(from, next) : null;
                if (track != null) {
                    // Sea legs draw in their own (configurable) colour: amber reads over both
                    // the ocean and the cyan walking path, then the path colour is restored
                    // for the legs that follow.
                    Color pathColour = graphics.getColor();
                    graphics.setColor(plugin.getSailingPathColor());
                    for (int s = 0; s < track.length - 1; s++)
                        drawMapSegment(graphics, map, track[s], track[s + 1], WALK);
                    graphics.setColor(pathColour);
                }
                else drawMapSegment(graphics, map, from, next, JUMP);
                i++;
                continue;
            }

            // Extend the straight walking run while the direction stays the same.
            int j = i + 1;
            while (j < path.size() - 1) {
                int a = path.get(j).getPackedPosition();
                int b = path.get(j + 1).getPackedPosition();
                if (distanceBetween(a, b) > 1 || directionChanges(path.get(j - 1).getPackedPosition(), a, b))
                    break;
                j++;
            }
            drawMapSegment(graphics, map, from, path.get(j).getPackedPosition(), WALK);
            i = j;
        }
    }

    private void drawMapSegment(Graphics2D graphics, WorldMapProjection.View map, int from, int to, Stroke stroke) {
        int x1 = map.pixelX(from), y1 = map.pixelY(from);
        int x2 = map.pixelX(to), y2 = map.pixelY(to);
        graphics.setStroke(stroke);
        graphics.drawLine(x1, y1, x2, y2);
        // Skip the head on segments too short to fit it (e.g. zoomed far out).
        if (Math.hypot(x2 - x1, y2 - y1) >= 10) ArrowHead.draw(graphics, x1, y1, x2, y2, 7);
    }

    private Area getWorldMapClipArea(Rectangle baseRectangle) {
        var clipArea = new Area(baseRectangle);
        for (int id : MAP_CONTROLS) {
            Widget control = client.getWidget(id);
            if (control != null && !control.isHidden()) clipArea.subtract(new Area(control.getBounds()));
        }
        return clipArea;
    }
}
