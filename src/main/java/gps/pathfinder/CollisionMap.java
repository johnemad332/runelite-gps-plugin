package gps.pathfinder;

import gps.*;
import gps.transport.*;
import lombok.RequiredArgsConstructor;

import static gps.WorldPointUtil.unpackWorldPlane;
import static gps.WorldPointUtil.unpackWorldX;
import static gps.WorldPointUtil.unpackWorldY;

@RequiredArgsConstructor public class CollisionMap {

    // Walking through a door costs real time: the collision data bakes doors open, so the walk
    // edge is passable, but the player still stops, clicks, and waits ~a tick for the swing —
    // priced here so the search prefers pure walking around a doorway when it's close. One mask
    // lookup per expanded tile (same profile as the transports lookup above it in the hot path).
    private static final int DOOR_COST_UNITS = CostUnits.fromTicks(ClosedDoors.COST_TICKS);

    private final SplitFlagMap collisionData;
    // This is only safe if pathfinding is single-threaded. Holds the ids of the neighbour nodes
    // appended to the NodeGraph during the most recent getNeighbors call.
    private final PrimitiveIntList neighbors = new PrimitiveIntList(16);
    private final boolean[] traversable = new boolean[8];
    private final PrimitiveIntHashMap<Integer> doorMasks = ClosedDoors.edgeMaskIndex();

    /**
     * Walkable plane count for allocating region-indexed side arrays — never below one:
     * pure-ocean regions record ZERO walkable planes, and every consumer that sized an array
     * from the raw count silently refused plane 0 there (the water-pin blind-search outage,
     * fixed three times in three consumers before the clamp moved here).
     */
    public byte getRegionPlaneCounts(int regionIndex) {
        return (byte) Math.max(1, collisionData.getRegionPlaneCounts(regionIndex));
    }

    private boolean get(int x, int y, int z, int flag) { return collisionData.get(x, y, z, flag); }

    public boolean n(int x, int y, int z) { return get(x, y, z, 0); }

    public boolean s(int x, int y, int z) { return n(x, y - 1, z); }

    public boolean e(int x, int y, int z) { return get(x, y, z, 1); }

    public boolean w(int x, int y, int z) { return e(x - 1, y, z); }

    /**
     * Whether a single walking step between two ADJACENT tiles is traversable, using the same
     * edge rules as the neighbour expansion (walls block even between two walkable tiles). False
     * for non-adjacent or cross-plane pairs. Used by the route progress tracker so straight-line
     * proximity can't see through walls.
     */
    public boolean canStep(int fromPacked, int toPacked) {
        int x = unpackWorldX(fromPacked);
        int y = unpackWorldY(fromPacked);
        int z = unpackWorldPlane(fromPacked);
        if (z != unpackWorldPlane(toPacked)) return false;
        int dx = unpackWorldX(toPacked) - x;
        int dy = unpackWorldY(toPacked) - y;
        if (Math.max(Math.abs(dx), Math.abs(dy)) != 1) return false;
        return (dx == 0 || horizontal(x, y, z, dx)) && (dy == 0 || vertical(x, y, z, dy))
            && (dx == 0 || dy == 0 || openCorner(x, y, z, dx, dy));
    }

    private boolean horizontal(int x, int y, int z, int dx) { return dx < 0 ? w(x, y, z) : e(x, y, z); }
    private boolean vertical(int x, int y, int z, int dy) { return dy < 0 ? s(x, y, z) : n(x, y, z); }

    private boolean openCorner(int x, int y, int z, int dx, int dy) {
        return horizontal(x, y + dy, z, dx) && vertical(x + dx, y, z, dy);
    }

    /** Forward walking edges, including stepping off a blocked transport landing. Writes in OrdinalDirection order. */
    boolean walkingDirections(int x, int y, int z, boolean[] open) {
        open[0] = w(x, y, z);
        open[1] = e(x, y, z);
        open[2] = s(x, y, z);
        open[3] = n(x, y, z);
        boolean blocked = !open[0] && !open[1] && !open[2] && !open[3];
        if (blocked) {
            for (int i = 0; i < 4; i++) {
                OrdinalDirection d = OrdinalDirection.ALL[i];
                open[i] = !isBlocked(x + d.x, y + d.y, z);
            }
        }
        for (int i = 4; i < OrdinalDirection.ALL.length; i++) {
            OrdinalDirection d = OrdinalDirection.ALL[i];
            open[i] = open[d.x < 0 ? 0 : 1] && open[d.y < 0 ? 2 : 3]
                && (blocked ? !isBlocked(x + d.x, y + d.y, z) : openCorner(x, y, z, d.x, d.y));
        }
        return blocked;
    }

