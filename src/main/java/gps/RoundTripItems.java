package gps;

import java.util.*;
import java.util.function.IntUnaryOperator;
import lombok.Getter;
import lombok.EqualsAndHashCode;
import gps.pathfinder.PathStep;
import gps.pathfinder.PathfinderConfig;
import gps.transport.BankPickupRequirements;
import gps.transport.Transport;
import static gps.transport.TransportType.*;
import net.runelite.api.Client;
import net.runelite.api.Item;
import static net.runelite.api.gameval.ItemID.HG_QUETZALWHISTLE_PERFECTED_INFINITE;
import static net.runelite.api.gameval.VarbitID.BOOKOFSCROLLS_WATSON_HIGHBITS;
import static net.runelite.api.gameval.VarbitID.BOOKOFSCROLLS_WATSON_LOWBITS;
import static net.runelite.api.gameval.VarbitID.DESERT_NARDAH_TELEPORT;
import static gps.transport.parser.TsvParser.resourceRows;

/** Supplies for one proposed round trip. Each outbound alternative starts with its own copy. */
@EqualsAndHashCode(of = {"supplies", "heldUses", "bank", "balances", "unmeasuredUsed"})
public final class RoundTripItems {
    private static final Map<Integer, Integer> PER_COPY = new HashMap<>();
    static {
        for (var row : resourceRows("/teleport-charges.tsv"))
            PER_COPY.put(Integer.parseInt(row[0]), Integer.parseInt(row[1]));
    }

    static boolean tracksVarbit(int id) {
        return BankPickupRequirements.pouchVarbit(id) || ScrollBookRows.COUNTERS.contains(id)
            || id == BOOKOFSCROLLS_WATSON_HIGHBITS || id == BOOKOFSCROLLS_WATSON_LOWBITS
            || id == DESERT_NARDAH_TELEPORT || id == 6035 || id == 1574;
    }

    private final Map<Integer, Long> heldUses = new HashMap<>();
    private final Map<Integer, Integer> bank = new HashMap<>();
    private final Set<Integer> unmeasuredUsed = new HashSet<>();
    // Shared in-game counters: Kharedst's books, the Camulet and each destination in the master scroll book.
    private final Map<Integer, Integer> balances = new HashMap<>();
    @Getter private final Set<TeleportMethod> withdrawals = new LinkedHashSet<>();
    private final Map<Integer, Integer> pickups = new LinkedHashMap<>();

    private final BankPickupRequirements supplies;
    private boolean spentCharge;
    private int charterFarePercent = 100;

    boolean spentSupplies() { return spentCharge || supplies.isSpentItems(); }

    public RoundTripItems(Client client, Item[] bankItems, Map<Integer, Integer> checked,
        int charterFarePercent, Map<Integer, Integer> storedLogs) {
        this(BankPickupRequirements.collectPlayerItems(client), bankItems, client::getVarbitValue, client, checked);
        this.charterFarePercent = charterFarePercent;
        // Balloon logs have no other use in this ledger. Storage and inventory jointly fund
        // flights of the matching type before any withdrawal is needed.
        storedLogs.forEach((id, count) -> heldUses.merge(id, count.longValue(), Long::sum));
    }

    public RoundTripItems(Map<Integer, Integer> carried, Item[] bankItems, IntUnaryOperator readVarbit) {
        this(carried, bankItems, readVarbit, null, Map.of());
    }

    private RoundTripItems(Map<Integer, Integer> carried, Item[] bankItems, IntUnaryOperator readVarbit, Client client, Map<Integer, Integer> checked) {
        supplies = new BankPickupRequirements(new HashMap<>(carried), client, bankItems);
        carried.forEach((id, count) -> heldUses.put(id, CheckedCharges.tracked(id) ? (long) checked.getOrDefault(id, 0)
            : (long) count * PER_COPY.getOrDefault(id, 1)));
        BankPickupRequirements.addItems(bank, bankItems);
        bank.keySet().removeIf(CheckedCharges::tracked); // a banked copy has no verified balance
        for (int id : ScrollBookRows.COUNTERS) balances.put(id, readVarbit.applyAsInt(id));
        for (int id : new int[]{6035, 1574}) balances.put(id, readVarbit.applyAsInt(id));
        balances.put(BOOKOFSCROLLS_WATSON_LOWBITS, readVarbit.applyAsInt(BOOKOFSCROLLS_WATSON_HIGHBITS) * 256
            + readVarbit.applyAsInt(BOOKOFSCROLLS_WATSON_LOWBITS));
        if (balances.get(1574) == 7) balances.put(1574, Integer.MAX_VALUE); // unlimited Camulet upgrade
        balances.put(DESERT_NARDAH_TELEPORT, readVarbit.applyAsInt(DESERT_NARDAH_TELEPORT) == 0 ? 1 : 0);
    }

    public RoundTripItems(RoundTripItems source) {
        supplies = new BankPickupRequirements(source.supplies);
        charterFarePercent = source.charterFarePercent;
        spentCharge = source.spentCharge;
        heldUses.putAll(source.heldUses);
        bank.putAll(source.bank);
        unmeasuredUsed.addAll(source.unmeasuredUsed);
        pickups.putAll(source.pickups);
        withdrawals.addAll(source.withdrawals);
        balances.putAll(source.balances);
    }

