package gps;

import com.google.inject.*;
import gps.pathfinder.*;
import gps.RouteDirections.Step;
import java.awt.*;
import java.awt.Point;
import java.awt.font.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import lombok.*;
import net.runelite.api.*;
import net.runelite.api.gameval.*;
import net.runelite.client.config.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.overlay.*;
import net.runelite.client.ui.overlay.components.*;

import static gps.WorldPointUtil.*;
import static net.runelite.client.ui.FontManager.*;
import static net.runelite.client.util.ColorUtil.colorWithAlpha;
import static net.runelite.client.util.ColorUtil.colorLerp;
import static java.lang.Math.*;

/**
 * Movable "directions" panel for the route currently shown on the map: the numbered steps to follow
 * — walking legs, teleports/transports to use, bank withdrawals and climbs — with live progress from
 * the player's position. Completed steps grey out (and collapse into a summary line), the step being
 * executed is orange (amber once it's nearly finished), the next step is white. Drag it wherever you
 * like (RuneLite overlay editing); hidden when no route is shown or via the config toggle.
 */
public class RouteDirectionsOverlay extends OverlayPanel {
    // The panel grows to fit its widest line between these bounds; only beyond MAX_WIDTH do lines
    // get ellipsized (clipping "Use Rat Pits M…" is worse than a wider panel).
    private static final int MIN_WIDTH = 140;
    private static final int MAX_WIDTH = 360;
    // Leave room for panel insets and the text shadow.
    private static final int PANEL_PADDING = 18;

    // The overlay's accent tone (map-app navigation blue by default, user-configurable): the
    // active step, header pin, divider rule and ETA badge. The lighter "about to end" shade and
    // the badge's border are derived from it each frame.
    private Color accent = new Color(0x4C8BF5);
    private static final Color NEXT = Color.WHITE;
    private static final Color UPCOMING = new Color(0xB4B4B4);
    private static final Color OFF_ROUTE = new Color(0xFF4C4C);

    // Magnifying-glass hierarchy: bold > regular > small, the native RuneScape faces at the size 16
    // their pixel art is drawn for, unless the custom font replaces them.
    // What the current fonts were built from (native, or the custom font's family, size and style).
    private FontType currentFont;
    private Font fontCurrent = getRunescapeBoldFont();
    private Font fontNext = getRunescapeFont();
    private Font fontOther = getRunescapeSmallFont();

    private final Client client;
    private final ShortestPathPlugin plugin;

    // Progress along the displayed route: each frame the marker moves to the eligible path tile
    // nearest the player, and the ETA is (walk time to that tile + remaining route time from it).
    // It counts down as the player travels, grows again when backtracking or straying off the
    // path, and mid-ride transports are interpolated separately (see the riding branch).
    private RouteOption progressRoute;
    private int remainingWaitTicks;
    @Getter(AccessLevel.PACKAGE) private int reachedIndex;
    // Remaining route time (ticks) from each path index, precomputed per route.
    private double[] remainingTicksAt;
    // The live remaining estimate chosen by the scoring pass.
    @Getter(AccessLevel.PACKAGE) private double liveRemainingTicks;
    // Distance from the player to the tile the scoring pass selected: 0 = standing on the
    // path. Arrival is only trusted at 0 — anything else may be proximity through a wall.
    private int lastSelectionDistance = Integer.MAX_VALUE;

    // Straight-line proximity is not reachability: a later leg can pass close by across a cliff the
    // route detours around, and straight-line cost always underprices a transport that exists
    // because you can't walk there. Progress therefore moves INCREMENTALLY — a few indexes per
    // update, and only while genuinely near the line — with two jump exceptions: standing exactly ON
    // a path tile at walking speed (teleport/transport landings), and ride interpolation.
    // Progress-selection thresholds live in RouteProgress (the unit-testable tracker); this alias
    // remains for the vehicle-speed heuristic below.
    private static final int NEAR_DISTANCE = RouteProgress.NEAR_DISTANCE;
    /**
     * Arrival radius for SAILING legs: the tracked position is the hull's anchor tile, and a
     * boat stops short — hull clearance, quarter-tile velocity snapping, and the game halting
     * adjacent to the target can leave the anchor several tiles out while the bow touches it.
     */
    private static final int SEA_NEAR_DISTANCE = 12;
    // Walk-distance flood memo (see updateProgress): recomputed only when the player's tile changes.
    private Map<Integer, Integer> walkCache;
    private int walkCacheTile = UNDEFINED;
    private static final double VEHICLE_TILES_PER_SECOND = 4.5;
    private static final long SPEED_SAMPLE_MILLIS = 400;
    private long speedSampleAt;
    private int speedSamplePosition = UNDEFINED;
    @Getter(AccessLevel.PACKAGE) private double speedTilesPerSecond;

