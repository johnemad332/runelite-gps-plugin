package gps;

import com.google.inject.*;
import static com.google.common.base.Strings.isNullOrEmpty;

import java.awt.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;

import net.runelite.api.*;
import net.runelite.api.Point;
import net.runelite.api.coords.*;
import net.runelite.api.gameval.*;
import net.runelite.client.ui.overlay.*;
import gps.pathfinder.*;
import gps.transport.*;

import static gps.WorldPointUtil.*;
import static net.runelite.client.util.ColorUtil.colorWithAlpha;

public class PathTileOverlay extends GpsOverlay {
    private static final int TRANSPORT_LABEL_GAP = 3;
    // The flowing highlight on the drawn line: a train of small ripples travelling towards the
    // destination — one every WAVE_SPACING steps, each fading over WAVE_HALF_WIDTH steps to either
    // side, moving at WAVE_TILES_PER_SECOND.
    private static final double WAVE_TILES_PER_SECOND = 20;
    private static final double WAVE_SPACING = 60;
    private static final double WAVE_HALF_WIDTH = 4;
    // Half-size of the window the debug off-route bands are computed over, in tiles. Bounds the cost and
    // keeps the render on-screen even when the configured recalculate distance is very large.
    private static final int BAND_WINDOW = 32;
    private static final Color WARN_FILL = new Color(0x46FFE000, true), WARN_LINE = new Color(0xC8FFE000, true);
    private static final Color RECALC_FILL = new Color(0x46FF3C3C, true), RECALC_LINE = new Color(0xC8FF3C3C, true);
    private static final Color ARRIVAL_FILL = new Color(0x3C3CC86A, true), ARRIVAL_LINE = new Color(0xAA3CC86A, true);
    private final RouteObjectHighlight objectHighlight = new RouteObjectHighlight();
    // Labels stack only with the other labels on their own tile; keyed by packed world tile, per frame.
    private final Map<Integer, Integer> tileLabelOffsets = new HashMap<>();
    // Door tiles already hinted this frame — a door can sit on two path edges (a diagonal
    // approach then the straight crossing), which would otherwise stack "Open Door" twice.
    private final Set<Integer> hintedDoorTiles = new HashSet<>();
    // Pickup hints already drawn this frame: a route fetching an item walks across neighbouring bank
    // stand tiles, each a "bank step", and the label would otherwise stack once per tile.
    private final Set<String> hintedPickups = new HashSet<>();

    @Inject public PathTileOverlay(Client client, ShortestPathPlugin plugin) {
        super(client, plugin, OverlayLayer.ABOVE_SCENE, PRIORITY_LOW);
    }

