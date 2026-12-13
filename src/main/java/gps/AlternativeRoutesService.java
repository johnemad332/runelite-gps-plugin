package gps;

import static gps.WorldPointUtil.*;
import static java.lang.Integer.MAX_VALUE;
import static gps.AlternativeRoutesMode.*;
import static gps.RouteAcceptance.*;
import gps.transport.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.google.common.util.concurrent.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.callback.*;
import gps.pathfinder.*;

import static gps.transport.TransportType.*;

/**
 * Generates up to {@link #MAX_ROUTES} alternative shortest paths to a target, each using a different
 * set of teleport/transport methods.
 * <p>
 * Strategy: run the planning-mode pathfinder, record the methods the best path used, exclude that
 * path's primary method, and search again. Repeating this yields successively-different routes in
 * increasing cost order. The user's own exclusions (methods they switched off in the panel) are
 * applied on top of every search.
 * <p>
 * Searches run on a dedicated background thread. Each search needs the planning config's transport
 * availability rebuilt for the current exclusion set, and {@link PathfinderConfig#refresh()} must run
 * on the client thread (it reads live game state), so the worker bounces each refresh onto the client
 * thread and waits for it before running the search off-thread.
 */
@Slf4j @RequiredArgsConstructor public class AlternativeRoutesService {
    public static final int MAX_ROUTES = 10;
    // Absolute safety backstop on how many routes one generation may enumerate. "Poll more" grows the
    // live limit toward this; it exists only so a runaway query can't enumerate without bound, not as a
    // user-facing ceiling — in practice the walk-cost cap ends enumeration long before this.
    public static final int MAX_ROUTES_CAP = 250;
    /** Closest-approach routes kept for a provably unreachable target (each is a full-world flood). */
    static final int UNREACHABLE_ESCAPE_ROUTES = 3;
    private static final long CLIENT_THREAD_TIMEOUT_SECONDS = 10;

    /**
     * Receives progressive updates for one generation: the catalog as soon as it's known, then the
     * routes-so-far after each one is found, and a final call with {@code done == true}. Invoked on
     * the worker thread; the caller marshals to the Swing EDT. Stale generations stop emitting.
     * {@code unavailable} maps each catalog method the player cannot use in the current mode to the
     * reason why (missing item, in the bank, missing level/quest, not unlocked), so the panel can mark
     * and explain them; it is populated in every mode.
     */
    public interface ResultListener {
        void onUpdate(List<RouteOption> routes, List<TeleportMethod> catalog,
            Map<TeleportMethod, MethodAvailability> unavailable, boolean done);
    }

    /**
     * Worker threads for the parallel seed searches (the exclusion loop itself is inherently
     * sequential). Small pool: searches are CPU-bound.
     */
    // Fixed pool size: the plugin hub disallows Runtime::availableProcessors. Four workers is the
    // measured sweet spot on the benchmark; on smaller machines surplus workers just idle.
    private static final int SEED_POOL_SIZE = 4;

