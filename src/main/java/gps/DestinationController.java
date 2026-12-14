package gps;

import lombok.Getter;
import lombok.experimental.Accessors;

import gps.pathfinder.*;
import static gps.WorldPointUtil.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;

/**
 * The GPS destination (plan step L36, out of the plugin class): the single source of truth for
 * where the player is going, and every way of setting it. A map pin or a searched place expands
 * to its walkable ring (a pin on furniture, a fence or an NPC's tile can never be settled by the
 * search; the world-map pin stays on the tile itself); an amenity category targets every site so
 * the nearest surfaces first, optionally as a round trip; another plugin's request arrives
 * already expanded. Setting a destination refreshes the live pathfinder config, filters the
 * ends, resets the route budget and the off-route tracker, arms the journey clock and places the
 * pin; the routes themselves come from the auto-compute on the next tick, keyed on the target
 * set, or from an explicit recompute. Written on the client thread, read from ticks and overlays.
 */
@RequiredArgsConstructor @Accessors(fluent = true) final class DestinationController {
    private final ShortestPathPlugin plugin;
    private final RouteSession session;
    private final RouteController routes;
    private final WorldMapMarker marker;
    private final OffRouteTracker offRoute;
    private final JourneyTracker journey;

    @Getter private volatile int start = UNDEFINED;
    @Getter private volatile Set<Integer> targets = Set.of();
    private Set<Integer> requestedTargets = Set.of();
    // Where the destination came from, for the GPS header: "map pin" for manual targets, the
    // sender's self-declared source for plugin messages (else "another plugin"), null when unset.
    @Getter private volatile String source;
    private volatile String placeName;
    // Outbound: the original tile to return to. Returning: the tile is the single active target
    // and each generation is one-way. Ordinary destinations use UNDEFINED in both directions.
    @Getter private volatile int returnTile = UNDEFINED;
    @Getter @Accessors(fluent = false) private volatile boolean returning;
    // The destination a nearest-bank trip replaced, resumed when the trip completes (see BankDetour).
    private final BankDetour bankTrip = new BankDetour();
    @Getter private volatile List<String> packingList = List.of();
    @Getter private RouteOption packedChoice;

    void forgetCharacterTrip() {
        session.setAfterPickup(null);
        if (isRoundTrip() || returning || bankTrip.isActive()) clear();
    }

    boolean hasTargets() { return !targets.isEmpty(); }

    /** Attributes the destination for the GPS header: the sender's source, "map pin", or null. */
    void setSource(String source) {
        this.source = source;
        placeName = null;
    }

    private int namedBankTile = UNDEFINED;
    private String namedBank;

    synchronized String headerLine() {
        String label = placeName;
        if (BankDetour.isBankSource(source)) {
            int tile = RouteVerdicts.arrivalTile(plugin.getDisplayedRoute());
            if (tile != namedBankTile) {
                namedBankTile = tile;
                namedBank = targets.contains(tile) ? Destinations.bankName(tile) : null;
            }
            label = namedBank;
        }
        return BankDetour.headerLine(source, label, bankTrip.pending(), isRoundTrip());
    }

    void routeToPlace(Destinations.Entry place) {
        plugin.getClientThread().invokeLater(() -> {
            if (plugin.getPlayerLocation() == UNDEFINED) return;
            source = "search";
            placeName = place.name;
            if (place.tiles.size() > 1) {
                setTargets(place.tiles, null);
                routes.recompute();
            }
            else setTarget(place.packedPosition);
        });
    }

    boolean isRoundTrip() { return returnTile != UNDEFINED; }

    Set<Integer> returnArrivalTiles(int finishDistance) { return finishDistance < 0 ? Set.of() : targets; }

    /** A physical visit to the chosen stop commits the remaining journey to the original tile. */
    boolean startReturnIfAtStop(int here, RouteOption route) {
        if (!isRoundTrip() || route == null || !route.isRoundTrip()) return false;
        int turn = RouteVerdicts.arrivalTile(route);
        if (distanceBetween(here, turn) > 2 || !RouteVerdicts.reachesTarget(route, targets, plugin.routeEndpointTolerance())) return false;
        if (here != turn && !targets.contains(here)
            && !(BankDetour.isBankSource(source) && BankSnapshotService.isOpen(plugin.getClient()))) return false;
        var home = Set.of(returnTile);
        returning = true;
        returnTile = UNDEFINED;
        setSource("return to start");
        placeName = "your starting spot";
        marker.place(home);
        offRoute.reset(here);
        set(here, home, false);
        if (hasTargets()) recalculateFrom(here);
        return true;
    }

    /** "Set GPS Target" from the map menu: the pick is attributed to the map pin. Client thread. */
    void pin(int packed) {
        setSource("map pin");
        setTarget(packed);
    }

    /** "Find closest" from a world-map icon: every destination of that kind, the nearest wins. */
    void findClosest(String destinationType) {
        setSource("map pin");
        setTargets(plugin.getPathfinderConfig().getDestinations(destinationType), destinationType);
    }