    // Arrival lingering: the plugin clears the target the moment the destination is reached, which
    // would vanish the panel mid-glance. When the route disappears right after progress was at the
    // end, an "Arrived!" panel lingers instead — until clicked, or until the configurable
    // auto-dismiss timer runs out (when enabled).
    private static final long NEAR_END_GRACE_MILLIS = 4_000;
    private long nearEndAtMillis = Long.MIN_VALUE / 2;
    @Getter private boolean arrivalShowing;
    private long arrivalUntilMillis;
    // Snapshots for the arrival panel — the plugin clears the target (and its source) the moment the
    // destination is reached, so they must be captured while the route is still alive. The journey
    // start itself is owned by the plugin (movement-based), read via getJourneyStartMillis.
    private String arrivalDestination;
    private long arrivalElapsedMillis;

    private static final Color ARRIVED = new Color(0x3CC86A);

    @Inject public RouteDirectionsOverlay(Client client, ShortestPathPlugin plugin) {
        super(plugin);
        this.client = client;
        this.plugin = plugin;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override public Dimension render(Graphics2D graphics) {
        OverlaySettings display = plugin.display();
        if (!display.showDirections) return null;
        // Override RuneLite's overlay transparency on request: the base OverlayPanel only
        // substitutes the user's preferred colour when the panel still has the STANDARD
        // background, so setting our own (and restoring STANDARD when the override is off)
        // overrides or yields cleanly. The transparency spinner picks how see-through: the
        // standard colour's tone with 100% = fully invisible, 0% = solid. Every text row draws
        // with a shadow, so the panel stays readable on bare game background.
        panelComponent.setBackgroundColor(display.overrideOverlayTransparency
            ? overriddenBackground(display.overlayTransparency) : ComponentConstants.STANDARD_BACKGROUND_COLOR);
        accent = display.colourOverlayAccent;
        refreshFonts();
        long now = System.currentTimeMillis();
        RouteOption route = plugin.getDisplayedRoute();
        List<Step> steps = route == null ? List.of() : plugin.getRouteDirections(route);
        List<String> pickups = plugin.packingList();
        if (steps.isEmpty() && !pickups.isEmpty()) {
            arrivalShowing = false;
            nearEndAtMillis = Long.MIN_VALUE / 2;
            arrivalDestination = plugin.getDestinationLine();
            return renderPanel(graphics, arrivalDestination, null, pickupLines(pickups));
        }
        if (route == null) {
            // A fresh destination whose routes are still computing: the ground stays clear, the
            // HUD says so — a line that may still change is never shown as the route.
            if (plugin.isFindingRoute()) {
                arrivalShowing = false;
                return renderFinding(graphics);
            }
            // The route just ended: if progress was at the destination moments ago, this is an
            // arrival — linger with a farewell instead of vanishing mid-glance.
            if (!arrivalShowing && now - nearEndAtMillis < NEAR_END_GRACE_MILLIS) {
                long journeyStart = plugin.getJourneyStartMillis();
                startArrival(now, journeyStart == 0 ? 0 : now - journeyStart);
            }
            nearEndAtMillis = Long.MIN_VALUE / 2;
            if (arrivalShowing && now < arrivalUntilMillis) return renderArrival(graphics);
            arrivalShowing = false;
            return null;
        }
        arrivalShowing = false;
        if (steps.isEmpty()) return null;
        updateProgress(route, steps, now);
        // "About to arrive" needs more than a small ETA — straight-line proximity can undercut
        // walls (the goal one tile away across a fence). It must be EARNED: standing exactly on
        // a path tile in the final stretch, with no unopened door left between here and the end.
        if (liveRemainingTicks <= 3.5 && lastSelectionDistance == 0 && lastLegClear(route, steps))
            nearEndAtMillis = now;

        // The first step whose span the player hasn't finished yet is the one being executed.
        int current = currentStepIndex(steps);

        arrivalDestination = plugin.getDestinationLine();
        List<Line> lines = pickupLines(pickups);
        // Drifting off the drawn path: warn before the route is recomputed (the middle of the three
        // distance bands — see ShortestPathPlugin's off-route handling).
        if (plugin.isOffRouteWarning()) {
            // With auto-recalculate off the route is deliberately kept, so don't promise a recompute.
            lines.add(new Line(plugin.isAutoRecalculateEnabled() ? "Off route — recomputing if you drift further"
                : "Off route", fontNext, OFF_ROUTE));
        }

        // Window: collapse all but the most recent completed step into one summary line, then show
        // the current step and what follows, capped.
        int windowStart = max(0, current - 1);
        if (windowStart > 0)
            lines.add(new Line("✓ " + windowStart + (windowStart == 1 ? " step done" : " steps done"), fontOther, Color.GRAY));
        // The line budget is the player's ("Steps shown"): a long route folds into "… N more".
        int maxLines = display.directionsSteps;
        int shown = 0;
        int i = windowStart;
        for (; i < steps.size() && shown < maxLines; i++, shown++) {
            Step step = steps.get(i);
            String stepText = i >= current && step.isDoor() ? doorStepText(route, step) : step.getText();
            String text = (i + 1) + ". " + stepText;
            Color colour;
            Font font;
            if (i < current) {
                text = "✓ " + text;
                colour = Color.GRAY;
                font = fontOther;
            }
            else if (i == current) {
                colour = nearEnd(step) ? colorLerp(new Color(accent.getRGB()), Color.WHITE, 0.35) : accent;
                font = fontCurrent;
            }
            else if (i == current + 1) {
                colour = NEXT;
                font = fontNext;
            }
            else {
                colour = UPCOMING;
                font = fontOther;
            }
            lines.add(new Line(text, font, colour));
            // The withdraw step's per-item list: indented, un-numbered, no own time.
            for (var detail : step.getDetails()) {
                if (shown + 1 >= maxLines) break;
                lines.add(new Line("      • " + detail, fontOther, colour));
                shown++;
            }
        }
        if (i < steps.size()) lines.add(new Line("… " + (steps.size() - i) + " more", fontOther, Color.GRAY));

        return renderPanel(graphics, arrivalDestination, "ETA: " + RouteDirections.formatTicks(liveRemainingTicks), lines);
    }

    /** Size the destination and ETA together, then use the full body width for each instruction. */
    private Dimension renderPanel(Graphics2D graphics, String destination, String eta, List<Line> lines) {
        // The bounds scale with the text-size preset (2x for Large) — at doubled glyph widths a
        // fixed cap would ellipsize twice as much of every step.
        float widthScale = fontCurrent.getSize2D() / 16f;
        int contentWidth = round(MIN_WIDTH * widthScale);
        boolean header = !plugin.display().compactOverlay;
        String title = labelFor(fontCurrent, destination == null || destination.isBlank() ? "GPS" : destination);
        TextLayout badge = header && eta != null ? new TextLayout(eta, fontOther, graphics.getFontRenderContext()) : null;
        int titleX = 8 + round(13 * widthScale);
        int rightInset = badge == null ? 6 : badgeWidth(badge) + 8;
        if (header) contentWidth = max(contentWidth, titleX + graphics.getFontMetrics(fontCurrent).stringWidth(title) + rightInset);
        for (var line : lines) {
            // A centred line (arrival, finding) reads as a label, not a list row: give it the
            // margin on both sides, or the text hugs the panel edges.
            int width = graphics.getFontMetrics(line.font).stringWidth(line.left)
                + (line.centred ? 2 * PANEL_PADDING : PANEL_PADDING);
            contentWidth = max(contentWidth, width);
        }
        int panelWidth = min(contentWidth, round(MAX_WIDTH * widthScale));
        panelComponent.setPreferredSize(new Dimension(panelWidth, 0));

        // RuneLite can override the computed width when the player resizes the overlay.
        int bodyWidth = getPreferredSize() == null ? panelWidth : getPreferredSize().width;
        LineComponent heading = header ? LineComponent.builder().left(" ").leftFont(fontCurrent).build() : null;
        if (header) panelComponent.getChildren().add(heading);
        for (var line : lines) {
            // Centred rows reserve one line; their text is positioned after the panel is sized.
            String body = line.centred ? " " : ellipsize(graphics, line.font, line.left, bodyWidth - PANEL_PADDING);
            panelComponent.getChildren().add(LineComponent.builder().left(body)
                .leftColor(line.colour).leftFont(line.font).build());
        }

        Dimension dimension = super.render(graphics);
        if (dimension != null) {
            if (header) {
                int dividerY = heading.getBounds().y + heading.getBounds().height - 1;
                drawTitle(graphics, dimension, dividerY, titleX, ellipsize(graphics, fontCurrent, title, dimension.width - titleX - rightInset));
                if (badge != null) drawEtaBadge(graphics, dimension, badge, dividerY);
            }
            drawCentredLines(graphics, dimension, lines);
        }
        return dimension;
    }

    /**
     * Draws the trailing centred lines over their reserved spacer rows, anchored bottom-up to the
     * panel's bottom edge. TextLayout's tight glyph bounds centre the text properly — the
     * RuneScape fonts' metrics don't match their visual size (see {@link #drawEtaBadge}).
     */
    private void drawCentredLines(Graphics2D graphics, Dimension panelSize, List<Line> lines) {
        float bottom = panelSize.height - 7;
        for (int i = lines.size() - 1; i >= 0; i--) {
            Line line = lines.get(i);
            if (!line.centred) break;
            if (line.left.isBlank()) {
                // A blank centred line is vertical air: its row is reserved in the panel, and the
                // text above it moves up by half that row (a full row would leave it floating).
                bottom -= line.font.getSize() / 2f + 5;
                continue;
            }
            var layout = new TextLayout(line.left, line.font, graphics.getFontRenderContext());
            Rectangle2D bounds = layout.getBounds();
            float x = (float) ((panelSize.width - bounds.getWidth()) / 2 - bounds.getX());
            // Place the glyph box's bottom on the anchor, then move the anchor up past it.
            float baseline = (float) (bottom - bounds.getHeight() - bounds.getY());
            drawLayout(graphics, layout, x, baseline, line.colour);
            bottom -= bounds.getHeight() + 5;
        }
    }

    /** Draws laid-out text with the stock one-pixel drop shadow (spacing-neutral in every mode). */
    private static void drawLayout(Graphics2D graphics, TextLayout layout, float x, float baseline, Color colour) {
        graphics.setColor(Color.BLACK);
        layout.draw(graphics, x + 1, baseline + 1);
        graphics.setColor(colour);
        layout.draw(graphics, x, baseline);
    }

    /**
     * The overridden overlay background: the standard background's tone at the configured
     * TRANSPARENCY (100% = invisible, 0% = solid), so a partially visible override still matches
     * RuneLite's palette. Never null — a null would re-enable the base panel's colour handling.
     */
    private static Color overriddenBackground(int transparencyPercent) {
        int alpha = max(0, min(255, round(255 * (100 - transparencyPercent) / 100f)));
        return colorWithAlpha(ComponentConstants.STANDARD_BACKGROUND_COLOR, alpha);
    }

    /** Rebuilds the three fonts when the custom font changes or is switched on or off. */
    private void refreshFonts() {
        OverlaySettings display = plugin.display();
        FontType custom = display.useCustomOverlayFont ? display.overlayFont : null;
        if (custom == currentFont) return;
        currentFont = custom;
        Font[] fonts = fontsFor(custom);
        fontCurrent = fonts[0];
        fontNext = fonts[1];
        fontOther = fonts[2];
    }

    /**
     * The fonts for the current step, the next step and the rest. A custom font (RuneLite's font
     * editor) draws every line, the current step in bold; without one, the native RuneScape faces.
     */
    static Font[] fontsFor(FontType custom) {
        if (custom != null) {
            Font base = custom.getFont();
            return new Font[]{base.deriveFont(base.getStyle() | Font.BOLD), base, base};
        }
        return new Font[]{getRunescapeBoldFont(), getRunescapeFont(), getRunescapeSmallFont()};
    }

    /**
     * Decorated header drawn over the reserved top row: a small location-pin glyph, the destination and
     * a navigation-blue rule under the header separating it from the steps.
     */
    private void drawTitle(Graphics2D graphics, Dimension panelSize, int dividerY, int titleX, String title) {
        // All header geometry scales with the header font (1x at the native 16, 2x for Large).
        float s = fontCurrent.getSize2D() / 16f;
        int px = 8;
        int py = max(1, (dividerY - round(13 * s)) / 2);
        // The destination's glyph: a location pin, or a bank while a bank trip will resume a
        // replaced route (the destination line says what comes after it).
        Graphics2D glyph = (Graphics2D) graphics.create();
        try {
            glyph.translate(px, py);
            glyph.scale(s, s);
            glyph.setColor(accent);
            if (plugin.isBankDetour()) {
                glyph.fillPolygon(new int[]{0, 10, 5}, new int[]{4, 4, 0}, 3);
                glyph.fillRect(0, 4, 10, 1);
                for (int x = 1; x < 9; x += 3) glyph.fillRect(x, 5, 2, 6);
                glyph.fillRect(0, 11, 10, 2);
            }
            else {
                glyph.fillOval(0, 0, 9, 9);
                glyph.fillPolygon(new int[]{1, 8, 4}, new int[]{7, 7, 13}, 3);
                glyph.setColor(new Color(0x101010));
                glyph.fillOval(3, 3, 3, 3);
            }
        }
        finally {
            glyph.dispose();
        }

        if (!title.isEmpty()) {
            var layout = new TextLayout(title, fontCurrent, graphics.getFontRenderContext());
            Rectangle2D bounds = layout.getBounds();
            drawLayout(graphics, layout, titleX, (float) ((dividerY - bounds.getHeight()) / 2 - bounds.getY()), Color.WHITE);
        }
        graphics.setColor(colorWithAlpha(accent, 170));
        graphics.drawLine(4, dividerY, panelSize.width - 4, dividerY);
    }

    private static int badgeWidth(TextLayout layout) { return (int) ceil(layout.getBounds().getWidth()) + 12; }

    /**
     * The ETA as a floating pill overlapping the panel's top-right corner — a badge rather than a
     * list row, map-app style.
     */
    private void drawEtaBadge(Graphics2D graphics, Dimension panelSize, TextLayout layout, int dividerY) {
        // TextLayout gives the glyphs' tight pixel bounds — the RuneScape fonts' metrics (ascent,
        // leading) don't match their visual size, which kept mis-centring the text in the pill.
        Rectangle2D bounds = layout.getBounds();
        int width = badgeWidth(layout);
        int height = min(dividerY - 2, (int) ceil(bounds.getHeight()) + 8);
        // Right edge pinned just inside the panel corner; the pill grows leftward as the countdown's
        // text widens. No overhang: with the overlay snapped to the screen edge, an overhanging pill
        // gets clipped and its text looks misaligned.
        int x = panelSize.width - width - 2;
        int y = (dividerY - height) / 2;

        graphics.setColor(accent);
        graphics.fillRoundRect(x, y, width, height, 8, 8);
        graphics.setColor(accent.darker());
        graphics.drawRoundRect(x, y, width, height, 8, 8);
        // Centre the tight glyph box inside the pill on both axes.
        float textX = (float) (x + (width - bounds.getWidth()) / 2 - bounds.getX());
        float textY = (float) (y + (height - bounds.getHeight()) / 2 - bounds.getY());
        drawLayout(graphics, layout, textX, textY, Color.WHITE);
    }

    /**
     * One pending panel line: collected first so the panel can be sized to the widest line before
     * any component is built.
     */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE) private static final class Line {
        private final String left;
        private final Font font;
        private final Color colour;
        // Centred lines are reserved as spacer rows and custom-drawn centred over the panel
        // afterwards — LineComponent only aligns left/right. Only trailing lines may be centred.
        private final boolean centred;

        private Line(String left, Font font, Color colour) {
            this(labelFor(font, left), font, colour, false);
        }

    }

