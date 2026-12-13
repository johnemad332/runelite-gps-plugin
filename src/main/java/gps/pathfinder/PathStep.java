package gps.pathfinder;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import gps.transport.Transport;

@Getter @RequiredArgsConstructor public final class PathStep {
    private final int packedPosition;
    private final boolean bankVisited;
    /** Cumulative routing score, including preferences. */
    private final int cost;
    // Set from the graph so stepping onto a teleport landing never counts as using the teleport.
    private final boolean walking;
    private final transient Transport transport;

    /** Time spent at the departure tile before the incoming transport became available. */
    private final int waitTicks;

    /** Physical travel time of the incoming edge, including its wait and any interaction. */
    private final int elapsedUnits;

    public PathStep(int packed, boolean bank, int cost, boolean walking, Transport transport, int wait) {
        this(packed, bank, cost, walking, transport, wait, UNKNOWN_COST);
    }

    public PathStep(int packed, boolean bank, int cost, boolean walking, Transport transport) {
        this(packed, bank, cost, walking, transport, 0);
    }

    public static final int UNKNOWN_COST = -1;

    public PathStep(int packedPosition, boolean bankVisited, int cost) { this(packedPosition, bankVisited, cost, false, null); }

    public PathStep withTransport(Transport row, int delta) {
        return new PathStep(packedPosition, bankVisited, cost + delta, walking, row, waitTicks, elapsedUnits + delta);
    }

    public PathStep withState(boolean bank, int newCost) { return new PathStep(packedPosition, bank, newCost, walking, transport, waitTicks, elapsedUnits); }

    public PathStep(int packedPosition, boolean bankVisited) { this(packedPosition, bankVisited, UNKNOWN_COST); }

}