    @Override public Dimension render(Graphics2D graphics) {
        if (plugin.isInCutscene()) return null;
        if (plugin.display().highlightRouteItem) objectHighlight.draw(graphics, client, plugin);
        tileLabelOffsets.clear();
        hintedDoorTiles.clear();
        hintedPickups.clear();

        if (plugin.display().drawRecalculationRanges) {
            drawArrivalTiles(graphics);
            drawRecalculationRanges(graphics);
        }

        if (plugin.display().drawTiles && !plugin.getDisplayPath().isEmpty()) {
            Color pathColor = plugin.getPathColor();
            Color color = halfAlpha(pathColor);
            Color blockedColor = halfAlpha(plugin.display().colourPathBlocked);
            // The stretch the player has already covered is greyed out — the live part is what's ahead.
            Color doneColor = colorWithAlpha(Color.GRAY, pathColor.getAlpha() / 2);

            List<PathStep> path = plugin.getDisplayPath();
            // The path beyond the first door not yet seen open renders in the blocked colour: the
            // route assumes doors are passable, this marks the part the player can't walk yet.
            int blockedFrom = plugin.blockedFromIndex(path);
            // Progress along the displayed route: edges up to here are done (greyed).
            int progress = plugin.displayedRouteProgress();
            // Repeating ripples flow along the line towards the destination: each edge's glow is
            // its proximity to the nearest ripple centre in a train spaced WAVE_SPACING apart.
            double waveOffset = ((System.currentTimeMillis() % 600_000L) / 1000.0 * WAVE_TILES_PER_SECOND)
                % WAVE_SPACING;
            Set<Integer> sailingEdges = plugin.getDisplaySailingEdges();
            // Per-frame context hoisted out of the per-edge loop: this used to rebuild the
            // player's item map and a teleport set for EVERY edge of the route, every frame
            // (~1M short-lived objects per second on a long route). Edges with neither end
            // near the loaded scene draw nothing and are skipped; sea tracks cross the scene
            // between far endpoints, so they are handled before the cull. Instances map
            // template coordinates, so they are never culled by world bounds.
            WorldView worldView = client.getTopLevelWorldView();
            Rectangle scene = new Rectangle(worldView.getBaseX(), worldView.getBaseY(),
                worldView.getSizeX() + 1, worldView.getSizeY() + 1);
            scene.grow(2, 2);
            boolean cullByScene = !worldView.isInstance();
            Map<Integer, Integer> playerHas = plugin.display().showTransportInfo
                ? BankPickupRequirements.collectPlayerItems(client) : Map.of();
            for (int i = 1; i < path.size(); i++) {
                PathStep nextStep = path.get(i);
                int from = path.get(i - 1).getPackedPosition(), to = nextStep.getPackedPosition();
                if (from == HostedHouse.LANDING) {
                    var visit = plugin.hostedHouseVisit();
                    if (visit != null && visit.kind() == HostedHouseVisit.Kind.HOST && plugin.display().showTransportInfo
                        && progress == i - 1 && nextStep.getTransport() != null)
                        drawLabelOnPlayerTile(graphics, nextStep.getTransport().method().routeLabel());
                    continue;
                }
                if (to == HostedHouse.LANDING) {
                    drawTransportInfo(graphics, path, i - 1, playerHas);
                    continue;
                }
                // A non-adjacent pair is a teleport/transport jump, not a walkable edge.
                boolean jump = distanceBetween(from, to) > 1;
                // Sailing legs draw their sea track through the scene: the jump's endpoints
                // are ports/pins far outside the loaded scene mid-voyage, so the dashed beam
                // below rendered NOTHING while actually sailing. Track segments near the boat
                // project fine; drawLine skips the rest.
                if (jump && sailingEdges.contains(i - 1)) {
                    int[] track = SailingSea.seaPath(from, to);
                    if (track != null && track.length > 1) {
                        boolean done = i <= progress;
                        // The sailed stretch greys waypoint by waypoint behind the boat: the
                        // aboard position scored against the track, same rule the tracker uses.
                        int sailedUpTo = -1;
                        if (!done && client.getVarbitValue(VarbitID.SAILING_BOARDED_BOAT) != 0) {
                            int playerPacked = fromLocalInstance(client, client.getLocalPlayer());
                            if (playerPacked != UNDEFINED) sailedUpTo = SailingSea.nearestWaypoint(track, playerPacked, 31);
                        }
                        Color sailColor = halfAlpha(plugin.getSailingPathColor());
                        for (int s = 1; s < track.length; s++) {
                            Color segment = done || s <= sailedUpTo ? doneColor : (i >= blockedFrom ? blockedColor : sailColor);
                            drawLine(graphics, track[s - 1], track[s], segment, s == track.length - 1, 0, false);
                        }
                        drawTransportInfo(graphics, path, i - 1, playerHas);
                        continue;
                    }
                }
                // Arrowheads only where they carry information: at direction changes and the end.
                boolean head = i == path.size() - 1 || directionChanges(from, to, path.get(i + 1).getPackedPosition());
                double phase = (i - waveOffset) % WAVE_SPACING;
                if (phase < 0) phase += WAVE_SPACING;
                double waveDistance = Math.min(phase, WAVE_SPACING - phase);
                if (cullByScene && !scene.contains(unpackWorldX(from), unpackWorldY(from))
                    && !scene.contains(unpackWorldX(to), unpackWorldY(to))) {
                    continue;
                }
                // Edge i covers path[i-1]->path[i]; it's done once progress has reached path[i].
                boolean done = i <= progress;
                double glow = jump || done || !plugin.display().showPathPulse ? 0 : Math.max(0, 1 - waveDistance / WAVE_HALF_WIDTH);
                Color edgeColor = done ? doneColor : (i >= blockedFrom ? blockedColor : color);
                drawLine(graphics, from, to, edgeColor, head, glow, jump);
                drawTransportInfo(graphics, path, i - 1, playerHas);
            }

            // GPS decorations for the displayed route: a small waypoint dot where each section ends
            // (walk up to here, then do the next step) and a growing green pulse on the destination.
            RouteOption displayedRoute = plugin.getDisplayedRoute();
            if (displayedRoute != null && plugin.display().showDirections) drawGpsMarkers(graphics, displayedRoute);

            if (plugin.isPathUnreachable()) drawLabelOnPlayerTile(graphics, plugin.display().unreachableText);
        }

        return null;
    }