    /** Fall back to readable punctuation when the selected face lacks a direction marker. */
    static String labelFor(Font font, String text) {
        if (font.canDisplayUpTo(text) < 0) return text;
        return text.replace("• ", "- ").replace("✓ ", "").replace("🍄 ", "").replace("⛵ ", "").replace("→", "->").replace('’', '\'');
    }

    /**
     * Truncates a line to {@code maxWidth} instead of letting LineComponent wrap it — wrapped steps
     * blur into their neighbours and break the list rhythm. With the panel sized to its content this
     * only kicks in past {@link #MAX_WIDTH}.
     */
    private static String ellipsize(Graphics2D graphics, Font font, String text, int maxWidth) {
        FontMetrics metrics = graphics.getFontMetrics(font);
        if (metrics.stringWidth(text) <= maxWidth) return text;
        String suffix = font.canDisplay('…') ? "…" : "...";
        if (metrics.stringWidth(suffix) > maxWidth) return "";
        int end = text.length();
        while (metrics.stringWidth(text.substring(0, end) + suffix) > maxWidth)
            end = text.offsetByCodePoints(end, -1);
        return text.substring(0, end) + suffix;
    }

    /**
     * Live wording for a pending door step: a door that already stands open needs walking
     * through, not opening. Out-of-scene doors keep the "Open" default — regular doors shut
     * themselves, so closed is the safe assumption until the door is visible.
     */
    private String doorStepText(RouteOption route, Step step) {
        ClosedDoors.Door door = RouteVerdicts.stepDoor(route.getPath(), step);
        if (door != null && ClosedDoors.state(client, door) == ClosedDoors.State.OPEN) return "Go through " + door.name;
        return step.getText();
    }

