package gps;

import java.awt.*;
import java.awt.geom.*;

/**
 * Draws a small triangular arrowhead at the end of a line segment, rotated to the segment's
 * direction, in the current colour of the graphics context.
 * <p>
 * Adapted from Quest Helper's {@code DirectionArrow.drawLineArrowHead}
 * (Copyright (c) 2021, Zoinkwiz &lt;https://github.com/Zoinkwiz&gt;, BSD 2-Clause licence),
 * as also used by the port-tasks plugin.
 */
public final class ArrowHead {
    private static final Shape UNIT_HEAD = new Polygon(new int[]{0, -1, 1}, new int[]{0, -2, -2}, 3);

    /**
     * Fills an arrowhead pointing from (x1, y1) towards (x2, y2), with its tip at (x2, y2).
     *
     * @param size length of the arrowhead in pixels (its width is {@code size})
     */
    public static void draw(Graphics2D graphics, double x1, double y1, double x2, double y2, double size) {
        var transform = AffineTransform.getTranslateInstance(x2, y2);
        transform.rotate(Math.atan2(y2 - y1, x2 - x1) - Math.PI / 2);
        transform.scale(size / 2, size / 2);
        graphics.fill(transform.createTransformedShape(UNIT_HEAD));
    }
}
