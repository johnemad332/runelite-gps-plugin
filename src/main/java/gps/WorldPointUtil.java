package gps;

import java.util.*;
import net.runelite.api.*;
import static net.runelite.api.Constants.CHUNK_SIZE;
import static net.runelite.api.Perspective.LOCAL_COORD_BITS;
import net.runelite.api.coords.*;

/**
 * Utility functions for packing, unpacking, and transforming {@link WorldPoint}
 * coordinates as compact {@code int} values.
 * <p>
 * A packed world point encodes {@code x}, {@code y}, and {@code plane} into a
 * single 32-bit integer using:
 *
 * <pre>
 * bits 0..14   : x (15 bits)
 * bits 15..29  : y (15 bits)
 * bits 30..31  : plane (2 bits)
 * </pre>
 * <p>
 * This representation allows efficient storage and hashing of coordinates
 * within the pathfinding data structures.
 */
public class WorldPointUtil {
    public static final int CHEBYSHEV_DISTANCE_METRIC = 1;
    public static final int EUCLIDEAN_SQUARED_DISTANCE_METRIC = 1414213562;
    public static final int MANHATTAN_DISTANCE_METRIC = 2;
    public static final int UNDEFINED = -1;

    /**
     * Packs a {@link WorldPoint} into a compact {@code int} encoding.
     *
     * @param point world point (may be {@code null}).
     * @return packed integer value, or {@link #UNDEFINED} if {@code point} is
     * {@code null}.
     */
    public static int packWorldPoint(WorldPoint point) {
        if (point == null) return -1;
        return packWorldPoint(point.getX(), point.getY(), point.getPlane());
    }

    /**
     * Packs the provided coordinate triple into a single {@code int}.
     * First 15 bits are {@code x}, next 15 bits are {@code y}, final 2 bits are the
     * plane.
     * Values are masked into range; overflow bits are discarded.
     *
     * @param x     world x (0..32767 effectively supported).
     * @param y     world y (0..32767 effectively supported).
     * @param plane plane (0..3).
     * @return packed integer representation.
     */
    public static int packWorldPoint(int x, int y, int plane) {
        return (x & 0x7FFF) | ((y & 0x7FFF) << 15) | ((plane & 0x3) << 30);
    }

    /**
     * Unpacks a packed world point into a new {@link WorldPoint} instance.
     *
     * @param tile packed coordinate.
     * @return decoded {@link WorldPoint}.
     */
    public static WorldPoint unpackWorldPoint(int tile) {
        return new WorldPoint(unpackWorldX(tile), unpackWorldY(tile), unpackWorldPlane(tile));
    }

    /**
     * Extracts the x component from a packed world point.
     *
     * @param tile packed coordinate.
     * @return x value.
     */
    public static int unpackWorldX(int tile) { return tile & 0x7FFF; }

    /**
     * Extracts the y component from a packed world point.
     *
     * @param tile packed coordinate.
     * @return y value.
     */
    public static int unpackWorldY(int tile) { return (tile >> 15) & 0x7FFF; }

    /**
     * Extracts the plane component from a packed world point.
     *
     * @param tile packed coordinate.
     * @return plane value (0..3).
     */
    public static int unpackWorldPlane(int tile) { return tile >>> 30; }

    /**
     * Offsets a packed world point by {@code (dx, dy)} on the same plane.
     *
     * @param tile base packed point.
     * @param dx          delta x to add.
     * @param dy          delta y to add.
     * @return packed point after applying deltas.
     */
    public static int dxdy(int tile, int dx, int dy) {
        return packWorldPoint(unpackWorldX(tile) + dx, unpackWorldY(tile) + dy, unpackWorldPlane(tile));
    }

    /**
     * Computes the distance between two packed points using Chebyshev metric
     * (diagonal = 1).
     */
    public static int distanceBetween(int from, int to) {
        return distanceBetween(from, to, 1);
    }

    /** Distance to the closest tile on this plane. An empty set has no reachable target. */
    static int nearestDistance(int origin, Set<Integer> targets) {
        int best = Integer.MAX_VALUE;
        for (int target : targets) best = Math.min(best, distanceBetween(origin, target));
        return best;
    }

    /**
     * Computes the 2D distance (ignoring plane) between two packed points using
     * Chebyshev metric (diagonal = 1).
     */
    public static int distanceBetween2D(int from, int to) {
        return distanceBetween2D(from, to, 1);
    }