    /**
     * Whether the current step is nearly finished: within the last fifth (or last 3 tiles) of its
     * span. Only meaningful for longer spans — short steps (a teleport edge) flip states quickly
     * anyway.
     */
    private boolean nearEnd(Step step) {
        int span = step.getEndIndex() - step.getStartIndex();
        return span >= 8 && step.getEndIndex() - reachedIndex <= max(3, span / 5);
    }

    /**
     * The HUD while a fresh destination's routes compute: no route yet, just the label with a row
     * of air above and below it. Static text on purpose — animated dots shift the centred label
     * and the panel width a few pixels every beat, which reads as jitter, not progress.
     */
    private Dimension renderFinding(Graphics2D graphics) {
        return renderPanel(graphics, plugin.getDestinationLine(), null, List.of(
            new Line(" ", fontOther, UPCOMING), new Line("Finding the best route...", fontCurrent, NEXT, true),
            new Line(" ", fontOther, NEXT, true)));
    }

    /** Shows the saved destination and the total elapsed journey time until dismissed. */
    private Dimension renderArrival(Graphics2D graphics) {
        return renderPanel(graphics, arrivalDestination, null, List.of(
            new Line("Arrived!", fontCurrent, ARRIVED, true),
            new Line("in " + RouteDirections.formatDuration((int) (arrivalElapsedMillis / 1000)), fontNext, NEXT, true),
            new Line("(click to dismiss)", fontOther, Color.GRAY, true)));
    }

