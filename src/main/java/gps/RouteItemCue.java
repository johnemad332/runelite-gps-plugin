package gps;

import gps.pathfinder.*;
import gps.transport.*;
import gps.transport.requirement.*;
import java.util.*;
import java.util.function.*;
import static gps.transport.TransportType.*;

/**
 * What the displayed route's NEXT step uses, for the widget highlights: the first method edge the
 * player has not reached, its items when the transport is an item teleport (every variant of the
 * item counts, so whichever the player carries lights up) and its spell when it is a spell
 * teleport, with the row's note when the spell is cast through Spellbook Swap (issue #14: the
 * generated variants of teleportation_spells.tsv), plus the carried staff or tome that stands in
 * for runes the player lacks, since the
 * engine counts it from the bag but the game only when wielded; a fairy ring asks for the Dramen
 * or Lunar staff until the Lumbridge Elite diary waives it, and asks one method ahead, so the
 * staff is wielded before the ring is reached. Null when the next thing to do is none of these. Also the route's bank step, whose pickup the bank highlight lights, and the rule for
 * "worn-only" items (the Camulet: its teleports are worn options), whose bag copy gets an "Equip" tag.
 */
final class RouteItemCue {
    /** Inventory options that use an item where it lies; an item with none of them teleports worn. */
    private static final String[] USE_VERBS = {"Rub", "Teleport", "Break", "Operate", "Commune", "Invoke", "Activate"};

    final Set<Integer> itemIds;
    /** The spell's Display info, for the spellbook; null unless the step casts one. */
    final String spell;
    /** The spell row's note, "Spellbook Swap first: ...", when the spell is cast from another book; else null. */
    final String swap;
    /** The items that do their work worn (the fairy-ring staff): the equipment tab has nothing to point at. */
    final Set<Integer> wornDone;

    private RouteItemCue(Set<Integer> itemIds, Transport cast, Set<Integer> wornDone) {
        this.itemIds = itemIds;
        this.spell = cast == null ? null : cast.getDisplayInfo();
        this.swap = cast == null ? null : cast.getNote();
        this.wornDone = wornDone;
    }

    static RouteItemCue next(RouteOption route, int reachedIndex, BiFunction<PathStep, PathStep, Set<Transport>> transportsForEdge,
        int[] ringStaves, Map<Integer, Integer> carried, Set<Integer> worn) {
        if (route == null) return null;
        List<PathStep> path = route.getPath();
        var cue = new Builder();
        int ahead = 0;
        for (int edge : route.getMethodEdgeIndexes()) {
            if (edge <= reachedIndex || edge <= 0 || edge >= path.size()) continue;
            if (ahead++ > 1) break;
            // Past the next step only the staff is asked for, ahead of its ring.
            cue.collect(transportsForEdge.apply(path.get(edge - 1), path.get(edge)), ahead > 1, ringStaves, carried, worn);
        }
        return cue.result();
    }

    /** What ONE step's transports ask for, for the step list's callouts; null when nothing. */
    static RouteItemCue ofStep(Set<Transport> transports, int[] ringStaves, Map<Integer, Integer> carried, Set<Integer> worn) {
        var cue = new Builder();
        cue.collect(transports, false, ringStaves, carried, worn);
        return cue.result();
    }

    private static final class Builder {
        private final Set<Integer> itemIds = new LinkedHashSet<>();
        private final Set<Integer> wornDone = new HashSet<>();
        private Transport cast;

        private RouteItemCue result() { return itemIds.isEmpty() && cast == null ? null : new RouteItemCue(itemIds, cast, wornDone); }

        /** Add the needed items and remember the first spell for the spellbook highlight. */
        private void collect(Set<Transport> transports, boolean staffOnly, int[] ringStaves, Map<Integer, Integer> carried, Set<Integer> worn) {
            for (var transport : transports) {
                TransportType type = transport.getType();
                if (type == FAIRY_RING) {
                    for (int id : ringStaves) {
                        itemIds.add(id);
                        wornDone.add(id);
                    }
                    continue;
                }
                if (staffOnly) continue;
                if (type == TELEPORTATION_SPELL) {
                    if (cast != null) continue;
                    cast = transport;
                    if (transport.getItemRequirements() != null) {
                        List<ItemRequirement> missing = new ArrayList<>();
                        for (var req : transport.getItemRequirements().getRequirements())
                            if (req.getQuantity() > 0 && !BankPickupRequirements.hasAnyItem(carried, req.getItemIds(), req.getQuantity())) missing.add(req);
                        Set<Integer> loadout = BankPickupRequirements.chooseEquipment(missing, carried, worn);
                        if (loadout != null) {
                            itemIds.addAll(loadout);
                            wornDone.addAll(loadout);
                        }
                    }
                    continue;
                }
                if ((type != TELEPORTATION_ITEM && type != QUETZAL_WHISTLE
                    && type != TELEPORTATION_BOX) || transport.getItemRequirements() == null)
                    continue;
                for (var req : transport.getItemRequirements().getRequirements())
                    if (req.getItemIds() != null) for (int id : req.getItemIds()) itemIds.add(id);
            }
        }
    }

    /**
     * The step list's lines for this cue, as the withdraw step lists its items: the swap note first
     * when the spell is cast from another book, then "Equip X" for an item that must be worn first
     * and is not, "Use X" for one used from where it is. Nothing for an item the player does not
     * carry (the withdraw step names those) or already wears.
     */
    List<String> callouts(Map<Integer, Integer> carried, Set<Integer> worn, IntPredicate wornOnly, IntFunction<String> name) {
        List<String> lines = new ArrayList<>();
        if (swap != null) lines.add(swap);
        for (int id : itemIds) {
            if (carried.getOrDefault(id, 0) <= 0) continue;
            boolean wearFirst = wornDone.contains(id) || wornOnly.test(id);
            if (wearFirst && worn.contains(id)) continue;
            String line = (wearFirst ? "Equip " : "Use ") + name.apply(id);
            if (!lines.contains(line)) lines.add(line);
        }
        return lines;
    }

    /** The index of the bank the route withdraws at (the first banked step), or -1 when it withdraws nothing. */
    static int bankStep(RouteOption route) {
        if (route == null || !route.isViaBank()) return -1;
        List<PathStep> path = route.getPath();
        for (int i = 0; i < path.size(); i++)
            if (path.get(i).isBankVisited()) return i;
        return -1;
    }

    /** Whether the item teleports only from the worn slot: none of its inventory options uses it. */
    static boolean wornOnly(String[] inventoryActions) {
        if (inventoryActions == null) return true;
        for (var action : inventoryActions) {
            if (action == null) continue;
            for (var verb : USE_VERBS)
                if (action.contains(verb)) return false;
        }
        return true;
    }
}
