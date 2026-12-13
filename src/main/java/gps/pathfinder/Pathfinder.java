package gps.pathfinder;

import java.util.*;

import java.util.function.*;
import lombok.Getter;
import gps.*;
import gps.leagues.*;

public class Pathfinder implements Runnable {
    private final PathfinderStats stats;
    private final int start;
    private final Set<Integer> targets;
    private final PathfinderConfig config;
    private final CollisionMap map;
    private final boolean targetInWilderness;
    private final boolean targetInBlockedRegion;
    // Nodes are stored structure-of-arrays style: each node is an int id into the graph, instead of
    // an object per explored tile. This keeps a whole search to a handful of arrays (issue #491).
    private final NodeGraph graph;
    private final SearchHeuristic heuristic;
    private final IntMinHeap pending;
    @Getter private final boolean astar;
    // Dial's queue preserves FIFO ties without skipping costly doors in an all-walking search.
    private final IntBucketQueue buckets;
    // Duplicate-enqueue pruner for the same searches: settle-dedup re-enqueues each tile from
    // every settled neighbour (~3-4x node volume); recording the best tentative cost per state
    // skips non-improving duplicates before their nodes are created. Improving duplicates still
    // go through, so costs stay exact.
    private final TentativeCosts tentative;
    private final VisitedTiles visited;
    // The node the search ended on (the reached target, or the best closest-tile candidate).
    private int bestLastNode = NodeGraph.NO_NODE;
    private int clockCounter;
    // Built once when the search finishes, before the node graph is released. The classic plugin
    // flow used to read a partial path progressively DURING the search; that machinery is retired -
    // every consumer now runs the search to completion and reads this snapshot.
    private volatile List<PathStep> finalPath = null;
    // Accumulated cost of the path to bestLastNode, captured before the node graph is released so
    // alternative-route ranking has a total cost without re-walking the (released) chain.
    private volatile int finalCost = -1;
    private volatile int closestReachedPoint = WorldPointUtil.UNDEFINED;
    private int bestRemainingDistance = Integer.MAX_VALUE;
    private int bestTravelledDistance = Integer.MAX_VALUE;
    private int bestX = Integer.MAX_VALUE;
    private int bestY = Integer.MAX_VALUE;
    private int reachedTarget = WorldPointUtil.UNDEFINED;
    private PathTerminationReason terminationReason;
    // The targets as a plain array: the closest-tile tracking compares every target, and iterating
    // the boxed set there was measurable with large target sets ("nearest bank" has ~150).
    private final int[] targetArray;
    // Hard cost ceiling: nodes above it are never expanded. Used by the alternative-routes engine to
    // bound every search at the walk-only cost (routes costlier than walking are never shown), which
    // keeps a useless seed teleport from flooding the map. MAX_VALUE = uncapped.
    private final int costCap;
    // Optional live ceiling polled on every pop, lowered mid-search from another thread. The walk-only
    // search uses it: it starts unbounded but drops to the best route's cost as soon as the chain finds
    // one, so a walk to an unreachable/far target stops flooding the map instead of exploring it whole.
    private IntSupplier dynamicCostCap;
    // Closest-tile tracking is O(targets) per node, so during the search it only runs on every
    // UNREACHABLE_TRACK_INTERVAL-th tile (enough for the cutoff extension and the progressively
    // rendered partial path); the exact best tile is recovered in one post-pass when the search
    // ends without reaching a target.
    private static final int UNREACHABLE_TRACK_INTERVAL = 16;
    // Test-only invariant check: in heap mode the settled orderCost sequence must never decrease
    // (Dijkstra/consistent-A* property). A decrease means the heuristic overestimated somewhere
    // (inadmissibility) or an ordering-only term crept into the key — the failure modes behind
    // returned-but-not-minimal routes. Off in production; the optimality tests switch it on.
    public static volatile boolean validateSettleOrder = false;
    private int lastSettledOrderCost = Integer.MIN_VALUE;
    private int unreachableTrackCounter = 0;
    /**
     * Teleportation transports are updated when this changes.
     * Can be either:
     * 0 = all teleports can be used (e.g. Chronicle)
     * 20 = most teleports can be used (e.g. Varrock Teleport)
     * 30 = some teleports can be used (e.g. Amulet of Glory)
     * 31 = no teleports can be used
     */
    private int wildernessLevel;

