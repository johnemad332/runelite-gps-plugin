package gps;

import static java.lang.Math.*;
import static gps.WorldPointUtil.*;
import gps.pathfinder.*;
import gps.transport.*;
import gps.transport.requirement.*;
import java.util.*;
import lombok.*;
import net.runelite.api.*;
import net.runelite.api.gameval.*;
import static net.runelite.api.gameval.ItemID.COINS;
import static gps.transport.TransportType.*;

/**
 * Builds the "Google Maps"-style step list for a route: walking legs with their length and target,
 * "Use ..." entries for each teleport/transport method, bank detours with what to withdraw, and
 * climb steps (stairs, ladders, trapdoors). Each step records the span of path indexes it covers so
 * the overlay can track execution progress from the player's position. Built once per displayed
 * route and cached by the plugin; rendered by {@link RouteDirectionsOverlay}.
 */
final class RouteDirections {
    /**
     * One OSRS game tick takes 0.6 seconds.
     */
    static final double SECONDS_PER_TICK = 0.6;

    private enum Kind { PLAIN, TRANSPORT, DOOR, OBSTACLE, EMBARK, WAIT }

    /**
     * One direction step, the route-path index range [start, end] it spans, and its estimated
     * duration in game ticks (for wall-time ETAs).
     */
    @Getter @RequiredArgsConstructor(access = AccessLevel.PRIVATE) static final class Step {
        private final String text;
        private final int startIndex;
        private final int endIndex;
        @With(AccessLevel.PACKAGE) private final int ticks;
        private final Kind kind;
        // The withdraw step's item list or a transport's Equip/Use callouts.
        private final List<String> details;

        private Step(String text, int startIndex, int endIndex, int ticks, Kind kind) {
            this(text, startIndex, endIndex, ticks, kind, List.of());
        }

        private Step(String text, int startIndex, int endIndex, int ticks) {
            this(text, startIndex, endIndex, ticks, Kind.PLAIN);
        }

        int startIn(int length) { return max(0, min(startIndex, length - 1)); }
        int endIn(int length, int start) { return max(start, min(endIndex, length - 1)); }

        // Boarding is a transport step, completed only once the player is aboard.
        boolean isTransport() { return kind == Kind.TRANSPORT || isEmbark(); }
        boolean isWait() { return kind == Kind.WAIT; }
        boolean isEmbark() { return kind == Kind.EMBARK; }
        boolean isDoor() { return kind == Kind.DOOR; }
        boolean isObstacle() { return kind == Kind.OBSTACLE; }
        boolean gatesWalk() { return isDoor() || isObstacle(); }
    }

