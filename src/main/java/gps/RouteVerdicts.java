package gps;

import gps.pathfinder.*;
import java.util.*;
import java.util.function.*;

/**
 * Judgements about a route (plan step L28, out of the plugin class): whether its endpoint is
 * close enough to the targets to count as reached, and where along it the player cannot
 * click-walk yet. Pure over the route, the targets and the configured tolerance.
 */
final class RouteVerdicts {
    /**
     * Whether a route that stopped short ends too far from every target to count as reached for
     * colouring: a route that stops at the closest reachable tile (the exact target being an NPC
     * or object spot) still counts while its endpoint is within {@code tolerance}.
     */
    static boolean endTooFar(RouteOption route, Set<Integer> targets, int tolerance) {
        if (route.isReached()) return false;
        var path = route.getPath();
        if (path == null || path.isEmpty() || targets.isEmpty()) return false;
        return WorldPointUtil.nearestDistance(arrivalTile(route), targets) > tolerance;
    }

    /**
     * Whether a route actually gets to the target: the exact tile, or, for object and other
     * adjacent destinations that legitimately end beside the goal (a bank booth, an altar),
     * within {@code tolerance} of it. False means the destination cannot be reached and the route
     * only got to the closest reachable tile. Judged on the route's own endpoint, so a target
     * reachable only by a teleport is not misreported.
     */
    static boolean reachesTarget(RouteOption route, Set<Integer> targets, int tolerance) {
        return route != null && !endTooFar(route, targets, tolerance);
    }

    static int arrivalTile(RouteOption route) {
        if (route == null || route.getPath().isEmpty()) return WorldPointUtil.UNDEFINED;
        return route.getPath().get(route.isRoundTrip() ? route.getTurnaroundIndex() : route.getPath().size() - 1).getPackedPosition();
    }

    static ClosedDoors.Door stepDoor(List<PathStep> path, RouteDirections.Step step) {
        if (step.getStartIndex() < 0 || step.getEndIndex() >= path.size()) return null;
        return ClosedDoors.doorBetween(path.get(step.getStartIndex()).getPackedPosition(), path.get(step.getEndIndex()).getPackedPosition());
    }

    /**
     * The first path index the player cannot click-walk to yet: at or beyond the first obstacle
     * ahead of {@code progress} they must interact with to cross (an agility shortcut, stairs, or
     * a door not seen open, per {@code doorOpen}). The path from there is drawn blocked.
     * {@link Integer#MAX_VALUE} when nothing ahead blocks.
     */
    static int blockedFromIndex(List<PathStep> path, List<RouteDirections.Step> steps, int progress, Predicate<ClosedDoors.Door> doorOpen) {
        for (var step : steps) {
            if (!step.gatesWalk() || step.getEndIndex() <= progress) continue;
            if (step.isDoor()) {
                ClosedDoors.Door door = stepDoor(path, step);
                if (door == null || doorOpen.test(door)) continue;
            }
            return step.getEndIndex();
        }
        return Integer.MAX_VALUE;
    }
}