    private List<Line> pickupLines(List<String> pickups) {
        List<Line> lines = new ArrayList<>();
        for (String pickup : pickups) lines.add(new Line("Planned pickup: " + pickup, fontOther, NEXT));
        return lines;
    }

    /** Hides the lingering "Arrived!" panel (the right-click menu's "Dismiss Arrival"). */
    public void dismissArrival() { arrivalShowing = false; }

    /** Whether the lingering "Arrived!" panel is what the overlay currently shows. */

    /**
     * Dismisses the arrival panel when {@code point} (canvas coordinates) is inside it. Called from
     * the plugin's mouse listener; returns true when the click was consumed.
     */
    public boolean dismissArrivalAt(Point point) {
        if (!arrivalShowing) return false;
        Rectangle bounds = getBounds();
        if (bounds == null || !bounds.contains(point)) return false;
        arrivalShowing = false;
        return true;
    }

    /**
     * Latches the "Arrived!" panel. Called by the plugin the moment it clears the target on arrival,
     * so arrival is shown even when the near-end proximity stamp never happened — e.g. a destination
     * set while already at it, which the plugin clears on the very next tick before the route renders.
     */
    public void markArrived(String destinationLine, long elapsedMillis) {
        arrivalDestination = destinationLine;
        startArrival(System.currentTimeMillis(), elapsedMillis);
    }

