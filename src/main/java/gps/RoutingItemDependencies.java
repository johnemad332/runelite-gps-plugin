package gps;

import gps.pathfinder.*;
import gps.transport.*;
import java.util.*;
import net.runelite.api.*;
import net.runelite.api.gameval.ItemID;

/**
 * Precomputed item-dependency index: which item IDs, at which quantity thresholds, can change
 * any transport's availability. Built once from the loaded transports; the plugin fingerprints
 * the routing-relevant slice of the inventory and equipment on every container change and only
 * marks the teleport catalog dirty when that slice actually changed - most inventory traffic
 * (logs, ore, food, loot) touches nothing any transport cares about (issues #23/#24).
 */
public final class RoutingItemDependencies {
    /** Item id -> sorted distinct quantities at which some requirement flips. */
    private final Map<Integer, NavigableSet<Integer>> thresholds = new HashMap<>();

    private final Set<Integer> counted = new HashSet<>();

    public static RoutingItemDependencies build(Transport[] transports) {
        var index = new RoutingItemDependencies();
        for (var transport : transports) {
            var items = transport.getItemRequirements();
            if (items == null) continue;
            for (var req : items.getRequirements()) {
                // Threshold 1 is always included alongside the required quantity, so checks
                // with presence semantics (staff substitution) are covered regardless of the
                // possession logic's internals; extra thresholds only cost a rare false dirty.
                index.collect(req.getItemIds(), req.getQuantity());
                // The remaining stack also funds later casts, swaps and the way back.
                if (req.getItemIds() != null && (transport.isType(TransportType.TELEPORTATION_SPELL)
                    || transport.isType(TransportType.TELEPORTATION_ITEM) && transport.isConsumable()))
                    for (int id : req.getItemIds()) index.counted.add(id);
                index.collect(req.getStaffIds(), 1);
                index.collect(req.getOffhandIds(), 1);
            }
        }
        // Implicit requirements that appear in no transport row: fairy rings demand a wielded
        // or carried Dramen/Lunar staff (all of them here, see BankPickupRequirements.fairyRingStaves), and a
        // rune pouch in the inventory unlocks its varbit-tracked runes for spell requirements.
        index.collect(ItemVariations.DRAMEN_STAFF.getIds(), 1);
        index.collect(ItemVariations.staves(ItemVariations.DRAMEN_STAFF), 1);
        index.collect(ItemVariations.offhands(ItemVariations.DRAMEN_STAFF), 1);
        for (int pouch : PathfinderConfig.RUNE_POUCHES) index.collect(new int[]{pouch}, 1);

        return index;
    }

    private void collect(int[] ids, int quantity) {
        if (ids == null) return;
        for (int id : ids) {
            var counts = thresholds.computeIfAbsent(id, key -> new TreeSet<>());
            counts.add(1);
            if (quantity > 1) counts.add(quantity);
        }
    }

    /** Whether this item id can influence any transport's availability at all. */
    public boolean isRelevant(int itemId) { return thresholds.containsKey(itemId); }

    public int size() { return thresholds.size(); }

    /**
     * Order-independent fingerprint of the routing-relevant item state across the inventory and
     * equipment. Two states with the same fingerprint satisfy exactly the same requirement
     * thresholds, so a transport availability pass would classify every method identically -
     * equal fingerprints mean the catalog refresh can be skipped. The container matters (a
     * wielded staff counts differently from a carried one), so each is folded in separately.
     */
    public long fingerprint(ItemContainer inventory, ItemContainer equipment) {
        long digest = containerDigest(inventory, 1) + containerDigest(equipment, 2);
        return lassarRingNeedsSpace(inventory, equipment) ? ~digest : digest;
    }

    public static boolean lassarRingNeedsSpace(ItemContainer inventory, ItemContainer equipment) {
        return inventory != null && inventory.count() == 28 && equipment != null
            && (equipment.contains(ItemID.RING_OF_SHADOWS) || equipment.contains(ItemID.RING_OF_SHADOWS_UNCHARGED));
    }

    private long containerDigest(ItemContainer container, int tag) {
        if (container == null) return 0;
        // Duplicate un-stacked items (two dramen staffs) aggregate per id before thresholding.
        var quantities = new HashMap<Integer, Integer>();
        BankPickupRequirements.addItems(quantities, container.getItems());
        long digest = 0;
        for (var entry : quantities.entrySet()) {
            int id = entry.getKey(), quantity = entry.getValue();
            if (!isRelevant(id)) continue;
            int amount = counted.contains(id) ? quantity : thresholds.get(id).floor(quantity);
            digest += mix64(((long) tag << 60) ^ ((long) id << 32) ^ amount);
        }
        return digest;
    }

    public static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