    Map<Integer, Integer> pickups() { return Collections.unmodifiableMap(pickups); }

    private static boolean device(Transport row) { return row.isType(TELEPORTATION_ITEM) || row.isType(QUETZAL_WHISTLE); }

    private static int[] consumedItems(Transport row) {
        if (row == null) return null;
        var items = row.getItemRequirements();
        boolean consumed = row.isType(HOT_AIR_BALLOON) || device(row) && (row.isConsumable() || row.hasVarbit(1574))
            || row.isType(MINECART) && row.isConsumable();
        return consumed && items != null && items.size() == 1 ? items.getRequirements().get(0).getItemIds() : null;
    }

    private static boolean spell(Transport row) {
        return row != null && row.getType() == TELEPORTATION_SPELL && row.getItemRequirements() != null;
    }

    public static boolean tracks(Transport row) { return category(row) != 0; }

    private int farePercent(Transport row) { return row.getType() == CHARTER_SHIP ? charterFarePercent : 100; }

    private int counter(Transport row) {
        for (var gate : row.getVarRequirements())
            if (gate.isVarbit() && balances.containsKey(gate.getId())) return gate.getId();
        return -1;
    }

    public boolean available(Transport row, boolean atBank) {
        int fare = PathfinderConfig.baseCoinFare(row);
        if (fare > 0 && row.getItemRequirements().size() == 1) return supplies.canPay(PathfinderConfig.scaleCoins(fare, farePercent(row)), atBank);
        if (fare > 0 || spell(row)) return supplies.spend(row, atBank, farePercent(row), null);
        int[] ids = consumedItems(row);
        return ids == null || (balances.getOrDefault(counter(row), 1) > 0 && select(ids, atBank) >= 0);
    }

    /** A bank visit lets the player take supplies for every later step, including the return. */
    TeleportMethod spend(List<PathStep> path) { return spend(path, false); }

    TeleportMethod spend(List<PathStep> path, boolean packed) {
        for (var step : path)
            if (!debit(step.getTransport(), packed || step.isBankVisited())) return step.getTransport().method();
        return null;
    }

    public static int category(Transport row) {
        if (PathfinderConfig.baseCoinFare(row) > 0) return 1;
        if (spell(row)) return 2;
        return consumedItems(row) == null ? 0 : 4;
    }

    public int shortage(List<PathStep> path, boolean packed) {
        RoundTripItems remaining = null;
        for (var step : path) {
            var row = step.getTransport();
            if (!tracks(row)) continue;
            if (remaining == null) remaining = new RoundTripItems(this);
            if (!remaining.debit(row, packed || step.isBankVisited())) return category(row);
        }
        return 0;
    }

    public boolean debit(Transport row, boolean atBank) {
        if (spell(row) || PathfinderConfig.baseCoinFare(row) > 0) {
            Map<Integer, Integer> needed = new LinkedHashMap<>();
            if (!supplies.spend(row, atBank, farePercent(row), needed)) return false;
            if (!needed.isEmpty()) withdrawals.add(row.method());
            needed.forEach((id, qty) -> pickups.merge(id, qty, Integer::sum));
            return true;
        }
        int[] ids = consumedItems(row);
        if (ids == null) return true;
        int key = counter(row);
        int id = select(ids, atBank);
        if (id < 0 || balances.getOrDefault(key, 1) == 0) return false;
        long held = heldUses.getOrDefault(id, 0L);
        if (held == 0) {
            bank.merge(id, -1, Integer::sum);
            pickups.merge(id, 1, Integer::sum);
            withdrawals.add(row.method());
            held = PER_COPY.getOrDefault(id, 1);
        }
        boolean unlimited = id == HG_QUETZALWHISTLE_PERFECTED_INFINITE || balances.getOrDefault(key, 0) == Integer.MAX_VALUE;
        spentCharge |= !unlimited;
        if (key >= 0 || unlimited) {
            if (!unlimited) balances.computeIfPresent(key, (k, left) -> left - 1);
            heldUses.put(id, held); // the book or amulet itself stays in the bag
            return true;
        }
        heldUses.put(id, held - 1);
        // No readable per-copy balance for this device. Avoid promising a second charge.
        if (device(row) && !CheckedCharges.tracked(id) && !PER_COPY.containsKey(id)) for (int variant : ids)
            if (variant != HG_QUETZALWHISTLE_PERFECTED_INFINITE) unmeasuredUsed.add(variant);
        return true;
    }

    private int select(int[] ids, boolean atBank) {
        int pickup = -1;
        for (int id : ids) {
            if (unmeasuredUsed.contains(id)) continue;
            if (heldUses.getOrDefault(id, 0L) > 0) return id;
            if (atBank && bank.getOrDefault(id, 0) > 0 && (pickup < 0 || id == HG_QUETZALWHISTLE_PERFECTED_INFINITE
                    || PER_COPY.getOrDefault(id, 1) > PER_COPY.getOrDefault(pickup, 1))) pickup = id;
        }
        return pickup;
    }
}