    /**
     * The steps for the route, in travel order. Method steps come from the route's own recorded edge
     * indexes — the route was computed with the planning config's availability, so re-deriving its
     * methods against the main config would silently miss some (and count a missed teleport's jump as
     * a thousand-tile walking leg). Only climbs are matched against the main config: they're plain
     * always-enabled transports, present in any mode.
     */
    static List<Step> build(ShortestPathPlugin plugin, RouteOption route) {
        var steps = new ArrayList<Step>();
        var path = route.getPath();
        if (path == null || path.size() < 2) return steps;
        // When the target can't be reached, the route stops at the closest tile — the final leg walks
        // "as close as possible", not "to the destination", so the overlay doesn't imply arrival.
        boolean reaches = plugin.routeReachesTarget(route);

        // Edge index -> position in the route's method list.
        var methodEdges = route.getMethodEdgeIndexes();
        int next = 0;
        int walk = 0, start = 0;
        boolean banked = false;
        for (int i = 1; i < path.size(); i++) {
            var from = path.get(i - 1);
            var to = path.get(i);

            // The tile where the path first enters the banked state is the bank it withdraws at —
            // but only worth a step when the route actually needs the bank for a method's item.
            if (!banked && to.isBankVisited()) {
                banked = true;
                if (route.isViaBank()) {
                    if (walk > 0) steps.add(new Step("Walk to the bank", start, i - 1, walkTicks(walk)));
                    walk = 0;
                    start = i;
                    steps.add(withdrawStep(plugin, route, path, i));
                    if (to.isWalking() && from.getPackedPosition() == to.getPackedPosition()) continue;
                }
            }

            if (next < methodEdges.size() && methodEdges.get(next) == i) {
                flushWalk(steps, walk, start, i - 1);
                walk = 0;
                var method = route.getMethods().get(next);
                int duration = route.getMethodDurations().get(next);
                if (to.getWaitTicks() > 0)
                    steps.add(new Step("Wait for teleport cooldown", i - 1, i - 1, to.getWaitTicks(), Kind.WAIT));
                if (SAILING.equals(method.getType())) addSailingSteps(steps, method, duration, i);
                else {
                    var callouts = itemCallouts(plugin, route, from, to);
                    // Several methods can share an edge. Only the selected row's advice applies.
                    var note = to.getTransport() == null ? null : to.getTransport().getNote();
                    if (note != null && !callouts.contains(note)) {
                        callouts = new ArrayList<>(callouts);
                        callouts.add(note);
                    }
                    var text = methodText(method);
                    // The verb belongs to the item line when there is one: "Amulet of glory:
                    // Draynor Village" over "Use Amulet of glory(4)", not "Use" twice.
                    if (text.startsWith("Use ") && callouts.stream().anyMatch(line -> line.startsWith("Use ")))
                        text = text.substring(4);
                    steps.add(new Step(text + fareText(plugin.getPathfinderConfig(), from, to), i - 1, i, duration, Kind.TRANSPORT, callouts));
                }
                next++;
                start = i;
                continue;
            }

            var object = findObjectTransport(plugin, from, to);
            ClosedDoors.Door door = object == null ? ClosedDoors.doorBetween(from.getPackedPosition(), to.getPackedPosition()) : null;
            if (object == null && door == null) {
                // Cap unknown connectors so their coordinate distance cannot inflate a walking leg.
                walk += min(distanceBetween(from.getPackedPosition(), to.getPackedPosition()), 10);
                continue;
            }
            flushWalk(steps, walk, start, i - 1);
            walk = 0;
            start = i;
            if (object == null) {
                steps.add(new Step("Open " + door.name, i - 1, i, ClosedDoors.COST_TICKS, Kind.DOOR));
            }
            else {
                var text = objectText(object) + fareLabel(plugin.getPathfinderConfig().effectiveCoinFare(object));
                if (object.getNote() != null) text += " — " + object.getNote();
                var kind = isDoorway(object) ? Kind.DOOR : Kind.OBSTACLE;
                steps.add(new Step(text, i - 1, i, max(1, object.getDuration()), kind));
            }
        }
        if (walk > 0) {
            steps.add(new Step(reaches ? "Walk to the destination" : "Walk to the closest point found",
                start, path.size() - 1, walkTicks(walk)));
        }
        return alignedToElapsedTime(steps, path);
    }

    /** Reconstructed elapsed half-ticks, including the interaction and wait on each edge. */
    static int[] elapsedAt(List<PathStep> path) {
        if (path.isEmpty() || path.get(0).getElapsedUnits() < 0) return null;
        var elapsed = new int[path.size()];
        for (int i = 1; i < elapsed.length; i++) elapsed[i] = elapsed[i - 1] + path.get(i).getElapsedUnits();
        return elapsed;
    }

    private static List<Step> alignedToElapsedTime(List<Step> steps, List<PathStep> path) {
        var elapsed = elapsedAt(path);
        if (elapsed == null) return steps;
        var aligned = new ArrayList<Step>(steps.size());
        for (var step : steps) {
            int start = step.startIn(path.size()), end = step.endIn(path.size(), start);
            int ticks = (elapsed[end] - elapsed[start] + 1) / CostUnits.UNITS_PER_TICK;
            if (step.isTransport() && end > start) {
                ticks -= path.get(end).getWaitTicks();
                if (!aligned.isEmpty() && aligned.get(aligned.size() - 1).isEmbark())
                    ticks -= aligned.get(aligned.size() - 1).getTicks();
            }
            aligned.add(start == end ? step : step.withTicks(max(0, ticks)));
        }
        return aligned;
    }

    /**
     * Game ticks to cover a walking leg, assuming the player runs (2 tiles per tick).
     */
    private static int walkTicks(int tiles) { return (tiles + 1) / 2; }

    /**
     * " — N gp fare" when the edge's transport charges coins (Barnaby's ship, charters,
     * travel carts), else "". A paid crossing looked free in the step list — the fare is a
     * real cost the player must carry, and the card's item chips don't say WHICH step
     * spends it.
     */
    private static String fareText(PathfinderConfig config, PathStep from, PathStep to) {
        if (to.getTransport() != null) return fareLabel(config.effectiveCoinFare(to.getTransport()));
        int fare = Integer.MAX_VALUE;
        // Older paths lack the chosen row. Include banked fares in the coordinate fallback.
        for (var transport : config.transportsOnEdge(from.getPackedPosition(), to.getPackedPosition())) {
            int coins = config.effectiveCoinFare(transport);
            if (coins > 0) fare = min(fare, coins);
        }
        return fare == Integer.MAX_VALUE ? "" : fareLabel(fare);
    }