    /**
     * Computes distance between two packed points with selectable distance metric.
     *
     * @param from first packed point.
     * @param to  second packed point.
     * @param metric       {@code 1} for Chebyshev (max), {@code 2} for Manhattan
     *                       (sum). Otherwise returns Euclidean squared distance.
     * @return distance or {@code Integer.MAX_VALUE} if plane differs.
     */
    public static int distanceBetween(int from, int to, int metric) {
        return unpackWorldPlane(from) == unpackWorldPlane(to)
            ? distanceBetween2D(from, to, metric) : Integer.MAX_VALUE;
    }

    /**
     * Computes 2D distance (ignoring plane) between two packed points with
     * selectable metric.
     *
     * @see #distanceBetween(int, int, int, int, int, int, int)
     */
    public static int distanceBetween2D(int from, int to, int metric) {
        return distanceBetween2D(unpackWorldX(from), unpackWorldY(from),
            unpackWorldX(to), unpackWorldY(to), metric);
    }

    /**
     * Computes distance between two coordinates with selectable metric; returns
     * {@code Integer.MAX_VALUE} if planes differ.
     *
     * @param ax x of first point.
     * @param ay y of first point.
     * @param az plane of first point.
     * @param bx  x of second point.
     * @param by  y of second point.
     * @param bz  plane of second point.
     * @param metric  metric selector ({@code 1}=Chebyshev, {@code 2}=Manhattan,
     *                  otherwise Euclidean squared distance).
     * @return distance or {@code Integer.MAX_VALUE} if planes differ.
     */
    public static int distanceBetween(int ax, int ay, int az, int bx, int by, int bz, int metric) {
        return az == bz ? distanceBetween2D(ax, ay, bx, by, metric) : Integer.MAX_VALUE;
    }

    /**
     * Computes a 2D distance using either Chebyshev, Manhattan or Euclidean squared
     * distance metric.
     *
     * @param ax x of first point.
     * @param ay y of first point.
     * @param bx  x of second point.
     * @param by  y of second point.
     * @param metric  metric selector ({@code 1}=Chebyshev, {@code 2}=Manhattan,
     *                  otherwise Euclidean squared distance).
     * @return distance.
     */
    public static int distanceBetween2D(int ax, int ay, int bx, int by, int metric) {
        int dx = Math.abs(ax - bx), dy = Math.abs(ay - by);

        if (metric == CHEBYSHEV_DISTANCE_METRIC) return Math.max(dx, dy);
        else if (metric == MANHATTAN_DISTANCE_METRIC) return dx + dy;

        return dx * dx + dy * dy;
    }

    /**
     * Convenience overload using Chebyshev distance between two
     * {@link WorldPoint}s.
     */
    public static int distanceBetween(WorldPoint previous, WorldPoint current) {
        return distanceBetween(previous, current, 1);
    }

    /**
     * Distance between two {@link WorldPoint}s with selectable metric.
     *
     * @see #distanceBetween(int, int, int, int, int, int, int)
     */
    public static int distanceBetween(WorldPoint previous, WorldPoint current, int metric) {
        return distanceBetween(previous.getX(), previous.getY(), previous.getPlane(),
            current.getX(), current.getY(), current.getPlane(), metric);
    }

    /** A named surface rectangle stored as name, x, y, width, height in a game data table. */
    public static WorldArea surfaceArea(String[] row) {
        return new WorldArea(Integer.parseInt(row[1]), Integer.parseInt(row[2]), Integer.parseInt(row[3]), Integer.parseInt(row[4]), 0);
    }

    /**
     * Distance from a packed point to a {@link WorldArea} using Chebyshev metric,
     * respecting plane.
     * Returns {@code Integer.MAX_VALUE} if the plane differs.
     */
    public static int distanceToArea(int tile, WorldArea area) {
        return area.getPlane() == unpackWorldPlane(tile) ? distanceToArea2D(tile, area) : Integer.MAX_VALUE;
    }

    /**
     * 2D distance (Chebyshev) from a packed point to a {@link WorldArea} ignoring
     * plane, equivalent to
     * {@link WorldArea#distanceTo(WorldPoint)} semantics in 2D.
     */
    public static int distanceToArea2D(int tile, WorldArea area) {
        return Math.max(gap(unpackWorldX(tile) - area.getX(), area.getWidth()),
            gap(unpackWorldY(tile) - area.getY(), area.getHeight()));
    }

    private static int gap(int offset, int size) {
        return Math.max(0, Math.max(-offset, offset - size + 1));
    }

    static int unpackChunkTemplateY(int chunk) { return (chunk >> 3 & 0x7FF) * CHUNK_SIZE; }