    public Pathfinder(PathfinderConfig config, int start, Set<Integer> targets, int costCap, SearchHeuristic heuristic) {
        this(config, start, targets, costCap, heuristic, null);
    }

    private Pathfinder(PathfinderConfig config, int start, Set<Integer> targets, int costCap, SearchHeuristic heuristic, TravelCooldowns initial) {
        this.heuristic = heuristic;
        stats = new PathfinderStats();
        this.config = config;
        this.map = config.getMap();
        this.start = start;
        this.targets = targets;
        this.costCap = costCap;
        this.astar = heuristic != null;
        this.buckets = astar ? null : new IntBucketQueue();
        // Tentative-cost pruning in BOTH heap regimes: it drops a re-enqueue whose g did not
        // improve, and with a tile-only heuristic a non-improving g is a non-improving f, so A*
        // ordering is untouched while the graph stops holding 3-4x the settled count.
        this.tentative = new TentativeCosts(map);
        this.graph = new NodeGraph(1 << 14, heuristic, initial);
        graph.unitsPerTile = Math.max(1, config.getUnitsPerTile());
        this.pending = astar ? new IntMinHeap(graph, 4096) : null;
        visited = new VisitedTiles(map);
        targetInWilderness = WildernessChecker.isInWilderness(targets);
        targetInBlockedRegion = anyInBlockedRegion(config.getLeagueModeState(), targets);
        wildernessLevel = 31;
        // Binary search avoids boxing a tile on every visit.
        targetArray = targets.stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    private boolean isTarget(int packed) { return Arrays.binarySearch(targetArray, packed) >= 0; }

    private static boolean anyInBlockedRegion(LeagueModeState league, Set<Integer> targets) {
        return league.isSeasonal() && targets != null && targets.stream().anyMatch(league::isInBlockedRegion);
    }

    public Pathfinder(PathfinderConfig config, int start, Set<Integer> targets) {
        this(config, start, targets, Integer.MAX_VALUE, null);
    }

    /**
     * Installs a live cost ceiling polled on every pop (in addition to the fixed {@code costCap}).
     * Set before {@link #run()}; the supplier may be lowered from another thread during the search.
     */
    public void setDynamicCostCap(IntSupplier dynamicCostCap) { this.dynamicCostCap = dynamicCostCap; }

    /** Only publish completed statistics to readers on other threads. */
    public PathfinderStats getStats() { return stats.ended ? stats : null; }

    /** The finished search's path (empty before {@link #run()} completes). */
    public List<PathStep> getPath() {
        List<PathStep> finalised = finalPath;
        return finalised != null ? finalised : List.of();
    }

    public PathfinderResult getResult() {
        PathfinderStats currentStats = getStats();
        if (currentStats == null) return null;

        List<PathStep> currentPath = getPath();
        boolean reached = reachedTarget != WorldPointUtil.UNDEFINED;
        int target = reached ? reachedTarget : (targets.isEmpty() ? WorldPointUtil.UNDEFINED : targets.iterator().next());
        // getStats() only returns non-null once the search has ended, so the snapshot is set.
        return new PathfinderResult(start, target, reached, currentPath, closestReachedPoint, finalCost, currentStats.getNodesChecked(),
            currentStats.getTransportsChecked(),
            currentStats.getElapsedTimeNanos(),
            terminationReason
        );
    }

    private void addNeighbors(int node, boolean nodeIsTile, int nodePacked) {
        PrimitiveIntList nodes = map.getNeighbors(node, visited, config, wildernessLevel, targetInWilderness, graph, tentative);
        int count = nodes.size();
        for (int i = 0; i < count; i++) {
            int neighbor = nodes.get(i);
            if (neighbor == NodeGraph.NO_NODE) continue;
            // Each graph.xxx(id) re-indexes a backing array, so read each neighbour field once and
            // reuse the loop-invariant node fields passed in (the JIT cached these for free when nodes
            // were objects, but not when they are int ids into structure-of-arrays storage).
            boolean neighborIsTile = graph.isTile(neighbor);
            if (nodeIsTile && neighborIsTile) {
                int neighborPacked = graph.packedPosition(neighbor);
                if (config.avoidWilderness(nodePacked, neighborPacked, targetInWilderness)) continue;
                if (config.avoidBlockedRegion(nodePacked, neighborPacked, targetInBlockedRegion)) continue;
            }

            enqueue(neighbor);
        }
    }

    private void enqueue(int node) {
        if (astar) pending.add(node);
        else buckets.add(node, graph.cost(node), graph.bankVisited(node));
    }

    /**
     * Pathfinding to an unreachable target is slightly different from normal pathfinding.
     * Straight-line movement before diagonal movement is no longer prioritized, because the
     * original target is moved to the closest reachable tile. To avoid having to move the
     * original target we instead do the following to favour the closest reachable tile:
     * - 1) Pick the path with the minimum Euclidean distance (no need to use square root though)
     * - 2) If a tie occurs, pick the path with minimum travelled distance
     * - 3) If another tie occurs, pick the path with minimum x-coordinate
     * - 4) If another tie occurs, pick the path with minimum y-coordinate
     */
    private boolean updateBestPathWhenUnreachable(int node, int packedPosition) {
        if (targetArray.length == 0) return false;
        int remaining = Integer.MAX_VALUE;
        for (int target : targetArray)
            remaining = Math.min(remaining, WorldPointUtil.distanceBetween(target, packedPosition, WorldPointUtil.EUCLIDEAN_SQUARED_DISTANCE_METRIC));

        int cost = graph.cost(node);
        int x = WorldPointUtil.unpackWorldX(packedPosition);
        int y = WorldPointUtil.unpackWorldY(packedPosition);
        if (remaining > bestRemainingDistance) return false;
        if (remaining == bestRemainingDistance) {
            if (cost > bestTravelledDistance) return false;
            if (cost == bestTravelledDistance && (x > bestX || (x == bestX && y >= bestY))) return false;
        }
        bestRemainingDistance = remaining;
        bestTravelledDistance = cost;
        bestX = x;
        bestY = y;
        bestLastNode = node;
        return true;
    }

    @Override public void run() { run(false); }

    /** A return leg continues the outbound bank visit, including its pickup cost already paid. */
    public void run(boolean alreadyBanked) {
        stats.start();
        enqueue(graph.createTile(start, NodeGraph.NO_NODE, alreadyBanked, 0));

        long cutoffDurationMillis = config.getCalculationCutoffMillis();
        long cutoffTimeMillis = System.currentTimeMillis() + cutoffDurationMillis;

        while (astar ? !pending.isEmpty() : !buckets.isEmpty()) {
            int node = astar ? (int) pending.poll() : buckets.poll();
            if (visited.get(node, graph)) continue;
            visited.set(node, graph);
            if (validateSettleOrder) {
                int key = graph.orderCost(node);
                if (key < lastSettledOrderCost)
                    throw new IllegalStateException("Settle order decreased from " + lastSettledOrderCost + " to " + key);
                lastSettledOrderCost = key;
            }
            if (graph.isTransport(node)) ++stats.transportsChecked;
            else ++stats.nodesChecked;
            // Cost cap, checked against f = g + h (orderCost), not g alone: with an admissible h,
            // g + h > cap proves no completion within the cap exists through this node, so it can be
            // skipped long before its g reaches the ceiling. This is what keeps a capped search that
            // has nothing left to find (the chain's terminal "no further route within the band" probe)
            // from settling every tile the cap's g-ball can reach — with a near-exact heuristic the
            // probe collapses to almost nothing. For uninformed searches h = 0 and this degenerates to
            // the plain g check. The optional dynamic ceiling can tighten the cap mid-search (the walk
            // search drops it once the chain finds a cheaper route).
            int effectiveCap = dynamicCostCap == null ? costCap : Math.min(costCap, dynamicCostCap.getAsInt());
            if (effectiveCap != Integer.MAX_VALUE && graph.orderCost(node) > effectiveCap) continue;
            // Read the node's tile-ness and position once; every graph.xxx(id) re-indexes a backing
            // array, and these are used by several of the checks below.
            boolean nodeIsTile = graph.isTile(node);
            int nodePacked = nodeIsTile ? graph.packedPosition(node) : WorldPointUtil.UNDEFINED;
            if (nodeIsTile) {
                if (wildernessLevel > 0) wildernessLevel = Math.min(wildernessLevel, WildernessChecker.level(nodePacked));

                if (isTarget(nodePacked) && (!config.bankRequired || graph.bankVisited(node))) {
                    bestLastNode = node;
                    reachedTarget = nodePacked;
                    terminationReason = PathTerminationReason.TARGET_REACHED;
                    break;
                }

                // Sampled: this is O(targets) per call — with a big target set ("nearest bank" has
                // ~150) running it on every tile dominated the whole search. Every 16th tile is
                // enough to keep extending the cutoff and to grow the progressively rendered
                // partial path; the exact closest tile is recovered in the post-pass below.
                if ((++unreachableTrackCounter & (UNREACHABLE_TRACK_INTERVAL - 1)) == 0
                    && updateBestPathWhenUnreachable(node, nodePacked)) {
                    cutoffTimeMillis = System.currentTimeMillis() + cutoffDurationMillis;
                }
            }

            // One clock read per 1,024 settled nodes: a syscall per node was ~40 ms of a 2M-node
            // search, and the cutoff is measured in tenths of seconds anyway.
            if ((++clockCounter & 1023) == 0 && System.currentTimeMillis() > cutoffTimeMillis) {
                terminationReason = PathTerminationReason.CUTOFF_REACHED;
                break;
            }

            addNeighbors(node, nodeIsTile, nodePacked);
        }

        if (terminationReason == null) terminationReason = PathTerminationReason.SEARCH_EXHAUSTED;

        // The search ended without reaching a target: recover the exact closest tile (same
        // tie-breaking as the sampled in-loop tracking) in one pass over the explored nodes —
        // paying O(nodes × targets) once, instead of on every expansion.
        if (reachedTarget == WorldPointUtil.UNDEFINED && targetArray.length > 0) {
            for (int id = 0; id < graph.size(); id++) {
                if (graph.isTile(id)) updateBestPathWhenUnreachable(id, graph.packedPosition(id));
            }
        }

        // Materialise the final path and closest reached tile, then release the large node graph.
        int lastNode = bestLastNode;
        List<PathStep> result;
        if (lastNode != NodeGraph.NO_NODE) {
            result = graph.getPathSteps(lastNode);
            closestReachedPoint = graph.getClosestTilePosition(lastNode);
            finalCost = graph.cost(lastNode);
        }
        else {
            result = List.of();
            closestReachedPoint = start;
            finalCost = 0;
        }

        visited.clear();
        if (pending != null) pending.clear();
        if (buckets != null) buckets.clear();
        tentative.clear();
        graph.release();

        // Ignoring a wait gives a lower bound. If this path needs no wait it is already optimal.
        // Only a winning path that actually needs a wait warrants the multi-label search.
        TravelCooldowns initial = config.getOutwardCooldowns();
        int delay = graph.timed ? 0 : new TravelCooldowns(initial, result).extraWaitTicks;
        RoundTripItems supplies = config.getRoundTripItems();
        int shortage = supplies == null ? 0 : supplies.shortage(result, config.isItemsPacked());
        if (delay > 0 || shortage != 0) {
            int cap = shortage != 0 || reachedTarget == WorldPointUtil.UNDEFINED ? costCap : (int) Math.min(costCap, finalCost + 2L * delay);
            Pathfinder retry = new Pathfinder(config, start, targets, cap, heuristic, initial == null ? TravelCooldowns.EMPTY : initial);
            retry.graph.journey = shortage == 0 ? graph.journey : new JourneySupplies(supplies,
                shortage | (graph.journey == null ? 0 : graph.journey.categories), config.isItemsPacked());
            retry.dynamicCostCap = dynamicCostCap;
            retry.run(alreadyBanked);
            result = retry.finalPath;
            finalCost = retry.finalCost;
            closestReachedPoint = retry.closestReachedPoint;
            reachedTarget = retry.reachedTarget;
            terminationReason = retry.terminationReason;
            stats.nodesChecked += retry.stats.nodesChecked;
            stats.transportsChecked += retry.stats.transportsChecked;
        }
        finalPath = result;
        stats.end(); // Include cleanup in stats to get the total cost of pathfinding
    }

    public static class PathfinderStats {
        @Getter private int nodesChecked = 0, transportsChecked = 0;
        private long startNanos, endNanos;
        private volatile boolean ended;

        public int getTotalNodesChecked() { return nodesChecked + transportsChecked; }

        public long getElapsedTimeNanos() { return endNanos - startNanos; }

        private void start() {
            ended = false;
            nodesChecked = 0;
            transportsChecked = 0;
            startNanos = System.nanoTime();
        }

        private void end() {
            endNanos = System.nanoTime();
            ended = true;
        }
    }
}
