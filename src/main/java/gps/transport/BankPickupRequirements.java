package gps.transport;

import java.util.*;
import java.util.function.*;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import net.runelite.api.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.*;
import gps.*;
import gps.pathfinder.*;
import gps.transport.requirement.*;
import static gps.transport.parser.TsvParser.slotVarbits;

/**
 * Determines what items need to be picked up from the bank for a given path.
 * This handles transport-specific requirements like the Dramen staff for fairy rings.
 * Multiple transports that connect the same edge are treated as alternatives (OR):
 * if any alternative is carried, no pickup is needed. Otherwise the bank hint lists
 * each alternative that the player can complete from the bank.
 */
@lombok.EqualsAndHashCode(of = {"playerHas", "bankHas", "pouchRunes"}) public final class BankPickupRequirements {
    private static final int[][] POUCH_SLOTS = slotVarbits("/rune-pouch-slots.tsv");
    private static final int[] STAVES = ItemVariations.DRAMEN_STAFF.getIds(),
        STAVES_UNTIL_LUNAR = Arrays.stream(STAVES).filter(id -> id != ItemID.LUNAR_MOONCLAN_LIMINAL_STAFF).toArray();

    /**
     * The staves that open fairy rings for this player, none once the Lumbridge elite diary waives the staff. The
     * Lunar staff counts only past Lunar Diplomacy stage 145, where it is made and the Oneiromancer is given one:
     * until then a finished Lunar staff can't be wielded. Dramen and part-made Lunar staves always work.
     */
    public static int[] fairyRingStaves(Client client) {
        if (client.getVarbitValue(VarbitID.LUMBRIDGE_DIARY_ELITE_COMPLETE) == 1) return new int[0];
        return client.getVarbitValue(VarbitID.LUNAR_QUEST_MAIN) > 145 ? STAVES : STAVES_UNTIL_LUNAR;
    }

    private final Map<Integer, Integer> playerHas;
    private final Map<Integer, Integer> bankHas = new HashMap<>(), pouchRunes = new HashMap<>();
    private final Integer bankPouch;
    @lombok.Getter private boolean spentItems;

    public BankPickupRequirements(Client client, Item[] bankItems, PathfinderConfig config) {
        this(client, bankItems);
        if (config != null) playerHas.keySet().removeIf(config::chargeUnconfirmed);
        bankHas.keySet().removeIf(gps.CheckedCharges::tracked);
    }

    public BankPickupRequirements(Client client, Item[] bankItems) {
        this(collectPlayerItems(client), client, bankItems);
    }

    public BankPickupRequirements(Map<Integer, Integer> carried, Client client, Item[] bankItems) {
        playerHas = carried;
        addItems(bankHas, bankItems);
        bankPouch = pouchIn(bankHas);
        if (client != null && bankPouch != null && pouchIn(carried) == null) readPouch(client, pouchRunes);
    }

    public BankPickupRequirements(BankPickupRequirements source) {
        playerHas = new HashMap<>(source.playerHas);
        bankHas.putAll(source.bankHas);
        pouchRunes.putAll(source.pouchRunes);
        bankPouch = source.bankPouch;
        spentItems = source.spentItems;
    }

    /** What a bank step must supply: one phrase per edge for the labels, and the bank slots to light. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE) public static final class Pickup {
        public final List<String> phrases;
        /** The item IDs named by the pickup phrases, including the actual charge variant. */
        public final Set<Integer> itemIds;

    }

    /**
     * Computes what needs to be picked up from the bank at a given path step: nothing unless
     * {@code pathIndex} is a bank tile, else one pass over the remaining edges.
     *
     * @param client           The game client
     * @param bankItems        The bank's items (live or the snapshot)
     * @param pathfinderConfig The pathfinder config, for fares
     * @param edgeTransports   The transports riding a path edge, as the ROUTE takes it: the config's
     *                         own usable set leaves out exactly the banked rows this exists for
     * @param bankLocations    Set of bank location coordinates
     * @param path             The current path
     * @param pathIndex        The current step index in the path
     */
    public static Pickup compute(Client client, Item[] bankItems, PathfinderConfig pathfinderConfig,
        BiFunction<PathStep, PathStep, Set<Transport>> edgeTransports,
        Set<Integer> bankLocations,
        List<PathStep> path,
        int pathIndex) {

        if (bankItems == null || path == null || pathIndex < 0 || pathIndex >= path.size()
            || !bankLocations.contains(path.get(pathIndex).getPackedPosition())) return new Pickup(List.of(), Set.of());

        var supplies = new BankPickupRequirements(client, bankItems, pathfinderConfig);
        var phrases = new LinkedHashSet<String>();
        var itemIds = new LinkedHashSet<Integer>();
        boolean usesFairyRing = false;
        for (int i = pathIndex; i < path.size() - 1; i++) {
            Set<Transport> rows = edgeTransports.apply(path.get(i), path.get(i + 1));
            if (rows.isEmpty()) continue;
            var alternatives = new LinkedHashSet<String>();
            var slots = new LinkedHashSet<Integer>();
            boolean carried = false;
            for (var row : rows) {
                if (TransportType.FAIRY_RING.equals(row.getType())) {
                    usesFairyRing = true;
                    continue;
                }
                if (TransportType.CANOE.equals(row.getType()) && pathfinderConfig.isCanoeAxeStored()) carried = true;
                if (carried) continue;
                var pickups = supplies.pickupsFor(row, pathfinderConfig.farePercent(row));
                if (pickups == null) continue;
                if (pickups.isEmpty()) carried = true;
                else {
                    slots.addAll(pickups.keySet());
                    alternatives.add(formatPickups(client, pickups));
                }
            }
            if (!carried && !alternatives.isEmpty()) {
                phrases.add(String.join(" or ", alternatives));
                itemIds.addAll(slots);
            }
        }
        if (usesFairyRing) {
            int[] staves = fairyRingStaves(client);
            int staff = firstAvailableId(supplies.bankHas, staves, 1);
            if (staff >= 0 && !hasAnyItem(supplies.playerHas, staves, 1)) {
                phrases.add(formatPickups(client, Map.of(staff, 1)));
                itemIds.add(staff);
            }
        }
        return new Pickup(new ArrayList<>(phrases), itemIds);
    }

    /**
     * Formats a pickup map (item id → quantity) as a comma-separated, human-readable string.
     */
    private static String formatPickups(Client client, Map<Integer, Integer> pickups) {
        List<String> parts = new ArrayList<>(pickups.size());
        for (var entry : pickups.entrySet()) {
            int itemId = entry.getKey();
            long qty = entry.getValue();
            String itemName = client.getItemDefinition(itemId).getName();
            if (itemName == null || itemName.isEmpty() || "null".equals(itemName)) itemName = "Unknown item";
            boolean isCurrency = PathfinderConfig.CURRENCIES.contains(itemId);
            if (isCurrency) {
                if (qty > 1) itemName += " (" + String.format("%,d", qty) + ")";
            }
            else itemName = qty + " " + itemName;
            parts.add(itemName);
        }
        return String.join(", ", parts);
    }

    /**
     * Returns true if the player has at least {@code requiredQty} of any id in {@code itemIds}
     * across inventory/equipment/rune-pouch.
     */
    public static boolean hasAnyItem(Map<Integer, Integer> playerHas, int[] itemIds, int requiredQty) {
        return firstAvailableId(playerHas, itemIds, requiredQty) != -1;
    }

    /**
     * Returns the item ID from {@code itemIds} present in the bank with at least
     * {@code requiredQty}, or -1 if none qualifies.
     */
    private static int firstAvailableId(Map<Integer, Integer> available, int[] itemIds, int requiredQty) {
        if (itemIds == null) return -1;
        for (int id : itemIds) {
            if (available.getOrDefault(id, 0) >= requiredQty) return id;
        }
        return -1;
    }

    /**
     * Returns true if every requirement of the transport is already met by the player's
     * inventory/equipment/rune-pouch (taking item-id, staff and offhand variations into account).
     */
    public static boolean transportSatisfiedBy(Transport transport, Map<Integer, Integer> playerHas) {
        return transportSatisfiedBy(transport, playerHas, 100);
    }

    /** As above with the charter fare discount ({@code coinPercent}) applied to coin requirements. */
    public static boolean transportSatisfiedBy(Transport transport, Map<Integer, Integer> playerHas, int coinPercent) {
        if (transport.getItemRequirements() == null) return true;
        List<ItemRequirement> equipmentNeeds = null;
        for (var req : transport.getItemRequirements().getRequirements()) {
            int qty = PathfinderConfig.scaledQuantity(req, coinPercent);
            if (qty == 0) {
                if (hasAnyItem(playerHas, req.getItemIds(), 1)) return false;
            }
            else if (!hasAnyItem(playerHas, req.getItemIds(), qty)) {
                if (req.getStaffIds() == null && req.getOffhandIds() == null) return false;
                if (equipmentNeeds == null) equipmentNeeds = new ArrayList<>();
                equipmentNeeds.add(req);
            }
        }
        return equipmentCovers(equipmentNeeds, playerHas);
    }

    /** The runes not supplied loose must fit a single wielded staff and a single equipped tome. */
    public static boolean equipmentCovers(List<ItemRequirement> needs, Map<Integer, Integer> items) {
        if (needs == null) return true;
        for (var req : needs)
            if (!hasAnyItem(items, req.getStaffIds(), 1) && !hasAnyItem(items, req.getOffhandIds(), 1)) return false;
        if (needs.size() <= 1) return true;
        return chooseEquipment(needs, items, null) != null;
    }

    /** Null if no combination works. For a cue prefer the fewest changes, then the fewest items. */
    public static Set<Integer> chooseEquipment(List<ItemRequirement> needs, Map<Integer, Integer> items, Set<Integer> worn) {
        if (needs.isEmpty()) return Set.of();
        IntPredicate held = id -> items.getOrDefault(id, 0) > 0;
        var staves = equipmentChoices(needs, ItemRequirement::getStaffIds, held);
        var offhands = equipmentChoices(needs, ItemRequirement::getOffhandIds, held);
        Set<Integer> best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int staff : staves) {
            nextPair:
            for (int offhand : offhands) {
                for (var req : needs)
                    if (!accepts(req.getStaffIds(), staff) && !accepts(req.getOffhandIds(), offhand)) continue nextPair;
                if (worn == null) return Set.of(); // Route classification needs only the yes/no result.
                int score = equipmentCost(staff, worn) + equipmentCost(offhand, worn);
                if (score >= bestScore) continue;
                bestScore = score;
                best = new LinkedHashSet<>();
                if (staff >= 0) best.add(staff);
                if (offhand >= 0) best.add(offhand);
            }
        }
        return best;
    }

    private static int equipmentCost(int item, Set<Integer> worn) {
        if (item < 0) return 0;
        return worn.contains(item) ? 1 : 4;
    }

    /** The bank slots and quantities this row still needs. Null means the bank cannot supply it. */
    public Map<Integer, Integer> pickupsFor(Transport transport, int coinPercent) {
        return pickupsFor(transport, coinPercent, null);
    }

    private Map<Integer, Integer> pickupsFor(Transport transport, int coinPercent, Map<Integer, Integer> spent) {
        if (transport.getItemRequirements() == null) return Map.of();
        List<ItemRequirement> needs = transport.getItemRequirements().getRequirements();
        IntPredicate available = id -> playerHas.containsKey(id) || bankHas.containsKey(id);
        Set<Integer> staves = equipmentChoices(needs, ItemRequirement::getStaffIds, available);
        Set<Integer> offhands = equipmentChoices(needs, ItemRequirement::getOffhandIds, available);
        Map<Integer, Integer> best = null;
        int leastSpent = Integer.MAX_VALUE;
        // A cast can use one staff and one offhand. Prefer the fewest distinct bank items.
        for (int staff : staves) {
            for (int offhand : offhands) {
                Map<Integer, Integer> used = spent == null ? null : new LinkedHashMap<>();
                Map<Integer, Integer> items = pickupsFor(needs, coinPercent, staff, offhand, used);
                if (items == null) continue;
                if (spent == null && items.isEmpty()) return items;
                int cost = used == null ? 0 : used.values().stream().mapToInt(Integer::intValue).sum();
                if (best == null || items.size() < best.size() || (items.size() == best.size() && cost < leastSpent)) {
                    best = items;
                    leastSpent = cost;
                    if (spent != null) {
                        spent.clear();
                        spent.putAll(used);
                    }
                }
            }
        }
        return best;
    }

    private static Set<Integer> equipmentChoices(List<ItemRequirement> needs, Function<ItemRequirement, int[]> alternatives, IntPredicate available) {
        Set<Integer> choices = new LinkedHashSet<>();
        choices.add(-1); // Loose items can satisfy the row without this equipment slot.
        for (var req : needs) {
            int[] ids = alternatives.apply(req);
            if (ids != null) for (int id : ids) if (available.test(id)) choices.add(id);
        }
        return choices;
    }

    private static boolean accepts(int[] ids, int choice) {
        if (choice >= 0 && ids != null) for (int id : ids) if (id == choice) return true;
        return false;
    }

    private Map<Integer, Integer> pickupsFor(List<ItemRequirement> needs, int coinPercent, int staff, int offhand, Map<Integer, Integer> spent) {
        Map<Integer, Integer> pickups = new LinkedHashMap<>();
        for (var req : needs) {
            int qty = PathfinderConfig.scaledQuantity(req, coinPercent);
            int[] ids = req.getItemIds();
            if (qty == 0) {
                if (hasAnyItem(playerHas, ids, 1)) return null;
                continue;
            }
            boolean useStaff = accepts(req.getStaffIds(), staff), useOffhand = accepts(req.getOffhandIds(), offhand);
            if ((useStaff && playerHas.containsKey(staff)) || (useOffhand && playerHas.containsKey(offhand))) continue;
            int id = bestItem(req, qty, needs, staff, offhand);
            int missing = qty - playerHas.getOrDefault(id, 0);
            if ((useStaff || useOffhand) && (missing > 0 || spent != null)) {
                pickups.put(useStaff ? staff : offhand, 1);
                continue;
            }
            if (id < 0) return null;
            if (missing > 0) {
                int inPouch = pouchRunes.getOrDefault(id, 0);
                if (inPouch > 0) pickups.put(bankPouch, 1);
                if (missing > inPouch) pickups.merge(id, missing - inPouch, Math::max);
            }
            // The same combination runes supply both elements on this cast.
            if (spent != null) spent.merge(id, qty, Math::max);
        }
        return pickups;
    }

    /** Prefer a carried stack, then a combination rune that pays for more of this cast at once. */
    private int bestItem(ItemRequirement requirement, int quantity, List<ItemRequirement> needs, int staff, int offhand) {
        int best = -1, bestOverlap = -1;
        boolean bestCarried = false;
        int[] ids = requirement.getItemIds();
        if (ids == null) return -1;
        for (int id : ids) {
            int missing = quantity - playerHas.getOrDefault(id, 0);
            boolean carried = missing <= 0;
            if (bestCarried && !carried || (long) bankHas.getOrDefault(id, 0) + pouchRunes.getOrDefault(id, 0) < missing) continue;
            int overlap = 0;
            if (ids.length > 1) for (var other : needs) {
                if (other != requirement && accepts(other.getItemIds(), id) && !accepts(other.getStaffIds(), staff)
                    && !accepts(other.getOffhandIds(), offhand)) overlap += Math.min(quantity, other.getQuantity());
            }
            if (best < 0 || carried && !bestCarried || overlap > bestOverlap) {
                best = id;
                bestCarried = carried;
                bestOverlap = overlap;
            }
        }
        return best;
    }

    public boolean canPay(int fare, boolean allowBank) {
        return (long) playerHas.getOrDefault(ItemID.COINS, 0) + (allowBank ? bankHas.getOrDefault(ItemID.COINS, 0) : 0) >= fare;
    }

    /** Debit one spell or fare, keeping reusable gear. A null receipt only checks affordability. */
    public boolean spend(Transport row, boolean allowBank, int coinPercent, Map<Integer, Integer> receipt) {
        Map<Integer, Integer> spent = receipt == null ? null : new LinkedHashMap<>();
        Map<Integer, Integer> needed = pickupsFor(row, coinPercent, spent);
        if (needed == null || (!allowBank && !needed.isEmpty())) return false;
        if (receipt != null) {
            needed.forEach((id, qty) -> {
                bankHas.merge(id, -qty, Integer::sum);
                addCount(playerHas, id, qty);
                receipt.merge(id, qty, Integer::sum);
            });
            if (bankPouch != null && needed.containsKey(bankPouch)) {
                pouchRunes.forEach((id, qty) -> addCount(playerHas, id, qty));
                pouchRunes.clear();
            }
            // The conductor checks the ring, then charges the discounted ticket price.
            if (row.isType(TransportType.MINECART)) spent.remove(ItemID.RING_OF_CHAROS_UNLOCKED);
            spentItems |= !spent.isEmpty();
            spent.forEach((id, qty) -> playerHas.merge(id, -qty, Integer::sum));
        }
        return true;
    }

    public static Map<Integer, Integer> collectPlayerItems(Client client) {
        return collectItems(client, true, true, null, true);
    }

    public static Map<Integer, Integer> collectItems(Client client, boolean inventory, boolean worn, Item[] bank, boolean includePouch) {
        Map<Integer, Integer> totals = new HashMap<>();
        if (inventory) addContainer(totals, client.getItemContainer(InventoryID.INV));
        if (worn) addContainer(totals, client.getItemContainer(InventoryID.WORN));
        addItems(totals, bank);
        if (includePouch && pouchIn(totals) != null) readPouch(client, totals);
        return totals;
    }

    private static void addContainer(Map<Integer, Integer> totals, ItemContainer container) {
        if (container != null) addItems(totals, container.getItems());
    }

    public static void addItems(Map<Integer, Integer> totals, Item[] items) {
        if (items == null) return;
        for (Item item : items)
            if (item != null && item.getId() >= 0 && item.getQuantity() > 0) addCount(totals, item.getId(), item.getQuantity());
    }

    private static void addCount(Map<Integer, Integer> totals, int id, int count) {
        totals.merge(id, count, (a, b) -> (int) Math.min(Integer.MAX_VALUE, (long) a + b));
    }

    private static Integer pouchIn(Map<Integer, Integer> items) {
        for (int id : PathfinderConfig.RUNE_POUCHES) if (items.containsKey(id)) return id;
        return null;
    }

    private static void readPouch(Client client, Map<Integer, Integer> totals) {
        EnumComposition types = client.getEnum(EnumID.RUNEPOUCH_RUNE);
        if (types == null) return;
        for (int[] slot : POUCH_SLOTS) {
            int type = client.getVarbitValue(slot[0]);
            int id = type > 0 ? types.getIntValue(type) : 0;
            int quantity = client.getVarbitValue(slot[1]);
            if (id > 0 && quantity > 0) addCount(totals, id, quantity);
        }
    }
}
