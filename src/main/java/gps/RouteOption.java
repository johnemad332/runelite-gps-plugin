package gps;

import gps.transport.*;
import java.util.*;
import lombok.*;
import gps.pathfinder.*;

/**
 * One alternative route to the target, produced by {@link AlternativeRoutesService}. Each route is a
 * shortest path under the constraint that it uses a different set of teleport/transport methods than
 * the other routes in the same result list.
 */
@Getter @RequiredArgsConstructor public final class RouteOption {
    /**
     * The full tile path, as returned by the pathfinder.
     */
    private final List<PathStep> path;
    /**
     * The teleport/transport methods used along the path, in travel order. Empty for a walk-only route.
     */
    private final List<TeleportMethod> methods;
    /**
     * Path index of the edge each method sits on, parallel to {@link #methods}: the index of the path
     * step the method arrives at. Authoritative method positions for the directions overlay — the
     * route was computed with the planning config's availability, so its methods cannot be reliably
     * re-derived against the main config's.
     */
    private final List<Integer> methodEdgeIndexes;
    /**
     * Travel time of each method's transport in game ticks, parallel to {@link #methods} — for the
     * directions overlay's time estimates.
     */
    private final List<Integer> methodDurations;
    /** Preference-adjusted search score in half-ticks. */
    private final int totalCost;
    /** Estimated elapsed half-ticks, including waits and bank interactions. */
    private final int rawCost;
    /**
     * Whether the path actually reaches the exact target. When false it ends at the closest reachable
     * tile (mirrors Shortest Path's own behaviour for unreachable targets, e.g. an NPC/object tile).
     */
    private final boolean reached;
    /**
     * The subset of {@link #methods} that require an item that must first be withdrawn from the bank —
     * the path includes a walk to a bank before each of these is used. Empty when the route needs no
     * bank visit. Lets the panel say <em>which</em> method the bank detour is for.
     */
    @NonNull private Set<TeleportMethod> bankMethods;
    /**
     * Plain connectors (not methods) the route can only use after the bank - a jungle bush
     * needing a banked machete. Named in the withdraw step; never on the card.
     */
    @NonNull private List<Transport> bankTransports;
    /**
     * Tiles walked before each method, parallel to {@link #methods} (walking to a minecart, a fairy
     * ring, a bank, ...). Plain connectors along the way (doors, stairs, shortcuts) count into the leg.
     */
    private final List<Integer> walkBeforeSteps;
    /**
     * Tiles walked after the last method to the destination; the whole walk for walk-only routes.
     */
    private final int trailingWalkSteps;
    /**
     * For round trips (out to the destination and back to the start): the path index of the
     * turnaround — the destination tile where the outbound leg ends. -1 for ordinary routes.
     * A round trip's path ends where it began, and its return leg often retraces the outbound
     * street, so progress tracking and the arrival check gate the return leg behind this index —
     * otherwise walking OUT reads as coming back (instant false arrival).
     */
    private final int turnaroundIndex;

    /**
     * DEPARTURE indexes of this route's sailing jumps: values i such that the path edge
     * path[i] -> path[i+1] is a SAILING leg. methodEdgeIndexes stores each transport edge by
     * its ARRIVAL step (MethodScan records edge (i-1)->i as i) — an implicit convention that
     * cost us an invisible off-by-one in the overlay (every sea leg permanently dashed); this
     * method is the single place that arithmetic lives now, pinned by RouteOptionTest.
     */
    public Set<Integer> sailingJumpDepartures() {
        // Memoized: the overlay asks once per rendered frame, and this object is immutable.
        // Benign race — concurrent first calls compute identical sets.
        Set<Integer> cached = sailingJumpDeparturesCache;
        if (cached != null) return cached;
        Set<Integer> departures = new HashSet<>();
        for (int i = 0; i < methods.size() && i < methodEdgeIndexes.size(); i++) {
            if (methods.get(i).getType() == TransportType.SAILING) departures.add(methodEdgeIndexes.get(i) - 1);
        }
        sailingJumpDeparturesCache = Collections.unmodifiableSet(departures);
        return sailingJumpDeparturesCache;
    }

    private transient volatile Set<Integer> sailingJumpDeparturesCache;