    private static Color halfAlpha(Color color) { return colorWithAlpha(color, color.getAlpha() / 2); }

    /** Prefer the named transport; an ordinary doorway only needs an action label while closed. */
    private String transportText(Transport transport) {
        if (!isNullOrEmpty(transport.getDisplayInfo())) return transport.getDisplayInfo();
        String action = RouteDirections.objectText(transport);
        if (action == null || !RouteDirections.isDoorway(transport)) return action;
        Integer objectId = transport.objectId();
        if (objectId != null && (SceneObjects.objectPresent(client, transport.getOrigin(), objectId)
            || SceneObjects.objectPresent(client, transport.getDestination(), objectId)))
            return action;
        return null;
    }

    private void drawGpsMarkers(Graphics2D graphics, RouteOption route) {
        List<RouteDirections.Step> steps = plugin.getRouteDirections(route);
        List<PathStep> path = route.getPath();
        if (steps.isEmpty() || path.isEmpty()) return;
        int destinationIndex = path.size() - 1;
        Set<Integer> marked = new HashSet<>();
        for (var step : steps) {
            int end = step.getEndIndex();
            if (end <= 0 || end >= destinationIndex) continue; // the destination gets the pulse
            int packed = path.get(end).getPackedPosition();
            if (marked.add(packed)) drawSectionMarker(graphics, packed);
        }
        // A round trip's halfway point (the bank) pulses GOLD while the outbound leg is being
        // walked — reach it and the beacon vanishes, leaving the green home pulse for the way back.
        if (route.isRoundTrip()) {
            int turnaround = route.getTurnaroundIndex();
            if (turnaround > 0 && turnaround < path.size() && plugin.displayedRouteProgress() < turnaround - 2)
                drawPulse(graphics, path.get(turnaround).getPackedPosition(), PULSE_TURNAROUND, Pulse.CIRCLE);
        }
        drawPulse(graphics, path.get(destinationIndex).getPackedPosition(), PULSE_DESTINATION, Pulse.CIRCLE);
    }

    /**
     * A small waypoint dot on the tile where a route section ends: white ring with a path-coloured
     * core, so the "walk up to here" points stand out along the drawn line.
     */
    private void drawSectionMarker(Graphics2D graphics, int location) {
        forEachTilePolygon(location, poly -> {
            Rectangle bounds = poly.getBounds();
            double cx = bounds.getCenterX(), cy = bounds.getCenterY();
            graphics.setColor(Color.WHITE);
            graphics.fill(new Ellipse2D.Double(cx - 4.5, cy - 4.5, 9, 9));
            graphics.setColor(new Color(plugin.getPathColor().getRGB()));
            graphics.fill(new Ellipse2D.Double(cx - 3, cy - 3, 6, 6));
        });
    }