    private final ClientThread clientThread;
    private final PathfinderConfig planningConfig;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
        new ThreadFactoryBuilder().setNameFormat("shortest-path-alts-%d").setDaemon(true).build());
    private final ExecutorService seedExecutor = Executors.newFixedThreadPool(SEED_POOL_SIZE,
        new ThreadFactoryBuilder().setNameFormat("shortest-path-alts-seed-%d").setDaemon(true).build());
    // Bumped on every generate()/cancel() so a stale in-flight generation discards its result.
    private final AtomicInteger generation = new AtomicInteger();

    /**
     * The specific missing-unlock reason per unavailable catalog method ("Requires 60 Mining"),
     * from the same client-thread refresh that produced the availability statuses.
     */
    public Map<TeleportMethod, String> getAvailabilityDetails() { return planningConfig.getMethodAvailabilityDetail(); }

    /**
     * Asynchronously computes the alternative routes, streaming progressive updates to {@code listener}
     * (catalog first, then each route as it's found, then a final done update). Supersedes any in-flight
     * generation.
     */
    public void generate(int start, Set<Integer> targets, Set<TeleportMethod> userExclusions,
        AlternativeRoutesMode mode, int maxRoutes, ResultListener listener) {
        generate(start, targets, userExclusions, mode, maxRoutes, 0, false, listener);
    }

    /**
     * Round-trip variant: every produced route goes out to a target AND back to the start, ranked
     * by the combined cost — the best round-trip destination is not necessarily the nearest one-way
     * one (a marginally farther bank with a cheap way home, or bank-unlocked teleports for the
     * return, can win).
     * <p>
     * {@code costMultiple} caps each search at {@code best route cost * costMultiple} (in addition
     * to the walk-cost ceiling), so only routes up to that many times the cheapest are computed —
     * a cheap global teleport otherwise makes the A* heuristic flat and a search for a far-worse
     * alternative floods the map. 0 disables the cap (used by tests). The "show more" action raises
     * the multiple and regenerates; {@link #wasMoreLikely()} reports whether raising it further
     * could surface routes the cap held back.
     */
    public void generate(int start, Set<Integer> targets, Set<TeleportMethod> userExclusions,
        AlternativeRoutesMode mode, int maxRoutes, int costMultiple, boolean roundTrip, ResultListener listener) {
        generate(start, targets, userExclusions, mode, maxRoutes, costMultiple, roundTrip ? start : UNDEFINED, -1, listener);
    }

    /** With a tolerance, only confirmed owned trips may be recommended for navigation. */
    void generate(int start, Set<Integer> targets, Set<TeleportMethod> userExclusions,
        AlternativeRoutesMode mode, int maxRoutes, int costMultiple, int returnTile, int arrivalTolerance,
        ResultListener listener) {
        int gen = generation.incrementAndGet();
        var ends = new HashSet<>(targets);
        var exclusions = new HashSet<>(userExclusions);
        boolean live = !mode.showsPlanningRoutes() && arrivalTolerance >= 0;
        boolean offerHost = live && exclusions.add(HostedHouse.BOARD_ENTRY);
        executor.submit(() -> {
            try {
                if (gen != generation.get()) return;
                var page = new Generation(gen, start, ends, exclusions, mode, maxRoutes, costMultiple,
                    returnTile, live ? arrivalTolerance : -1);
                if (page.searchPage(listener) && !page.stale()) {
                    if (offerHost && page.catalog.contains(HostedHouse.BOARD_ENTRY)) {
                        var permitted = new HashSet<>(exclusions);
                        permitted.remove(HostedHouse.BOARD_ENTRY);
                        page.host = hostAlternative(page, permitted);
                    }
                    if (!page.stale()) finish(page);
                }
            }
            catch (Exception e) {
                log.warn("Alternative route generation failed", e);
                emit(gen, listener, List.of(), List.of(), Map.of(), true);
            }
        });
    }

    /** Estimates with gear already packed. Always search owned gear before optional missing gear. */
    void generateGear(int start, Set<Integer> targets, Set<TeleportMethod> userExclusions, boolean includeMissing,
        int maxRoutes, int costMultiple, int returnTile, int tolerance, ResultListener listener) {
        int gen = generation.incrementAndGet();
        var ends = Set.copyOf(targets);
        var exclusions = new HashSet<>(userExclusions);
        exclusions.add(HostedHouse.BOARD_ENTRY);
        executor.submit(() -> {
            var suggestions = new ArrayList<RouteOption>();
            try {
                OwnedRoutes owned = null;
                for (var mode : List.of(OWNED_PREPARED, ALL_EVERYTHING)) {
                    if (gen != generation.get()) return;
                    if (!includeMissing && mode == ALL_EVERYTHING) break;
                    var page = new Generation(gen, start, new HashSet<>(ends), exclusions, mode, maxRoutes, costMultiple, returnTile, -1);
                    if (!page.searchPage(null) || page.stale()) break;
                    finish(page);
                    if (owned == null) {
                        var base = page.permitted;
                        owned = new OwnedRoutes(base.getTransportAvailability(false), base.getTransportAvailability(true),
                            base.getRoundTripItems());
                    }
                    for (var r : page.choices()) {
                        if (RouteVerdicts.reachesTarget(r, page.ends, tolerance)
                            && suggestions.stream().noneMatch(r::sameJourney)
                            && owned.withDifferentGear(r, mode == ALL_EVERYTHING)) suggestions.add(r);
                    }
                }
                suggestions.sort(Comparator.comparing((RouteOption r) -> !r.isOncePacked()).thenComparing(RouteOption.BY_COST));
            }
            catch (Exception e) {
                log.warn("Gear comparison failed", e);
            }
            emit(gen, listener, suggestions, List.of(), Map.of(), true);
        });
    }

    /** An unconfirmed host is a separate suggestion and never consumes a live navigation slot. */
    private RouteOption hostAlternative(Generation g, Set<TeleportMethod> exclusions) {
        planningConfig.rebuildAvailabilityWithExclusions(exclusions);
        var route = confirmedPath(g.gen, planningConfig, g.start, g.ends);
        if (route == null || !route.needsHost()) return null;
        return g.roundTrip() ? completeRoundTrip(g, route, Set.of(g.returnTile), null) : route;
    }

    public void cancel() { generation.incrementAndGet(); }

    /** What the panel shows beside the catalog: the catalog and who can't use what. */
    public interface CatalogListener {
        void onCatalog(List<TeleportMethod> catalog, Map<TeleportMethod, MethodAvailability> unavailable);
    }

    /**
     * Re-snapshots the game state and re-classifies the method catalog WITHOUT generating routes
     * (issue #5: the "usable/total" count and the per-method reasons were a per-generation
     * snapshot — opening the bank, equipping runes or gaining a level changed nothing until the
     * next route computation). Serialized on the generation executor so it never overlaps a
     * generation; the listener runs there too.
     */
    public void refreshCatalog(AlternativeRoutesMode mode, CatalogListener listener) {
        executor.submit(() -> {
            try {
                resumeState = null;
                if (!refreshOnClientThread(planningConfig, null, mode)) return;
                listener.onCatalog(List.copyOf(planningConfig.getMethodCatalog()), notUsable());
            }
            catch (Exception e) {
                log.warn("Catalog refresh failed", e);
            }
        });
    }

    /**
     * The catalog is the full method universe in every mode; this maps each entry the player can't
     * use straight from the inventory to WHY (missing item/level/quest, in the bank, not unlocked),
     * mode-independently. The panel counts banked items in modes that can visit a bank.
     */
    private Map<TeleportMethod, MethodAvailability> notUsable() {
        var statuses = new HashMap<>(planningConfig.getMethodAvailability());
        statuses.values().removeIf(status -> status == MethodAvailability.AVAILABLE);
        return Collections.unmodifiableMap(statuses);
    }

    /** One bounded owned search on an explicit packing click. A missing match leaves guidance to the nearest bank. */
    void searchPackedTrip(int start, RouteOption tip, Set<TeleportMethod> excluded, Consumer<RouteOption> done) {
        int gen = generation.get();
        executor.submit(() -> {
            RouteOption match = null;
            try {
                if (gen != generation.get()) return;
                var config = planningConfig.copyForParallelSearch();
                var end = new HashSet<>(Set.of(RouteVerdicts.arrivalTile(tip)));
                if (refreshOnClientThread(config, end, OWNED_WITH_BANK) && !end.isEmpty()) {
                    var skip = new HashSet<>(config.getMethodCatalog());
                    skip.removeAll(tip.getMethods());
                    var blocked = new HashSet<>(excluded);
                    blocked.add(HostedHouse.BOARD_ENTRY);
                    config.rebuildAvailabilityWithExclusions(blocked);
                    config.restrictAfterBank(skip);
                    var route = confirmedPath(gen, config, start, end);
                    if (route != null && route.matchesPackingTip(tip)) {
                        route.markUsableNow();
                        match = route;
                    }
                }
            }
            catch (RuntimeException e) {
                log.warn("Could not price the selected route through a bank", e);
            }
            if (gen == generation.get()) done.accept(match);
        });
    }

    /** Price a single optional journey without running another alternatives enumeration. */
    private RouteOption confirmedPath(int gen, PathfinderConfig config, int start, Set<Integer> ends) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        var finder = new Pathfinder(config, start, ends);
        finder.setDynamicCostCap(() -> gen != generation.get() || System.nanoTime() >= deadline ? -1 : MAX_VALUE);
        finder.run();
        var result = finder.getResult();
        if (!result.isReached()) return null;
        var path = result.getPathSteps();
        return new MethodScan(config, path).route(result.getTotalCost(), true);
    }

    public void shutdown() {
        executor.shutdownNow();
        seedExecutor.shutdownNow();
        cachedField = null;
        cachedFieldKey = null;
    }

    /** Keep a second exit through the same house even after the chain has excluded its entrance. */
    private void addHouseAlternative(Generation g) {
        if (g.limit < 2 || g.routes.isEmpty() || g.stale() || g.targetProvablyUnreachable) return;
        var first = g.routes.get(0);
        if (!usesHouseExit(first)) return;
        var methods = first.getMethods();
        var exclusions = new HashSet<>(g.catalog);
        // Only the original approach, its continuation, and physical house exits can compete.
        // searchAlternative reapplies the current mode's availability to these candidates.
        for (Transport row : planningConfig.getAllTransports())
            if (PlayerOwnedHouse.isInside(row.getOrigin())) exclusions.remove(row.method());
        var config = planningConfig.copyForParallelSearch();
        exclusions.removeAll(methods);
        exclusions.add(methods.get(1));
        exclusions.addAll(g.userExclusions);
        int cap = g.searchCap(capOf(g.walkFuture));
        var result = searchAlternative(g, config, exclusions, cap, null, "house exit");
        RouteOption route = alternative(g, config, result);
        if (route == null || !usesHouseExit(route) || !methods.get(0).equals(route.getMethods().get(0))
            || beyondBand(route.getTotalCost(), g.routes, g.costMultiple)) return;
        g.offer(route, route.getTotalCost(), kept -> !kept.isWalkOnly());
    }

    private static boolean usesHouseExit(RouteOption route) {
        if (route.getMethods().size() < 2 || route.getMethods().get(0).getDestination() != PlayerOwnedHouse.LANDING) return false;
        var exit = route.getPath().get(route.getMethodEdgeIndexes().get(1)).getTransport();
        return exit != null && PlayerOwnedHouse.isInside(exit.getOrigin()) && !PlayerOwnedHouse.isInside(exit.getDestination());
    }

    /**
     * One generation's shared state (plan step L2): the query, the page under construction and
     * the per-generation search inputs, handed to every pass instead of the ten-to-eighteen
     * parameter signatures that used to carry them, plus the one {@link #emit} that cannot forget
     * the staleness check. Mutable fields are written by the generation thread between passes.
     */
    @RequiredArgsConstructor private final class Generation {
        final int gen, start;
        final Set<Integer> ends;
        final Set<TeleportMethod> userExclusions;
        final AlternativeRoutesMode mode;
        final int maxRoutes, costMultiple, returnTile, arrivalTolerance;
        int limit;
        int searchCap(int walkCap) { return cappedByBestCost(walkCap, routes, 2 * costMultiple); }

        boolean roundTrip() { return returnTile != UNDEFINED; }
        ResultListener updates;
        RouteOption host;
        final GenTimer timer = new GenTimer();
        List<TeleportMethod> catalog;
        Map<TeleportMethod, MethodAvailability> unavailable;
        List<Transport> seedCandidates;
        Transport nearestPort;
        final List<RouteOption> routes = new ArrayList<>();
        final Set<String> seenSignatures = new HashSet<>();
        // State written by one phase and read by the next (generation thread only).
        /** Grow the user's exclusions by the first method(s) of each complete choice. */
        Set<TeleportMethod> excluded;
        /** Chain acceptances per shared tail, for the saturation filter (resumable). */
        final Map<String, Integer> chainTailCounts = new HashMap<>();
        /** The synthesized sea legs of this generation (water pins, the helm). */
        final List<Transport> seaLegs = new ArrayList<>();
        /** Whether this generation continues a previous one ("+ more routes"). */
        boolean resumed;
        final long wallStart = clock.getAsLong();
        /** Whether the availability already matches {@link #excluded} for the chain's first search. */
        boolean availabilityCurrent;
        /** A complete field that never reached the start: every search would find nothing. */
        boolean targetProvablyUnreachable;
        final AtomicInteger walkCeiling = new AtomicInteger(MAX_VALUE);
        Future<WalkResult> walkFuture;
        /** The cost cap held a route back (a wider band can reveal it). */
        boolean cappedByCost;
        /** The chain stopped on its own terms rather than on the route-count budget. */
        boolean chainExhausted;
        /** The generation's distance field, once built (null for an empty target set). */
        DistanceField field;
        /** Remaining distance of the first route's endpoint; -1 until the chain knows it. */
        int bestRemaining = -1;
        /** The cheapest pure-sail continuation seen at the helm (the keep-sailing baseline). */
        RouteOption bestSail;

        /**
         * Always refresh the travel snapshot before deciding whether to resume a wider page.
         * A failed refresh or an empty set of legal targets ends the request here.
         */
        boolean searchPage(ResultListener listener) {
            limit = Math.max(1, Math.min(maxRoutes, MAX_ROUTES_CAP));
            updates = listener;
            Generation prior = resumeState;
            resumeState = null;
            long clientStart = System.nanoTime();
            boolean refreshed = refreshOnClientThread(planningConfig, ends, mode);
            timer.clientNanos += System.nanoTime() - clientStart;
            if (!refreshed) {
                emit(gen, listener, List.of(), List.of(), Map.of(), true);
                return false;
            }
            catalog = new ArrayList<>(planningConfig.getMethodCatalog());
            unavailable = notUsable();
            if (ends.isEmpty()) {
                publish(List.of(), true);
                return false;
            }

            // Sea legs must use the fresh boat state even when widening a page.
            var wetTargets = SailingSea.waterPins(planningConfig.getMap(), ends, planningConfig.isOnSailingBoat());
            for (int target : wetTargets)
                seaLegs.addAll(SailingSea.seaLegTransports(target, 6, planningConfig.gatedBoatMoorings()));
            // Player aboard: the start tile is sealed ocean with no walk edges — without legs
            // FROM it (disembark at nearby ports, or sail straight to a water pin), every search
            // dies on the start node and the whole generation reports unreachable. Gated on the
            // BOARDED varbit, not tile wateriness: stilt decks (the Pandemonium) are sailable
            // tiles a player stands on afoot, and offering "sail from here" there was wrong.
            if (planningConfig.isOnSailingBoat()) seaLegs.addAll(SailingSea.aboardLegTransports(start, wetTargets));
            planningConfig.setExtraTransports(seaLegs);

            // Widen only across equivalent snapshots, including quantities, charges and the rune pouch.
            hopBaselineTeleports = teleportHopBaseline(planningConfig, userExclusions);
            fieldKey = new FieldKey(planningConfig.getUsableFingerprint(), userExclusions, extrasFingerprint(seaLegs), ends, costMultiple);
            resumed = canResume(prior);
            excluded = new HashSet<>(resumed ? prior.excluded : userExclusions);
            if (resumed) {
                routes.addAll(prior.routes);
                companions.putAll(prior.companions);
                seenSignatures.addAll(prior.seenSignatures);
                chainTailCounts.putAll(prior.chainTailCounts);
                bestRemaining = prior.bestRemaining;
            }
            publish(routes, false);

            seedCandidates = new ArrayList<>(Arrays.asList(
                planningConfig.getUsableTeleports(mode == OWNED_WITH_BANK)));
            // Abandonment forbidden: teleport-FIRST seeds would cast from the helm — the
            // search itself blocks that (teleportsBlockedAt), so the seeds are dead weight.
            if (planningConfig.teleportsBlockedAt(start)) seedCandidates.clear();
            // Aboard: EVERY disembark port gets its own seeded search — nearest first. With
            // abandonment forbidden this is the whole diversity engine (teleport-first seeds
            // are barred, and one port seed + chains produced exactly one route in the
            // field); with abandonment allowed it still guarantees the "park the boat
            // properly" options ride alongside the teleport routes.
            if (planningConfig.isOnSailingBoat()) {
                var ports = new ArrayList<Transport>();
                for (var leg : seaLegs) if (leg.getOrigin() == start && disembarks(leg.method())) ports.add(leg);
                ports.sort(Comparator.comparingInt(Transport::getDuration));
                seedCandidates.addAll(0, ports);
                if (!ports.isEmpty()) nearestPort = ports.get(0);
            }
            if (stale()) return false;
            buildField();
            startWalkSearch();
            if (!runChain()) return false;
            fillPage(this);
            addHouseAlternative(this);
            appendBaselines(this);
            return true;
        }

        /** Builds (or reuses) the generation's distance field and its unreachable verdict. */
        private void buildField() {
            // Per-generation preprocessing: one multi-source reverse flood from the target set builds a
            // walking+transport distance field — the near-exact A* heuristic every search of this
            // generation shares (chain, walk, seeds). Compact target sets only; a map-wide nearest-X
            // set would flood everything for searches that are already cheap.
            // The field's reverse-transport index must see the sea legs set above: availability
            // only absorbs extras on REBUILD, and the first in-loop rebuild happens after the field
            // is built. Water pins therefore got an EMPTY field — production diagnostics showed 0
            // guided / 19 blind searches and a 30s wall for a pin the direct probe (which rebuilt
            // first) served a healthy field for.
            // Over the USER exclusions only: a resumed generation's chain set already holds the
            // previous chain's exclusions, and a field flooded over that smaller availability is not
            // a lower bound for the seed and tail searches, which run with the user exclusions alone
            // (a reverse flood over fewer transports can only overestimate).
            planningConfig.rebuildAvailabilityWithExclusions(userExclusions);
            availabilityCurrent = excluded.equals(userExclusions);
            long fieldStart = System.nanoTime();
            // The horizon matches the searches' sanity ceiling (2x the display band), so the fill region
            // past the band edge still gets exact heuristic guidance. Same inputs as the last
            // generation: the previous field is reused instead of flooded again (plan step N4).
            permitted = planningConfig.copyForParallelSearch();
            lastFieldReused = cachedField != null && fieldKey.sameInputs(cachedFieldKey, cachedField.horizon() == MAX_VALUE);
            if (!lastFieldReused) {
                cachedField = DistanceField.buildIfCompact(planningConfig, ends, 2 * costMultiple);
                cachedFieldKey = cachedField != null ? fieldKey : null;
            }
            field = cachedField;
            timer.fieldNanos = System.nanoTime() - fieldStart;
            // A complete reverse field that never reached the start, with no usable teleport landing
            // inside its flooded pocket, proves the target unreachable for EVERY search of this
            // generation (exclusions only shrink availability) - exactly the condition under which
            // SearchHeuristic already discards the field. Capture 20260830-172137 then ran seven
            // full-world floods (~2M nodes, ~400 ms each) to rediscover that verdict seven times.
            // The chain then keeps a SHORT escape menu (UNREACHABLE_ESCAPE_ROUTES distinct closest-
            // approach routes - a sealed-cell capture wants several ways out, see HybridPageFillTest)
            // and skips the walk, seed and tail passes entirely. In every mode: the reverse flood
            // runs over BOTH bank states (reverse transport index, teleport landings, blocked-landing
            // patch), so a route that needs a banked item is part of the proof (plan step N7; the
            // former "+ Bank" exclusion predated that and left bank mode with a one-route page).
            targetProvablyUnreachable = field != null && field.horizon() == MAX_VALUE
                && field.distance(start) == DistanceField.UNREACHED && SearchHeuristic.buildWithField(planningConfig, field) != null
                && SearchHeuristic.buildWithField(planningConfig, field, start) == null;
        }

        /** Starts the concurrent walk-only search (none for single-route pages or a sealed target). */
        private void startWalkSearch() {
            // Walk-only search, run concurrently on the seed pool (its own config copy — the chain
            // mutates planningConfig per iteration): its cost is a rigorous expansion cap for every
            // search that starts after it finishes (routes costlier than walking are never shown, so a
            // node above walk cost is provably useless — this keeps a dead-end seed teleport from
            // flooding the map), and its path is the last-resort route appended when the chain doesn't
            // derive it. Polled non-blockingly so route 1's latency is unchanged. Skipped for
            // single-route generations (limit 1): one search, a cap can't pay for itself.
            // Live ceiling for the walk search: unbounded until the chain finds its (cheapest) route, then
            // dropped to that route's cost band so the walk stops flooding the map when walking is
            // uncompetitive — which is most queries, since a teleport route usually wins.
            if (resumed && !routes.isEmpty() && costMultiple > 0)
                // The best route is already known, so the walk search starts pre-capped at the (widened)
                // sanity ceiling instead of waiting for the chain's in-loop drop (which only fires on the
                // FIRST route — already found on a resume).
                limitWalk(routes.get(0).getTotalCost());
            walkFuture = limit > 1 && !targetProvablyUnreachable ? seedExecutor.submit(() -> runWalkSearch(this, walkCeiling)) : null;
        }

        /**
         * The exclusion chain: each accepted route excludes its primary method for the next search,
         * so the page walks down the distinct ways in. False when a newer generation superseded this
         * one mid-chain (nothing more is emitted for it).
         */
        private boolean runChain() {
            for (int i = routes.size(); i < limit; i++) {
                if (stale()) return false;
                if (chainBudgetNanos > 0 && !routes.isEmpty() && routes.get(0).isReached() && !targetProvablyUnreachable
                    && clock.getAsLong() - wallStart > chainBudgetNanos) {
                    // The chain is cut, not exhausted: the page can be continued. The walk search is
                    // bounded by the first route's ceiling: let it finish so the seeds keep its cap.
                    walkResult(walkFuture);
                    break;
                }
                if (targetProvablyUnreachable && routes.size() >= UNREACHABLE_ESCAPE_ROUTES) {
                    // The escape menu is full; every further search would flood the same world to
                    // the same verdict.
                    chainExhausted = true;
                    break;
                }
                // Rebuild availability for the current exclusion set — pure computation over the base lists
                // captured by the client-thread pass above, so no client-thread round-trip per search.
                long rebuildStart = System.nanoTime();
                // The pre-field rebuild covered the first iteration's exclusion set; later
                // iterations rebuild because the chain grows the set between them.
                if (!availabilityCurrent) planningConfig.rebuildAvailabilityWithExclusions(excluded);
                availabilityCurrent = false;
                timer.recordRebuild(rebuildStart, System.nanoTime());

                long searchStart = System.nanoTime();
                int walkCap = capOf(walkFuture);
                // Searches run under the hard sanity ceiling (twice the display band): the band itself is
                // no longer a hard cut — past it the page keeps FILLING while each next route stays within
                // a modest gap of the acceptance region (see the accept check below), so the first page
                // never stops mid-cluster (e. 105 shown, 107 hidden) the way a bare best*multiple cut did.
                int chainCap = searchCap(walkCap);
                // The cost ceiling is the binding one (tighter than the walk ceiling) — a search failing now
                // was held back by cost, not by walking being cheaper or methods running out.
                boolean costLimited = chainCap < walkCap;
                // Heuristic rebuilt per iteration: the exclusion set changes the usable teleports and
                // with them the field floor — excluding the good teleports raises it, so the heuristic
                // gets stronger exactly when the searches get expensive. Null field (map-wide target
                // sets) means uninformed, which those cheap searches don't need anyway.
                PathfinderResult result = search(this, planningConfig, chainCap, null, "chain#" + i, searchStart);
                var path = result.getPathSteps();
                boolean reached = result.isReached();
                // Closeness (tooFar): with the best route reaching, an unreached result
                // is a cap truncation a few tiles short, not a route (a phantom "unreachable" quetzal
                // route at cost 28 under a 27 band was shown once); with an unreachable target, routes
                // are accepted while they end about as close as the best approach. Either way the
                // route is beyond the band, and "more routes" reveals it by widening.
                int remaining = reached || path.isEmpty() ? 0 : remainingDistance(path, ends);
                if (path.isEmpty() || tooFar(reached, remaining, bestRemaining)) {
                    cappedByCost |= costLimited;
                    chainExhausted = true;
                    break;
                }
                if (bestRemaining < 0) bestRemaining = remaining;

                // Hybrid band edge: routes inside the display band are always accepted; past it the page
                // keeps filling while the next cost stays within a modest gap of max(band, costliest
                // accepted) — so a cost cluster straddling the band edge is shown whole, but a genuine
                // cliff (the next route being far pricier than everything shown) still ends the page.
                // A minimum page overrides the cliff: one super-cheap route (a direct minigame teleport)
                // otherwise produced a single-entry page with no alternatives at all (user capture).
                int totalCost = result.getTotalCost();
                if (beyondBand(totalCost, routes, costMultiple, limit)) {
                    // A route exists beyond what this page shows: "+" (a wider band) can reveal it.
                    cappedByCost = true;
                    chainExhausted = true;
                    break;
                }

                var scan = new MethodScan(planningConfig, path);
                var methods = scan.methods;

                // A kept route nested inside this one (detour + same ending): skip it WITHOUT burning
                // its signature, and keep the chain moving by excluding its primary like any accepted
                // route — the next iteration can still find genuinely different endings.
                if (nestsAKeptRoute(methods, scan.viaBank(), routes)) {
                    excluded.add(methods.get(0));
                    continue;
                }

                // A whistle-hop variant of a direct teleport (see hasRedundantTeleportHop): skip it
                // WITHOUT burning its signature or a route slot (the loop is iteration-bounded, and
                // one filtered variant per whistle site would eat the whole budget - the probe run
                // came back with 2 routes of 10). Excluding its primary keeps the chain moving to
                // genuinely different methods; the growing exclusion set bounds the extra turns.
                // Saturated tails count chain acceptances only, so widening replays the same sequence.
                String tail = tailSignature(methods);
                if (hasRedundantTeleportHop(hopBaselineTeleports, methods)
                    || (tail != null && chainTailCounts.getOrDefault(tail, 0) >= TAIL_DOMINANCE)) {
                    excluded.add(methods.get(0));
                    i--;
                    continue;
                }

                // Distinct method-signature gate: if this route uses the same ordered methods as a previous
                // one, excluding more would only reshuffle, so stop.
                if (!seenSignatures.add(signature(methods))) {
                    chainExhausted = true;
                    break;
                }
                var alternate = add(scan.route(totalCost, reached));
                if (alternate != null) excluded.add(alternate.getMethods().get(0));
                if (tail != null) chainTailCounts.merge(tail, 1, Integer::sum);
                // The chain's first route is the cheapest; drop the concurrent walk search's ceiling to the
                // search sanity ceiling (twice the display band). A walk costlier than that can never be
                // shown, so a walk to an unreachable/far target stops instead of flooding the map. Only when
                // route 0 actually reached — an unreachable-target run keeps the walk uncapped so it can be
                // the last resort.
                if (routes.size() == 1 && reached && costMultiple > 0)
                    limitWalk(totalCost);
                // Stream the route we just found so the panel shows it immediately. Round-trip mode
                // streams only the merged results — one-way costs would reorder once returns are added.
                publishOneWays();

                // Unreached target: every extra route is another escape toward the same closest area,
                // and with the heuristic degenerate (sealed pocket) each iteration is an uninformed
                // sweep. Time-boxed rather than counted: the page holds whatever the search budget
                // affords, and "+" resumes with a fresh budget.
                if (!reached && searchBudgetExhausted(timer)) {
                    cappedByCost = true;
                    chainExhausted = true;
                    break;
                }

                if (methods.isEmpty()) {
                    // Walk-only route: the exclusion strategy has nothing left to remove. Seeding below can
                    // still surface teleport routes that lost to walking on cost.
                    chainExhausted = true;
                    break;
                }
                excluded.add(methods.get(0));
            }
            return true;
        }

        private void limitWalk(int cost) {
            walkCeiling.set((int) Math.min(MAX_VALUE, (long) cost * 2 * costMultiple));
        }

        boolean canResume(Generation prior) {
            return !roundTrip() && prior != null && prior.gen + 1 == gen && start == prior.start && fieldKey.sameInputs(prior.fieldKey, true)
                && prior.arrivalTolerance == arrivalTolerance && unavailable.equals(prior.unavailable)
                && prior.permitted.getUnitsPerTile() == planningConfig.getUnitsPerTile()
                && Objects.equals(prior.permitted.getRoundTripItems(), planningConfig.getRoundTripItems())
                && mode == prior.mode
                && limit >= prior.limit && costMultiple >= prior.costMultiple && (limit > prior.limit || costMultiple > prior.costMultiple);
        }

        boolean stale() { return gen != generation.get(); }

        void publish(List<RouteOption> page, boolean done) {
            if (updates == null || stale()) return;
            List<RouteOption> visible = page == routes ? choices() : new ArrayList<>(page);
            if (arrivalTolerance >= 0) {
                visible.forEach(RouteOption::markUsableNow);
                visible.sort(Comparator.comparing((RouteOption r) -> RouteVerdicts.endTooFar(r, ends, arrivalTolerance)).thenComparing(RouteOption.BY_COST));
                if (host != null && done) visible.add(host);
            }
            emit(gen, updates, visible, catalog, unavailable, done);
        }

        /** Reserve a distinct route, replacing only an eligible, costlier entry on a full page. */
        boolean offer(RouteOption route, int costlierThan, Predicate<RouteOption> replaceable) {
            String key = signature(route.getMethods());
            if (seenSignatures.contains(key)) return false;
            if (routes.size() >= limit) {
                int drop = evictionIndex(routes, costlierThan, replaceable);
                if (drop < 0) return false;
                routes.remove(drop);
            }
            seenSignatures.add(key);
            add(route);
            return true;
        }

        FieldKey fieldKey;
        PathfinderConfig permitted;
        final Map<RouteOption, RouteOption> companions = new IdentityHashMap<>();

        List<RouteOption> choices() {
            var page = new ArrayList<>(routes);
            for (var route : routes) if (companions.containsKey(route)) page.add(companions.get(route));
            return page;
        }

        // One spell/tablet choice per retained trip. The untouched availability snapshot
        // predates the chain's exclusions, so a shared approach or house exit remains usable.
        RouteOption add(RouteOption route) {
            routes.add(route);
            if (!mode.isOwned() || roundTrip() || !route.isReached()) return null;
            for (int i : route.getMethodEdgeIndexes()) {
                var step = route.getPath().get(i);
                var row = step.getTransport();
                if (row == null || !row.isType(TELEPORTATION_ITEM) && !row.isType(TELEPORTATION_SPELL)) continue;
                int adjustment = permitted.getAdditionalTransportCost(row);
                for (var other : permitted.getUsableTeleports(step.isBankVisited())) {
                    if (row.getMaxWildernessLevel() != other.getMaxWildernessLevel()
                        || RouteCardGroup.commonLabel(row.method(), other.method(), row.getDuration(), other.getDuration()) == null
                        || adjustment != permitted.getAdditionalTransportCost(other)) continue;
                    int delta = CostUnits.fromTicks(other.getDuration() - row.getDuration());
                    if (delta != 0 && adjustment < -CostUnits.fromTicks(4)) continue;
                    var path = new ArrayList<>(route.getPath());
                    var arrival = step.withTransport(other, delta);
                    path.set(i, arrival);
                    var tail = path.subList(i + 1, path.size());
                    int cost = route.getTotalCost() + delta;
                    if (row.getDestination() != other.getDestination()) {
                        if (!route.walkAfter(i)) continue;
                        // Preserve the common approach. Search only from this method's actual landing.
                        // Give the alternate walk one short-route band of slack. Pairing rechecks that
                        // neither route changes bank state or adds another transport after the choice.
                        int tile = other.getDestination();
                        var finder = new Pathfinder(permitted, tile, ends, cost - arrival.getCost() + MIN_BEST_FOR_BAND,
                            SearchHeuristic.buildWithField(permitted, field, tile));
                        finder.setDynamicCostCap(() -> stale() ? -1 : MAX_VALUE);
                        finder.run(step.isBankVisited());
                        var result = finder.getResult();
                        if (!result.isReached()) continue;
                        tail.clear();
                        cost = appendLeg(path, arrival.getCost(), result);
                    }
                    else if (delta != 0) {
                        if (tail.stream().anyMatch(s -> s.getTransport() != null && TravelCooldowns.timer(s.getTransport()) != null)) continue;
                        tail.replaceAll(s -> s.withCost(s.getCost() + delta));
                    }
                    var scan = new MethodScan(permitted, path);
                    if (scan.shortage) continue;
                    var choice = scan.route(cost, true);
                    if (new RouteCardGroup(route).pair(choice, unavailable, r -> 0)
                        && seenSignatures.add(signature(choice.getMethods()))) {
                        companions.put(route, choice);
                        return choice;
                    }
                }
            }
            return null;
        }

        void publishOneWays() {
            if (!roundTrip()) publish(routes, false);
        }
    }

    /** The seed and tail-diversity passes, and whether a wider request could show more. */
    private void fillPage(Generation g) {
        var routes = g.routes;
        int costMultiple = g.costMultiple;
        var walkFuture = g.walkFuture;
        // Stop at the pure-walk option: once walking there is on the list, anything more expensive than
        // just walking isn't worth showing. Seeding only ever surfaces teleports that lost to walking on
        // cost (i.e. routes MORE expensive than walk-only), so skip it entirely when a walk-only route was
        // already found. A FULL list does not skip seeding: a small floor of attempts always runs, and a
        // cheaper seed evicts the costliest route — the safety net for anything the chain missed must not
        // be silenced by a low route limit (the exact failure a user capture showed at limit 10).
        boolean hasWalkOnly = routes.stream().anyMatch(RouteOption::isWalkOnly);
        if (!hasWalkOnly && !routes.isEmpty() && !g.targetProvablyUnreachable)
            seedTeleportRoutes(g, g.searchCap(capOf(walkFuture)));
        // Tail-diversity pass: when the page is dominated by one shared method TAIL, surface a
        // variant with a different middle. Runs after seeds so eviction sees the full page.
        if (!g.stale() && !g.targetProvablyUnreachable)
            diversifySharedTails(g, g.searchCap(capOf(walkFuture)));

        // More routes are worth polling for when the count budget was the binding limit (the chain kept
        // finding distinct routes and simply ran out of slots), or the cost cap held routes back — the
        // latter only while it sat below the walk ceiling, since once it reaches walking there's nothing
        // cheaper-than-walk left to reveal.
        int moreWalkCap = capOf(walkFuture);
        boolean costHeldBack = g.cappedByCost && cappedByBestCost(moreWalkCap, routes, costMultiple) < moreWalkCap;
        lastGenerationMoreLikely = !g.chainExhausted || costHeldBack;
    }

    /** The walk-only and keep-sailing baselines, the final ordering, and the cut at walking. */
    private void appendBaselines(Generation g) {
        var routes = g.routes;
        // The walk-only route from the concurrent search is the last resort: append it when the
        // chain didn't derive it (signature dedup skips it when it did), under the same closeness
        // guard as every other route. Blocking here is fine — the generation is finishing anyway.
        WalkResult walk = walkResult(g.walkFuture);
        // Ties lose to walking: a method route costing the same as (or more than) plain walking
        // isn't worth a slot. The searches race the concurrent walk search, and now that they're
        // heuristic-directed they can finish before its cap exists — under f-ordering an
        // equal-cost method route can then win the tie the FIFO search implicitly gave to walking.
        if (walk != null && walk.cap != MAX_VALUE) {
            int walkCost = walk.cap;
            // When the baseline itself is the keep-sailing route (aboard), an equal-cost
            // pure-sail route IS that baseline - culling it here and letting the signature
            // dedupe block the re-add below would empty the page (close water pins: the
            // direct sail ties its own ceiling).
            boolean sailWalk = walk.route.isPureSail();
            routes.removeIf(r -> !r.isWalkOnly() && r.getTotalCost() >= walkCost
                && !(sailWalk && r.isPureSail() && r.getTotalCost() == walkCost));
            // Even a full page keeps the walk baseline when it reaches as close as the other routes.
            if (g.bestRemaining < 0 || walk.remaining <= g.bestRemaining + CLOSEST_DISTANCE_TOLERANCE)
                addBaseline(g, walk.route);
        }
        // At the helm, also keep the cheapest pure-sail continuation if the band removed it.
        var sailBaseline = g.bestSail;
        if (sailBaseline != null && routes.stream().noneMatch(RouteOption::isPureSail)) addBaseline(g, sailBaseline);

        routes.sort(RouteOption.BY_COST);
        // Drop anything after the pure-walk option (belt-and-braces alongside the skipped seeding above).
        for (int i = 0; i < routes.size(); i++) {
            if (routes.get(i).isWalkOnly()) {
                routes.subList(i + 1, routes.size()).clear();
                break;
            }
        }
    }

    /** Make room on a full page without evicting the baseline itself or the walking option. */
    private void addBaseline(Generation g, RouteOption baseline) {
        if (!g.seenSignatures.add(signature(baseline.getMethods()))) return;
        g.routes.add(baseline);
        while (g.routes.size() > g.limit) {
            int drop = evictionIndex(g.routes, -1, r -> r != baseline && !r.isWalkOnly());
            if (drop < 0) break;
            g.routes.remove(drop);
        }
    }

    private static long millis(long nanos) { return TimeUnit.NANOSECONDS.toMillis(nanos); }

    /** Round trips, the timing summary, the resume state, the unreachable cause, the terminal update. */
    private void finish(Generation g) {
        var routes = g.routes;
        GenTimer timer = g.timer;
        // Round-trip mode: give every one-way route its return leg and re-rank by combined cost.
        if (g.roundTrip() && !routes.isEmpty() && !g.stale()) {
            List<RouteOption> merged = buildRoundTrips(g, routes);
            routes.clear();
            routes.addAll(merged);
        }

        synchronized (timer) {
            // Retained for the GPS debug snapshot:
            // [wallMs, clientMs, rebuildMs, searchCpuMs, searches, fieldMs].
            lastTimingSummary = new long[]{
                millis(System.nanoTime() - g.wallStart),
                millis(timer.clientNanos),
                millis(timer.rebuildNanos),
                millis(timer.searchNanos),
                timer.records.size(),
                millis(timer.fieldNanos)};
            var records = new ArrayList<>(timer.records);
            records.sort(Comparator.comparingLong((SearchRecord r) -> r.cpuMs).reversed());
            lastSearchRecords = Collections.unmodifiableList(records);
        }
        // Capture the chain state so a widened re-request ("+ more routes") can continue this
        // generation instead of starting over. Round trips merge return legs into the route list,
        // which the one-way chain state can't be rebuilt from — they always regenerate.
        if (!g.stale() && !g.roundTrip()) {
            // Carry ONLY the shown routes' signatures forward — not the full seenSignatures, which
            // also holds combos the seed pass tried but couldn't fit (cost/slot). A resume that
            // inherited those burned signatures would reject them again when the wider limit COULD
            // show them: a panel-hidden limit-1 generation would poison the full limit-10 resume,
            // silently dropping cheap routes (user capture: Quest-Helper target lost the 164 route).
            g.seenSignatures.clear();
            for (var route : g.choices()) g.seenSignatures.add(signature(route.getMethods()));
            g.companions.keySet().retainAll(routes);
            resumeState = g;
        }
        if (!g.stale()) lastUnreachableCause = unreachableCause(routes, g);
        // A superseded run leaves the previous state alone: the newer generation overwrites it when it
        // completes, and the eligibility check (start/targets/mode/exclusions) guards staleness anyway.
        g.publish(routes, true);
        g.field = null;
        g.walkFuture = null;
        g.updates = null;
    }

    /**
     * A completed generation's chain state, kept so "+ more routes" (same query, wider
     * limit/multiple) resumes instead of recomputing: the found routes are emitted immediately and
     * the exclusion chain continues where it stopped. Only ever read and written on the generation
     * executor thread.
     */
    private Generation resumeState;

    /**
     * The last completed generation's timing, for the GPS debug snapshot:
     * [wallMs, clientMs, rebuildMs, searchCpuMs, searches]. Null before the first generation.
     */
    private volatile long[] lastTimingSummary;

    long[] getLastTimingSummary() {
        long[] summary = lastTimingSummary;
        return summary == null ? null : summary.clone();
    }

    // Whether the last generation's cost cap held routes back — a higher cost multiple ("show more")
    // could surface them. False when walking is the binding ceiling (nothing cheaper-than-walk left).
    private volatile boolean lastGenerationMoreLikely = false;

    /**
     * The last built distance field and the inputs it was built from (plan step N4). A field is
     * immutable once built and a pure function of the target set, the usable transports (the
     * refresh fingerprint), the user exclusions, the synthesized sea legs and the flood horizon.
     * A player walking toward a pinned target regenerates every few tiles with all of those
     * unchanged, and used to flood the identical field each time (~200 ms per generation against
     * ~1 ms per guided search). Generation-thread only.
     */
    private DistanceField cachedField;
    private FieldKey cachedFieldKey;
    private volatile boolean lastFieldReused;

    /** Whether the last generation reused the previous generation's distance field. */
    boolean lastFieldReused() { return lastFieldReused; }

    @RequiredArgsConstructor private static final class FieldKey {
        private final long usableFingerprint;
        private final Set<TeleportMethod> userExclusions;
        private final long extrasFingerprint;
        private final Set<Integer> ends;
        private final int costMultiple;

        /** Same inputs; a complete field (horizon at MAX) serves any cost multiple. */
        boolean sameInputs(FieldKey cached, boolean cachedComplete) {
            return cached != null && usableFingerprint == cached.usableFingerprint && extrasFingerprint == cached.extrasFingerprint
                && (costMultiple == cached.costMultiple || cachedComplete) && userExclusions.equals(cached.userExclusions)
                && ends.equals(cached.ends);
        }
    }

    /** Commutative content fingerprint of the synthesized sea legs (fresh objects every generation). */
    private static long extrasFingerprint(List<Transport> extras) {
        long fingerprint = 0;
        for (var extra : extras) {
            long key = ((long) extra.getOrigin() << 32) ^ (extra.getDestination() & 0xffffffffL);
            fingerprint += RoutingItemDependencies.mix64(key * 31 + extra.getDuration());
        }
        return fingerprint;
    }

    /** Whether raising the cost multiple and regenerating could surface more routes. */
    public boolean wasMoreLikely() { return lastGenerationMoreLikely; }

    /**
     * Per-generation timing breakdown: time blocked on the client thread, time rebuilding
     * availability off-thread, and time in the searches. Seed searches run in parallel, so their
     * rebuild/search nanos are CPU-summed across workers (can exceed wall time); accumulation from
     * worker threads synchronizes on this object.
     */
    private static final class GenTimer {
        private volatile boolean hitCutoff;
        private long clientNanos, rebuildNanos, searchNanos, fieldNanos;
        private final List<SearchRecord> records = new ArrayList<>();

        synchronized void recordRebuild(long start, long end) { rebuildNanos += end - start; }
    }

    /**
     * One search's profile within a generation — which search ran, what it found, and how much it
     * explored — for the benchmark report and for pinpointing slow searches (the aggregate GenTimer
     * numbers can't tell a few expensive searches from many cheap ones).
     */
    @RequiredArgsConstructor static final class SearchRecord {
        final String label;
        final long cpuMs;
        /** Total cost of the found path, -1 when the search produced none. */
        final int resultCost;
        final boolean reached;
        final String termination;
        final int nodesChecked, transportsChecked;
        final boolean capped, astar;

    }

    /** Timing starts before building the heuristic. Worker and generation searches share one set of counters. */
    private static PathfinderResult runProfiled(GenTimer timer, String label, long start, Pathfinder pathfinder, int cap, boolean banked) {
        pathfinder.run(banked);
        long searchNanos = System.nanoTime() - start;
        PathfinderResult result = pathfinder.getResult();
        var searchRecord = new SearchRecord(label, millis(searchNanos), result.getPathSteps().isEmpty() ? -1 : result.getTotalCost(),
            result.isReached(), result.getTerminationReason().name(), result.getNodesChecked(), result.getTransportsChecked(),
            cap != MAX_VALUE, pathfinder.isAstar());
        synchronized (timer) {
            timer.searchNanos += searchNanos;
            timer.records.add(searchRecord);
            if (result.getTerminationReason() == PathTerminationReason.CUTOFF_REACHED) timer.hitCutoff = true;
        }
        return result;
    }

    /**
     * The last completed generation's per-search profiles, slowest first. Empty before the first
     * generation. For the benchmark report.
     */
    List<SearchRecord> getLastSearchRecords() { return lastSearchRecords; }

    private volatile List<SearchRecord> lastSearchRecords = List.of();

    /** Why the last generation's routes all stop short of the target (plan step N12). */
    public enum UnreachableCause {
        /** The page has a route that reaches the target (or there is no page). */
        NONE,
        /** Reachable with everything the game offers, not with this mode's items and unlocks. */
        MISSING_UNLOCKS,
        /** No known route in any mode: a sealed tile, or a gap in the map data. */
        NO_KNOWN_ROUTE, SEARCH_LIMIT
    }

    private volatile UnreachableCause lastUnreachableCause = UnreachableCause.NONE;

    public UnreachableCause lastUnreachableCause() { return lastUnreachableCause; }

    /**
     * Tells "not with what you have" from "no known route" for a page whose routes all stop
     * short: an all-everything planning copy is refreshed on the client thread and its distance
     * field flooded from the targets; the target is reachable with everything when that field
     * reaches the start or any teleport landing. Runs only for an unreached page in an owned
     * mode (the all mode already includes everything), so the probe costs nothing on a normal
     * generation.
     */
    private UnreachableCause unreachableCause(List<RouteOption> routes, Generation g) {
        if (g.ends.isEmpty() || routes.stream().anyMatch(RouteOption::isReached)) return UnreachableCause.NONE;
        if (g.timer.hitCutoff) return UnreachableCause.SEARCH_LIMIT;
        if (routes.isEmpty()) return UnreachableCause.NONE;
        if (g.mode == ALL_EVERYTHING) return UnreachableCause.NO_KNOWN_ROUTE;
        var probe = planningConfig.copyForPlanning();
        if (!refreshOnClientThread(probe, null, ALL_EVERYTHING))
            return UnreachableCause.NO_KNOWN_ROUTE;
        probe.rebuildAvailabilityWithExclusions(Set.of());
        DistanceField everything = DistanceField.buildIfCompact(probe, g.ends, 0);
        boolean reachableWithEverything = everything != null && SearchHeuristic.buildWithField(probe, everything, g.start) != null;
        return reachableWithEverything ? UnreachableCause.MISSING_UNLOCKS : UnreachableCause.NO_KNOWN_ROUTE;
    }

    /**
     * Seeds additional routes when the exclusion loop ended early: for each candidate global teleport
     * (best estimated arrival first), run one search with every OTHER global teleport excluded, so the
     * result is "the best route if you use this teleport". Routes with an already-seen method
     * signature, walk-only results, or endpoints meaningfully further than the best route are skipped.
     */
    private void seedTeleportRoutes(Generation g, int costCap) {
        int limit = g.limit;
        var seedCandidates = g.seedCandidates;
        var routes = g.routes;
        // Every global teleport is excluded from each seed search except the seed itself, so the
        // exclusion universe must span ALL candidates — including ones that don't get an attempt.
        Set<TeleportMethod> allSeedMethods = new HashSet<>();
        for (var transport : seedCandidates) allSeedMethods.add(transport.method());

        // A floor of attempts even when the chain filled every slot: the best-ranked seeds are the
        // safety net against a missed-cheap-route bug, and cost nearly nothing when they lose.
        int maxAttempts = Math.max(6, (limit - routes.size()) * 3);
        List<Transport> attempts = rankSeedCandidates(seedCandidates, g.ends, g.userExclusions, maxAttempts);
        // Guarantee the nearest disembark even if teleports filled the seed budget.
        if (g.nearestPort != null && !attempts.contains(g.nearestPort)) {
            if (attempts.size() == maxAttempts) attempts.remove(maxAttempts - 1);
            attempts.add(g.nearestPort);
        }
        if (attempts.isEmpty()) return;

        // One config per concurrent worker (shares immutable data + the refreshed state); the seed
        // searches run in parallel and the generation thread collects them in a stable order.
        int workers = Math.min(SEED_POOL_SIZE, attempts.size());
        Queue<PathfinderConfig> configPool = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < workers; i++) configPool.add(planningConfig.copyForParallelSearch());
        var stop = new AtomicBoolean(false);
        List<Future<RouteOption>> futures = new ArrayList<>(attempts.size());
        for (var seed : attempts) {
            futures.add(seedExecutor.submit(() -> runSeedSearch(g, stop, allSeedMethods, seed,
                    seed == g.nearestPort,
                    costCap, configPool)));
        }

        try {
            // Results are collected first and accepted in a DETERMINISTIC order (cost, then
            // signature), not completion order: the page-fill ceiling ratchets as routes are
            // accepted, so completion order (JIT warmth, load) decided which seeds made the page
            // and the same query produced different pages run to run (plan step N10; the seeds
            // take milliseconds each, so nothing is lost by waiting for all of them).
            List<RouteOption> results = new ArrayList<>(futures.size());
            for (var future : futures) {
                if (g.stale()) break;
                try {
                    RouteOption route = future.get();
                    if (route != null) results.add(route);
                }
                catch (ExecutionException e) {
                    log.warn("Seed search failed", e);
                }
            }
            results.sort(RouteOption.BY_COST.thenComparing(r -> signature(r.getMethods())));
            for (var route : results) {
                var methods = route.getMethods();
                if (g.stale()) break;
                // Same hybrid acceptance as the chain: a seed beyond the page-fill ceiling isn't shown
                // (skip, not stop — seeds complete in parallel, a later one can be cheaper). Checked
                // BEFORE the signature is consumed: a cost-rejected seed must stay eligible for a
                // widened re-run ("+"), which resumes with this generation's seenSignatures.
                // The nearest-port disembark is the walk fallback's sea twin: docking properly
                // is ALWAYS on the card when aboard, however cheap the teleports are. It is
                // exempt from the cost band and, below, evicts the costliest teleport route
                // even when every shown route is cheaper (finding 4: the seed always ran but
                // its route died here, and the service test caught the gap the field saw).
                boolean portPromise = g.nearestPort != null && g.nearestPort.method().equals(methods.get(0))
                    && !hasPortFirstRoute(routes);
                // At the helm the cheapest PURE-SAIL continuation is a protected baseline (the
                // walk route's sibling): the cost band otherwise culls every keep-sailing option
                // while cheap disembark-teleport chains fill the page (capture 20260829-204334),
                // leaving a sailor mid-task with no sea route at all.
                if (planningConfig.isOnSailingBoat() && route.isReached() && route.isPureSail()) {
                    var prior = g.bestSail;
                    if (prior == null || route.getTotalCost() < prior.getTotalCost()) g.bestSail = route;
                }
                if (!portPromise && beyondBand(route.getTotalCost(), routes, g.costMultiple)) continue;
                // The port promise IS a detour with the same ending (Disembark + the teleport
                // the bare route uses) — the nesting filter would always drop it.
                if (!portPromise && nestsAKeptRoute(methods, route.isViaBank(), routes)) continue;
                if (hasRedundantTeleportHop(hopBaselineTeleports, methods)) continue;
                // A port promise may replace any teleport. In the single-slot overlay the best
                // route can also replace walking, otherwise the walk baseline remains protected.
                if (g.offer(route, portPromise ? -1 : route.getTotalCost(), r -> limit == 1 || !r.isWalkOnly()))
                    g.publishOneWays();
            }
        }
        catch (InterruptedException e) {
            // Interruption means shutdown/cancellation: just stop. (The plugin hub disallows
            // Thread::interrupt, so the flag is not restored; this generation thread is ours and
            // nothing downstream reads it.)
        }
        finally {
            stop.set(true);
            for (var future : futures) future.cancel(false);
        }
    }

    /**
     * Selects and orders the seed-teleport attempt list: user-excluded methods and duplicate landings
     * (e.g. tab vs spell to the same tile) are dropped, the rest are ranked by estimated arrival cost
     * — the teleport's cast/travel duration (in {@link CostUnits}) plus the straight-line distance
     * from its landing to the NEAREST target (a lower bound of the remaining run, in the same
     * currency) — and the list is capped at {@code maxAttempts}. Ranking against the whole target set
     * matters for multi-target queries ("nearest bank" has ~150): a teleport landing beside a distant
     * bank is an excellent seed, but measured against only the player's local bank it would rank last
     * and be cut by the cap.
     * <p>
     * Candidates landing farther than the start are deliberately KEPT: when an obstacle separates the
     * start from the target, the straight-line start distance understates the real walk, and a
     * teleport landing "farther" can be much closer by path (it also keeps cross-plane landings,
     * where the straight-line distance is unknowable). Ranking tries them last and the attempt cap
     * bounds the work, so this costs nothing when closer candidates exist. Each attempt is priced by
     * a full search afterwards — this pre-selection never decides a shown cost, only which candidates
     * get a search.
     */
    static List<Transport> rankSeedCandidates(List<Transport> seedCandidates, Set<Integer> targets,
        Set<TeleportMethod> userExclusions, int maxAttempts) {
        var ranked = new ArrayList<>(seedCandidates);
        // Long arithmetic: a cross-plane landing has straight-line distance MAX_VALUE, which
        // must rank last rather than overflow into ranking first.
        Map<Transport, Long> costs = new IdentityHashMap<>();
        for (var candidate : ranked)
            costs.put(candidate, (long) CostUnits.fromTicks(candidate.getDuration()) + nearestDistance(candidate.getDestination(), targets));
        ranked.sort(Comparator.comparingLong(costs::get));
        Set<Integer> destinations = new HashSet<>();
        List<Transport> attempts = new ArrayList<>();
        for (var transport : ranked) {
            if (attempts.size() >= maxAttempts) break;
            if (!userExclusions.contains(transport.method()) && destinations.add(transport.getDestination())) attempts.add(transport);
        }
        return attempts;
    }

    /** A tail shared by this many kept routes triggers the diversity pass. */

    private static final int TAIL_DOMINANCE = 3;
    /** At most this many extra searches per generation, one per shared-tail method. */
    private static final int TAIL_DIVERSITY_SEARCHES = 2;

    /** The signature of everything after the primary, or null when there is no tail. */
    private static String tailSignature(List<TeleportMethod> methods) {
        return methods.size() < 2 ? null : signature(methods.subList(1, methods.size()));
    }

    /**
     * Tail-diversity pass (captures 20260823-230534, 20260824-183101): the exclusion chain only
     * varies each route's PRIMARY method, and exclusions accumulate — so when every cheap route
     * shares a tail (bank teleport + "Salve graveyard tablet + fairy ring", with the staff banked),
     * the page fills with first-leg variants, and a route that shares a kept PRIMARY but differs in
     * the middle (Ardougne cloak to the monastery ring) can never be generated: its primary is
     * already spent. When one tail dominates the page, this pass runs a couple of fresh searches
     * with ONLY the user's exclusions plus one shared-tail method — primaries deliberately come
     * back — and feeds any distinct result through the exact acceptance the seeds use, evicting
     * the costliest member of the dominant family when the page is full.
     */
    private void diversifySharedTails(Generation g, int costCap) {
        var routes = g.routes;
        // The dominant tail among the kept routes.
        Map<String, List<RouteOption>> byTail = new LinkedHashMap<>();
        for (var route : routes) {
            String tail = tailSignature(route.getMethods());
            if (tail != null) byTail.computeIfAbsent(tail, k -> new ArrayList<>()).add(route);
        }
        if (byTail.isEmpty()) return;
        var family = Collections.max(byTail.entrySet(), Comparator.comparingInt(entry -> entry.getValue().size()));
        if (family.getValue().size() < TAIL_DOMINANCE) return;

        var methodsWithTail = family.getValue().get(0).getMethods();
        int searches = 0;
        for (var shared : methodsWithTail.subList(1, methodsWithTail.size())) {
            if (searches >= TAIL_DIVERSITY_SEARCHES || g.stale()) break;
            if (g.userExclusions.contains(shared)) continue;
            searches++;
            var config = planningConfig.copyForParallelSearch();
            var exclusions = new HashSet<>(g.userExclusions);
            exclusions.add(shared);
            var result = searchAlternative(g, config, exclusions, costCap, null, "tail:" + shared.label());
            if (beyondBand(result.getTotalCost(), routes, g.costMultiple)) continue;
            RouteOption route = alternative(g, config, result);
            if (route == null) continue;
            var methods = route.getMethods();
            if (nestsAKeptRoute(methods, route.isViaBank(), routes)
                || hasRedundantTeleportHop(hopBaselineTeleports, methods)) continue;
            if (g.offer(route, -1, kept -> family.getKey().equals(tailSignature(kept.getMethods()))))
                g.publishOneWays();
        }
    }

    /** A transport alternative must get as close as the best approach. */
    private RouteOption alternative(Generation g, PathfinderConfig config, PathfinderResult result) {
        var path = result.getPathSteps();
        if (path.isEmpty()) return null;
        boolean reached = result.isReached();
        int remaining = reached ? 0 : remainingDistance(path, g.ends);
        if (tooFar(reached, remaining, g.bestRemaining)) return null;
        var scan = new MethodScan(config, path);
        return scan.methods.isEmpty() ? null : scan.route(result.getTotalCost(), reached);
    }

    /** Run and profile one search on a worker's config after applying that alternative's exclusions. */
    private PathfinderResult searchAlternative(Generation g, PathfinderConfig config, Set<TeleportMethod> exclusions,
        int costCap, IntSupplier dynamicCap, String label) {
        long rebuildStart = System.nanoTime();
        config.rebuildAvailabilityWithExclusions(exclusions);
        long searchStart = System.nanoTime();
        g.timer.recordRebuild(rebuildStart, searchStart);
        return search(g, config, costCap, dynamicCap, label, searchStart);
    }

    private PathfinderResult search(Generation g, PathfinderConfig config, int costCap, IntSupplier dynamicCap,
        String label, long searchStart) {
        var heuristic = SearchHeuristic.buildWithField(config, g.field, g.start);
        var pathfinder = new Pathfinder(config, g.start, g.ends, costCap, heuristic);
        pathfinder.setDynamicCostCap(dynamicCap);
        return runProfiled(g.timer, label, searchStart, pathfinder, costCap, false);
    }

    private RouteOption runSeedSearch(Generation g, AtomicBoolean stop, Set<TeleportMethod> allSeedMethods,
        Transport seed, boolean portPromiseSeed, int costCap, Queue<PathfinderConfig> configPool) {
        if (g.stale() || stop.get()) return null;
        // Unreached-target seeds are uninformed sweeps too — same budget as the chain, checked as
        // each queued seed comes up so a long tail of pending seeds drains cheaply.
        if (g.bestRemaining > 0 && searchBudgetExhausted(g.timer)) return null;
        PathfinderConfig config = configPool.poll();
        if (config == null)
            // Should not happen (pool size == max concurrency), but never block on it.
            config = planningConfig.copyForParallelSearch();
        try {
            // Exclude every other global teleport so the search is forced onto (at most) this one.
            var seedExclusions = new HashSet<>(allSeedMethods);
            seedExclusions.remove(seed.method());
            seedExclusions.addAll(g.userExclusions);
            // The port-promise seed forces its port by excluding only the OTHER sailing
            // seeds; teleports stay usable but position-gated off the water start, so the
            // route is 'Disembark at the nearest port, then the best of everything'.
            config.portPromiseSearch = portPromiseSeed;
            if (portPromiseSeed) seedExclusions.removeIf(method -> method.getType().isTeleport());
            // The same method label identifies a search in the profile and its destination in the catalog.
            var result = searchAlternative(g, config, seedExclusions, costCap, null, "seed:" + seed.method().label());
            return alternative(g, config, result);
        }
        finally {
            config.portPromiseSearch = false;
            configPool.offer(config);
        }
    }

    /**
     * The walk-only search: every method in the catalog excluded (plain connectors — doors, stairs,
     * shortcuts — remain, walking uses those). Its reached cost is the universal search cap, and its
     * path is the last-resort route. Runs on the seed pool concurrently with the chain's first
     * searches, on its own config copy.
     */
    private WalkResult runWalkSearch(Generation g, AtomicInteger walkCeiling) {
        if (g.stale()) return null;
        var config = planningConfig.copyForParallelSearch();
        var walkExclusions = new HashSet<>(g.catalog);
        walkExclusions.addAll(g.userExclusions);
        // Excluding all methods makes the heuristic use the raw distance field.
        var result = searchAlternative(g, config, walkExclusions, MAX_VALUE, walkCeiling::get, "walk");
        var path = result.getPathSteps();
        if (path.isEmpty()) return null;
        var scan = new MethodScan(config, path);
        if (!scan.methods.isEmpty()) {
            // Aboard, the catalog-wide exclusion leaves the SAILING legs untouched (sea legs are
            // not catalog methods), so this search naturally yields the KEEP-SAILING route: sail
            // to the port nearest the target and walk ashore. That is the baseline a sailor
            // wants surfaced (capture 20260829-204334: every page slot was a disembark-teleport
            // chain and the band culled all keep-sailing options), not a defect - return it,
            // and its cost still serves as the universal ceiling. Any NON-sailing method here
            // remains a defect and must not become the walk cap or route.
            if (!(planningConfig.isOnSailingBoat() && RouteOption.onlySailing(scan.methods))) return null;
        }
        boolean reached = result.isReached();
        var route = scan.route(result.getTotalCost(), reached);
        // Only a walk that actually reaches the target is a valid cost ceiling; a closest-tile
        // partial walk (island target) must not constrain teleport routes that can truly get there.
        int cap = reached ? result.getTotalCost() : MAX_VALUE;
        return new WalkResult(route, cap, reached ? 0 : remainingDistance(path, g.ends));
    }

    /**
     * Extends each one-way route with its return leg: one search from the route's endpoint back to
     * the start — all sharing a single start-rooted distance field — the two paths concatenated and
     * re-scanned so methods, directions and progress work on the whole loop, then re-ranked by
     * combined cost. The best round-trip destination is not necessarily the nearest one-way one.
     * In bank mode the return leg naturally gets the banked-state teleports: the leg starts ON a
     * bank tile, so the engine flips into the banked state immediately.
     */
    private List<RouteOption> buildRoundTrips(Generation g, List<RouteOption> oneWays) {
        var userExclusions = g.userExclusions;
        GenTimer timer = g.timer;
        Set<Integer> home = Set.of(g.returnTile);
        // Outbound alternatives left some methods excluded. Both the return search and its
        // distance estimate must see the same restored set of usable transports.
        long rebuildStart = System.nanoTime();
        planningConfig.rebuildAvailabilityWithExclusions(userExclusions);
        timer.recordRebuild(rebuildStart, System.nanoTime());
        long fieldStart = System.nanoTime();
        DistanceField returnField = DistanceField.buildIfCompact(planningConfig, home, 0);
        timer.fieldNanos += System.nanoTime() - fieldStart;
        List<RouteOption> merged = new ArrayList<>();
        Set<String> signatures = new HashSet<>();
        for (var oneWay : oneWays) {
            if (g.stale()) break;
            RouteOption loop = completeRoundTrip(g, oneWay, home, returnField);
            if (loop == null || !signatures.add(signature(loop.getMethods()))
                || hasRedundantTeleportHop(hopBaselineTeleports, loop.getMethods())) continue;
            merged.add(loop);
            merged.sort(RouteOption.BY_COST);
            g.publish(merged, false);
        }
        return merged;
    }

    private RouteOption completeRoundTrip(Generation g, RouteOption outward, Set<Integer> home, DistanceField field) {
        int endpoint = RouteVerdicts.arrivalTile(outward);
        RoundTripItems remaining = g.mode.isOwned() ? new RoundTripItems(planningConfig.getRoundTripItems()) : null;
        if (remaining != null && remaining.spend(outward.getPath(), planningConfig.isItemsPacked()) != null) return null;
        TravelCooldowns cooldowns = new TravelCooldowns(planningConfig.getOutwardCooldowns(), outward.getPath());
        var config = planningConfig.forReturn(remaining, cooldowns);
        long begin = System.nanoTime();
        var back = new Pathfinder(config, endpoint, home, MAX_VALUE, SearchHeuristic.buildWithField(config, field));
        String label = "return:" + unpackWorldX(endpoint) + "," + unpackWorldY(endpoint);
        PathfinderResult result = runProfiled(g.timer, label, begin, back, MAX_VALUE, outward.isViaBank());
        if (!result.isReached() || result.getPathSteps().isEmpty()) return null;
        var path = result.getPathSteps();
        RoundTripItems complete = remaining == null ? null : new RoundTripItems(remaining);
        if (complete != null && complete.spend(path, config.isItemsPacked()) != null) return null;
        var loop = new ArrayList<>(outward.getPath());
        int turn = loop.size() - 1;
        int cost = appendLeg(loop, outward.getTotalCost(), result);
        return new MethodScan(planningConfig, loop, turn, config, complete).route(cost, outward.isReached());
    }

    /** Each pathfinder starts a new score at its origin. Keep the connecting tile only once. */
    private static int appendLeg(List<PathStep> path, int offset, PathfinderResult leg) {
        var steps = leg.getPathSteps();
        for (var step : steps.subList(1, steps.size())) path.add(step.withCost(offset + step.getCost()));
        return offset + leg.getTotalCost();
    }

    /**
     * Search-CPU budget for UNREACHED targets (sealed cells, through-the-bars NPC tiles): with
     * the heuristic degenerate, every chain route and seed costs an uninformed sweep — the page
     * fills with whatever the budget affords (fast machines get more escapes, slow ones fewer)
     * instead of enumerating the whole teleport catalog. "+" resumes with a fresh budget.
     */
    private static final long UNREACHED_SEARCH_BUDGET_NANOS = 4_000_000_000L;
    /**
     * Wall-clock budget for the exclusion chain per request, one second: a page took 2.8 s for
     * the Ruins of Tapoyauik (capture 2026-10-14), 2.6 s of it in four searches for routes three
     * times as costly as the best. The best route is known after the first search and every later
     * one only adds a costlier alternative, so past the budget the page settles with what it has
     * and "Search for more routes" continues the chain with a second of its own. Real time rather
     * than work, so the wait is the same on every machine (the player's call, 2026-10-17); the
     * extra alternatives a slow machine misses are a "more routes" away. Escape menus for sealed
     * targets are exempt: their searches flood by design and the 4 s CPU budget bounds them.
     * Zero disables it (the test suite runs without it, for pages identical from run to run).
     */
    static final long CHAIN_BUDGET_NANOS = Long.getLong("gps.altRoutesBudgetMs", 1000L) * 1_000_000L;
    private long chainBudgetNanos = CHAIN_BUDGET_NANOS;
    /** The clock the budget reads; a test swaps it to spend the budget on cue. */
    private LongSupplier clock = System::nanoTime;

    void setChainBudget(long nanos, LongSupplier clock) {
        chainBudgetNanos = nanos;
        this.clock = clock;
    }
    /** Cumulative search CPU spent this generation vs the unreached-target budget. */
    private static boolean searchBudgetExhausted(GenTimer timer) {
        synchronized (timer) {
            return timer.searchNanos >= UNREACHED_SEARCH_BUDGET_NANOS;
        }
    }

    private static int capOf(Future<WalkResult> walkFuture) {
        WalkResult walk = walkFuture != null && walkFuture.isDone() ? walkResult(walkFuture) : null;
        return walk == null ? MAX_VALUE : walk.cap;
    }

    /** The finished walk search's result, waiting for it if needed (used once, at generation end). */
    private static WalkResult walkResult(Future<WalkResult> walkFuture) {
        if (walkFuture == null) return null;
        try {
            return walkFuture.get();
        }
        catch (InterruptedException e) {
            // Shutdown/cancellation: no walk route to append. (Hub rule: no Thread::interrupt.)
            return null;
        }
        catch (ExecutionException e) {
            log.warn("Walk search failed", e);
            return null;
        }
    }

    /** The walk-only search's route, its cost cap for other searches, and its closeness to the target. */
    @RequiredArgsConstructor private static final class WalkResult {
        private final RouteOption route;
        private final int cap;
        private final int remaining;

    }

    private static int remainingDistance(List<PathStep> path, Set<Integer> targets) {
        return nearestDistance(path.get(path.size() - 1).getPackedPosition(), targets);
    }

    private void emit(int gen, ResultListener listener, List<RouteOption> routes,
        List<TeleportMethod> catalog, Map<TeleportMethod, MethodAvailability> unavailable, boolean done) {
        // Gear-only passes have no live listener.
        if (listener != null && gen == generation.get()) listener.onUpdate(routes, catalog, unavailable, done);
    }

    /**
     * Runs {@code setExcludedMethods + refresh} (and, when {@code endsToFilter} is non-null, target
     * wilderness filtering) on the client thread and blocks the worker until it completes.
     *
     * @return false if the client thread did not run the task within the timeout.
     */
    private boolean refreshOnClientThread(PathfinderConfig target, Set<Integer> endsToFilter, AlternativeRoutesMode mode) {
        var refresh = new FutureTask<>(() -> {
            target.setPlanningMode(mode == ALL_EVERYTHING);
            target.setBypassItemPossession(!mode.isOwned());
            target.setItemsPacked(mode == OWNED_PREPARED);
            target.setConsiderBank(mode == OWNED_WITH_BANK || target.isItemsPacked());
            target.setExcludedMethods(Set.of());
            target.refresh();
            if (endsToFilter != null && mode.isOwned()) target.snapshotRoundTripItems();
            if (endsToFilter != null) target.filterLocations(endsToFilter);
            return true;
        });
        clientThread.invokeLater(refresh);
        try {
            return refresh.get(CLIENT_THREAD_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        catch (InterruptedException | ExecutionException | TimeoutException e) {
            refresh.cancel(false);
            log.warn("Planning refresh failed", e);
            return false;
        }
    }

    /**
     * Derives the ordered list of teleport/transport methods a path uses, by inspecting each edge for
     * a method-type transport (anything beyond plain walking connectors) whose destination matches.
     * Also collects which of those methods are bank-gated (only available in the post-bank state), i.e.
     * the route walks to a bank to withdraw that method's required item first — so the panel can say
     * which method the bank detour is for.
     */
    private static final class MethodScan {
        final List<TeleportMethod> methods = new ArrayList<>();
        final List<Integer> methodEdges = new ArrayList<>(), methodDurations = new ArrayList<>();
        final Set<TeleportMethod> bankGated = new LinkedHashSet<>();
        final List<Transport> bankGatedTransports = new ArrayList<>();
        final List<Integer> walkBefore = new ArrayList<>();
        int trailingWalk;
        final boolean packed;
        RoundTripItems spent;
        boolean shortage;

        final List<PathStep> path;
        final int turn;

        MethodScan(PathfinderConfig config, List<PathStep> path) {
            this(config, path, -1, config, config.getRoundTripItems());
        }

        MethodScan(PathfinderConfig outbound, List<PathStep> path, int turn, PathfinderConfig returning, RoundTripItems stock) {
            this.path = path;
            this.turn = turn;
            packed = outbound.isItemsPacked();
            for (int i = 1; i < path.size(); i++) {
                var config = i <= turn ? outbound : returning;
                var from = path.get(i - 1);
                var to = path.get(i);
                boolean bankVisited = config.isItemsPacked() || from.isBankVisited() || to.isBankVisited();
                var row = to.getTransport();
                boolean methodEdge = row != null && (TeleportMethod.isMethodType(row.getType()) || row.getType() == SAILING);
                boolean bankGatedEdge = bankVisited && row != null && (methodEdge || row.getItemRequirements() != null)
                    && !config.getTransportAvailability(false).contains(from.getPackedPosition(), row);
                if (methodEdge) {
                    var method = row.method();
                    methods.add(method);
                    methodEdges.add(i);
                    methodDurations.add(row.getDuration());
                    walkBefore.add(trailingWalk);
                    trailingWalk = 0;
                    // Bank-gated: used in the post-bank state and not available without the bank.
                    if (bankGatedEdge) bankGated.add(method);
                }
                else if (bankGatedEdge) bankGatedTransports.add(row);
                if (to.isWalking()) trailingWalk += distanceBetween(from.getPackedPosition(), to.getPackedPosition());
            }
            // A completed loop already paid for both legs. Each one-way choice gets its own receipt.
            if (stock != null && (turn >= 0 || path.stream().anyMatch(step -> RoundTripItems.tracks(step.getTransport())))) {
                spent = turn >= 0 ? stock : new RoundTripItems(stock);
                shortage = turn < 0 && spent.spend(path, packed) != null;
                bankGated.addAll(spent.getWithdrawals());
            }
        }

        boolean viaBank() { return !packed && !bankGated.isEmpty(); }

        /**
         * A bank flip that unlocked nothing is not a bank stop (issues #20 / #7). The search may
         * enter the banked state on a bank tile the path merely crosses; when no method and no
         * connector after it needed a banked item, the flip is noise — and downstream a banked step
         * READS as a withdrawal (the overlay's pickup hint and bank glyph, the capture JSON). The
         * flags are cleared in place of the steps; no step is dropped, so the scan's edge indexes
         * still line up with the path.
         */
        private List<PathStep> withoutIdleBankFlip() {
            if (needsItems() || path.stream().noneMatch(PathStep::isBankVisited)) return path;
            var plain = new ArrayList<PathStep>(path.size());
            for (int i = 0; i < path.size(); i++) {
                var step = path.get(i);
                boolean idle = i > 0 && step.isBankVisited() && !path.get(i - 1).isBankVisited()
                    && step.getPackedPosition() == path.get(i - 1).getPackedPosition() && step.isWalking();
                plain.add(idle ? new PathStep(step.getPackedPosition(), false, step.getCost(), true, null, 0, 0)
                    : step.withBankVisited(false));
            }
            return plain;
        }

        private boolean needsItems() { return !bankGated.isEmpty() || !bankGatedTransports.isEmpty(); }

        RouteOption route(int cost, boolean reached) {
            var steps = withoutIdleBankFlip();
            int elapsed = steps.stream().mapToInt(PathStep::getElapsedUnits).sum();
            var route = new RouteOption(steps, methods, methodEdges, methodDurations, cost, elapsed,
                reached, bankGated, bankGatedTransports, walkBefore, trailingWalk, turn);
            if (spent != null) route.applySpend(spent);
            if (packed && needsItems()) route.markOncePacked();
            return route;
        }

    }

    /**
     * Whether the candidate's method sequence ENDS WITH a kept route's entire (non-empty)
     * method sequence — the kept route is nested inside it: the candidate detours and then runs
     * the kept route anyway ("Ring of dueling + glory + carts" when "glory + carts" is already
     * shown; a field capture had SEVEN of these). Strictly costlier, zero new information.
     * Seeds produce them because a seed search only excludes fellow NEAR-TARGET teleports, so a
     * far teleport chain stays available inside every seed's search. Bank-fetching candidates
     * are spared when the kept route isn't via-bank: withdrawing the item IS their point.
     */
    /**
     * Two shared-destination networks reached the same tile as one (capture 20260823-213943): the
     * quetzal whistle lands at any built site, so "Whistle to Quetzacalli, quetzal to Civitas,
     * charter on" is "Whistle to Civitas, charter on" with extra steps — six of ten routes were
     * such variants, one per whistle destination the exclusion chain tried. A teleport followed
     * IMMEDIATELY by a flight of the network that shares its destinations
     * ({@link TransportType#sharesDestinationsWith}), landing where a usable
     * teleport of the same kind could already go, adds nothing over the direct form (which has
     * its own signature and its own slot). Bankless usability is checked: if the direct teleport
     * only works from the bank, the hop variant is a genuinely different (bankless) route.
     */
    /**
     * The teleports the hop filter treats as "already available": bankless-usable, of a kind
     * paired with a flight network (sharesDestinationsWith), minus the USER's exclusions — an
     * excluded direct teleport is genuinely unavailable, so its hop variants are then legitimate
     * alternatives. Captured once per generation (see computeRoutes) because the chain's own
     * exclusion rebuilds must not blind the filter to the direct teleport they just removed.
     */
    static List<Transport> teleportHopBaseline(PathfinderConfig config, Set<TeleportMethod> userExclusions) {
        List<Transport> baseline = new ArrayList<>();
        for (var teleport : config.getUsableTeleports(false)) {
            if (teleport.getType() != null && teleport.getType().sharesDestinationsWith() != null
                && !userExclusions.contains(teleport.method())) {
                baseline.add(teleport);
            }
        }
        return baseline;
    }

    /** The current generation's hop-filter baseline; set per generation, read by chain/seed/merge filters. */
    private volatile List<Transport> hopBaselineTeleports = List.of();

    private static String signature(List<TeleportMethod> methods) {
        // Parking-variant collapse (capture 233931): when a LATER method re-embarks under
        // the summon assumption, the boat gets summoned away from wherever the route just
        // disembarked — the parking port has zero lasting effect, and five routes differing
        // only in it crowded out real alternatives. The leading disembark becomes a
        // wildcard so one such route represents the family. Abandon-off overland
        // continuations (finding 5) have no later embark: their ports stay distinct.
        boolean parked = !methods.isEmpty() && disembarks(methods.get(0))
            && methods.stream().skip(1).anyMatch(m -> m.getType() == SAILING && m.label().startsWith("Embark at "));
        var key = new StringBuilder(parked ? "Disembark at *|" : "");
        for (int i = parked ? 1 : 0; i < methods.size(); i++) key.append(methods.get(i)).append('|');
        return key.toString();
    }

    private static boolean disembarks(TeleportMethod method) {
        return method.getType() == SAILING && method.label().startsWith("Disembark");
    }
}