    private void startArrival(long now, long elapsedMillis) {
        arrivalElapsedMillis = max(0, elapsedMillis);
        arrivalShowing = true;
        arrivalUntilMillis = plugin.display().arrivalAutoDismiss ? now + plugin.display().arrivalDismissSeconds * 1000L : Long.MAX_VALUE;
    }

    /**
     * Moves the progress marker to the eligible path tile nearest the player, preferring the one
     * closest to the previous position on ties — so standing where the path crosses itself doesn't
     * teleport the highlight to the other pass. The ETA is then (walk time to that tile + remaining
     * route time from it). No same-plane tile at all (e.g. an off-route dungeon detour) freezes the
     * estimate.
     */
    void updateProgress(RouteOption route, List<Step> steps, long now) {
        List<PathStep> path = route.getPath();
        if (route != progressRoute) {
            progressRoute = route;
            reachedIndex = 0;
            remainingWaitTicks = path.size() < 2 ? 0 : path.get(1).getWaitTicks();
            remainingTicksAt = buildRemainingTicks(route, steps);
            liveRemainingTicks = remainingTicksAt.length > 0 ? remainingTicksAt[0] : 0;
        }
        if (remainingTicksAt.length != path.size()) return;
        // Boat-aware: aboard, the raw local position is in the boat's sub-WorldView — the
        // tracker froze the moment the player boarded. UNDEFINED transients (view swaps)
        // simply skip this frame's update.
        int playerPacked = plugin.getPlayerLocation();
        if (playerPacked == UNDEFINED) return;
        int playerPlane = unpackWorldPlane(playerPacked);

        // Rolling speed estimate (tiles/second): faster than any running player means a transport is
        // carrying us — freeze the estimate until we land instead of scoring transient positions.
        // The house is a virtual graph tile. Neither entering nor leaving it measures travel speed.
        boolean houseTransition = (playerPacked == PlayerOwnedHouse.LANDING) != (speedSamplePosition == PlayerOwnedHouse.LANDING);
        if (houseTransition || speedSamplePosition == UNDEFINED || now - speedSampleAt >= SPEED_SAMPLE_MILLIS) {
            if (houseTransition) speedTilesPerSecond = 0;
            else if (speedSamplePosition != UNDEFINED && now > speedSampleAt) {
                // A plane change between samples reads as a big move (stairs/teleports).
                int moved = unpackWorldPlane(speedSamplePosition) == playerPlane ? distanceBetween(speedSamplePosition, playerPacked)
                    : NEAR_DISTANCE * 2;
                speedTilesPerSecond = moved * 1000.0 / (now - speedSampleAt);
            }
            speedSampleAt = now;
            speedSamplePosition = playerPacked;
        }
        // Speed alone cannot see a slow boat: 2 tiles/tick equals running speed, so the
        // vehicle threshold never trips aboard and the ETA froze (field report at sea). The
        // boarded varbit says it plainly.
        boolean onBoat = aboard();
        if (onBoat || speedTilesPerSecond > VEHICLE_TILES_PER_SECOND) {
            // Mid-transport: interpolate through the ride geometrically. Distance to the landing
            // tile over the full hop length gives the fraction completed; the ETA becomes the
            // remainder of the ride plus everything after it. Progress itself (step completion)
            // still only advances on landing — and mid-flight never counts as standing on the
            // path, so a ride passing over the destination can't stamp an arrival.
            lastSelectionDistance = Integer.MAX_VALUE;
            Step ride = currentStep(steps);
            // Aboard, the ride is found by GEOMETRY: boarding happens from range, so the
            // boarding node may never have been stood on — currentStep would stay the walk
            // leg forever, freezing the list at "Walk" and never stamping the arrival. The
            // sail step whose cached track passes nearest the boat is the active one; being
            // aboard also means everything before its departure node is done.
            if (onBoat) {
                Step sail = activeSailRide(route, steps, playerPacked);
                if (sail != null) {
                    ride = sail;
                    reachedIndex = max(reachedIndex, sail.getStartIndex());
                }
            }
            if (ride != null && ride.isTransport()) {
                int origin = path.get(max(0, ride.getStartIndex())).getPackedPosition();
                int destination = path.get(ride.getEndIndex()).getPackedPosition();
                // Sailing rides follow a CURVED track: the embarked world position scores
                // directly against the leg's own waypoints (no walls at sea, so straight-line
                // to the track IS the walk metric — the collision BFS the land selector uses
                // cannot flood a sealed ocean). Progress advances waypoint by waypoint; the
                // last waypoint, or proximity to the landing, stamps the arrival — that is
                // what greys the sailed stretch and completes water-pin routes.
                boolean sailingRide = route.sailingJumpDepartures().contains(ride.getStartIndex());
                // Proximity to the landing IS arrival — checked before anything track-based,
                // because the live learner invalidates the track cache exactly when arriving
                // at an obstacle-rich port, and the stamp must not depend on a cache.
                if (sailingRide && distanceBetween(playerPacked, destination)
                    <= SEA_NEAR_DISTANCE) {
                    finishSail(ride);
                    return;
                }
                int[] track = sailingRide ? SailingSea.seaPath(origin, destination) : null;
                if (track != null && track.length > 1) {
                    int nearest = SailingSea.nearestWaypoint(track, playerPacked, Integer.MAX_VALUE);
                    if (nearest < 0) return;
                    // Last FEW waypoints, not the literal last: waypoints are decimated
                    // (every 3rd tile) and the hull parks short of the pin.
                    if (nearest >= track.length - 3) finishSail(ride);
                    else updateRideEta(ride, 1 - nearest / (double) (track.length - 1));
                }
                else if (unpackWorldPlane(destination) == playerPlane) {
                    double total = distanceBetween(origin, destination);
                    if (total > 4) updateRideEta(ride, min(1, distanceBetween(playerPacked, destination) / total));
                }
            }
            return;
        }

        // The first uncrossed door ahead gates progress: straight-line proximity sees through a
        // closed door (path tiles beyond it are physically a wall's width away — even adjacent,
        // from the near doorway tile), so several door steps used to complete at once while
        // still outside. Anything at or past that edge only counts once the player is standing
        // exactly on the path beyond it, which a one-tile doorway forces anyway.
        int doorGate = Integer.MAX_VALUE;
        for (var step : steps) {
            if (step.isDoor() && step.getEndIndex() > reachedIndex) {
                doorGate = step.getEndIndex();
                break;
            }
        }

        // Round trips: the return leg often retraces the outbound street, so its tiles match the
        // player's position from the very first step OUT. Until the turnaround (the destination)
        // has been reached, return-leg indexes are ineligible — otherwise walking out reads as
        // coming back and the route completes instantly.
        int turnaround = route.getTurnaroundIndex();
        int returnGate = (turnaround >= 0 && reachedIndex < turnaround - 2) ? turnaround : Integer.MAX_VALUE;

        // Progress = the eligible path tile NEAREST the player by WALKING distance (ties broken
        // toward the current position) — see RouteProgress for the wall-aware maze rules; the
        // selection logic lives there so it is unit-testable. The ETA is derived from the selected
        // tile afterwards, keeping its walk-back charge without steering the selection.
        // The BFS is memoized by player tile: render runs per FRAME, but the flood only changes
        // when the player's tile does (game movement is tick-paced) — ~2 floods/s instead of ~100.
        if (playerPacked != walkCacheTile) {
            walkCache = RouteProgress.walkDistances(plugin.getCollisionMap(), playerPacked, RouteProgress.REACH_RADIUS);
            walkCacheTile = playerPacked;
        }
        RouteProgress.Result selection = RouteProgress.select(path, reachedIndex, doorGate, returnGate, playerPacked, walkCache);
        if (selection == null)
            // Nowhere near the route (long off-path detour): hold the last honest estimate.
            return;
        reachedIndex = selection.index;
        var config = plugin.getPathfinderConfig();
        double walkBack = selection.distance * (config == null ? 1 : max(1, config.getUnitsPerTile())) / 2.0;
        liveRemainingTicks = walkBack + remainingTicksAt[selection.index];
        if (reachedIndex + 1 < path.size()) {
            PathStep next = path.get(reachedIndex + 1);
            if (next.getWaitTicks() > 0) {
                // The in-game cooldown keeps running while stationary, or while choosing a different route.
                remainingWaitTicks = TravelCooldowns.remainingTicks(next.getTransport(), client::getVarpValue, now);
                liveRemainingTicks += max(0, remainingWaitTicks - walkBack) - next.getWaitTicks();
            }
        }
        lastSelectionDistance = selection.distance;
    }