    /**
     * Debug view of the off-route bands, drawn as contours hugging the PATH (not the player): tiles
     * exactly the warning distance from the nearest path tile are tinted yellow and those exactly the
     * recalculate distance red — the same Chebyshev metric the recalc check uses, so the two thresholds
     * trace the corridor the player must stay inside. Computed over a bounded window around the player
     * (the on-screen stretch) so a large configured distance can't blow up the render. A label reports
     * the live distance from the path.
     */
    private void drawRecalculationRanges(Graphics2D graphics) {
        Player player = client.getLocalPlayer();
        int recalc = plugin.getRecalculateDistance();
        List<PathStep> path = plugin.getDisplayPath();
        if (player == null || recalc < 0 || path == null || path.isEmpty()) return;
        int warn = plugin.getOffRouteWarnDistance();
        int centre = fromLocalInstance(client, player);
        int plane = unpackWorldPlane(centre);
        int window = Math.min(recalc + 1, BAND_WINDOW);

        // Path tiles near enough to be some window tile's nearest (within window of a tile within window).
        var near = new int[path.size()];
        int nearCount = 0;
        for (var step : path) {
            int p = step.getPackedPosition();
            if (distanceBetween(centre, p) <= 2 * window) near[nearCount++] = p;
        }
        if (nearCount > 0) {
            for (int dx = -window; dx <= window; dx++) {
                for (int dy = -window; dy <= window; dy++) {
                    int tile = dxdy(centre, dx, dy);
                    int dmin = Integer.MAX_VALUE;
                    for (int k = 0; k < nearCount; k++) {
                        dmin = Math.min(dmin, distanceBetween(tile, near[k]));
                        if (dmin < warn) {
                            break; // interior to the warning band — not a boundary tile
                        }
                    }
                    // Only the two contour lines; the recalc boundary wins a tie with the warn boundary.
                    if (dmin == recalc) highlightWorldTile(graphics, tile, RECALC_FILL, RECALC_LINE);
                    else if (dmin == warn) highlightWorldTile(graphics, tile, WARN_FILL, WARN_LINE);
                }
            }
        }

        int d = plugin.getPathDistance();
        Point anchor = Perspective.localToCanvas(client, player.getLocalLocation(), plane);
        if (anchor != null) {
            String label = "off-route: " + (d < 0 ? "?" : d) + " (warn " + warn + " / recalc " + recalc + ")";
            graphics.setColor(plugin.isOffRouteWarning() ? new Color(0xFF4C4C) : Color.WHITE);
            graphics.drawString(label, anchor.getX() + 6, anchor.getY());
        }
    }

    /** One world tile may appear in multiple local instance chunks. */
    private void forEachTilePolygon(int location, java.util.function.Consumer<Polygon> draw) {
        var points = toLocalInstance(client, location);
        for (int i = 0; i < points.size(); i++) {
            LocalPoint local = toLocalPoint(client, points.get(i));
            if (local == null) continue;
            Polygon tile = Perspective.getCanvasTilePoly(client, local);
            if (tile != null && tile.npoints > 0) draw.accept(tile);
        }
    }

    private void highlightWorldTile(Graphics2D graphics, int location, Color fill, Color outline) {
        forEachTilePolygon(location, poly -> {
            graphics.setColor(fill);
            graphics.fill(poly);
            graphics.setColor(outline);
            graphics.draw(poly);
        });
    }

    /**
     * Tint the ACTUAL arrival tiles green: the plugin's arrival zone, i.e. every walkable tile within
     * the finish distance of the destination (flooded over the collision map). This is the exact set
     * the arrival check tests membership of — standing on any tinted tile completes the journey.
     */
    private void drawArrivalTiles(Graphics2D graphics) {
        for (int tile : plugin.getArrivalTiles()) highlightWorldTile(graphics, tile, ARRIVAL_FILL, ARRIVAL_LINE);
    }