    static int unpackChunkTemplateX(int chunk) { return (chunk >> 14 & 0x3FF) * CHUNK_SIZE; }

    private static int unpackChunkTemplatePlane(int chunk) { return chunk >> 24 & 0x3; }

    /**
     * A one-line summary of an instance's template chunk origins, for debug logging: how many
     * distinct ones, their x and y spans and planes, so a house's 7040 band shows at a glance.
     * "not an instance" when the world view isn't one.
     */
    public static String describeInstanceChunks(WorldView view) {
        if (view == null || !view.isInstance()) return "not an instance";
        int[][][] chunks = view.getInstanceTemplateChunks();
        if (chunks == null) return "no chunk data";
        var seen = new HashSet<Integer>();
        var planes = new TreeSet<Integer>();
        var xs = new IntSummaryStatistics();
        var ys = new IntSummaryStatistics();
        for (var layer : chunks) {
            if (layer == null) continue;
            for (var column : layer) {
                if (column == null) continue;
                for (int chunk : column) {
                    if (chunk == -1 || !seen.add(chunk)) continue;
                    xs.accept(unpackChunkTemplateX(chunk));
                    ys.accept(unpackChunkTemplateY(chunk));
                    planes.add(unpackChunkTemplatePlane(chunk));
                }
            }
        }
        if (seen.isEmpty()) return "all chunks empty";
        var text = new StringBuilder(seen.size() + " template chunks, x " + xs.getMin() + ".." + xs.getMax() + ", y " + ys.getMin() + ".." + ys.getMax() + ", planes");
        for (int plane : planes) text.append(' ').append(plane);
        return text.toString();
    }

    public static int fromLocalInstance(Client client, Player player) {
        int id = player.getWorldView().getId();
        if (id != WorldView.TOPLEVEL) {
            // The boat is a WorldEntity in the top level; byIndex is briefly null during view
            // transitions (boarding, chunk swaps) — a single NPE here used to stall every
            // position consumer for the rest of the session. Resolution goes through
            // RuneLite's own fromLocalInstance, which stays correct on the open sea
            // (port-tasks' path matching depends on the same call mid-sail).
            var entity = client.getTopLevelWorldView().worldEntities().byIndex(id);
            LocalPoint boat = entity == null ? null : entity.getLocalLocation();
            return boat == null ? UNDEFINED : fromLocalInstance(client, boat);
        }
        return fromLocalInstance(client, player.getLocalLocation());
    }

    /**
     * Converts an instanced {@link LocalPoint} to its corresponding packed world
     * point coordinate, resolving the
     * underlying template chunk mapping and rotation.
     *
     * @param client     RuneLite client.
     * @param point local scene coordinate.
     * @return packed world point.
     */
    public static int fromLocalInstance(Client client, LocalPoint point) {
        var view = client.getWorldView(point.getWorldView());
        int plane = view.getPlane();

        if (!view.isInstance()) {
            return packWorldPoint((point.getX() >> LOCAL_COORD_BITS) + view.getBaseX(),
                (point.getY() >> LOCAL_COORD_BITS) + view.getBaseY(),
                plane);
        }

        return packWorldPoint(WorldPoint.fromLocalInstance(client, point, plane));
    }

    /**
     * Converts a packed world point to one or more packed world points representing
     * its locations within an instanced
     * map (e.g., dungeons or raids). If the current top-level world is not
     * instanced, the result contains exactly the
     * original point.
     *
     * @param client      RuneLite client.
     * @param tile packed world coordinate.
     * @return list of packed coordinates valid in the current instance.
     */
    public static PrimitiveIntList toLocalInstance(Client client, int tile) {
        var view = client.getTopLevelWorldView();

        var tiles = new PrimitiveIntList();
        if (!view.isInstance()) tiles.add(tile);
        else for (WorldPoint point : WorldPoint.toLocalInstance(view, unpackWorldPoint(tile)))
            tiles.add(packWorldPoint(point));
        return tiles;
    }

    /**
     * Converts a packed world point into a {@link LocalPoint} relative to the
     * top-level world view if it resides in
     * the currently loaded scene and on the same plane; returns {@code null}
     * otherwise.
     *
     * @param client      RuneLite client.
     * @param tile packed world point.
     * @return {@link LocalPoint} or {@code null} if out of scene or plane.
     */
    public static LocalPoint toLocalPoint(Client client, int tile) {
        var view = client.getTopLevelWorldView();

        if (view.getPlane() != unpackWorldPlane(tile)) return null;

        return LocalPoint.fromWorld(view, unpackWorldX(tile), unpackWorldY(tile));
    }
}