    /** Clears the destination and its attribution, on the client thread (a tick, a hotkey, a clear request). */
    void clear() {
        setSource(null);
        setTarget(UNDEFINED);
    }

    /** Clears the destination from another thread (the panel's Clear button). */
    void clearLater() { plugin.getClientThread().invokeLater(this::clear); }

    /**
     * The player arrived: the destination clears, and a completed bank trip picks the destination
     * it replaced back up, from the bank, with a chat line saying so (see BankDetour). Client thread.
     */
    void arrived() {
        // Read before the clear, which would forget it.
        var resume = bankTrip.complete();
        var choice = packedChoice;
        clear();
        if (resume == null) return;
        source = resume.source;
        placeName = resume.placeName;
        if (resume.marker != UNDEFINED) marker.pinNextAt(resume.marker);
        setTargets(resume.targets, null);
        // A new target resets both legs of any previous trip.
        returnTile = resume.returnTile;
        returning = resume.returning;
        if (returning) bankTrip.begin(resume.next);
        if (choice != null) {
            session.setAfterPickup(choice);
            routes.trigger(start, targets);
        }
        else if (isRoundTrip()) routes.recompute();
        plugin.getClient().addChatMessage(ChatMessageType.GAMEMESSAGE, "", "GPS: resuming your previous route.", null);
    }

    /** Another plugin's new destination replaces a bank trip like any other change. */
    void forgetBankTrip() {
        bankTrip.cancel();
        returning = false;
        returnTile = UNDEFINED;
        packingList = List.of();
        packedChoice = null;
        session.setAfterPickup(null);
    }

    /** The destination the current bank trip will resume, or null (see BankDetour.pending). */
    BankDetour.Route pendingResume() { return bankTrip.pending(); }

    /** Whether a bank click now would add a stop: a route would resume after it (see BankDetour.wouldResume). */
    boolean bankClickAddsStop() { return bankTrip.wouldResume(hasTargets()); }

    /**
     * A searched place or amenity (the panel search box), attributed to {@code source}. A label
     * can sit on an unwalkable tile (a fountain): it expands to the nearest walkable ring, like a
     * map pin, while the world-map pin stays on the place itself.
     */
    void setSearched(int packedPosition, String source) {
        plugin.getClientThread().invokeLater(() -> {
            setSource(source);
            setTarget(packedPosition);
        });
    }

    /**
     * The NEAREST of an amenity category (bank, altar, ...): every tile of the category is a
     * target, so the shortest paths with the teleports currently available surface first,
     * whichever site they reach. A round trip additionally routes BACK to the current position:
     * every route goes out to a site and home again, ranked by the combined cost (the best
     * round-trip bank is not necessarily the nearest one-way bank).
     */
    void setNearestCategory(Set<Integer> tiles, String source, boolean roundTrip) {
        if (tiles == null || tiles.isEmpty()) return;
        plugin.getClientThread().invokeLater(() -> {
            if (plugin.getPlayerLocation() == UNDEFINED) return;
            setSource(source);
            setTargets(tiles, null);
            // A new target resets both legs of any previous trip.
            returnTile = roundTrip ? start : UNDEFINED;
            routes.recompute();
        });
    }

    /**
     * Runs one nearest-X option: the panel's quick buttons and menu, its search box's nearest-of
     * row, and the two bank hotkeys. A bank option starts a bank trip: the destination it replaces
     * is resumed once the trip completes (see BankDetour). The tiles are read on the calling
     * thread, as the panel always read them; the destination changes on the client thread.
     */
    void goToNearest(Destinations.NearestOption option) { goToNearest(option, null); }

    void goToNearestBank(boolean trip, RouteOption packed) {
        if (packed != null && (isRoundTrip() || packed.isRoundTrip())) return;
        var bank = Destinations.parseNearest(trip ? "bank round trip" : "bank");
        if (bank != null) goToNearest(bank, packed);
    }

    private void goToNearest(Destinations.NearestOption option, RouteOption packed) {
        var tiles = Destinations.tilesForCategory(option.id, plugin.getTransports());
        boolean trip = "bank_round_trip".equals(option.id);
        boolean bank = trip || "bank".equals(option.id);
        if (bank)
            // Union in the engine's accessible-bank tiles: the amenity dump misses oddly-named
            // bank objects (Slepe's "Bank Chest-wreck"), and "nearest bank" must never disagree
            // with where the engine itself can bank.
            tiles.addAll(plugin.getEngineBankTiles());
        // The source is also used by bank access checks, return guidance and plugin messages.
        String label = trip ? "nearest bank (and back)" : "nearest " + option.label.toLowerCase(Locale.ROOT);
        if (bank) visitStop(tiles, label, trip, packed);
        else setNearestCategory(tiles, label, false);
    }

    /** A setup or bank stop resumes the previous destination on arrival. */
    void visitStop(Set<Integer> tiles, String label, boolean trip) { visitStop(tiles, label, trip, null); }