    private static String fareLabel(int coins) { return coins > 0 ? " — " + coins + " gp fare" : ""; }

    private static Transport findObjectTransport(ShortestPathPlugin plugin, PathStep from, PathStep to) {
        var candidates = plugin.transportsForEdge(from, to);
        for (var transport : candidates) {
            if (objectText(transport) != null) return transport;
        }
        return null;
    }

    private static void flushWalk(List<Step> steps, int walk, int start, int endIndex) {
        if (walk <= 0) return;
        // No coordinates or tile counts: they mean nothing to the player. The leg's endpoint is
        // marked in the world instead (section marker / destination pulse), the next step names
        // what's there.
        steps.add(new Step("Walk", start, endIndex, walkTicks(walk)));
    }

    /**
     * A sailing leg reads like the player experiences it: board the boat at a NAMED port, then
     * sail — with the fixed boarding overhead and the travel time split the way Walk legs get
     * their own time. The display info carries "Sailing: {origin} \u2192 {destination}"; when
     * the arrow is absent (older data), the leg stays one step.
     */
    private static void addSailingSteps(List<Step> steps, TeleportMethod method, int duration, int i) {
        var label = Objects.toString(method.getDisplayInfo(), "");
        if (label.startsWith("Sailing: ")) label = label.substring(9);
        String origin, destination;
        int arrow = label.indexOf(" \u2192 ");
        if (arrow >= 0) {
            // Port-to-port rows: "Sailing: {origin} \u2192 {destination}".
            origin = label.substring(0, arrow);
            destination = label.substring(arrow + 3);
        }
        else if (label.startsWith("Embark at ")) {
            // Synthetic water-pin legs: the card just says where to board; the sail step
            // mirrors the walk phrasing.
            origin = label.substring(10);
            destination = "the destination";
        }
        else {
            steps.add(new Step("\u26F5 " + (label.isEmpty() ? "Sail" : label), i - 1, i, duration, Kind.TRANSPORT));
            return;
        }
        int sailTicks = max(1, duration - SailingSea.OVERHEAD_TICKS);
        steps.add(new Step("\u26F5 Embark at " + origin, i - 1, i - 1, max(0, duration - sailTicks), Kind.EMBARK));
        steps.add(new Step("Sail to " + destination, i - 1, i, sailTicks, Kind.TRANSPORT));
    }

    /**
     * The instruction for a method step. Fairy rings get their own glyph and phrasing: the raw
     * data label is a spaced dial code ("A I Q", chained hops "A I R - D L R"), which reads
     * better compacted the way players write them ("AIQ", "AIR → DLR"); named destinations
     * (ZANARIS) are shouted in the data and get title-cased. Everything else keeps "Use X".
     */
    static String methodText(TeleportMethod method) {
        var info = method.getDisplayInfo();
        if (HostedHouse.ENTER.equals(info) || method.getType() == TELEPORTATION_PORTAL && info != null && info.startsWith(HostedHouse.LEAVE)) return info;
        if (FAIRY_RING.equals(method.getType()) && info != null)
            // The mushroom renders via the JVM's system-font fallback (verified in-game on
            // Windows, monochrome); if other platforms report missing-glyph boxes, drop it.
            return "🍄 Fairy ring to " + fairyRingLabel(info);
        // Network methods (balloons, minecarts, mountain guides, ...) phrase themselves as
        // "<Vehicle> to X" — their bare data label is a destination, so "Use Varrock" read as
        // nonsense. Everything else keeps "Use X".
        var routeLabel = method.routeLabel();
        return routeLabel.equals(method.label()) ? "Use " + routeLabel : routeLabel;
    }

    private static String fairyRingLabel(String displayInfo) {
        var sb = new StringBuilder();
        for (var hop : displayInfo.split(" - ")) {
            if (sb.length() > 0) sb.append(" → ");
            var code = hop.replace(" ", "");
            if (code.length() > 3) code = code.charAt(0) + code.substring(1).toLowerCase(Locale.ROOT);
            sb.append(code);
        }
        return sb.toString();
    }