    // The two pulse colours: green marks the journey's end; gold marks a round trip's turnaround
    // (the bank) while the outbound leg is being walked — an "arrive here first" beacon that
    // disappears once the player reaches it and the trip continues home.
    private static final Color PULSE_DESTINATION = new Color(0x00DC5A);
    private static final Color PULSE_TURNAROUND = new Color(0xFFC440);

    private enum Pulse { CIRCLE, DIAMOND }

    private static final Stroke PULSE_STROKE = new BasicStroke(2.2f);

    /** Both markers use two fading rings. A teleport expands the tile outline; an arrival
     * uses an ellipse that flattens with the pitch of the camera. */
    private void drawPulse(Graphics2D graphics, int location, Color colour, Pulse pulse) {
        long time = System.currentTimeMillis();
        Stroke previous = graphics.getStroke();
        graphics.setStroke(PULSE_STROKE);
        forEachTilePolygon(location, tile -> {
            Rectangle bounds = tile.getBounds();
            for (int ring = 0; ring < 2; ring++) {
                double phase = ((time + ring * 700) % 1400) / 1400.0;
                int alpha = (int) Math.round((pulse == Pulse.DIAMOND ? 170 : 180) * (1 - phase));
                if (alpha == 0) continue;
                graphics.setColor(colorWithAlpha(colour, alpha));
                graphics.draw(pulse == Pulse.DIAMOND ? diamondRing(tile, bounds, phase) : circleRing(bounds, phase));
            }
        });
        graphics.setStroke(previous);
    }

    private static Shape diamondRing(Polygon tile, Rectangle bounds, double phase) {
        double scale = 1 + phase * 2.6;
        // Scale about the tile's center, keeping the pulsing outline anchored to its four corners.
        return new AffineTransform(scale, 0, 0, scale, bounds.getCenterX() * (1 - scale), bounds.getCenterY() * (1 - scale))
            .createTransformedShape(tile);
    }

    private static Shape circleRing(Rectangle bounds, double phase) {
        double radius = Math.max(8, bounds.width) * (0.25 + phase * 1.1);
        double flatten = Math.min(1, Math.max(0.1, bounds.getHeight() / Math.max(1, bounds.width)));
        return new Ellipse2D.Double(bounds.getCenterX() - radius, bounds.getCenterY() - radius * flatten, radius * 2, radius * 2 * flatten);
    }

    // Immutable strokes shared by every edge (BasicStroke is immutable; allocating three per edge
    // per frame was pure garbage).
    private static final BasicStroke JUMP_STROKE = new BasicStroke(2, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
        10f, new float[]{8, 8}, 0);
    private static final BasicStroke LINE_STROKE = new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    private static final BasicStroke GLOW_STROKE = new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    private void drawLine(Graphics2D graphics, int startLoc, int endLoc, Color color, boolean arrowHead, double glow, boolean jump) {
        Point p1 = canvasPoint(startLoc);
        Point p2 = canvasPoint(endLoc);
        if (p1 == null || p2 == null) return;

        var line = new Line2D.Double(p1.getX(), p1.getY(), p2.getX(), p2.getY());

        graphics.setColor(color);
        graphics.setStroke(jump ? JUMP_STROKE : LINE_STROKE);
        graphics.draw(line);
        if (arrowHead && plugin.display().showPathArrows)
            ArrowHead.draw(graphics, p1.getX(), p1.getY(), p2.getX(), p2.getY(), 12);
        if (glow > 0) {
            // The flowing ripple: a subtly brighter core stroke — only a mild step towards white,
            // at the path colour's own opacity, so it reads as a sheen rather than a flash.
            graphics.setColor(new Color(brighten(color.getRed(), glow), brighten(color.getGreen(), glow),
                brighten(color.getBlue(), glow), color.getAlpha()));
            graphics.setStroke(GLOW_STROKE);
            graphics.draw(line);
        }
    }