    private void visitStop(Set<Integer> tiles, String label, boolean trip, RouteOption packed) {
        if (tiles.isEmpty()) return;
        plugin.getClientThread().invoke(() -> {
            if (plugin.getPlayerLocation() == UNDEFINED)
                // Logged out: setTargets would change nothing, so no trip may start either.
                return;
            // Read before the destination changes: setting it forgets any trip under way.
            var replaced = BankDetour.Route.of(requestedTargets, source, placeName, returnTile, returning, marker.pinnedTile());
            // Picking return gear adds a stop on the way home. Home still precedes any earlier destination.
            if (returning && packed != null) replaced.next = bankTrip.pending();
            else replaced = bankTrip.replacing(replaced);
            setSource(label);
            setTargets(tiles, null);
            // A new target forgets the previous trip.
            returnTile = trip ? start : UNDEFINED;
            bankTrip.begin(replaced);
            packedChoice = packed;
            if (packed != null) {
                var lines = RouteDirections.pickupLines(plugin, packed);
                if (lines.isEmpty()) lines.add(packed.getBankMethods().isEmpty() ? "Supplies for this route" : TeleportMethod.joinLabels(packed.getBankMethods()));
                packingList = List.copyOf(lines);
            }
            routes.recompute();
        });
    }

    /**
     * Records the destination (after the wilderness filter) and refreshes the live config so
     * display lookups (transport labels, house exits) see current availability. Route
     * computation happens in the generation, auto-triggered on the next tick by the target-set
     * change. Hops to the client thread.
     */
    void set(int newStart, Set<Integer> ends, boolean canReviveFiltered) {
        set(newStart, ends, canReviveFiltered, null);
    }

    private void set(int newStart, Set<Integer> ends, boolean canReviveFiltered, String appendedCategory) {
        plugin.getClientThread().invoke(() -> {
            var pathfinderConfig = plugin.getPathfinderConfig();
            // The panel's method catalog is the single customization surface: methods the user has
            // excluded there are also excluded here.
            pathfinderConfig.setExcludedMethods(plugin.getUserExclusions());
            pathfinderConfig.refresh();
            var sites = new HashSet<>(ends);
            if ("bank".equals(appendedCategory)) pathfinderConfig.filterInaccessibleBanks(sites);
            if (appendedCategory != null || (canReviveFiltered && ends.equals(targets))) sites.addAll(requestedTargets);
            requestedTargets = Set.copyOf(sites);
            if (BankDetour.isBankSource(source)) pathfinderConfig.filterInaccessibleBanks(sites);
            pathfinderConfig.filterLocations(sites);
            if (sites.isEmpty()) setTarget(UNDEFINED);
            else {
                start = newStart;
                targets = Set.copyOf(sites);
            }
        });
    }

    /** Keep a manual choice and its search range until the new results can confirm or replace it. */
    void recalculateFrom(int newStart) {
        if (session.selected() == null || !targets.equals(session.lastTargets())) session.resetBudget(routes.defaultLimit());
        start = newStart;
        routes.trigger(newStart, targets);
    }

    /** A single tile, expanded to its walkable ring; UNDEFINED clears. Client thread. */
    private void setTarget(int target) {
        // A pin on an unwalkable tile (furniture, a fence, an NPC's tile from Quest Helper) can
        // never be settled by the search: it would explore the entire map and fall back to a
        // closest-tile path (captured in-game: 11 exhausted searches, 8.2 s). Target the nearest
        // walkable ring instead; walkable pins stay exact, and the map pin stays on the tile.
        Set<Integer> tiles = target == UNDEFINED ? Set.of() : walkable(target);
        if (tiles.size() > 1) marker.pinNextAt(target);
        setTargets(tiles, null);
    }

    private Set<Integer> walkable(int packed) {
        var pathfinderConfig = plugin.getPathfinderConfig();
        return Destinations.walkableTargets(pathfinderConfig != null ? pathfinderConfig.getMap() : null, packed,
            pathfinderConfig != null ? pathfinderConfig::isTransportOrigin : null);
    }

    /** The target set as given (already expanded); empty clears. Client thread. */
    private void setTargets(Set<Integer> newTargets, String appendedCategory) {
        // Any change of destination forgets a bank trip's saved route; a bank trip re-arms after.
        forgetBankTrip();
        if (newTargets == null || newTargets.isEmpty()) {
            start = UNDEFINED;
            requestedTargets = targets = Set.of();
            marker.clear();
            session.clearSelection();
            session.setLimit(routes.defaultLimit());
            // Keep the teleport-methods catalog visible with no target selected.
            routes.trigger(start, targets);
            return;
        }
        int here = plugin.getPlayerLocation();
        if (here == UNDEFINED) return;
        marker.place(newTargets);
        offRoute.reset(here);
        // Arm the journey timer: it starts counting from the player's first movement.
        journey.arm();
        // The routes themselves come from the tick-level auto-compute (keyed on the target-set
        // change) or the panel's "Find routes" button.
        set(here, newTargets, false, appendedCategory);
    }
}