    /**
     * The withdraw step as a titled per-item LIST — one indented line per bank method,
     * fares attributed ("30 gp — Brimhaven fare"), plain items by name — resolved from the
     * UNFILTERED edge rows like {@link #fareText} (availability drops rows whose
     * requirement is banked, which is every row this step exists for). Falls back to the
     * single-line text when nothing resolves.
     */
    private static Step withdrawStep(ShortestPathPlugin plugin, RouteOption route, List<PathStep> path, int index) {
        var details = pickupLines(plugin, route);
        int ticks = (CostUnits.BANK_WITHDRAW + 1) / CostUnits.UNITS_PER_TICK;
        if (!details.isEmpty()) return new Step("Withdraw item(s):", index - 1, index, ticks, Kind.PLAIN, details);

        // The bank-tile hint resolves these same phrases. An unknown bank yields no items.
        var config = plugin.getPathfinderConfig();
        var items = BankPickupRequirements.compute(plugin.getClient(), config.getBankSnapshot(), config,
            (from, to) -> EdgeTransports.forRouteEdge(config, route, from, to),
            Set.of(path.get(index).getPackedPosition()), path, index).phrases;
        var pickup = items.isEmpty() ? "item" : String.join(", ", items);
        return new Step("Withdraw " + pickup + " for: " + TeleportMethod.joinLabels(route.getBankMethods()), index - 1, index, ticks);
    }

    /**
     * A method step's item callouts (see RouteItemCue.callouts), read from what the player carries
     * and wears right now: the directions cache rebuilds when those change.
     */
    private static List<String> itemCallouts(ShortestPathPlugin plugin, RouteOption route, PathStep from, PathStep to) {
        var client = plugin.getClient();
        if (client == null) return List.of();
        var carried = BankPickupRequirements.collectPlayerItems(client);
        carried.keySet().removeIf(plugin.getPathfinderConfig()::chargeUnconfirmed);
        var rows = EdgeTransports.forRouteEdge(plugin.getPathfinderConfig(), route, from, to);
        // A canoe paddled with the axe stored at the stations: say what the route is counting on.
        for (var row : rows)
            if (CANOE.equals(row.getType()) && plugin.getPathfinderConfig().isCanoeAxeStored())
                return List.of("Axe stored at the canoe station");
        var worn = BankPickupRequirements.collectItems(client, false, true, null, false).keySet();
        var cue = RouteItemCue.ofStep(rows, BankPickupRequirements.fairyRingStaves(client), carried, worn);
        if (cue == null) return List.of();
        return cue.callouts(carried, worn, plugin::wornOnly, id -> client.getItemDefinition(id).getName());
    }

    /**
     * All pickup lines of a via-bank route, in method order — shared by the withdraw step
     * and the panel's bank tooltips.
     */
    static List<String> pickupLines(ShortestPathPlugin plugin, RouteOption route) {
        var details = new ArrayList<String>();
        route.getRoundTripPickups().forEach((id, count) -> {
            var name = plugin.getClient().getItemDefinition(id).getName();
            details.add(count > 1 ? count + " × " + name : name);
        });
        // Connectors first: they are the ones nobody would otherwise know about.
        for (var connector : route.getBankTransports()) {
            if (route.receiptCovers(connector)) continue;
            var label = objectText(connector);
            var line = pickupLine(plugin, List.of(connector), label == null ? "the way" : label);
            if (line != null && !details.contains(line)) details.add(line);
        }
        for (var method : route.getMethods()) {
            if (!route.getBankMethods().contains(method)) continue;
            var line = pickupLineFor(plugin, route, method);
            if (line != null && !details.contains(line)) details.add(line);
        }
        // The fairy-ring staff is a SPECIAL requirement (hasRequiredItems' Dramen/Lunar case),
        // carried on no ring row — so the loops above name nothing for a bank-gated ring and
        // the withdraw step listed everything BUT the staff (field capture 20260824-183101:
        // "Withdraw: Salve graveyard tablet" while the ring needed the banked Dramen staff).
        var bankMethods = new LinkedHashSet<>(route.getBankMethods());
        for (var row : route.getBankTransports()) bankMethods.add(row.method());
        for (var method : bankMethods) {
            if (!FAIRY_RING.equals(method.getType())) continue;
            int[] staves = BankPickupRequirements.fairyRingStaves(plugin.getClient());
            if (staves.length > 0) details.add(bankedStaffName(plugin, staves) + " — " + method.label());
            break;
        }
        return details;
    }