    private static int brighten(int channel, double glow) { return channel + (int) ((255 - channel) * glow * 0.18); }

    private Point canvasPoint(int packed) {
        PrimitiveIntList copies = toLocalInstance(client, packed);
        if (copies.isEmpty()) return null;
        LocalPoint local = toLocalPoint(client, copies.get(0));
        return local == null ? null : project(local);
    }

    private Point project(LocalPoint local) {
        return Perspective.localToCanvas(client, local, client.getTopLevelWorldView().getPlane());
    }

    /** Draws a label above the tile, stacked over the labels already drawn on that tile this frame. */
    private void drawLabelAtPackedLocation(Graphics2D graphics, int location, String text) {
        int base = tileLabelOffsets.getOrDefault(location, 0);
        int used = base;
        PrimitiveIntList points = toLocalInstance(client, location);
        for (int i = 0; i < points.size(); i++) {
            LocalPoint lp = toLocalPoint(client, points.get(i));
            if (lp == null) continue;

            Point p = project(lp);

            // an instanced tile has a copy per chunk: each copy gets the label at the same height
            used = Math.max(used, base + drawLabelAtCanvasPoint(graphics, p, text, base));
        }
        tileLabelOffsets.put(location, used);
    }

    private int drawLabelAtCanvasPoint(Graphics2D graphics, Point point, String text, int verticalOffset) {
        if (point == null || isNullOrEmpty(text)) return 0;
        Rectangle2D textBounds = graphics.getFontMetrics().getStringBounds(text, graphics);
        double height = textBounds.getHeight();
        int x = (int) (point.getX() - textBounds.getWidth() / 2);
        int y = (int) (point.getY() - height) - verticalOffset;
        graphics.setColor(Color.BLACK);
        graphics.drawString(text, x + 1, y + 1);
        graphics.setColor(plugin.display().colourText);
        graphics.drawString(text, x, y);
        return (int) height + TRANSPORT_LABEL_GAP;
    }

    private void drawLabelOnPlayerTile(Graphics2D graphics, String text) {
        Player player = client.getLocalPlayer();
        if (player == null || player.getLocalLocation() == null) return;
        LocalPoint local = player.getLocalLocation();
        int tile = fromLocalInstance(client, local);
        int base = tileLabelOffsets.getOrDefault(tile, 0);
        Point playerPoint = project(local);
        tileLabelOffsets.put(tile, base + drawLabelAtCanvasPoint(graphics, playerPoint, text, base));
    }