    public RouteOption(List<PathStep> path, List<TeleportMethod> methods, List<Integer> methodEdgeIndexes,
        List<Integer> methodDurations, int totalCost, int rawCost, boolean reached, Set<TeleportMethod> bankMethods,
        List<Integer> walkBeforeSteps, int trailingWalkSteps) {
        this(path, methods, methodEdgeIndexes, methodDurations, totalCost, rawCost, reached, bankMethods,
            List.of(), walkBeforeSteps, trailingWalkSteps, -1);
    }

    /** Finalize the receipt of a gear suggestion before publishing it. */
    void setPackingRequirements(Set<TeleportMethod> methods, List<Transport> connectors) {
        bankMethods = Set.copyOf(methods);
        bankTransports = List.copyOf(connectors);
    }

    private boolean usableNow;
    private boolean oncePacked;
    @Setter(AccessLevel.PACKAGE) private Map<Integer, Integer> roundTripPickups = Map.of();

    Set<Integer> remainingPickups(int bankStep, RoundTripItems live) {
        return live != null && live.spend(path.subList(bankStep + 1, path.size()), true) == null
            ? live.pickups().keySet() : roundTripPickups.keySet();
    }

    boolean receiptCovers(Transport row) { return !roundTripPickups.isEmpty() && RoundTripItems.tracks(row); }

    static final Comparator<RouteOption> FEWER_STOPS = Comparator.comparing(RouteOption::isViaBank)
        .thenComparingInt(r -> r.methods.size()).thenComparing(RouteOption::usesSupplies)
        // Only break an exact tie. Fewer distinct withdrawals do not change the bank timer.
        .thenComparingInt(r -> r.roundTripPickups.size());
    static final Comparator<RouteOption> BY_COST = Comparator.comparingInt(RouteOption::getTotalCost).thenComparing(FEWER_STOPS);

    // Owned routes have a receipt from the actual variant used. Planning estimates fall back to their transport rows.
    private Boolean spentSupplies;
    void applySpend(RoundTripItems stock) {
        spentSupplies = stock.spentSupplies();
        roundTripPickups = stock.pickups();
    }

    private boolean usesSupplies() {
        if (spentSupplies == null) spentSupplies = methods.stream().anyMatch(TeleportMethod::isConsumable)
            || path.stream().anyMatch(step -> RoundTripItems.tracks(step.getTransport()));
        return spentSupplies;
    }

    int walkedTiles() { return trailingWalkSteps + walkBeforeSteps.stream().mapToInt(Integer::intValue).sum(); }

    boolean fromHere(AlternativeRoutesMode mode) {
        return !oncePacked && !needsHost() && (!mode.showsPlanningRoutes() || usableNow);
    }

    boolean needsHost() { return methods.contains(HostedHouse.BOARD_ENTRY); }

    int etaSeconds() { return (int) Math.ceil(rawCost * CostUnits.SECONDS_PER_UNIT); }

    void markUsableNow() { usableNow = true; }

    void markOncePacked() { oncePacked = true; }

    /** The entire promised sequence must follow a real withdrawal on the way to the same landing. */
    boolean matchesPackingTip(RouteOption tip) {
        int bank = RouteItemCue.bankStep(this);
        if (bank < 0 || !reached || isRoundTrip() || needsHost() || tip.methods.isEmpty()
            || RouteVerdicts.arrivalTile(this) != RouteVerdicts.arrivalTile(tip)) return false;
        int after = 0;
        while (after < methodEdgeIndexes.size() && methodEdgeIndexes.get(after) <= bank) after++;
        return methods.subList(after, methods.size()).equals(tip.methods) && bankTransports.containsAll(tip.bankTransports);
    }

    boolean sameChoice(RouteOption other) {
        return usableNow == other.usableNow && bankMethods.equals(other.bankMethods)
            && bankTransports.equals(other.bankTransports) && roundTripPickups.equals(other.roundTripPickups) && sameJourney(other);
    }

    boolean sameJourney(RouteOption other) {
        return methods.equals(other.methods) && methodDurations.equals(other.methodDurations)
            && methodEdgeIndexes.equals(other.methodEdgeIndexes) && sameItinerary(other, -1, 0);
    }