    /** The banked Dramen/Lunar staff's proper name, or the generic pair when unresolvable. */
    private static String bankedStaffName(ShortestPathPlugin plugin, int[] staves) {
        var bank = plugin.getPathfinderConfig().getBankSnapshot();
        if (bank != null) {
            for (int staffId : staves) {
                for (var item : bank) {
                    if (item.getId() == staffId && item.getQuantity() > 0) {
                        var name = itemName(plugin, staffId);
                        if (name != null) return name;
                    }
                }
            }
        }
        return "Dramen or Lunar staff";
    }

    /** The pickup line for ONE of a route's bank methods, or null when it can't resolve. */
    static String pickupLineFor(ShortestPathPlugin plugin, RouteOption route, TeleportMethod method) {
        var methods = route.getMethods();
        var path = route.getPath();
        for (int m = 0; m < methods.size(); m++) {
            if (!methods.get(m).equals(method)) continue;
            int edge = route.methodEdgeAt(m);
            if (edge < 0) continue;
            var chosen = path.get(edge).getTransport();
            if (chosen != null) {
                if (route.receiptCovers(chosen)) continue;
                return pickupLine(plugin, List.of(chosen), method.label());
            }
            var rows = plugin.getPathfinderConfig().transportsOnEdge(
                path.get(edge - 1).getPackedPosition(), path.get(edge).getPackedPosition());
            if (rows.isEmpty())
                rows = plugin.getPathfinderConfig().teleportsOnEdge(path.get(edge).getPackedPosition(), method.getDisplayInfo());
            var line = pickupLine(plugin, rows, method.label());
            if (line != null) return line;
        }
        return null;
    }

    /** One pickup line for a bank method: its fare attributed, else its items by name. */
    private static String pickupLine(ShortestPathPlugin plugin, List<Transport> rows, String label) {
        if (rows.isEmpty()) return null;
        var config = plugin.getPathfinderConfig();
        var supplies = new BankPickupRequirements(plugin.getClient(), config.getBankSnapshot(), config);
        for (var row : rows) {
            var pickups = supplies.pickupsFor(row, config.farePercent(row));
            if (pickups == null || pickups.isEmpty()) continue;
            if (pickups.size() == 1 && pickups.containsKey(COINS))
                return pickups.get(COINS) + " gp — " + label + " fare";
            var names = new ArrayList<String>();
            pickups.forEach((id, quantity) -> {
                var name = itemName(plugin, id);
                if (name != null) names.add(quantity > 1 ? name + " (" + quantity + ")" : name);
            });
            if (!names.isEmpty()) return String.join(", ", names) + " — " + label;
        }
        return null;
    }

    private static String itemName(ShortestPathPlugin plugin, int id) {
        var name = plugin.getClient().getItemDefinition(id).getName();
        return name == null || name.isEmpty() || "null".equals(name) ? null : name;
    }

    static String formatTicks(double ticks) { return formatDuration((int) ceil(ticks * SECONDS_PER_TICK)); }

    /** Seconds as "59s" or "1m 5s". */
    static String formatDuration(int seconds) {
        if (seconds < 60) return seconds + "s";
        return (seconds / 60) + "m " + (seconds % 60) + "s";
    }

    /**
     * The menu-style instruction carried by an object transport's data ("Climb-up Staircase",
     * "Walk-across Log balance", "Open Door"), with the trailing object id stripped. Null when
     * the transport carries no object info.
     */
    /**
     * Whether an "Open ..." transport is a doorway: a door or gate crossed between neighbouring tiles
     * on one plane, which needs no cue once open. "Open Trapdoor" to the tunnels below is the
     * transport itself and keeps its label (capture 2026-10-03, the Mourner HQ trapdoor).
     */
    static boolean isDoorway(Transport transport) {
        var text = objectText(transport);
        return text != null && text.startsWith("Open ") && distanceBetween(transport.getOrigin(), transport.getDestination()) <= 2;
    }

    static String objectText(Transport transport) {
        var info = transport.getObjectInfo();
        if (info == null || info.isEmpty()) return null;
        int lastSpace = info.lastIndexOf(' ');
        if (lastSpace > 0 && info.substring(lastSpace + 1).chars().allMatch(Character::isDigit))
            return info.substring(0, lastSpace);
        return info;
    }
}