    /**
     * Whether the remaining leg is clear of doors that haven't been seen open — the "green"
     * condition for arrival: a small ETA behind a still-closed (or unverified) door is not
     * an arrival.
     */
    private boolean lastLegClear(RouteOption route, List<Step> steps) {
        List<PathStep> path = route.getPath();
        for (var step : steps) {
            if (!step.isDoor() || step.getEndIndex() <= reachedIndex) continue;
            ClosedDoors.Door door = RouteVerdicts.stepDoor(path, step);
            if (door != null && ClosedDoors.state(client, door) != ClosedDoors.State.OPEN) return false;
        }
        return true;
    }

    /**
     * Progress state exposed for the debug snapshot.
     */

    /**
     * The tracked progress along {@code route}, or 0 when that route isn't the one being
     * tracked (different selection, or nothing tracked yet).
     */
    int reachedIndexFor(RouteOption route) { return route == progressRoute ? reachedIndex : 0; }

    /**
     * The step the player is currently executing: the first whose span isn't finished.
     */
    Step currentStep(List<Step> steps) { return steps.isEmpty() ? null : steps.get(currentStepIndex(steps)); }

    private int currentStepIndex(List<Step> steps) {
        for (int i = 0; i < steps.size(); i++)
            if (!finished(steps.get(i))) return i;
        return steps.size() - 1;
    }