    public boolean isBlocked(int x, int y, int z) { return !n(x, y, z) && !s(x, y, z) && !e(x, y, z) && !w(x, y, z); }

    public PrimitiveIntList getNeighbors(int node, VisitedTiles visited, PathfinderConfig config, int wildernessLevel, boolean targetInWilderness, NodeGraph graph) {
        return getNeighbors(node, visited, config, wildernessLevel, targetInWilderness, graph, null);
    }

    /**
     * {@code tentative} (nullable) is the duplicate-enqueue pruner for settle-dedup searches: a
     * neighbour whose candidate cost does not improve on an already-queued arrival at the same
     * (tile, bank) state is skipped before its node is even created.
     */
    public PrimitiveIntList getNeighbors(int node, VisitedTiles visited, PathfinderConfig config, int wildernessLevel, boolean targetInWilderness, NodeGraph graph, TentativeCosts tentative) {
        // A cheaper arrival with a spent timer can lose to an arrival with that timer ready.
        if (graph.cooldowns(node) != 0 || graph.journey != null) tentative = null;
        if (graph.isTile(node)) return getTileNeighbors(node, visited, config, wildernessLevel, graph, tentative);
        else return getAbstractNodeNeighbors(node, visited, config, targetInWilderness, graph);
    }

    // Get neighbours for a walkable tile:
    //      * Neighbouring tiles we can walk to
    //      * An OPTIONAL same-tile transition into the banked state, if the current tile is a bank
    //        (priced at the bank-pickup cost — the un-banked path continues in parallel).
    //      * Transition into abstract global teleport nodes, if we haven't tried that yet.
    private PrimitiveIntList getTileNeighbors(int node, VisitedTiles visited, PathfinderConfig config, int wildernessLevel, NodeGraph graph, TentativeCosts tentative) {
        int packedPosition = graph.packedPosition(node);
        int x = unpackWorldX(packedPosition);
        int y = unpackWorldY(packedPosition);
        int z = unpackWorldPlane(packedPosition);

        neighbors.clear();

        // Banking is a CHOICE, not a consequence of standing near a booth: from an un-banked node
        // on a bank-accessible tile, offer a same-tile transition into the banked state priced at
        // the pickup cost — every other edge continues un-banked, free of the surcharge. (The flip
        // used to be FORCED on every path touching a bank tile, which charged routes that never
        // withdraw anything — e.g. every route starting at the GE — cancelling the surcharge out
        // of the route ranking, and made plain walking detour around bank plazas to dodge it.)
        boolean bankVisited = graph.bankVisited(node);
        if (!bankVisited && config.isBankPathEnabled() && config.bankAccessible(packedPosition) && !visited.get(packedPosition, true)
            && (tentative == null || !tentative.shouldPrune(packedPosition, true, graph.cost(node) + config.getBankPickupCost()))) {
            neighbors.add(graph.createTile(packedPosition, node, true, config.getBankPickupCost()));
        }

        // Firstly check if there are any transports or teleports which are applicable from the current tile.
        Transport[] transports = config.getTransportsPacked(bankVisited).getOrDefault(packedPosition, TransportAvailability.EMPTY_TRANSPORTS);
        for (var transport : transports) {
            // A transport to an already-SETTLED destination is pointless (settled = final under
            // cost-ordered settling); same-destination competitors race in the queue otherwise.
            if (visited.get(transport.getDestination(), bankVisited) || config.localReturnBlocked(transport, bankVisited)) continue;
            // NB: Do not need to check for wilderness level for transports, since transports have specific origin tile.
            // The whistle differential is REAL cost inside getAdditionalTransportCost, so a chain
            // (whistle -> landing site A -> fly to B) prices itself above the direct whistle-to-B
            // teleport with no special inheritance.
            int transportTravelTime = CostUnits.fromTicks(transport.getDuration());
            int approach = graph.previous(node) == NodeGraph.NO_NODE && (packedPosition == PlayerOwnedHouse.LANDING || packedPosition == HostedHouse.LANDING)
                ? config.houseApproachCost(transport) : 0;
            int transportAdditionalCost = config.getAdditionalTransportCost(transport);
            if (tentative != null && tentative.shouldPrune(transport.getDestination(), bankVisited,
                graph.cost(node) + approach + Math.max(0, transportTravelTime + transportAdditionalCost))) {
                continue;
            }
            neighbors.add(graph.createTransport(transport, node, transportAdditionalCost, bankVisited, null, approach));
        }

        // Global teleports are only considered from an abstract node, so each
        // wilderness/bank state expands them once. Water nodes may be barred from expanding
        // it entirely (abandonment forbidden: no casting from the helm; land nodes fine).
        boolean noMinigame = AbstractNodeKind.blocksMinigame(packedPosition);
        AbstractNodeKind abstractKind = noMinigame ? AbstractNodeKind.NO_MINIGAME_TELEPORTS : AbstractNodeKind.fromWildernessLevel(wildernessLevel);
        if (!visited.abstractSettled(abstractKind, node, graph) && !config.teleportsBlockedAt(packedPosition)) {
            // Different timer histories can now reopen a previously explored wilderness bucket.
            // Restrict that departure to the current tile's real wilderness level.
            AbstractNodeKind actual = noMinigame ? abstractKind : AbstractNodeKind.fromWildernessLevel(WildernessChecker.level(packedPosition));
            if (actual == abstractKind || !visited.abstractSettled(actual, node, graph))
                neighbors.add(graph.createAbstract(actual, node, bankVisited, 0));
        }

        // Then add tiles which we can walk to, which go into the FIFO boundary queue.
        walkingDirections(x, y, z, traversable);

        // One walking step costs 1 (Chebyshev-adjacent); stepping through a doorway adds the
        // door's opening + reaction time on top.
        int walkStepCost = graph.cost(node) + graph.unitsPerTile;
        int doorMask = doorMasks.getOrDefault(packedPosition, 0);
        for (int i = 0; i < traversable.length; i++) {
            OrdinalDirection d = OrdinalDirection.ALL[i];
            int neighborPacked = d.stepFrom(packedPosition);
            if (visited.get(neighborPacked, bankVisited)) continue;

            if (traversable[i]) {
                int doorCost = (doorMask & (1 << i)) != 0 ? DOOR_COST_UNITS : 0;
                if (tentative != null && tentative.shouldPrune(neighborPacked, bankVisited, walkStepCost + doorCost))
                    continue;
                neighbors.add(graph.createTile(neighborPacked, node, bankVisited, doorCost));
            }
            else if (Math.abs(d.x + d.y) == 1 && isBlocked(x + d.x, y + d.y, z)) {
                // The transport starts from a blocked adjacent tile, e.g. fairy ring
                // Only checks non-teleport transports (includes portals and levers, but not
                // items and spells)
                Transport[] neighborTransports = config.getTransportsPacked(bankVisited).getOrDefault(neighborPacked,
                    TransportAvailability.EMPTY_TRANSPORTS);
                for (var transport : neighborTransports) {
                    // Remapped transports (POH interiors re-homed onto the landing by MAP KEY) keep
                    // their original origin field; stepping onto it would jump the path into the
                    // house template. Only true blocked-tile transports (origin == the map key,
                    // e.g. fairy rings) may be entered this way.
                    if (transport.getOrigin() != neighborPacked || !(transport.isUsableAtWildernessLevel(wildernessLevel))
                        || visited.get(transport.getOrigin(), bankVisited) || config.localReturnBlocked(transport, bankVisited)) {
                        continue;
                    }
                    if (tentative != null && tentative.shouldPrune(transport.getOrigin(), bankVisited, walkStepCost))
                        continue;
                    neighbors.add(graph.createTile(transport.getOrigin(), node, bankVisited, 0));
                }
            }
        }

        return neighbors;
    }

    // The only abstract nodes are currently for global teleports
    private PrimitiveIntList getAbstractNodeNeighbors(int node, VisitedTiles visited, PathfinderConfig config,
        boolean targetInWilderness, NodeGraph graph) {
        neighbors.clear();
        int sourceTile = graph.getClosestTilePosition(node);
        boolean bankVisited = graph.bankVisited(node);
        AbstractNodeKind kind = graph.abstractKind(node);
        for (var transport : config.getUsableTeleports(bankVisited)) {
            if (visited.get(transport.getDestination(), bankVisited)) continue;
            if (!transport.isUsableAtWildernessLevel(kind.maxWildernessLevel())) continue;
            if (kind == AbstractNodeKind.NO_MINIGAME_TELEPORTS && transport.getType() == TransportType.TELEPORTATION_MINIGAME) continue;
            if (config.avoidWilderness(sourceTile, transport.getDestination(), targetInWilderness)) continue;
            neighbors.add(graph.createTransport(transport, node, config.getAdditionalTransportCost(transport), bankVisited,
                graph.timed ? TravelCooldowns.timer(transport) : null));
        }
        return neighbors;
    }
}