    private void drawTransportInfo(Graphics2D graphics, List<PathStep> path, int pathIndex, Map<Integer, Integer> playerHas) {
        PathStep currentStep = path.get(pathIndex), nextStep = path.get(pathIndex + 1);
        int location = currentStep.getPackedPosition();
        if (!plugin.display().showTransportInfo || unpackWorldPlane(location) != client.getTopLevelWorldView().getPlane()) return;

        // Sailing: teleports are suppressed while aboard a boat. When the path is
        // unreachable as a result, show a one-time hint on the player tile.
        if (pathIndex == 0 && plugin.getPathfinderConfig().isOnSailingBoat() && plugin.isPathUnreachable()) {
            drawLabelOnPlayerTile(graphics, "Disembark the boat to resume pathfinding");
            return;
        }

        if (plugin.isPathUnreachable()) return;
        int locationEnd = nextStep.getPackedPosition();

        // Workaround for weird pathing inside PoH to instead show info on the player
        // tile
        Set<Transport> candidateTransports = plugin.transportsForEdge(currentStep, nextStep);
        if (PlayerOwnedHouse.isInside(location)) {
            Player player = client.getLocalPlayer();
            LocalPoint local = player == null ? null : player.getLocalLocation();
            if (local != null && PlayerOwnedHouse.isInside(fromLocalInstance(client, local))) {
                String exit = PlayerOwnedHouse.exitInfo(locationEnd, path, pathIndex, plugin::transportsForEdge);
                if (exit != null) drawLabelAtCanvasPoint(graphics, project(local), transportHint(candidateTransports, exit), 0);
                return;
            }
        }

        // A doorway on a plain walk edge: the collision map bakes openable doors passable, so
        // the path assumes they are open. Hint while the door is actually closed (the closed
        // object still stands in the scene) — opening it replaces the object, so the hint
        // clears by itself. Edges with a mapped door transport are handled below instead.
        if (candidateTransports.isEmpty()) {
            ClosedDoors.Door door = ClosedDoors.doorBetween(location, locationEnd);
            if (door != null && ClosedDoors.state(client, door) == ClosedDoors.State.CLOSED && hintedDoorTiles.add(door.packedPosition))
                drawLabelAtPackedLocation(graphics, door.packedPosition, "Open " + door.name);
        }

        // Check if this is a bank step and items need to be picked up. The SNAPSHOT (live
        // contents once a bank opens, the previous session's persisted state before that)
        // stands in for the live container so the hint works from login.
        var bankConfig = plugin.getPathfinderConfig();
        if (bankConfig.bankAccessible(location) && bankConfig.getBankSnapshot() != null) {
            RouteOption route = plugin.getDisplayedRoute();
            List<String> bankPickupItems = List.of();
            if (route != null && !route.getRoundTripPickups().isEmpty()) {
                if (currentStep.isBankVisited() && pathIndex == RouteItemCue.bankStep(route))
                    bankPickupItems = RouteDirections.pickupLines(plugin, route);
            }
            else if (route == null || !route.isOncePacked()) {
                bankPickupItems = BankPickupRequirements.compute(client, bankConfig.getBankSnapshot(),
                    bankConfig, plugin::transportsForEdge, Set.of(location), path, pathIndex).phrases;
            }
            if (!bankPickupItems.isEmpty()) {
                String pickupText = "Pick up: " + String.join(", ", bankPickupItems);
                if (hintedPickups.add(pickupText)) drawLabelAtPackedLocation(graphics, location, pickupText);

                // By default, bank pickup info replaces the default transport hint text;
                // enable the option to show both
                if (!plugin.display().showBankPickupInfo) return;
            }
        }

        TeleportMethod selected = plugin.displayedRouteMethodAt(pathIndex);
        boolean selectedTeleport = selected != null && selected.getType() != null && selected.getType().isTeleport();
        if (!selectedTeleport && candidateTransports.isEmpty()) return;

        // Only show transports the player can currently use; fall back to all if none are usable.
        List<Transport> usableTransports = new ArrayList<>();
        for (var t : candidateTransports) {
            if (BankPickupRequirements.transportSatisfiedBy(t, playerHas, plugin.getPathfinderConfig().farePercent(t)))
                usableTransports.add(t);
        }
        Collection<Transport> transportsToShow = usableTransports.isEmpty() ? candidateTransports : usableTransports;

        // The selected method remains authoritative when availability filtering omits its charged item.
        boolean teleport = selectedTeleport;
        Set<String> labels = new LinkedHashSet<>();
        for (var transport : transportsToShow) {
            if (transport.getType() != null && transport.getType().isTeleport()) teleport = true;
            String label = transportText(transport);
            if (!isNullOrEmpty(label)) labels.add(label);
        }
        if (teleport && plugin.display().showTeleportPulse)
            drawPulse(graphics, location, plugin.display().colourTeleportPulse, Pulse.DIAMOND);
        if (!labels.isEmpty()) {
            String exit = PlayerOwnedHouse.exitInfo(locationEnd, path, pathIndex, plugin::transportsForEdge);
            for (String label : labels) drawLabelAtPackedLocation(graphics, location, withExit(label, exit));
        }
        else if (selectedTeleport && !isNullOrEmpty(selected.label())) drawLabelAtPackedLocation(graphics, location, selected.label());
    }

}
