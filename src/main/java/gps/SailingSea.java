package gps;

import static gps.WorldPointUtil.*;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import gps.pathfinder.*;
import gps.transport.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;

import static gps.transport.parser.TsvParser.forEachResourceRow;
import static gps.transport.parser.TsvParser.resourceRows;
import static gps.transport.TransportType.*;

/**
 * The sailable ocean and the mooring endpoints, shipped as resources by the tooling repo's
 * WaterMapResourceTest. Lets routing treat a sea tile as a destination: when a target is
 * sailable water, {@link #seaLegTransports} synthesizes the final leg — board at a nearby
 * mooring's land tile, sail straight out to the target. Durations use the same PROVISIONAL
 * speed model as the generated port-to-port rows until the calibration pass.
 */
@lombok.extern.slf4j.Slf4j @lombok.RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE) public final class SailingSea {
    /** Deliberate fixed approximation, not a placeholder: hulls cruise 1.5 (wooden) to 3.0
     * (rosewood) tiles/tick per the wiki hull table, so the mid-table 2.0 keeps every ETA
     * within ~33% without per-boat calibration machinery. */
    private static final double TILES_PER_TICK = 2.0;
    /** Board + cast off + moor + disembark, in ticks — every sailing edge's fixed cost.
     * Shared with RouteDirections, which splits a leg into embark + sail steps. */
    static final int OVERHEAD_TICKS = 20;
    /** Wet-endpoint flood early stop: only the closest few moorings can appear in sea legs. */
    private static final int SETTLE_ENDPOINTS = 12;
    /** Wet floods keep going until this many WALK-REACHABLE ports settle (field anchors). */
    private static final int REACHABLE_QUOTA = 4;
    /** Sea-leg sets always include at least this many walk-reachable ports (field anchors). */
    private static final int REACHABLE_LEGS = 3;
    /** Moor + step off, for legs that START aboard (the full cycle is OVERHEAD_TICKS). */
    private static final int DISEMBARK_TICKS = 8;

    private static final class Ocean {
        static final SailingSea INSTANCE = load();
    }

    private final int minX;
    private final int minY;
    private final int width;
    private final int height;
    private final byte[] bits;
    private final List<Mooring> moorings = new ArrayList<>();
    private final Map<Integer, Integer> byLand = new HashMap<>();
    private final PrimitiveIntHashMap<Integer> endpointIndex = new PrimitiveIntHashMap<>(128);

    private static final class Mooring {
        final int land, water;
        final boolean walkReachable;
        final String name;

        Mooring(String[] fields) {
            land = tile(fields, 1);
            water = tile(fields, 3);
            walkReachable = fields.length > 5 && "true".equals(fields[5].trim());
            String label = fields.length > 6 ? fields[6].trim() : "";
            name = label.isEmpty() ? unpackWorldX(land) + "," + unpackWorldY(land) : label;
        }
    }

    private static int tile(String[] fields, int column) {
        return packWorldPoint(Integer.parseInt(fields[column]), Integer.parseInt(fields[column + 1]), 0);
    }

    /** Port-to-port sea distances in centitiles (shipped matrix, MAX_VALUE = unconnected),
     * indexed like {@link #moorings} — lets partial wet floods reach EVERY port by
     * composing through a settled near one. Null when the resource is absent. */
    private int[][] portMatrix;

    private void addMooring(String[] fields) {
        if (fields.length < 5) return;
        Mooring port = new Mooring(fields);
        int index = moorings.size();
        if (byLand.putIfAbsent(port.land, index) != null) return;
        moorings.add(port);
        endpointIndex.put(gridIndex(port.water), index);
    }

    private int gridIndex(int packed) { return (unpackWorldY(packed) - minY) * width + unpackWorldX(packed) - minX; }

    /** Whether the tile is a mooring's boarding (land) tile — the origin class of every
     * static sailing row and synthetic embark leg. */
    public static boolean isMooringLand(int packed) { return get().byLand.containsKey(packed); }

    /** The shipped port-to-port matrix, re-keyed from land tiles to mooring indices; null
     * (composition disabled, floods stand alone) when the resource is missing. */
    private int[][] loadPortMatrix() {
        try {
            var matrix = new int[moorings.size()][moorings.size()];
            for (var row : matrix) Arrays.fill(row, Integer.MAX_VALUE);
            for (int i = 0; i < matrix.length; i++) matrix[i][i] = 0;
            forEachResourceRow("/sailing-sea-matrix.tsv", fields -> {
                if (fields.length < 5) return;
                Integer from = byLand.get(tile(fields, 0));
                Integer to = byLand.get(tile(fields, 2));
                // Self-pairs never carry information (a mooring is 0 from itself).
                if (from != null && to != null && !from.equals(to)) matrix[to][from] = Integer.parseInt(fields[4]);
            });
            return matrix;
        }
        catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Sea distance from {@code packed} to EVERY mooring: the partial wet flood's exact
     * values where it settled, and flood + port-matrix composition everywhere else — so far
     * ports get honest (slightly conservative: the join is a settled endpoint, not the true
     * merge point) distances instead of MAX_VALUE. This is what lets aboard starts offer a
     * single continuous sail to ANY port rather than a disembark/re-embark chain.
     */
    private static int[] composedPortDistances(int packed) {
        int[] flood = seaDistances(packed);
        int[][] matrix = get().portMatrix;
        if (matrix == null) return flood;
        int[] out = flood.clone();
        for (int far = 0; far < out.length; far++)
            if (flood[far] == Integer.MAX_VALUE) out[far] = viaPort(flood, matrix[far]);

        return out;
    }

    /** Joins two sea legs at the cheapest reachable mooring. MAX_VALUE marks a missing leg. */
    private static int viaPort(int[] arrivals, int[] departures) {
        long best = Integer.MAX_VALUE;
        for (int i = 0; i < arrivals.length; i++) best = Math.min(best, (long) arrivals[i] + departures[i]);
        return (int) best;
    }

    private static SailingSea get() { return Ocean.INSTANCE; }

    private static SailingSea load() {
        try (InputStream in = SailingSea.class.getResourceAsStream("/sailing-sea.bin")) {
            var header = new DataInputStream(in);
            var loaded = new SailingSea(header.readInt(), header.readInt(), header.readInt(), header.readInt(),
                new InflaterInputStream(in).readAllBytes());
            forEachResourceRow("/sailing-moorings.tsv", loaded::addMooring);
            loaded.portMatrix = loaded.loadPortMatrix();
            return loaded;
        }
        catch (IOException | RuntimeException e) {
            // Missing/corrupt resources must not break routing; sailing sea targets just
            // won't resolve.
            return new SailingSea(0, 0, 0, 0, new byte[0]);
        }
    }

    /** Whether this tile is on the sailable ocean (plane 0 only). */
    public static boolean isSailable(int packed) {
        if (unpackWorldPlane(packed) != 0) return false;
        SailingSea sea = get();
        int x = unpackWorldX(packed) - sea.minX;
        int y = unpackWorldY(packed) - sea.minY;
        return sea.wet(x, y);
    }

    // A target set spanning more than this on either axis is a category spread over the map
    // ("nearest bank"), not one place (a pin, a searched spot, a named bank's booths).
    private static final int COMPACT_SPAN = 64;

    /**
     * The targets that get sea legs: the blocked ones (open water is sealed to walkers; stilt
     * decks are walkable, so never wet), for whose sailable members {@link #seaLegTransports}
     * then builds the legs. A compact set is one place and always qualifies. A category spread
     * over the map qualifies only for a player already aboard: its few water tiles (the Bank Boat,
     * the Fossil Island shipwreck's chest) matter to a sailor at sea, while synthesizing them
     * anyway cost every on-foot "nearest bank" click four ocean floods, about 700 ms (measured
     * 2026-09-27).
     */
    public static Set<Integer> waterPins(CollisionMap map, Set<Integer> targets, boolean aboard) {
        if (map == null || targets.isEmpty() || (!aboard && !isCompact(targets))) return Set.of();
        Set<Integer> wet = new HashSet<>();
        for (int target : targets) {
            if (map.isBlocked(unpackWorldX(target), unpackWorldY(target), unpackWorldPlane(target))) wet.add(target);
        }
        return wet;
    }

    /** Whether the targets fit within {@link #COMPACT_SPAN} tiles on both axes: one place. */
    private static boolean isCompact(Set<Integer> targets) {
        var xs = new IntSummaryStatistics();
        var ys = new IntSummaryStatistics();
        for (int target : targets) {
            xs.accept(unpackWorldX(target));
            ys.accept(unpackWorldY(target));
        }
        return xs.getMax() - xs.getMin() <= COMPACT_SPAN && ys.getMax() - ys.getMin() <= COMPACT_SPAN;
    }

    /**
     * The synthesized final sea legs for a sailable-water target: board at each of the
     * {@code count} closest-by-sea moorings' land tiles and sail out. Distances come from the
     * wet-endpoint flood ({@link #seaDistances}) — a real Dijkstra over the shipped ocean, so
     * islands and coastlines are respected. Gated like any SAILING transport (master toggle).
     */
    /**
     * Legs for a search STARTING on the water (player aboard): sail from the start to EVERY
     * sea-connected mooring and disembark — the start-side twin of {@link #seaLegTransports},
     * matrix-composed so far ports get one continuous sail instead of the field's
     * disembark/re-embark chains (findings 6-7) — plus, when a target is itself sailable
     * water, one direct sail-to-the-pin leg (staged-box exact, matrix-composed when the pin
     * is beyond the boxes). Without these, a search from aboard dies on its sealed start
     * tile ("unreachable" the moment the player boards and drops a pin).
     */
    public static List<Transport> aboardLegTransports(int startPacked, Set<Integer> targets) {
        if (!isSailable(startPacked)) return List.of();
        List<Transport> legs = new ArrayList<>();
        SailingSea sea = get();
        int[] distances = composedPortDistances(startPacked);
        for (int i : portsByDistance(distances)) {
            // Moor + step off only (~8 ticks): the player is already aboard and under way;
            // the full 20-tick cycle (board, cast off, moor, disembark) double-charged every
            // aboard hop — a berth-adjacent disembark priced at 16 seconds in the field.
            var port = sea.moorings.get(i);
            legs.add(sailingLeg(startPacked, port.land, distances[i], DISEMBARK_TICKS, "Disembark at " + port.name));
        }
        for (int target : targets) {
            int centitiles = seaDistanceBetween(startPacked, target);
            if (centitiles < 0) {
                // Beyond the staged boxes: sail via the cheapest port join — the composed
                // start-side distances plus the target's own composed distances share every
                // mooring as a meeting point.
                int joined = viaPort(distances, composedPortDistances(target));
                if (joined != Integer.MAX_VALUE) centitiles = joined;
            }
            if (centitiles >= 0) legs.add(sailingLeg(startPacked, target, centitiles, 0, "Sail to the destination"));
        }
        return legs;
    }

    /**
     * Exact sea distance between two sailable tiles in centitiles, or -1 when either tile is
     * not sailable or no path fits the staged search boxes (60 then 600 margin — no full-grid
     * stage: this runs on the generation thread, and a leg the 600 box cannot connect is
     * served by the mooring legs instead).
     */
    public static synchronized int seaDistanceBetween(int fromPacked, int toPacked) {
        SailingSea sea = get();
        if (!isSailable(fromPacked) || !isSailable(toPacked)) return -1;
        int start = sea.gridIndex(fromPacked);
        int goal = sea.gridIndex(toPacked);
        if (start == goal) return 0;
        int cost = sea.boxDistance(start, goal, 60);
        return cost >= 0 ? cost : sea.boxDistance(start, goal, 600);
    }

    /** Identical bounds and passable moves for estimating a sea leg and drawing its track. */
    private static final class SearchBox {
        private final SailingSea sea;
        final int west, south, width, height, start, goal;

        SearchBox(SailingSea sea, int from, int to, int margin) {
            this.sea = sea;
            int startX = from % sea.width, goalX = to % sea.width;
            int startY = from / sea.width, goalY = to / sea.width;
            west = Math.max(0, Math.min(startX, goalX) - margin);
            south = Math.max(0, Math.min(startY, goalY) - margin);
            // Clamp the padding before adding it: MAX_VALUE requests the full ocean.
            width = Math.min(sea.width - 1, Math.max(startX, goalX) + Math.min(margin, sea.width)) - west + 1;
            height = Math.min(sea.height - 1, Math.max(startY, goalY) + Math.min(margin, sea.height)) - south + 1;
            start = (startY - south) * width + startX - west;
            goal = (goalY - south) * width + goalX - west;
        }

        int neighbour(int x, int y, int[] move) {
            int nx = x + move[0], ny = y + move[1];
            if (nx < 0 || ny < 0 || nx >= width || ny >= height
                || !sea.bit(west + nx, south + ny) || sea.obstacleAtGrid(west + nx, south + ny)
                || sea.knightBlocked(west + x, south + y, move[0], move[1])) return -1;
            return ny * width + nx;
        }
    }

    /** A distance-only flood stops at its goal or once enough moorings have settled.
     * A displayed track also records the arrival bearing and prices shore clearance and turns. */
    private static int flood(SearchBox box, int[] dist, LongHeap queue, byte[] incoming, PortDistances ports) {
        Arrays.fill(dist, Integer.MAX_VALUE);
        byte[] shore = null;
        if (incoming != null) {
            Arrays.fill(incoming, (byte) -1);
            shore = box.sea.shoreDistances(box.west, box.south, box.width, box.height);
        }
        queue.clear();
        dist[box.start] = 0;
        queue.add(box.start);
        while (!queue.isEmpty()) {
            long head = queue.poll();
            int index = (int) head;
            int cost = (int) (head >>> 32);
            if (cost != dist[index]) continue;
            if (ports == null ? index == box.goal : ports.settle(box.sea, index, cost)) return cost;
            int x = index % box.width, y = index / box.width;
            for (int m = 0; m < MOVES.length; m++) {
                int[] move = MOVES[m];
                int next = box.neighbour(x, y, move);
                if (next < 0) continue;
                int candidate = cost + move[2];
                if (incoming != null) {
                    candidate += SHORE_PENALTIES[shore[next]];
                    if (incoming[index] >= 0 && incoming[index] != m) candidate += TURN_PENALTY;
                }
                if (candidate < dist[next]) {
                    dist[next] = candidate;
                    if (incoming != null) incoming[next] = (byte) m;
                    queue.add((long) candidate << 32 | next);
                }
            }
        }
        return -1;
    }

    private int boxDistance(int start, int goal, int margin) {
        SearchBox box = new SearchBox(this, start, goal, margin);
        return flood(box, new int[box.width * box.height], new LongHeap(4096), null, null);
    }

    private static List<Integer> portsByDistance(int[] distances) {
        List<Integer> ports = new ArrayList<>();
        for (int i = 0; i < distances.length; i++) {
            if (distances[i] != Integer.MAX_VALUE) ports.add(i);
        }
        ports.sort(Comparator.comparingInt(i -> distances[i]));
        return ports;
    }

    private static Transport sailingLeg(int from, int to, int centitiles, int overhead, String name) {
        int ticks = overhead + (int) Math.ceil(centitiles / 100.0 / TILES_PER_TICK);
        return new Transport.TransportBuilder().origin(from).destination(to).type(SAILING)
            .duration(Math.max(1, ticks)).displayInfo(name).build();
    }

    public static List<Transport> seaLegTransports(int targetPacked, int count) {
        return seaLegTransports(targetPacked, count, Set.of());
    }

    /**
     * @param mustIncludeLands packed mooring land tiles that get an embark leg even when
     *                         outside the nearest-{@code count} — with Summon Boat not
     *                         assumed, the boat's actual berth is the ONLY legal embark, and
     *                         nearest-selection would happily gate every offered leg away.
     */
    public static List<Transport> seaLegTransports(int targetPacked, int count, Set<Integer> mustIncludeLands) {
        if (!isSailable(targetPacked)) return List.of();
        int[] distances = composedPortDistances(targetPacked);
        List<Mooring> moorings = get().moorings;
        // Nearest-by-sea plus a guarantee of REACHABLE_LEGS walk-reachable ports. Near new
        // islands every nearby mooring is an unreachable unlock — legs only from those give
        // the heuristic field nothing on the mainland, and every search of the generation
        // runs blind (the 30s water-pin captures).
        List<Transport> legs = new ArrayList<>();
        int reachableChosen = 0;
        for (int i : portsByDistance(distances)) {
            var port = moorings.get(i);
            if (legs.size() < count || (port.walkReachable && reachableChosen < REACHABLE_LEGS) || mustIncludeLands.contains(port.land)) {
                legs.add(sailingLeg(port.land, targetPacked, distances[i], OVERHEAD_TICKS, "Embark at " + port.name));
                if (port.walkReachable) reachableChosen++;
            }
        }
        return legs;
    }

    /**
     * 16-bearing moves: 8 grid steps plus 8 half-wind (knight) steps at cost 224 (euclidean
     * centitiles, sqrt5 x 100) — cuts the 8-dir staircase overestimate on off-axis legs from
     * ~8.2% to ~2.8%, matching the offline matrix. Knight steps require both interposed tiles
     * sailable so no move skips across an obstacle corner.
     */
    private static final int[][] MOVES = new int[16][];
    private static final int[][] BEARINGS = new int[16][];
    static {
        int angle = 0;
        for (String[] row : resourceRows("/sailing-bearings.tsv")) {
            int[] values = Arrays.stream(row).mapToInt(Integer::parseInt).toArray();
            MOVES[values[0]] = Arrays.copyOfRange(values, 1, 4);
            BEARINGS[angle++] = Arrays.copyOfRange(values, 4, 6);
        }
    }

    /** The last wet-endpoint flood, keyed by target: generations repeat the same pin. */
    private static volatile int cachedTarget = UNDEFINED;
    private static volatile int[] cachedDistances;

    /** Scratch distance grid reused across wet floods (24MB: never reallocate per pin). */
    private static int[] wetScratch;
    private static final LongHeap wetHeap = new LongHeap(4096);

    /**
     * The wet-endpoint flood: exact sea distance in centitiles from a sailable target to every
     * mooring's water endpoint (MAX_VALUE where no sea path exists). Dijkstra over the shipped
     * ocean bitset, stopping early once the {@link #SETTLE_ENDPOINTS} nearest endpoints AND
     * {@link #REACHABLE_QUOTA} walk-reachable ports are settled.
     */
    public static synchronized int[] seaDistances(int targetPacked) {
        if (targetPacked == cachedTarget && cachedDistances != null) return cachedDistances;
        SailingSea sea = get();
        var result = new int[sea.moorings.size()];
        Arrays.fill(result, Integer.MAX_VALUE);
        if (!isSailable(targetPacked)) return result;
        if (wetScratch == null || wetScratch.length != sea.width * sea.height)
            wetScratch = new int[sea.width * sea.height];
        int start = sea.gridIndex(targetPacked);
        PortDistances ports = new PortDistances(result);
        flood(new SearchBox(sea, start, start, Integer.MAX_VALUE), wetScratch, wetHeap, null, ports);
        cachedDistances = result;
        cachedTarget = targetPacked;
        return result;
    }

    private static final class PortDistances {
        final int[] result;
        int settled, reachableCount;

        PortDistances(int[] result) { this.result = result; }

        boolean settle(SailingSea sea, int index, int cost) {
            Integer port = sea.endpointIndex.get(index);
            if (port == null || result[port] != Integer.MAX_VALUE) return false;
            result[port] = cost;
            settled++;
            if (sea.moorings.get(port).walkReachable) reachableCount++;
            return settled >= SETTLE_ENDPOINTS && reachableCount >= REACHABLE_QUOTA;
        }
    }

    /**
     * Session-learned sea blockers: tiles the shipped ocean calls sailable but LIVE scene
     * collision blocks — moored vessels, harbour clutter, true hazards. The offline map stays
     * the approximate planner; the client corrects itself as scenes reveal the truth (the
     * user's chosen architecture over curated harvests). Dilated by one tile for hull
     * standoff; water within 4 of a mooring's water endpoint is never masked so berth
     * approaches survive. Volatile copy-on-write: hot flood loops read without locks.
     */
    private static volatile PrimitiveIntHashMap<Boolean> liveObstacles;

    /** Whether a world tile is masked by a live-learned obstacle. */
    public static boolean obstacleAt(int worldX, int worldY) {
        PrimitiveIntHashMap<Boolean> mask = liveObstacles;
        return mask != null && mask.get(packWorldPoint(worldX, worldY, 0)) != null;
    }

    private boolean obstacleAtGrid(int gridX, int gridY) { return obstacleAt(minX + gridX, minY + gridY); }

    /**
     * Learns live-blocked sailable tiles (packed world points). New knowledge invalidates
     * every cached track and wet flood — they recompute lazily against the corrected sea.
     */
    public static synchronized void learnObstacles(List<Integer> packedTiles) {
        SailingSea sea = get();
        if (sea.width == 0 || packedTiles.isEmpty()) return;
        PrimitiveIntHashMap<Boolean> current = liveObstacles;
        PrimitiveIntHashMap<Boolean> grown = null;
        for (int packed : packedTiles) {

            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    int tile = packWorldPoint(unpackWorldX(packed) + dx, unpackWorldY(packed) + dy, 0);
                    var known = grown == null ? current : grown;
                    if (!isSailable(tile) || sea.nearMooringWater(tile) || known != null && known.get(tile) != null) continue;
                    if (grown == null) grown = current == null ? new PrimitiveIntHashMap<>(256) : new PrimitiveIntHashMap<>(current);
                    grown.put(tile, Boolean.TRUE);
                }
            }
        }
        if (grown != null) replaceLiveObstacles(grown);
    }

    private boolean nearMooringWater(int tile) {
        for (var port : moorings) if (distanceBetween(port.water, tile) <= 4) return true;
        return false;
    }

    /** Test seam: forget everything learned this session. */
    static synchronized void clearLiveObstacles() { replaceLiveObstacles(null); }

    private static void replaceLiveObstacles(PrimitiveIntHashMap<Boolean> obstacles) {
        liveObstacles = obstacles;
        trackCache.invalidateAll();
        failedTracks.invalidateAll();
        cachedTarget = UNDEFINED;
        cachedDistances = null;
    }

    /** Sea tracks for the displayed route's sailing legs, keyed by (from, to). */
    private static final Cache<Long, int[]> trackCache = CacheBuilder.newBuilder().maximumSize(8).build();
    private static final Cache<Long, Boolean> failedTracks = CacheBuilder.newBuilder().expireAfterWrite(10, TimeUnit.SECONDS).build();

    /**
     * The actual sea track between two sailing-leg endpoints, as decimated packed waypoints —
     * what the overlays draw instead of a straight jump line. Runs a bounded 16-bearing
     * Dijkstra inside the leg's bounding box (+60 tiles margin) on first request and caches;
     * null when either endpoint has no sailable water within 6 tiles or no track fits the box
     * (the caller falls back to the dashed jump).
     */
    private static final Set<Long> tracksInFlight = ConcurrentHashMap.newKeySet();
    private static final ExecutorService trackExecutor = Executors.newSingleThreadExecutor(
        new ThreadFactoryBuilder().setNameFormat("gps-sea-track").setDaemon(true).build());

    /**
     * The overlay-facing track lookup: NEVER computes on the caller's thread. Absent tracks
     * schedule a background computation and return null — the overlay draws the dashed hint
     * for a beat and the solid track appears once cached. Long legs (rounding a continent,
     * threading to Weiss) can take seconds on the full grid; render must not pay that.
     */
    public static int[] seaPath(int fromPacked, int toPacked) {
        long key = trackKey(fromPacked, toPacked);
        int[] cached = trackCache.getIfPresent(key);
        if (cached != null) return cached;
        if (failedTracks.getIfPresent(key) != null) return null;
        if (tracksInFlight.add(key)) {
            trackExecutor.submit(() -> {
                // try/finally: an exception here must not wedge the key in-flight forever
                // (permanent silent dashes) — cache the null so the overlay falls back cleanly.
                try {
                    seaPathBlocking(fromPacked, toPacked);
                }
                catch (RuntimeException e) {
                    log.warn("sea track computation failed for {} -> {}", fromPacked, toPacked, e);
                    failedTracks.put(key, true);
                }
                finally {
                    tracksInFlight.remove(key);
                }
            });
        }
        return null;
    }

    /** Synchronous computation+cache, for tests and background workers. */
    static int[] seaPathBlocking(int fromPacked, int toPacked) {
        long key = trackKey(fromPacked, toPacked);
        int[] cached = trackCache.getIfPresent(key);
        if (cached != null) return cached;
        var obstacles = liveObstacles;
        int[] track = computeSeaPath(fromPacked, toPacked);
        synchronized (SailingSea.class) {
            if (obstacles != liveObstacles) return null;
            if (track != null && track.length > 1) trackCache.put(key, track);
            else failedTracks.put(key, true);
        }
        return track;
    }

    private static int[] computeSeaPath(int fromPacked, int toPacked) {
        SailingSea sea = get();
        if (sea.width == 0) return null;
        int start = sea.trackEndpoint(fromPacked);
        int goal = sea.trackEndpoint(toPacked);
        if (start < 0 || goal < 0 || start == goal) return null;
        // Leg bounding box + margin first (cheap, covers open-water legs); a leg that must
        // round a continent — Sunset coast to Kandarin dips far south of its box — retries on
        // the full grid. Both results cache, so the expensive case pays once per leg.
        // Staged margins: 60 covers open-water legs; 600 covers rounding a continent
        // (Sunset coast -> Kandarin dips ~500 south of its leg box). No full-grid stage —
        // a 6M-cell Dijkstra is too heavy for the render thread even once.
        for (int margin : TRACK_MARGINS) {
            int[] track = sea.computeSeaPathInBox(start, goal, margin);
            if (track != null) return track;
        }
        return null;
    }

    private static final int[] TRACK_MARGINS = {60, 600, Integer.MAX_VALUE};

    private int[] computeSeaPathInBox(int start, int goal, int margin) {
        SearchBox box = new SearchBox(this, start, goal, margin);
        int cells = box.width * box.height;
        byte[] incoming = new byte[cells];
        if (flood(box, new int[cells], new LongHeap(4096), incoming, null) < 0) return null;
        List<Integer> waypoints = new ArrayList<>();
        int at = box.goal;
        while (true) {
            waypoints.add(packWorldPoint(minX + box.west + at % box.width, minY + box.south + at / box.width, 0));
            if (at == box.start) break;
            // The arrival bearing identifies the parent without a second full-size grid.
            int[] move = MOVES[incoming[at]];
            at -= move[1] * box.width + move[0];
        }
        Collections.reverse(waypoints);
        return new Track(waypoints.get(0), waypoints.get(waypoints.size() - 1)).smooth(waypoints);
    }

    /**
     * Graded near-land penalty, indexed by tiles-from-land (capped): hugging (≤2) stays
     * expensive, the 3–5 band is mildly taxed so open water wins whenever it is free, and
     * beyond that the sea is flat. Replaces the old single-radius check — tracks sat at
     * exactly radius 2 because one tile past the cliff was already "free".
     */
    private static final int[] SHORE_PENALTIES = {200, 200, 140, 40, 20, 10, 0};
    /**
     * Per direction-change tax (~1.5 tiles): distance-optimal 16-move paths stair-step for
     * free, and the smoothing could only partially clean the resulting wiggle (screenshot
     * report 2026-08-14). Straightness now wins every tie at the search itself; real turns
     * (channels, headlands) cost one small constant each.
     */
    private static final int TURN_PENALTY = 150;

    /**
     * Tiles-from-land for every box cell (8-dir BFS from land, capped at the penalty
     * table) — one linear pass instead of a 5x5 scan per relaxation.
     */
    private byte[] shoreDistances(int x0, int y0, int boxWidth, int boxHeight) {
        var shore = new byte[boxWidth * boxHeight];
        Arrays.fill(shore, (byte) (SHORE_PENALTIES.length - 1));
        var queue = new IntDeque(4096);
        for (int y = 0; y < boxHeight; y++) {
            for (int x = 0; x < boxWidth; x++) {
                int gx = x0 + x;
                int gy = y0 + y;
                if (gx >= width || gy >= height || !bit(gx, gy)) {
                    shore[y * boxWidth + x] = 0;
                    queue.addLast(y * boxWidth + x);
                }
            }
        }
        while (!queue.isEmpty()) {
            int index = queue.pollFirst();
            int depth = shore[index];
            if (depth >= SHORE_PENALTIES.length - 1) continue;
            int x = index % boxWidth;
            int y = index / boxWidth;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = x + dx;
                    int ny = y + dy;
                    if (nx < 0 || ny < 0 || nx >= boxWidth || ny >= boxHeight) continue;
                    int next = ny * boxWidth + nx;
                    if (shore[next] > depth + 1) {
                        shore[next] = (byte) (depth + 1);
                        queue.addLast(next);
                    }
                }
            }
        }
        return shore;
    }
    /** Re-densified waypoint spacing: progress tracking and off-route bands need dense points. */
    private static final int TRACK_POINT_SPACING = 4;

    /** Standoff radius: hugging means within TWO tiles of land — one tile still reads
     * "almost touching" at sea scale (field capture 212843). */
    private static final int STANDOFF = 2;

    private boolean nearLand(int gridX, int gridY) {
        for (int dx = -STANDOFF; dx <= STANDOFF; dx++) {
            for (int dy = -STANDOFF; dy <= STANDOFF; dy++) {
                if (!wet(gridX + dx, gridY + dy)) return true;
            }
        }
        return false;
    }

    /** First closest waypoint on this sailing leg, closer than the supplied distance. */
    static int nearestWaypoint(int[] track, int player, int bestDistance) {
        int closest = -1;
        for (int i = 0; i < track.length; i++) {
            int distance = distanceBetween(player, track[i]);
            if (distance < bestDistance) {
                closest = i;
                bestDistance = distance;
            }
        }
        return closest;
    }

    private static final double[] DOGLEG_FRACTIONS = {0.8, 0.65, 0.5, 0.35, 0.2};

    private static int deltaX(int from, int to) { return unpackWorldX(to) - unpackWorldX(from); }

    private static int deltaY(int from, int to) { return unpackWorldY(to) - unpackWorldY(from); }

    private static int sample(int from, int to, int step, int steps) {
        return dxdy(from, Math.round((float) deltaX(from, to) * step / steps), Math.round((float) deltaY(from, to) * step / steps));
    }

    /** Snaps the furthest visible chords to the 16 steering bearings without reducing shore clearance. */
    @lombok.RequiredArgsConstructor private final class Track {
        final int start, goal;
        final List<Integer> corners = new ArrayList<>();

        int[] smooth(List<Integer> path) {
            corners.add(start);
            for (int at = 0; at < path.size() - 1;) {
                int reach = path.size() - 1;
                int from = path.get(at);
                while (reach > at + 1 && !clear(from, path.get(reach))) reach--;
                int to = path.get(reach);
                if (!snap(from, to, 0)) corners.add(to);
                at = reach;
            }
            List<Integer> dense = new ArrayList<>();
            for (int i = 1; i < corners.size(); i++) {
                int from = corners.get(i - 1), to = corners.get(i);
                int count = Math.max(1, distanceBetween(from, to) / TRACK_POINT_SPACING);
                for (int step = 0; step < count; step++) dense.add(sample(from, to, step, count));
            }
            dense.add(goal);
            return com.google.common.primitives.Ints.toArray(dense);
        }

        boolean clear(int from, int to) {
            int steps = distanceBetween(from, to) * 2;
            for (int s = 0; s <= steps; s++) {
                int tile = sample(from, to, s, steps);
                int x = unpackWorldX(tile) - minX, y = unpackWorldY(tile) - minY;
                if (!wet(x, y) || obstacleAtGrid(x, y)) return false;
                if (distanceBetween(tile, start) > 8 && distanceBetween(tile, goal) > 8 && nearLand(x, y)) return false;
            }
            return true;
        }

        boolean appendClear(int from, int... legs) {
            for (int next : legs) {
                if (next == from || !clear(from, next)) return false;
                from = next;
            }
            for (int next : legs) corners.add(next);
            return true;
        }

        boolean snap(int from, int to, int depth) {
            int dx = deltaX(from, to), dy = deltaY(from, to);
            int[] bends = bearingCorners(from, to, dx, dy);
            if (bends.length == 0) {
                corners.add(to); // Already aligned. Its parent checked the chord.
                return true;
            }
            for (int bend : bends) if (appendClear(from, bend, to)) return true;
            for (int bend : bends) {
                int firstX = deltaX(from, bend), firstY = deltaY(from, bend);
                for (double t : DOGLEG_FRACTIONS) {
                    int a = dxdy(from, (int) Math.round(firstX * t), (int) Math.round(firstY * t));
                    if (appendClear(from, a, dxdy(a, dx - firstX, dy - firstY), to)) return true;
                }
            }
            // Tight channels can need a smaller maneuver on each half of a clear chord.
            if (depth < 2 && distanceBetween(from, to) >= 8) {
                int half = dxdy(from, dx / 2, dy / 2);
                if (isSailable(half)) {
                    int mark = corners.size();
                    if (snap(from, half, depth + 1) && snap(half, to, depth + 1)) return true;
                    corners.subList(mark, corners.size()).clear();
                }
            }
            return false;
        }
    }

    /** Two equivalent orders of the adjacent steering bearings that span the displacement. */
    private static int[] bearingCorners(int from, int to, int dx, int dy) {
        for (int k = 0; k < BEARINGS.length; k++) {
            int[] u = BEARINGS[k], v = BEARINGS[(k + 1) % BEARINGS.length];
            double det = u[0] * v[1] - u[1] * v[0];
            double a = (dx * v[1] - dy * v[0]) / det;
            double b = (dy * u[0] - dx * u[1]) / det;
            if (a < -1e-9 || b < -1e-9) continue;
            if (a < 0.5 || b < 0.5) break;
            int first = dxdy(from, (int) Math.round(a * u[0]), (int) Math.round(a * u[1]));
            if (first == from || first == to) break;
            int second = dxdy(from, (int) Math.round(b * v[0]), (int) Math.round(b * v[1]));
            return second == from || second == to ? new int[]{first} : new int[]{first, second};
        }
        return new int[0];
    }

    /** Test visibility: whether a SUCCESSFUL track sits in the cache for this pair. */
    static boolean trackPermanentlyCached(int fromPacked, int toPacked) {
        return trackCache.getIfPresent(trackKey(fromPacked, toPacked)) != null;
    }

    private static long trackKey(int fromPacked, int toPacked) {
        return (long) fromPacked << 32 | toPacked & 0xFFFFFFFFL;
    }

    /**
     * The sea tile a track starts/ends at. A mooring LAND tile maps to its PAIRED water
     * endpoint from the shipped data — the radius spiral can snap to a disconnected inland
     * magenta pocket instead of the harbour (Sunset coast: every track from that port flooded
     * a puddle, returned null, and dashed the whole port). Water tiles map to themselves.
     */
    private int trackEndpoint(int packed) {
        Integer port = byLand.get(packWorldPoint(unpackWorldX(packed), unpackWorldY(packed), 0));
        if (port != null) return gridIndex(moorings.get(port).water);
        int px = unpackWorldX(packed) - minX, py = unpackWorldY(packed) - minY;
        for (int radius = 0; radius <= 10; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    if (Math.max(Math.abs(dx), Math.abs(dy)) != radius) continue;
                    int x = px + dx, y = py + dy;
                    if (wet(x, y)) return y * width + x;
                }
            }
        }
        return -1;
    }

    /**
     * Sea tiles covered by a sailing leg of the given duration — the inverse of the duration
     * model every sailing edge (static rows and synthetic legs) is generated with:
     * OVERHEAD_TICKS + tiles / TILES_PER_TICK. COUPLED to that model: if the constants ever
     * change, this must keep inverting whatever replaces them.
     */
    public static int tilesFromDuration(int durationTicks) {
        return (int) Math.round(Math.max(0, durationTicks - OVERHEAD_TICKS) * TILES_PER_TICK);
    }

    /**
     * Half-wind (knight) steps must not cut across obstacle corners: both interposed tiles —
     * the half-step along the long axis, and the full short-axis neighbour beside it — must be
     * sailable. The one subtle piece of the 16-bearing geometry, shared by both Dijkstras.
     */
    private boolean knightBlocked(int x, int y, int dx, int dy) {
        return Math.abs(dx) + Math.abs(dy) == 3 && (!bit(x + dx / 2, y + dy / 2) || !bit(Math.abs(dx) == 2 ? x + dx / 2 : x + dx,
                    Math.abs(dx) == 2 ? y + dy : y + dy / 2));
    }

    /** Local-grid sailability test used by the wet-endpoint flood's move loop. */
    private boolean wet(int x, int y) { return x >= 0 && y >= 0 && x < width && y < height && bit(x, y); }

    private boolean bit(int x, int y) {
        long index = (long) y * width + x;
        return (bits[(int) (index >> 3)] & 1 << (index & 7)) != 0;
    }
}
