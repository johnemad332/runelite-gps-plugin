package gps;

import com.google.inject.*;

import java.awt.*;

import java.util.List;
import net.runelite.api.*;
import net.runelite.api.Point;
import net.runelite.api.coords.*;
import net.runelite.client.ui.overlay.*;
import gps.pathfinder.*;

public class PathMinimapOverlay extends GpsOverlay {
    @Inject private PathMinimapOverlay(Client client, ShortestPathPlugin plugin) {
        super(client, plugin, OverlayLayer.ABOVE_WIDGETS, PRIORITY_LOW);
    }

    public static void renderMinimapRect(Client client, Graphics2D graphics, Point center, Color color) {
        double angle = client.getCameraYawTarget() * Perspective.UNIT;
        double tileSize = client.getMinimapZoom();
        int x = (int) Math.round(center.getX() - tileSize / 2);
        int y = (int) Math.round(center.getY() - tileSize / 2);
        int size = (int) Math.round(tileSize);
        graphics.setColor(color);
        graphics.rotate(angle, center.getX(), center.getY());
        graphics.fillRect(x, y, size, size);
        graphics.rotate(-angle, center.getX(), center.getY());
    }

    @Override public Dimension render(Graphics2D graphics) {
        if (plugin.isInCutscene() || !plugin.display().drawMinimap || !plugin.hasPathTargets()) return null;

        Shape minimapClipArea = plugin.minimapClip().area();
        if (minimapClipArea == null) return null;
        graphics.setClip(minimapClipArea);
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);

        List<PathStep> pathPoints = plugin.getDisplayPath();
        Color pathColor = plugin.getPathColor();
        // Same tri-state colouring as the scene: grey for the covered stretch, blocked colour past
        // the first un-crossed obstacle, normal in between.
        int progress = plugin.displayedRouteProgress();
        int blockedFrom = plugin.blockedFromIndex(pathPoints);
        for (int i = 0; i < pathPoints.size(); i++) {
            int pathPoint = pathPoints.get(i).getPackedPosition();
            if (pathPoint == HostedHouse.LANDING || WorldPointUtil.unpackWorldPlane(pathPoint) != client.getTopLevelWorldView().getPlane()) continue;

            Color color = i <= progress ? Color.GRAY : (i >= blockedFrom ? plugin.display().colourPathBlocked : pathColor);
            drawOnMinimap(graphics, pathPoint, color);
        }
        for (int target : plugin.getPathTargets()) {
            if (unusedTarget(pathPoints, target))
                drawOnMinimap(graphics, target, plugin.display().colourPathCalculating);
        }

        return null;
    }

    private void drawOnMinimap(Graphics2D graphics, int location, Color color) {
        PrimitiveIntList points = WorldPointUtil.toLocalInstance(client, location);
        for (int i = 0; i < points.size(); i++) {
            LocalPoint lp = WorldPointUtil.toLocalPoint(client, points.get(i));

            if (lp == null) continue;

            Point posOnMinimap = Perspective.localToMinimap(client, lp);

            if (posOnMinimap == null) continue;

            renderMinimapRect(client, graphics, posOnMinimap, color);
        }
    }
}