    /**
     * A step is finished once the player has passed its last path node — EXCEPT the boarding
     * half of a sailing leg, which shares its node with the walk that leads there: standing on
     * the dock is not boarding, only the BOARDED varbit finishes it.
     */
    private boolean finished(Step step) {
        if (step.getEndIndex() > reachedIndex) return false;
        if (step.isWait() && step.getStartIndex() == reachedIndex) return remainingWaitTicks == 0;
        return !step.isEmbark() || aboard();
    }

    private void finishSail(Step ride) {
        reachedIndex = max(reachedIndex, ride.getEndIndex());
        liveRemainingTicks = remainingTicksAt[ride.getEndIndex()];
        // Sea arrival counts as standing on the selected endpoint for the arrival banner.
        lastSelectionDistance = 0;
    }

    /**
     * The sailing ride step whose cached sea track passes nearest the aboard player (within
     * 30 tiles), or null: multiple sail legs in one route disambiguate by geometry.
     */
    private Step activeSailRide(RouteOption route, List<Step> steps, int playerPacked) {
        List<PathStep> path = route.getPath();
        Step best = null;
        int bestDistance = 30;
        for (var step : steps) {
            if (!step.isTransport() || step.getEndIndex() >= path.size() || !route.sailingJumpDepartures().contains(step.getStartIndex()))
                continue;
            int origin = path.get(max(0, step.getStartIndex())).getPackedPosition();
            int destination = path.get(step.getEndIndex()).getPackedPosition();
            int[] track = SailingSea.seaPath(origin, destination);
            // If the sea track was invalidated while approaching a port, its endpoints still identify the leg.
            int distance = Integer.MAX_VALUE;
            if (track == null) distance = min(distanceBetween(playerPacked, origin), distanceBetween(playerPacked, destination));
            else {
                int nearest = SailingSea.nearestWaypoint(track, playerPacked, bestDistance);
                if (nearest >= 0) distance = distanceBetween(playerPacked, track[nearest]);
            }
            if (distance < bestDistance) {
                bestDistance = distance;
                best = step;
            }
        }
        return best;
    }

    /** Whether the player is at the helm (SAILING_BOARDED_BOAT). */
    private boolean aboard() { return client.getVarbitValue(VarbitID.SAILING_BOARDED_BOAT) != 0; }

    /** A ride's duration as the ETA table sees it, so mid-ride interpolation stays on the same line. */
    private void updateRideEta(Step ride, double remaining) {
        int start = ride.startIn(remainingTicksAt.length);
        int end = ride.endIn(remainingTicksAt.length, start);
        double duration = progressRoute.sailingJumpDepartures().contains(start) ? ride.getTicks()
            : max(0, remainingTicksAt[start] - remainingTicksAt[end] - progressRoute.getPath().get(end).getWaitTicks());
        liveRemainingTicks = remainingTicksAt[end] + duration * remaining;
    }

    static double[] buildRemainingTicks(RouteOption route, List<Step> steps) {
        List<PathStep> path = route.getPath();
        int pathSize = path.size();
        var elapsed = RouteDirections.elapsedAt(path);
        if (elapsed != null) {
            var exact = new double[pathSize];
            for (int i = 0; i < pathSize; i++) exact[i] = (elapsed[pathSize - 1] - elapsed[i]) / (double) CostUnits.UNITS_PER_TICK;
            return exact;
        }
        var remaining = new double[pathSize];
        double after = 0;
        for (int s = steps.size() - 1; s >= 0; s--) {
            Step step = steps.get(s);
            int start = step.startIn(pathSize);
            int end = step.endIn(pathSize, start);
            if (step.isWait()) {
                after += step.getTicks();
                remaining[start] = after;
                continue;
            }
            int span = max(1, end - start);
            for (int i = end; i >= start; i--) {
                double throughStep = step.getTicks() * ((end - i) / (double) span);
                remaining[i] = max(remaining[i], after + throughStep);
            }
            after += step.getTicks();
        }
        return remaining;
    }
}