    /** Last tile before the next interaction, or the destination for a terminal walk. */
    int walkEnd(int edge) {
        var landing = path.get(edge);
        if (!reached || landing.getWaitTicks() != 0 || landing.getPackedPosition() != methodArrivingAt(edge).getDestination()) return -1;
        while (++edge < path.size()) {
            var step = path.get(edge);
            if (step.getTransport() != null) break;
            if (!step.isWalking() || step.getWaitTicks() != 0 || step.isBankVisited() != landing.isBankVisited()) return -1;
        }
        return edge - 1;
    }

    /** Compare the approach and continuation exactly. Only the walk from an approved landing may vary. */
    boolean sameItinerary(RouteOption other, int method, int delta) {
        if (turnaroundIndex != other.turnaroundIndex || reached != other.reached
            || totalCost - rawCost != other.totalCost - other.rawCost) return false;
        int edge = methodEdgeAt(method), shift = other.path.size() - path.size();
        boolean split = edge >= 0 && methods.get(method).getDestination() != other.methods.get(method).getDestination();
        if (!split && (shift != 0 || rawCost + delta != other.rawCost)) return false;
        for (int i = 0, j = 0; i < path.size(); i++, j++) {
            PathStep a = path.get(i), b = other.path.get(j);
            if (a.isBankVisited() != b.isBankVisited() || a.isWalking() != b.isWalking() || a.getWaitTicks() != b.getWaitTicks()
                || a.getElapsedUnits() + (i == edge ? delta : 0) != b.getElapsedUnits()) return false;
            if (split && i == edge) {
                i = walkEnd(i);
                j = other.walkEnd(j);
                if (i < 0 || j < 0 || j - i != shift || i + 1 < path.size()
                    && path.get(i).getPackedPosition() != other.path.get(j).getPackedPosition()) return false;
                delta = other.rawCost - rawCost;
            }
            else if (a.getPackedPosition() != b.getPackedPosition() || a.getCost() + (i >= edge ? delta : 0) != b.getCost()
                || a.getTransport() != b.getTransport() && (method < 0 ? !methodEdgeIndexes.contains(i) : i != edge)) return false;
        }
        return true;
    }

    /** Whether this route is a round trip — see {@link #turnaroundIndex}. */
    public boolean isRoundTrip() { return turnaroundIndex >= 0; }

    /** The arrival step for a method, or -1 when this route has no matching edge metadata. */
    int methodEdgeAt(int method) {
        if (method < 0 || method >= methodEdgeIndexes.size() || path == null) return -1;
        int edge = methodEdgeIndexes.get(method);
        return edge > 0 && edge < path.size() ? edge : -1;
    }

    /**
     * Tiles walked before the method at {@code index}, or 0 when unknown.
     */
    public int walkBefore(int index) {
        return (index >= 0 && index < walkBeforeSteps.size()) ? walkBeforeSteps.get(index) : 0;
    }

    /**
     * Whether one of this route's methods requires a bank withdrawal first (see {@link #bankMethods}).
     */
    public boolean isViaBank() { return !oncePacked && (!bankMethods.isEmpty() || !bankTransports.isEmpty()); }

    /** Whether every method is a sailing leg: the route never leaves the water system. */
    public boolean isPureSail() { return onlySailing(methods); }

    static boolean onlySailing(List<TeleportMethod> methods) {
        return !methods.isEmpty() && methods.stream().allMatch(m -> m.getType() == TransportType.SAILING);
    }

    public boolean isWalkOnly() { return methods.isEmpty(); }

    private int nextMethodIndex(int progress) {
        for (int i = 0; i < methodEdgeIndexes.size(); i++) {
            int edge = methodEdgeIndexes.get(i);
            if (edge > progress) return turnaroundIndex <= progress || edge <= turnaroundIndex ? i : -1;
        }
        return -1;
    }

    TeleportMethod nextMenuMethod(int progress) {
        int i = nextMethodIndex(progress);
        if (i < 0) return null;
        TeleportMethod method = methods.get(i);
        return bankMethods.contains(method) && progress < RouteItemCue.bankStep(this) ? null : method;
    }

    /** The method whose edge arrives at path index {@code arriveIndex}, or null when that edge is walking. */
    public TeleportMethod methodArrivingAt(int arriveIndex) {
        int index = methodEdgeIndexes.indexOf(arriveIndex);
        return index < 0 || index >= methods.size() ? null : methods.get(index);
    }
}
