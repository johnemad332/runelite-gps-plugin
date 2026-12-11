package gps.pathfinder;

import static gps.ConfigOverrides.override;
import gps.*;
import java.util.*;
import com.google.common.primitives.Ints;

import lombok.Getter;
import lombok.Setter;
import net.runelite.api.*;
import net.runelite.api.gameval.*;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import gps.leagues.*;
import gps.transport.*;
import gps.transport.parser.*;
import gps.transport.requirement.*;

import static gps.WorldPointUtil.unpackWorldX;
import static gps.WorldPointUtil.unpackWorldY;
import static gps.transport.TransportType.*;
import static gps.MethodAvailability.*;

@SuppressWarnings("SameParameterValue") public class PathfinderConfig {
    public static final List<Integer> RUNE_POUCHES = Arrays.asList(ItemID.BH_RUNE_POUCH, ItemID.BH_RUNE_POUCH_TROUVER,
        ItemID.DIVINE_RUNE_POUCH, ItemID.DIVINE_RUNE_POUCH_TROUVER
    );
    public static final Set<Integer> CURRENCIES = Set.of(
        ItemID.COINS, ItemID.VILLAGE_TRADE_STICKS, ItemID.ECTOTOKEN, ItemID.WARGUILD_TOKENS);

    private final SplitFlagMap mapData;
    private final ThreadLocal<CollisionMap> map;
    /**
     * All transports by origin. The WorldPointUtil.UNDEFINED key is used for transports centered on the player.
     */
    // Flat list of every loaded transport. refreshTransports only ever iterates these (the origin
    // is re-derived from each transport), so the per-origin Set/HashMap/Integer-key map the loader
    // produces is flattened here and not retained (issue #491).
    @Getter private final Transport[] allTransports;
    // Every data-level transport origin tile, availability-ignored: used to snap blocked
    // object-footprint targets (a Quest Helper cave tile) to the object's real entrance side.
    @Getter private final Map<Integer, Integer> housePortals;
    private final Set<Integer> transportOriginTiles;
    private final Map<String, Set<Integer>> allDestinations;
    private final Map<String, Set<Integer>> filteredDestinations;
    /**
     * Per packed tile; only bank.tsv rows with Skills/Quests/Varbits/VarPlayers.
     */
    private final Map<Integer, DestinationRequirements> bankRequirements;
    @Getter private int unitsPerTile = 1;
    private final Client client;
    private final ShortestPathConfig config;
    private final PohFurnitureSettings houseFurniture;
    // Centralized transport type enable/disable config
    private final TransportTypeConfig transportTypeConfig;
    private static final Skill[] SKILLS = Skill.values();
    private final int[] boostedSkillLevelsAndMore = new int[SKILLS.length + 3];
    private final int[] baseLevels = new int[SKILLS.length];
    private static final Set<String> FREE_MINIGAMES = Set.of("Castle Wars Minigame Teleport", "Clan Wars Minigame Teleport",
        "Last Man Standing Minigame Teleport");
    private static final Set<Quest> DREAM_QUESTS = gps.transport.parser.TsvParser.resourceRows("/nightmare-zone-quests.tsv").stream()
        .map(row -> Quest.valueOf(row[0])).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private final Map<Quest, QuestState> questStates = new HashMap<>();
    private final Map<Integer, Integer> varbitValues = new HashMap<>();
    /**
     * Item names for the catalog's detail strings, kept across refreshes (names never change;
     * an empty string marks an id that could not be resolved). Plan step N5: the detail strings
     * asked the client for a definition per requirement per refresh.
     */
    private final Map<Integer, String> itemNames = new HashMap<>();
    private final Map<Integer, Integer> varPlayerValues = new HashMap<>();
    // Not final: parallel-seed copies share the primary planning copy's (already refreshed) instance.
    @Getter private LeagueModeState leagueModeState = new LeagueModeState();
    public ItemContainer bank = null;
    /**
     * Copy of the bank's items captured while the bank interface was open (ItemContainerChanged).
     * The live {@link #bank} container can be emptied by the client once the interface closes, which
     * also empties every reference to it — so bank-aware item checks fall back to this snapshot.
     */
    @Getter private Item[] bankSnapshot = null;
    @Getter @Setter private int fossilUnlocks;
    @Getter @Setter private String confirmedRespawn;
    private String selectedRespawn;
    public Set<String> availableSpiritTrees = null;
    /**
     * Bank tiles the player may use for path banking state (requirements satisfied). Rebuilt in {@link #refresh()}.
     */
    private PrimitiveIntHashMap<Boolean> accessibleBankIndex = new PrimitiveIntHashMap<>(16);
    /**
     * Which transports are available for the current user configuration in the
     * unbanked/banked state.
     * - transportAvailabilityWithoutBank answers the question, which transport can a player take right now?
     * - transportAvailabilityWithBank answers the question, which transports can a player take if they visit a bank?
     */
    private TransportAvailability transportAvailabilityWithoutBank = emptyAvailability();
    private TransportAvailability transportAvailabilityWithBank = emptyAvailability();
    /**
     * Planning copies only: the availability built by the last client-thread {@link #refresh()}
     * with no exclusions and no extras. Since alt-routes exclusions only ever REMOVE entries, a
     * per-search availability is a filtered view of these
     * ({@link #rebuildAvailabilityWithExclusions}) computed off the client thread without
     * re-reading any game state (plan step N3).
     */
    private TransportAvailability baseAvailabilityWithoutBank;
    private TransportAvailability baseAvailabilityWithBank;
    /**
     * Planning copies only: a content fingerprint of the usable transports admitted by the last
     * {@link #refresh()} (both bank states, with the destination each row resolved to). Two
     * refreshes that admit the same rows produce the same value, so a consumer of the availability
     * can tell "nothing changed" from a fresh object (plan step N4: the distance field is reused
     * across generations with the same inputs).
     */
    @Getter private long usableFingerprint;
    /**
     * Planning copies: every method-type transport that structurally exists in the world (independent of
     * item possession, character unlocks, config toggles and the user's own exclusions), mapped to
     * whether the player can use it right now and, if not, why. Built during the last client-thread
     * {@link #refresh()}; drives the panel's full teleport-method catalog and its per-method availability
     * markers in every mode. Insertion-ordered so the catalog keeps a stable order.
     */
    @Getter private Map<TeleportMethod, MethodAvailability> methodAvailability = Collections.emptyMap();
    /**
     * The specific missing unlock behind each unavailable catalog method ("Requires 60 Mining",
     * "Requires quest: Enlightened Journey", "Missing item: Willow logs"), for the panel's status
     * tooltips. Computed on the client thread alongside {@link #methodAvailability}; a method with
     * no entry has nothing more specific to say than its status.
     */
    @Getter private Map<TeleportMethod, String> methodAvailabilityDetail = Collections.emptyMap();
    /**
     * Reference that points to either allDestinations or filteredDestinations
     */
    private Map<String, Set<Integer>> destinations;
    @Getter private long calculationCutoffMillis;
    @Getter private boolean avoidWilderness;
    // When on, the travel menu gates farmable trees. When off, all five patches are assumed grown.
    private boolean spiritTreeSmartMode;
    // POH-specific settings (not tied to a single TransportType)
    private boolean usePohFairyRing, usePohSpiritTree, usePohMountedItems, usePoh, useSailing, usePohObelisk, includeBankPath;
    private Set<PohMount> builtMounts = Set.of();
    private JewelleryBoxTier pohJewelleryBoxTier;
    // The house scan's portal chamber portals by object id (null: never scanned), and whether a
    // portal nexus stands there (its teleports come from the nexus slot varbits on its own rows).
    private Set<Integer> pohBuiltPortals;
    private HostedHouse hosted = HostedHouse.OFF;

    public boolean setHostedVisit(HostedHouse next) {
        if (hosted.equals(next)) return false;
        hosted = next;
        return true;
    }
    private boolean pohNexus;
    private Map<Integer, String> pohPortalNames;
    private int costConsumableTeleportationItems;
    private int currencyThreshold;
    // Charter fares: Cabin Fever halves every crew's price and the Ring of charos (a) halves
    // again (they stack to a quarter). Rows carry the BASE fare; possession checks, bank
    // pickups and the "N gp fare" label all scale by this (capture 20260907-114507: the crew
    // charged half the row). 100 = no discount.
    @Getter private int charterFarePercent = 100;
    private boolean lassarRingNeedsSpace;


    /** The percentage of a transport's listed coin fare the player actually pays (100 unless charter). */
    public int farePercent(Transport transport) {
        return transport != null && CHARTER_SHIP.equals(transport.getType()) ? charterFarePercent : 100;
    }

    /** The coin fare a transport actually charges: its listed COINS requirement scaled by farePercent. */
    public int effectiveCoinFare(Transport transport) {
        return scaleCoins(baseCoinFare(transport), farePercent(transport));
    }

    public static int baseCoinFare(Transport transport) {
        if (transport == null || transport.getItemRequirements() == null) return 0;
        for (var requirement : transport.getItemRequirements().getRequirements()) {
            if (requiresCoins(requirement)) return requirement.getQuantity();
        }
        return 0;
    }

    public static int scaleCoins(int coins, int percent) {
        return coins <= 0 || percent >= 100 || percent <= 0 ? coins : Math.max(1, coins * percent / 100);
    }

    /** A requirement's quantity with the coin discount applied when it is a coin requirement. */
    public static int scaledQuantity(ItemRequirement requirement, int coinPercent) {
        int quantity = requirement.getQuantity();
        return coinPercent < 100 && quantity > 0 && requiresCoins(requirement) ? scaleCoins(quantity, coinPercent) : quantity;
    }

    private static boolean requiresCoins(ItemRequirement requirement) {
        int[] ids = requirement.getItemIds();
        return ids != null && Ints.contains(ids, ItemID.COINS);
    }
    // Balloon log storage (chat-parsed, config-persisted): item id -> stored count. A balloon
    // flight's log requirement is satisfiable from this storage as well as from the inventory.
    @Setter private Map<Integer, Integer> balloonStoredLogs = Map.of();
    private boolean balloonSmartMode;
    // An axe stored at a canoe station (any station, shared by all; chat-tracked or set by hand) paddles
    // without one on the player (see CanoeAxeStorage).
    @Getter private boolean canoeAxeStored;
    /** This pass's fairy ring staff (see BankPickupRequirements.fairyRingStaves); null when the diary waives it. */
    private TransportItems ringStaff;
    /**
     * Extra search cost (in tiles) charged once when a path first detours through a bank to withdraw a
     * teleport item, so the pathfinder only banks when it saves more than this many tiles overall.
     * Applies wherever bank routing is enabled ({@link #isBankPathEnabled()}).
     */
    @Getter private int bankPickupCost;
    /**
     * Floor for a non-negative bank pickup cost: one game tick. Entering the banked state is a
     * same-tile edge on every bank tile a path crosses; at a cost of 0 it TIES with staying
     * un-banked and the tie can land on the banked side — a bank stop the route never needed,
     * which the overlay then reads as a withdrawal (issues #20 / #7). A tick is below any real
     * withdraw and only settles the tie. A negative cost is the user asking to favour banking
     * and is left alone.
     */
    public static final int MIN_BANK_PICKUP_COST = CostUnits.fromTicks(1);
    /** Whether the player is aboard their boat (SAILING_BOARDED_BOAT, read at refresh). */
    @Getter private boolean isOnSailingBoat;

    /** Packed mooring land tiles where an owned boat is moored (SAILING_BOAT_N_PORT, read
     * at refresh), mapped to the best teleport focus installed on a boat at that berth. */
    private Map<Integer, Integer> boatFocusByMooring = Map.of();
    /** Any owned boat seen this refresh. */
    private boolean boatSeen;
    /** Whether boat varbits have actually been read (logged in): only then does "no owned
     * boat" MEAN no boat — sailing is on by default, so a boatless account must get no
     * boarding legs rather than a permissive stand-down. Unread (logged out, bare test
     * configs) stays permissive: no data beats wrong data. */
    private boolean boatStateFresh;
    /** Summon Boat assumed available: the toggle, and (outside planning mode) its real
     * requirements — 56 Magic and Pandemonium. With it, any mooring can host an embark. */
    private boolean assumeSummonBoat;

    /** The moorings that may host an embark under the boat-location gate, or empty when the
     * gate stands down (summon assumed, or no boat seen) — leg synthesis must offer these. */
    public Set<Integer> gatedBoatMoorings() { return assumeSummonBoat ? Set.of() : boatFocusByMooring.keySet(); }

    private void refreshBoatLocations() {
        boatFocusByMooring = new HashMap<>();
        boatSeen = false;
        for (var boat : SailingPorts.BoatSlot.ALL) {
            if (!boat.owned(client)) continue;
            boatSeen = true;
            int focus = boat.focus(client);
            for (int tile : SailingPorts.portMoorings(boat.port(client))) boatFocusByMooring.merge(tile, focus, Math::max);
        }
        boatStateFresh = true;
        // The toggle plus the spell's real requirements; the "All" family needs no term
        // here — the gate is possession-class and bypassItemPossession covers it there.
        assumeSummonBoat = boatSeen && config.sailingAssumeSummon() && boostedSkillLevelsAndMore[Skill.MAGIC.ordinal()] >= 56
            && questFinished(Quest.PANDEMONIUM);
    }

    /**
     * With boat abandonment forbidden, WATER nodes must not expand global teleports — you
     * cannot cast away from the helm — but LAND nodes may: disembark first, then teleport.
     * The earlier config-wide teleport kill made every post-landing continuation walk-only
     * (field capture 20260731-134750: 'very inefficient path after getting back to port').
     */
    public boolean teleportsBlockedAt(int packed) {
        return isOnSailingBoat && (!config.sailingTeleportAbandon() || portPromiseSearch) && SailingSea.isSailable(packed);
    }

    /**
     * Per-search override: the nearest-port promise seed wants "dock first, then anything" —
     * teleports suppressed at the water start ONLY, exactly like abandon-off, regardless of
     * the abandon toggle. Without it the promise seed had to exclude every teleport seed
     * outright and could not afford the walk-only continuation (the service test's finding).
     */
    public boolean portPromiseSearch;
    /**
     * Alternative-routes "planning" mode. When true the per-player possession/unlock gates (transport
     * type toggles, item/rune/level/quest/var requirements, jewellery-box tier) are bypassed so the
     * search offers every teleport that exists in the game, regardless of whether the player can use
     * it right now. Structural world rules (sailing, POH master switch, league regions, POH variants,
     * planted spirit trees) still apply. Used by the alternative-routes service, never by the main path.
     */
    private boolean planningMode = false;
    /**
     * Alternative-routes "All" family: bypass item possession and the config-preference gates (type
     * toggles, consumable rules, jewellery tier) while still respecting character unlocks (skills,
     * quests, varbits) unless {@link #planningMode} is also set. Both "All" variants set this; only
     * "Everything" also sets {@code planningMode}.
     */
    private boolean bypassItemPossession = false;
    /**
     * True on the alternative-routes planning copy (not the main path config). Gates the per-mode
     * item/bank overrides applied in {@link #refresh()}.
     */
    private boolean planningCopy = false;
    /**
     * On planning copies: the main config this copy was created from. Used to fall back to the bank
     * container the main config captured from ItemContainerChanged events, since
     * {@code client.getItemContainer(BANK)} can return null once the bank interface is closed.
     */
    private PathfinderConfig planningSource;
    @Getter private RoundTripItems roundTripItems;
    @Setter private Map<Integer, Integer> checkedCharges = Map.of();

    /** Captured alongside the owned-mode refresh, on the client thread. */
    public void snapshotRoundTripItems() {
        roundTripItems = playerSupplies(includeBankPath ? resolveBankItems() : null);
    }

    public RoundTripItems playerSupplies(Item[] bankItems) {
        return new RoundTripItems(client, bankItems, checkedCharges, charterFarePercent, balloonSmartMode ? balloonStoredLogs : Map.of());
    }

    @Getter private TravelCooldowns outwardCooldowns;
    private RoundTripItems returnItems;

    boolean localReturnBlocked(Transport row, boolean bank) {
        return returnItems != null && !returnItems.available(row, bank || itemsPacked);
    }

    public PathfinderConfig forReturn(RoundTripItems remaining, TravelCooldowns cooldowns) {
        PathfinderConfig copy = copyForParallelSearch();
        copy.roundTripItems = remaining;
        copy.outwardCooldowns = cooldowns;
        if (remaining != null) {
            copy.returnItems = remaining;
            copy.transportAvailabilityWithoutBank = transportAvailabilityWithoutBank.withRemainingItems(remaining, false);
            copy.transportAvailabilityWithBank = transportAvailabilityWithBank.withRemainingItems(remaining, true);
        }
        return copy;
    }
    /**
     * Alternative-routes "owned with bank" mode: when true (and possession is not bypassed), the
     * planning copy offers teleport items in the bank and routes through a bank to pick them up.
     */
    private boolean considerBank = false;
    @Getter @Setter private boolean itemsPacked;
    /**
     * Teleport methods the user has switched off in the alternative-routes panel; excluded from the
     * next search so a different method is forced.
     */
    private Set<TeleportMethod> excludedMethods = Collections.emptySet();

    public PathfinderConfig(Client client, ShortestPathConfig config) {
        this(client, config, new PohFurnitureSettings(config, null));
    }

    public PathfinderConfig(Client client, ShortestPathConfig config, PohFurnitureSettings houseFurniture) {
        this(client, config, houseFurniture, SplitFlagMap.fromResources(), loadTransports(), Destination.loadAllFromResources(),
            null, Destination.loadBankRequirementsFromResources());
    }

    static Map<Integer, Set<Transport>> loadTransports() {
        var transports = TransportLoader.loadAllFromResources();
        remapPohDestinations(transports);
        return transports;
    }

    protected PathfinderConfig(Client client, ShortestPathConfig config, SplitFlagMap mapData, Map<Integer, Set<Transport>> transports,
        Map<String, Set<Integer>> destinations, Map<String, Set<Integer>> filtered, Map<Integer, DestinationRequirements> banks) {
        this(client, config, new PohFurnitureSettings(config, null), mapData, transports, destinations, filtered, banks);
    }

    private PathfinderConfig(Client client, ShortestPathConfig config, PohFurnitureSettings houseFurniture, SplitFlagMap mapData,
        Map<Integer, Set<Transport>> allTransports, Map<String, Set<Integer>> allDestinations,
        Map<String, Set<Integer>> filteredDestinations, Map<Integer, DestinationRequirements> bankRequirements) {
        this.houseFurniture = houseFurniture;
        this.client = client;
        this.config = config;
        this.transportTypeConfig = new TransportTypeConfig(config);
        this.mapData = mapData;
        this.map = ThreadLocal.withInitial(() -> new CollisionMap(this.mapData));
        this.allTransports = flatten(allTransports);
        var portals = new HashMap<Integer, Integer>();
        var origins = new HashSet<Integer>();
        for (var transport : this.allTransports) {
            if (transport.getOrigin() != Transport.UNDEFINED_ORIGIN) origins.add(transport.getOrigin());
            if (transport.isType(TELEPORTATION_PORTAL) && transport.getDestination() == PlayerOwnedHouse.LANDING && transport.objectId() != null)
                portals.put(transport.objectId(), transport.getOrigin());
        }
        this.housePortals = Collections.unmodifiableMap(portals);
        this.transportOriginTiles = Collections.unmodifiableSet(origins);
        this.allDestinations = allDestinations;
        this.filteredDestinations = filteredDestinations == null ? filterDestinations(allDestinations) : filteredDestinations;
        this.destinations = allDestinations;
        this.bankRequirements = bankRequirements;
    }

    /**
     * Builds a second config that shares this one's heavy immutable data (collision map, loaded
     * transports, destinations, bank requirements) so the alternative-routes service can run its own
     * searches without reloading the ~20 MB collision map or re-parsing the transport data. The copy
     * keeps its own mutable availability/state, so its {@link #refresh()} passes never disturb the
     * main path's config.
     */
    protected PathfinderConfig(PathfinderConfig source) {
        this.client = source.client;
        this.houseLayout = source.houseLayout;
        this.config = source.config;
        this.houseFurniture = source.houseFurniture;
        copyDiscoveries(source);
        balloonSmartMode = source.balloonSmartMode;
        this.transportTypeConfig = new TransportTypeConfig(source.transportTypeConfig);
        this.mapData = source.mapData;
        this.map = ThreadLocal.withInitial(() -> new CollisionMap(this.mapData));
        this.allTransports = source.allTransports;
        this.pohPortalNames = source.pohPortalNames;
        this.housePortals = source.housePortals;
        this.transportOriginTiles = source.transportOriginTiles;
        this.allDestinations = source.allDestinations;
        this.filteredDestinations = source.filteredDestinations;
        this.destinations = source.allDestinations;
        this.bankRequirements = source.bankRequirements;
    }

    /**
     * A planning-mode sibling of this config for the alternative-routes feature (see {@link #planningMode}).
     */
    public PathfinderConfig copyForPlanning() {
        PathfinderConfig copy = newPlanningCopy();
        copy.planningCopy = true;
        copy.planningMode = true;
        copy.bypassItemPossession = true;
        copy.planningSource = this;
        return copy;
    }

    /**
     * The copy allocation used by {@link #copyForPlanning()}; overridable so test subclasses can keep
     * their quest/varbit bypasses on the planning copy.
     */
    protected PathfinderConfig newPlanningCopy() { return new PathfinderConfig(this); }

    /**
     * A sibling of this (already refreshed) planning copy for a parallel seed-search worker: shares
     * the immutable data plus every piece of refresh-derived state a search reads, so the worker can
     * {@link #rebuildAvailabilityWithExclusions rebuild} and search without any client-thread work.
     * The searcher-visible mutable state (transport availability) is per-copy, and the collision map
     * is per-thread, so concurrent searches don't interfere.
     */
    public PathfinderConfig copyForParallelSearch() {
        PathfinderConfig copy = newPlanningCopy();
        copy.planningCopy = true;
        copy.planningMode = planningMode;
        copy.bypassItemPossession = bypassItemPossession;
        copy.considerBank = considerBank;
        copy.itemsPacked = itemsPacked;
        copy.roundTripItems = roundTripItems;
        copy.outwardCooldowns = outwardCooldowns;
        copy.excludedMethods = excludedMethods;
        // Boat-location state rides along: inner per-search copies never re-read varbits.
        copy.boatSeen = boatSeen;
        copy.boatStateFresh = boatStateFresh;
        copy.boatFocusByMooring = boatFocusByMooring;
        copy.assumeSummonBoat = assumeSummonBoat;
        // Search-time state derived by the last refresh() of this config.
        copy.calculationCutoffMillis = calculationCutoffMillis;
        copy.avoidWilderness = avoidWilderness;
        copy.unitsPerTile = unitsPerTile;
        copy.spiritTreeSmartMode = spiritTreeSmartMode;
        copy.extraTransports = extraTransports;
        copy.houseApproaches = houseApproaches;
        // Refresh-derived master gate: without this, every parallel copy rebuilt WITHOUT
        // sailing — seeds and the walk search silently lost all sea edges (extras AND static
        // rows) and blind-exhausted 1.2M nodes per search on water pins.
        copy.useSailing = useSailing;
        copy.isOnSailingBoat = isOnSailingBoat;
        copy.includeBankPath = includeBankPath;
        copy.accessibleBankIndex = accessibleBankIndex;
        copy.destinations = destinations;
        copy.leagueModeState = leagueModeState;
        copy.costConsumableTeleportationItems = costConsumableTeleportationItems;
        copy.currencyThreshold = currencyThreshold;
        copy.charterFarePercent = charterFarePercent;
        copy.lassarRingNeedsSpace = lassarRingNeedsSpace;
        copy.canoeAxeStored = canoeAxeStored;
        copy.ringStaff = ringStaff;
        copy.bankPickupCost = bankPickupCost;
        copy.bank = bank;
        copy.bankSnapshot = bankSnapshot;
        copy.planningSource = planningSource;
        // Base availability lists (rebuild inputs) and the current availability as a starting point.
        copy.baseAvailabilityWithoutBank = baseAvailabilityWithoutBank;
        copy.baseAvailabilityWithBank = baseAvailabilityWithBank;
        copy.transportAvailabilityWithoutBank = transportAvailabilityWithoutBank;
        copy.transportAvailabilityWithBank = transportAvailabilityWithBank;
        // The type config was copied by value in the constructor (states as refreshed and adjusted).
        // Unlock state the extras gate reads (skills), and the catalog views (plan step N8: the
        // ParallelCopyFidelityTest audit found these missing).
        System.arraycopy(baseLevels, 0, copy.baseLevels, 0, baseLevels.length);
        System.arraycopy(boostedSkillLevelsAndMore, 0, copy.boostedSkillLevelsAndMore, 0, boostedSkillLevelsAndMore.length);
        copy.usableFingerprint = usableFingerprint;
        copy.methodAvailability = methodAvailability;
        copy.methodAvailabilityDetail = methodAvailabilityDetail;
        return copy;
    }

    /**
     * Captures a copy of the bank's items; called from ItemContainerChanged while the bank is open,
     * when the contents are guaranteed present.
     */
    public void setBankSnapshot(Item[] items) {
        if (items != null) this.bankSnapshot = items.clone();
    }

    /** The captured bank snapshot, for persisting it across sessions. Null if never seen. */

    /**
     * Forgets everything known about the bank — the live container reference and the snapshot.
     * Called at logout so a different character logging in doesn't inherit this one's bank.
     */
    public void clearBank() {
        bank = null;
        bankSnapshot = null;
    }

    /**
     * The bank items to use for bank-aware checks: the live container while it has contents, else the
     * snapshot captured while the bank was open (this config's own, or the main config's for planning
     * copies). Null when the bank has never been seen this session.
     */
    private Item[] resolveBankItems() {
        Item[] live = (bank != null) ? bank.getItems() : null;
        if (live != null && live.length > 0) return live;
        if (bankSnapshot != null) return bankSnapshot;
        return (planningSource != null) ? planningSource.resolveBankItems() : live;
    }

    public void setExcludedMethods(Set<TeleportMethod> excludedMethods) {
        this.excludedMethods = (excludedMethods == null || excludedMethods.isEmpty())
            ? Collections.emptySet() : new HashSet<>(excludedMethods);
    }

    /**
     * For the planning copy: whether to also consider teleport items in the bank (routing through a
     * bank to pick them up). Ignored in full planning mode, which offers everything anyway.
     */
    public void setConsiderBank(boolean considerBank) { this.considerBank = considerBank; }

    /**
     * Toggles whether this (planning) config bypasses character unlocks as well ({@code true} = the
     * "Everything" variant) or respects them. Takes effect on the next {@link #refresh()}.
     */
    public void setPlanningMode(boolean planningMode) { this.planningMode = planningMode; roundTripItems = null; }

    /**
     * Toggles whether item possession (and config-preference gates) are bypassed — the "All" family.
     * Takes effect on the next {@link #refresh()}.
     */
    public void setBypassItemPossession(boolean bypassItemPossession) {
        this.bypassItemPossession = bypassItemPossession;
    }

    /**
     * Pure combat-level formula, extracted for testability.
     */
    static int computeCombatLevel(int attack, int strength, int defence, int hitpoints, int magic, int ranged, int prayer) {
        int base = defence + hitpoints + Math.floorDiv(prayer, 2);
        int casterOrRanger = 3 * Math.floorDiv(Math.max(magic, ranged), 2);
        return (int) Math.floor(0.25 * base + 13 * Math.max(attack + strength, casterOrRanger) / 40.0);
    }

    private static final Map<String, net.runelite.api.coords.WorldArea> PATCHES =
        TsvParser.resourceIndex("/spirit-tree-patches.tsv", WorldPointUtil::surfaceArea);
    /** The farmable spirit-tree patch locations, in menu order. */
    public static final List<String> FARMABLE_SPIRIT_TREES = List.copyOf(PATCHES.keySet());

    static String getPlantedSpiritTreeName(int x, int y) {
        int tile = WorldPointUtil.packWorldPoint(x, y, 0);
        for (var patch : PATCHES.entrySet()) if (WorldPointUtil.distanceToArea2D(tile, patch.getValue()) == 0) return patch.getKey();
        return null;
    }

    /** Whether any transport leaves this tile, irrespective of its current availability. */
    public boolean isTransportOrigin(int packed) { return transportOriginTiles.contains(packed); }

    public CollisionMap getMap() { return map.get(); }

    /**
     * WARNING: This method collapses the banked/unbanked transport distinction into a single view.
     * <p>
     * It exists only for legacy display-oriented callers such as overlays which want a coarse
     * "currently relevant" set of transports to render. It must not be used for path-state-sensitive
     * logic, because transport availability now depends on whether a path has visited a bank.
     * <p>
     * Use {@link #getTransportAvailability(boolean)}, {@link #getTransportsPacked(boolean)}, or
     * {@link #getUsableTeleports(boolean)} for pathfinding and path analysis code.
     */
    public PrimitiveIntHashMap<Transport[]> getTransports() {
        return getTransportAvailability(includeBankPath).getDisplayTransports();
    }

    public PrimitiveIntHashMap<Transport[]> getTransportsPacked(boolean bankVisited) {
        return getTransportAvailability(bankVisited || itemsPacked).getTransportsPacked();
    }

    public Transport[] getUsableTeleports(boolean bankVisited) {
        return getTransportAvailability(bankVisited || itemsPacked).getUsableTeleports();
    }

    /**
     * Every LOADED transport on origin -> destination, unfiltered by availability — for
     * labeling an edge the shown route has already committed to (fares). Availability
     * filters by what the player can use right now, so a row whose fare sits in the BANK
     * dropped out exactly when a via-bank route was about to spend it, and the step lost
     * its label (capture 205518: a fare-less 'Ship to Brimhaven' on a withdraw route).
     */
    public List<Transport> transportsOnEdge(int originPacked, int destinationPacked) {
        List<Transport> matches = new ArrayList<>();
        for (var transport : allTransports) {
            if (transport.getOrigin() == originPacked && transport.getDestination() == destinationPacked)
                matches.add(transport);
        }
        return matches;
    }

    /** The committed-edge lookup's teleport twin: origin-less rows landing on the
     * destination whose display matches the route's method — same unfiltered rationale
     * as {@link #transportsOnEdge}. */
    public List<Transport> teleportsOnEdge(int destinationPacked, String displayInfo) {
        if (displayInfo == null) return new ArrayList<>();
        List<Transport> matches = transportsOnEdge(Transport.UNDEFINED_ORIGIN, destinationPacked);
        matches.removeIf(row -> !displayInfo.equals(row.getDisplayInfo()));
        return matches;
    }

    /**
     * The full teleport-method catalog: every distinct travel method (teleports + networks, never plain
     * walking connectors) that structurally exists in the world, regardless of whether the current mode
     * can route through it. Mode-independent, so flipping between Owned/All keeps the same catalog; each
     * entry's usability is reported separately by {@link #getMethodAvailability()}. Built during the last
     * client-thread {@link #refresh()} on a planning copy.
     */
    public Set<TeleportMethod> getMethodCatalog() { return new LinkedHashSet<>(methodAvailability.keySet()); }

    private static TransportAvailability emptyAvailability() { return new TransportAvailability.Builder(0).build(); }

    public TransportAvailability getTransportAvailability(boolean bankVisited) {
        return bankVisited ? transportAvailabilityWithBank : transportAvailabilityWithoutBank;
    }

    public boolean isBankPathEnabled() { return includeBankPath && !itemsPacked; }

    public boolean hasDestination(String destinationType) { return destinations.containsKey(destinationType); }

    public Set<Integer> getDestinations(String destinationType) { return destinations.get(destinationType); }

    /**
     * Whether standing on this tile may flip the path into {@code bankVisited} (inventory-from-bank) state.
     */
    public boolean bankAccessible(int packedPosition) { return accessibleBankIndex.get(packedPosition) != null; }

    /** House visits and item confirmations can arrive after the planning copy is created. */
    private void copyDiscoveries(PathfinderConfig source) {
        checkedCharges = source.checkedCharges;
        balloonStoredLogs = source.balloonStoredLogs;
        fossilUnlocks = source.fossilUnlocks;
        confirmedRespawn = source.confirmedRespawn;
        selectedRespawn = source.selectedRespawn;
        pohBuiltPortals = source.pohBuiltPortals;
        pohNexus = source.pohNexus;
        hosted = source.hosted;
    }

    private HouseApproach houseLayout = new HouseApproach();
    private Map<Integer, Integer> houseApproaches = Map.of();

    public int houseApproachCost(Transport exit) {
        return houseApproaches.isEmpty() ? 0 : getUnitsPerTile() * HouseApproach.tiles(houseApproaches, exit, getPohPortalNames());
    }

    public void refresh() {
        houseApproaches = houseLayout.snapshot(client);
        if (planningSource != null) copyDiscoveries(planningSource);
        calculationCutoffMillis = (long) config.calculationCutoff() * Constants.GAME_TICK_LENGTH;
        avoidWilderness = override("avoidWilderness", config.avoidWilderness());
        usePoh = override("usePoh", config.usePoh());
        useSailing = override("useSailing", config.useSailing());
        // Read before refreshTransports() below — worldLock() gates farmable spirit
        // trees on it.
        spiritTreeSmartMode = override("spiritTreeSmartMode", config.spiritTreeSmartMode());
        leagueModeState.refresh(client);

        // Refresh transport type enabled states
        transportTypeConfig.refresh();
        // POH-specific settings
        usePohFairyRing = override("usePohFairyRing", houseFurniture.fairyRing());
        usePohSpiritTree = override("usePohSpiritTree", houseFurniture.spiritTree());
        usePohMountedItems = override("usePohMountedItems", config.usePohMountedItems());
        builtMounts = houseFurniture.enabledMounts();
        usePohObelisk = override("usePohObelisk", houseFurniture.obelisk());
        pohJewelleryBoxTier = override("pohJewelleryBoxTier", houseFurniture.jewelleryBoxTier());

        // Other settings (useTeleportationItems is now managed by transportTypeConfig)
        currencyThreshold = override("currencyThreshold", config.currencyThreshold());
        includeBankPath = override("includeBankPath", config.includeBankPath());

        // Note: Transport type costs are now managed by transportTypeConfig.getCost()
        costConsumableTeleportationItems = override("costConsumableTeleportationItems", config.costConsumableTeleportationItems());
        int configuredBankPickup = override("costBankPickup", config.costBankPickup());
        bankPickupCost = configuredBankPickup < 0 ? configuredBankPickup : Math.max(MIN_BANK_PICKUP_COST, configuredBankPickup);

        // Balloon log storage counts (chat-parsed by the plugin; see BalloonLogStorage). Outside
        // smart mode the storage is not tracked, so flights fall back to inventory checks only.
        canoeAxeStored = override("canoeAxeStored", config.canoeAxeStored());
        balloonSmartMode = config.balloonSmartMode();

        // Alternative-routes "Owned" family: restrict teleport items to what the player possesses —
        // inventory + equipment only, or additionally the bank (routing through a bank to pick items
        // up). The "All" family bypasses possession via bypassItemPossession/planningMode instead.
        if (planningCopy && !bypassItemPossession) {
            includeBankPath = considerBank;
            transportTypeConfig.setTeleportationItemSetting(considerBank ? TeleportationItem.INVENTORY_AND_BANK : TeleportationItem.INVENTORY);
        }

        if (GameState.LOGGED_IN.equals(client.getGameState())) {
            unitsPerTile = client.getLocalPlayer() != null && (client.getVarpValue(VarPlayerID.OPTION_RUN) == 0
                || client.getEnergy() <= 0) ? 2 : 1;
            isOnSailingBoat = client.getVarbitValue(VarbitID.SAILING_BOARDED_BOAT) != 0;

            int farePercent = 100;
            if (questFinished(Quest.CABIN_FEVER)) farePercent /= 2;
            ItemContainer worn = client.getItemContainer(InventoryID.WORN);
            lassarRingNeedsSpace = RoutingItemDependencies.lassarRingNeedsSpace(client.getItemContainer(InventoryID.INV), worn);
            if (worn != null && worn.contains(ItemID.RING_OF_CHAROS_UNLOCKED)) farePercent /= 2;
            charterFarePercent = farePercent;

            int i = 0;
            for (; i < SKILLS.length; i++) {
                boostedSkillLevelsAndMore[i] = client.getBoostedSkillLevel(SKILLS[i]);
                baseLevels[i] = client.getRealSkillLevel(SKILLS[i]);
            }
            boostedSkillLevelsAndMore[i++] = client.getTotalLevel(); // skill total level
            boostedSkillLevelsAndMore[i++] = getCombatLevel(); // combat level
            boostedSkillLevelsAndMore[i] = client.getVarpValue(VarPlayerID.QP); // quest points

            refreshBoatLocations();
            refreshTransports();
        }

        refreshDestinations();
        rebuildAccessibleBankTiles();
        // The pass is over: later possession checks read the live containers again.
        refreshPassActive = false;
        itemSnapshots.clear();
    }

    private void refreshDestinations() { destinations = avoidWilderness ? filteredDestinations : allDestinations; }

    private void rebuildAccessibleBankTiles() {
        Set<Integer> tiles = destinations.getOrDefault("bank", Set.of());
        var index = new PrimitiveIntHashMap<Boolean>(Math.max(16, tiles.size() * 2));
        boolean loggedIn = GameState.LOGGED_IN.equals(client.getGameState());
        for (int tile : tiles) {
            if (!loggedIn || satisfiesBankDestinationRequirements(tile)) index.put(tile, true);
        }
        accessibleBankIndex = index;
    }

    /**
     * Quest/skill/var gates for bank tiles (not used for transport overlays).
     */
    private boolean satisfiesBankDestinationRequirements(int tile) {
        DestinationRequirements dr = bankRequirements.get(tile);
        if (dr == null || dr.isEmpty()) return true;
        if (nextMissingLevel(dr.getSkillLevels(), 0, false, false) >= 0) return false;
        for (var quest : dr.getQuests()) {
            if (!questFinished(quest)) return false;
        }
        for (var req : dr.getVarbits()) {
            if (!req.checkWith(client::getVarbitValue)) return false;
            // Without their seal, Lunar diplomats can bank only at Jack's eastern booth after Dream Mentor,
            // or at any booth once they have claimed the elite Fremennik reward.
            if (req.getId() == VarbitID.LUNAR_QUEST_MAIN && varbitValue(VarbitID.FREMENNIK_ELITE_REWARD) == 0
                && !itemSnapshot(ItemSource.CARRIED).containsKey(ItemID.LUNAR_SEAL_OF_PASSAGE)
                && !(tile == WorldPointUtil.packWorldPoint(2099, 3919, 0) && questFinished(Quest.DREAM_MENTOR))) return false;
        }
        for (var req : dr.getVarPlayers()) {
            if (!req.checkWith(client::getVarpValue)) return false;
        }
        return true;
    }

    /** Removes known unusable booths while retaining additional amenity-only bank sites. */
    public void filterInaccessibleBanks(Set<Integer> sites) {
        sites.removeIf(tile -> bankRequirements.containsKey(tile) && !bankAccessible(tile));
    }

    /**
     * Changes to the config might have invalidated some locations, e.g. those in the wilderness
     */
    public void filterLocations(Set<Integer> locations) {
        if (avoidWilderness && locations.stream().anyMatch(tile -> !WildernessChecker.isInWilderness(tile)))
            locations.removeIf(WildernessChecker::isInWilderness);
    }

    /**
     * Returns the user-configured additional cost for a given transport, including — for types
     * that share destinations with a partner type (the quetzal whistle) — the type's differential
     * modifier as a REAL cost. It used to be a priority-queue-ordering-only term, but any term in
     * the ordering key that is not part of the true cost breaks the search's first-settle-is-optimal
     * invariant (a cheaper arrival at a shared destination could lose the settle race to a costlier
     * competitor and be discarded). As real cost it expresses the same intent — the whistle must
     * save more than the modifier to justify a charge — and the config text always promised it
     * ("modifier added to the route's cost").
     */
    public int getAdditionalTransportCost(Transport transport) {
        TransportType type = transport.getType();
        if (transport.isConsumable() && type == TELEPORTATION_ITEM) return costConsumableTeleportationItems;
        var differential = type.differentialCostFunction();
        int cost = transportTypeConfig.getCost(type) + (differential == null ? 0 : differential.apply(config));
        return cost + (transport.isConsumable() && type == QUETZAL_WHISTLE ? costConsumableTeleportationItems : 0);
    }

    static Map<String, Set<Integer>> filterDestinations(Map<String, Set<Integer>> allDestinations) {
        Map<String, Set<Integer>> safe = new HashMap<>();
        allDestinations.forEach((type, tiles) -> {
            var outside = new HashSet<>(tiles);
            outside.removeIf(WildernessChecker::isInWilderness);
            if (!outside.isEmpty()) safe.put(type, outside);
        });
        return safe;
    }

    private void refreshTransports() {
        if (!Thread.currentThread().equals(client.getClientThread())) {
            return; // Has to run on the client thread; data will be refreshed when path finding commences
        }

        // Fresh quest progress for this pass: getQuestState memoizes per refresh (see there).
        questStates.clear();
        // Var requirements repeat the same ids hundreds of times per pass: one client read each.
        varbitValues.clear();
        varPlayerValues.clear();
        outwardCooldowns = TravelCooldowns.snapshot(client::getVarpValue, System.currentTimeMillis());
        // Item snapshots are per pass (see itemSnapshot); refresh() ends the pass.
        itemSnapshots.clear();
        refreshPassActive = true;

        // Fairy ring staff/diary requirements are enforced later in hasRequiredItems() and classifyAvailability().
        int[] staves = BankPickupRequirements.fairyRingStaves(client);
        ringStaff = staves.length == 0 ? null : new TransportItems(List.of(new ItemRequirement(null, staves, null, 1)));
        var world = client.getWorldType();
        selectedRespawn = client.getGameState() == GameState.LOGGED_IN && world != null && world.contains(WorldType.MEMBERS)
            && !world.contains(WorldType.DEADMAN)
            ? RespawnPoint.selected(this::varbitValue, questFinished(Quest.SONG_OF_THE_ELVES), confirmedRespawn) : null;
        boolean noMinigames = world != null && (world.contains(WorldType.PVP)
            || world.contains(WorldType.DEADMAN) && !world.contains(WorldType.SEASONAL));
        boolean freeWorld = client.getWorld() > 0 && world != null && !world.contains(WorldType.MEMBERS);
        var missingNetworkQuests = new EnumMap<TransportType, List<String>>(TransportType.class);
        for (TransportType type : TransportType.values()) {
            Quest quest = TransportTypePresentation.gateQuestOf(type);
            if (quest != null && !questFinished(quest)) missingNetworkQuests.put(type, new ArrayList<>(List.of(quest.getName())));
        }
        if (varbitValue(VarbitID.FAIRY2_QUEENCURE_QUEST) <= 39)
            missingNetworkQuests.computeIfAbsent(FAIRY_RING, key -> new ArrayList<>()).add("Fairy Tale II (partial)");
        for (var type : missingNetworkQuests.keySet()) transportTypeConfig.setEnabled(type, false);

        var withoutBank = new TransportAvailability.Builder(allTransports.length);
        var withBank = new TransportAvailability.Builder(allTransports.length);
        // Planning copies capture the usable-transport base lists so per-exclusion rebuilds can run
        // off the client thread. Valid because the alt-routes service always runs this client-thread
        // refresh with an empty exclusion set (the catalog pass).
        // Planning copies build the full teleport-method catalog (every structurally-possible method,
        // independent of the current mode/possession/unlocks) alongside a per-method availability status,
        // so the panel can show — and explain — the methods the player can't use right now in any mode.
        Map<TeleportMethod, MethodAvailability> catalog = planningCopy ? new LinkedHashMap<>() : null;
        Map<TeleportMethod, String> catalogDetail = planningCopy ? new HashMap<>() : null;
        boolean hostsEligible = hosted.available(client);
        long fingerprint = itemsPacked ? 1 : 0;
        for (int index = 0; index < allTransports.length; index++) {
            Transport transport = allTransports[index];
            TransportType type = transport.getType();
            boolean guest = HostedHouse.isRoute(transport);
            if (type == TELEPORTATION_MINIGAME && (noMinigames || freeWorld && !FREE_MINIGAMES.contains(transport.getDisplayInfo()))) continue;
            if (guest && (!hostsEligible || !hosted.allows(transport)
                || (HostedHouse.garden(type) && !transportTypeConfig.isEnabled(type))
                || (type == SPIRIT_TREE && !checkPlantedSpiritTrees(transport)))) continue;
            for (var quest : transport.getQuests())
                // The explicit put also covers getQuestState overrides (the test harness);
                // with the base memo it is a redundant self-assignment, repeats are map hits.
                questStates.put(quest, getQuestState(quest));

            boolean lunarReturn = false;
            for (var varRequirement : transport.getVarRequirements()) {
                for (int id : varRequirement.ids()) {
                    if (varRequirement.isVarbit()) {
                        varbitValue(id);
                        if (type == TRANSPORT && id == VarbitID.FREMENNIK_ELITE_REWARD) lunarReturn = true;
                    }
                    else varPlayerValues.computeIfAbsent(id, client::getVarpValue);
                }
            }

            // Catalog + availability: record every method-type transport that structurally exists, with
            // why the player can (or can't) use it. Runs before the mode/possession/unlock filter below so
            // the catalog is the same full set in every mode; user exclusions are intentionally ignored
            // here (excluded methods still appear in the catalog, flagged separately).
            boolean catalogEligible = passesCatalogGates(transport);
            if (!guest && !catalogEligible) continue;
            String worldLock = respawnMismatch(transport) ? "lock.respawn" : guest ? null : worldLock(transport);
            if (catalog != null && TeleportMethod.isMethodType(type) && catalogEligible) {
                // Keep the BEST status among the transports sharing a method identity, and the
                // missing-unlock detail of that best transport (its requirements are the mildest).
                TeleportMethod method = transport.method();
                String lock = worldLock;
                if (!guest && typeSwitchedOff(type) && !boatTeleportLocked(transport))
                    lock = type == TELEPORTATION_PORTAL_POH ? "lock.portalsOff" : "lock.type";
                List<String> quests = missingNetworkQuests.getOrDefault(type, List.of());
                MethodAvailability status = lock == null ? classifyAvailability(transport, quests) : LOCKED;
                MethodAvailability prior = catalog.get(method);
                if (prior == null || status.ordinal() < prior.ordinal()) {
                    catalog.put(method, status);
                    String detail = availabilityDetail(transport, status, lock, quests);
                    if (detail != null) catalogDetail.put(method, detail);
                    else catalogDetail.remove(method);
                }
            }

            // The elite reward changes what is physically there, even in All.
            if (worldLock != null || (lunarReturn && characterLock(transport, false) != null) || !useTransport(transport)) continue;

            var items = transport.getItemRequirements();
            boolean absence = type == TRANSPORT && items != null && items.requiresAbsentItem();
            boolean usableWithoutBank = bypassItemPossession && !absence || hasRequiredItems(transport, false);
            boolean usableWithBank = includeBankPath && !absence ? bypassItemPossession || hasRequiredItems(transport, true) : usableWithoutBank;
            // Commutative mix of (row index, resolved destination) per admitted row and bank state.
            long rowKey = ((long) index << 32) ^ (transport.getDestination() & 0xffffffffL);
            if (usableWithoutBank) {
                withoutBank.add(transport);
                fingerprint += RoutingItemDependencies.mix64(rowKey);
            }
            if (usableWithBank) {
                withBank.add(transport);
                fingerprint += RoutingItemDependencies.mix64(rowKey + 0x9E3779B97F4A7C15L);
            }
        }

        withoutBank.remapPohTransports();
        withBank.remapPohTransports();
        transportAvailabilityWithoutBank = withoutBank.build();
        transportAvailabilityWithBank = withBank.build();
        if (planningCopy) {
            baseAvailabilityWithoutBank = transportAvailabilityWithoutBank;
            baseAvailabilityWithBank = transportAvailabilityWithBank;
            usableFingerprint = fingerprint;
            methodAvailability = Collections.unmodifiableMap(catalog);
            methodAvailabilityDetail = Collections.unmodifiableMap(catalogDetail);
        }
    }

    /**
     * The specific unlock this transport is missing, phrased for the panel's status tooltip. Null
     * when there is nothing more specific than the status itself (LOCKED's varbit gates carry no
     * player-facing name). Runs on the client thread during refresh, so live item names, skill
     * levels and quest states are readable.
     */
    private String availabilityDetail(Transport transport, MethodAvailability status, String lock, List<String> quests) {
        switch (status) {
            case MISSING_LEVEL:
                return missingLevelsDetail(transport);
            case MISSING_QUEST:
                return missingQuestsDetail(transport, quests);
            case MISSING_ITEM:
            case IN_BANK: {
                String items = itemRequirementNames(transport.getItemRequirements());
                if (items == null) return null;
                return (status == IN_BANK ? "In your bank: " : "Missing item: ") + items;
            }
            case LOCKED:
                if (lock != null) return lock.equals("lock.type") ? String.format(TravelText.get(lock),
                    TransportTypePresentation.travelOptionOf(transport.getType())) : TravelText.get(lock);
                if (!HostedHouse.isRoute(transport) && !mountBuilt(transport)) return TravelText.get("lock.notBuilt");
                if (fossilLocked(transport)) return TravelText.get(transport.getType() == MAGIC_MUSHTREE ? "lock.mushtree" : "lock.pendant");
                String charge = chargeLock(transport);
                return charge == null ? null : TravelText.get(charge);
            default:
                return null;
        }
    }

    private String missingLevelsDetail(Transport transport) {
        int[] required = transport.getSkillLevels();
        List<String> missing = new ArrayList<>();
        for (int i = nextMissingLevel(transport, 0); i >= 0; i = nextMissingLevel(transport, i + 1)) {
            String name = i < SKILLS.length ? SKILLS[i].getName()
                : i == SKILLS.length ? "total level" : i == SKILLS.length + 1 ? "combat level" : "quest points";
            missing.add(required[i] + " " + name);
        }
        return missing.isEmpty() ? null : "Requires " + String.join(", ", missing);
    }

    private String missingQuestsDetail(Transport transport, List<String> networkQuests) {
        if ("Nightmare Zone Minigame Teleport".equals(transport.getDisplayInfo())) return "Complete five eligible Nightmare Zone quests.";
        var missing = new LinkedHashSet<>(networkQuests);
        for (var quest : transport.getQuests()) if (!questFinished(quest)) missing.add(quest.getName());
        return missing.isEmpty() ? null : "Requires quest: " + String.join(", ", missing);
    }

    /**
     * The item requirements as player-facing names ("Willow logs", "Law rune x2, Air rune"), read
     * from the live item definitions (client thread). Null when no name could be resolved (e.g.
     * under test mocks), so callers fall back to the generic status wording.
     */
    private String itemRequirementNames(TransportItems items) {
        if (items == null) return null;
        List<String> names = new ArrayList<>();
        for (var requirement : items.getRequirements()) {
            int[] ids = requirement.getItemIds();
            if (ids == null || ids.length == 0) continue;
            String name = itemName(ids[0]);
            if (name != null) names.add(requirement.getQuantity() > 1 ? name + " x" + requirement.getQuantity() : name);
        }
        return names.isEmpty() ? null : String.join(", ", names);
    }

    private String itemName(int itemId) {
        String cached = itemNames.get(itemId);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String name = null;
        try {
            ItemComposition definition = client.getItemDefinition(itemId);
            name = definition != null ? definition.getName() : null;
        }
        catch (RuntimeException e) {
            // Unresolvable here (not the client thread, or no definition): remembered as such.
        }
        itemNames.put(itemId, name == null ? "" : name);
        return name;
    }

    /** One varbit read per id per pass (see {@link #varbitValues}), for reads outside the row loop. */
    private int varbitValue(int varbitId) { return varbitValues.computeIfAbsent(varbitId, client::getVarbitValue); }

    /**
     * Classifies why the player can or cannot use this transport right now, independent of the mode's
     * possession/unlock bypasses and of the (hidden) teleportation-item config setting. Checks the
     * character-unlock gates first (missing level/quest/unlock), then item possession, distinguishing
     * "in the bank" from "not owned at all". Assumes the caller has already limited the input to
     * method-type transports that pass their world-state checks.
     */
    private MethodAvailability classifyAvailability(Transport transport, List<String> networkQuests) {
        TransportType type = transport.getType();
        if (!networkQuests.isEmpty()) return MISSING_QUEST;
        // A mount the player says isn't built: present in the catalog, locked.
        if (!HostedHouse.isRoute(transport) && !mountBuilt(transport)) return LOCKED;
        // Per-transport unlock gates.
        MethodAvailability lock = characterLock(transport, false);
        if (lock != null) return lock;

        // Fairy rings additionally need a Dramen/Lunar staff unless the Lumbridge Elite diary is complete
        // (mirrors hasRequiredItems' special case).
        if (FAIRY_RING.equals(type) && ringStaff != null) return classifyItems(ringStaff, 100);
        // Balloon flights payable from the log storage are available without carrying logs; a canoe
        // with an axe stored at the stations likewise.
        if (usesStoredSupplies(transport)) return AVAILABLE;
        MethodAvailability items = classifyItems(transport.getItemRequirements(), farePercent(transport));
        if (items == MISSING_ITEM && chargeLock(transport) != null) return LOCKED;
        return items;
    }

    public boolean chargeUnconfirmed(int id) {
        return CheckedCharges.tracked(id) && checkedCharges.getOrDefault(id, 0) <= 0;
    }

    private String chargeLock(Transport row) {
        boolean whistle = row.getType() == QUETZAL_WHISTLE;
        if ((!whistle && !"Chronicle".equals(row.getDisplayInfo())) || row.getItemRequirements() == null) return null;
        var owned = itemSnapshot(ItemSource.BANK_WITHOUT_POUCH);
        for (int id : row.getItemRequirements().getRequirements().get(0).getItemIds()) {
            if (!owned.containsKey(id) || !chargeUnconfirmed(id)) continue;
            if (checkedCharges.getOrDefault(id, -1) == 0) return whistle ? "lock.emptyWhistle" : "lock.emptyChronicle";
            return whistle ? "lock.checkWhistle" : "lock.checkChronicle";
        }
        return null;
    }

    private boolean usesStoredSupplies(Transport transport) {
        return (transport.getType() == HOT_AIR_BALLOON && balloonStorageCovers(transport.getItemRequirements()))
            || (transport.getType() == CANOE && canoeAxeStored);
    }

    /**
     * Whether every item requirement of a balloon flight is covered by the balloon log storage
     * (chat-parsed counts; conservative zero until the game confirms contents).
     */
    private boolean balloonStorageCovers(TransportItems items) {
        if (items == null) return true;
        if (!balloonSmartMode) return false;
        for (var requirement : items.getRequirements()) {
            if (!BankPickupRequirements.hasAnyItem(balloonStoredLogs, requirement.getItemIds(), 1)) return false;
        }
        return true;
    }

    /**
     * Item-possession half of {@link #classifyAvailability}: AVAILABLE if the requirement is satisfied
     * from the inventory/equipment (rune pouch included), else IN_BANK if the bank could supply it, else
     * MISSING_ITEM. The bank read here always consults the bank (unlike the routing checks, which gate it
     * on the teleportation-item setting) so a banked item is reported the same way in every mode.
     */
    private MethodAvailability classifyItems(TransportItems items, int coinPercent) {
        if (hasRequiredItems(items, ItemSource.CARRIED, coinPercent)) return AVAILABLE;
        if (hasRequiredItems(items, ItemSource.BANK, coinPercent)) return IN_BANK;
        return MISSING_ITEM;
    }

    /**
     * Per-generation synthetic transports (sailing sea legs to a water target). Applied during
     * {@link #rebuildAvailabilityWithExclusions} through the same {@link #useTransport} gates as
     * static rows, so the sailing master toggle governs them; carried onto parallel-search copies.
     */
    private List<Transport> extraTransports = List.of();

    public void setExtraTransports(List<Transport> extras) { extraTransports = extras == null ? List.of() : extras; }

    /**
     * Rebuilds the transport availability as a view of the base availability captured by the last
     * client-thread {@link #refresh()}, applying only the given exclusion filter and the extras.
     * Pure computation over cached data, safe to call from the alt-routes worker thread. Planning
     * copies only; no-op until a refresh has captured the base availability. With nothing to
     * remove or add the immutable base objects are shared as-is (plan step N3).
     */
    /** See {@link #usableFingerprint}; 0 until a planning refresh has run. */

    public void rebuildAvailabilityWithExclusions(Set<TeleportMethod> excluded) {
        if (baseAvailabilityWithoutBank == null || baseAvailabilityWithBank == null) return;
        List<Transport> extras = List.of();
        if (!extraTransports.isEmpty()) {
            // The exclusion filter applies to extras exactly as to the base rows: seed searches
            // exclude every OTHER seed to force diversity, and unfiltered extras made all six
            // aboard port seeds find the same route (field capture 225226: six searches, six
            // identical results).
            extras = new ArrayList<>(extraTransports.size());
            for (var transport : extraTransports) {
                if (!respawnMismatch(transport) && (HostedHouse.isRoute(transport) || (passesCatalogGates(transport) && worldLock(transport) == null))
                    && useTransport(transport) && !excluded.contains(transport.method())) extras.add(transport);
            }
        }
        transportAvailabilityWithoutBank = baseAvailabilityWithoutBank.filtered(excluded, extras);
        transportAvailabilityWithBank = baseAvailabilityWithBank.filtered(excluded, extras);
    }

    public boolean avoidWilderness(int packedPosition, int packedNeighborPosition, boolean targetInWilderness) {
        return avoidWilderness && !targetInWilderness && !WildernessChecker.isInWilderness(packedPosition)
            && WildernessChecker.isInWilderness(packedNeighborPosition);
    }

    /**
     * League-mode neighbour gate: parallels {@link #avoidWilderness} but
     * blocks crossing into the always-blocked Misthalin region. Always
     * returns {@code false} on non-seasonal worlds so vanilla pathfinding is
     * unaffected.
     */
    public boolean avoidBlockedRegion(int packedPosition, int packedNeighborPosition, boolean targetInBlockedRegion) {
        if (!leagueModeState.isSeasonal()) return false;
        return !targetInBlockedRegion && !leagueModeState.isInBlockedRegion(packedPosition)
            && leagueModeState.isInBlockedRegion(packedNeighborPosition);
    }

    /**
     * Whether both endpoints of the supplied transport are in unlocked
     * regions for the current league state. Always-unlocked tiles
     * (NEUTRAL, Varlamore, Karamja) pass through unchanged on any world.
     *
     * <p>If the transport declares a {@link Transport#getRegionOverride()
     * region override}, it replaces the chunk-classifier result for the
     * destination endpoint. Used for shortcuts whose destination chunk
     * sits in a different region than the wiki classifies the shortcut
     * under (e.g. Trollheim Wilderness climb — destination chunk is
     * Wilderness, but the shortcut is wiki-listed as Asgarnia).
     */
    private boolean isTransportRegionAllowed(Transport transport) {
        if (!leagueModeState.isSeasonal()) return true;
        LeagueRegion origin = LeagueRegionChecker.getRegion(transport.getOrigin());
        if (!leagueModeState.isUnlocked(origin)) return false;
        LeagueRegion destination = transport.getRegionOverride() != null ? transport.getRegionOverride()
            : LeagueRegionChecker.getRegion(transport.getDestination());
        return leagueModeState.isUnlocked(destination);
    }

    /**
     * Remaps POH transport destinations to the house landing tile.
     * Transports that arrive inside the POH (e.g., fairy ring DIQ, spirit tree "Your house")
     * are remapped so chaining with other POH transports is possible.
     * Called once at load time since Transport objects in allTransports are shared references.
     */
    private static Transport[] flatten(Map<Integer, Set<Transport>> transports) {
        List<Transport> all = new ArrayList<>();
        for (var set : transports.values()) all.addAll(set);
        return all.toArray(new Transport[0]);
    }

    private static void remapPohDestinations(Map<Integer, Set<Transport>> transports) {
        int pohLanding = PlayerOwnedHouse.LANDING;
        for (var transportSet : transports.values()) {
            for (var transport : transportSet) {
                int destination = transport.getDestination();
                if (destination != pohLanding && PlayerOwnedHouse.isInside(destination))
                    transport.setDestination(pohLanding);
            }
        }
    }

    private RoutingItemDependencies routingItemDependencies;

    /**
     * The precomputed item-dependency index over every loaded transport, built once on first
     * use. The plugin consults it on inventory/equipment changes to skip catalog refreshes for
     * items no transport cares about (issues #23/#24).
     */
    public RoutingItemDependencies getRoutingItemDependencies() {
        if (routingItemDependencies == null) routingItemDependencies = RoutingItemDependencies.build(allTransports);
        return routingItemDependencies;
    }

    public QuestState getQuestState(Quest quest) {
        // Memoized for the duration of a refresh pass: every call runs a clientscript (4029),
        // and the transport loop repeats the same quests hundreds of times per refresh - at one
        // script per row that is a visible client-thread stall on every inventory change
        // (issues #23/#24, micro stutters). refreshTransports() clears the memo at the top of
        // each pass so quest progress is still re-read live.
        return questStates.computeIfAbsent(quest, q -> q.getState(client));
    }

    private boolean questFinished(Quest quest) { return QuestState.FINISHED.equals(getQuestState(quest)); }

    private boolean completedQuests(Transport transport) {
        if ("Nightmare Zone Minigame Teleport".equals(transport.getDisplayInfo()))
            return DREAM_QUESTS.stream().filter(this::questFinished).limit(5).count() == 5;
        for (var quest : transport.getQuests()) {
            if (questStates.get(quest) != QuestState.FINISHED) return false;
        }
        return true;
    }

    public boolean varbitChecks(Transport transport) {
        for (var varRequirement : transport.getVarRequirements()) {
            if (varRequirement.isVarbit() && !varRequirement.check(varbitValues)) return true;
        }
        return false;
    }

    public boolean varPlayerChecks(Transport transport) {
        for (var varRequirement : transport.getVarRequirements()) {
            if (varRequirement.isVarPlayer() && !varRequirement.check(varPlayerValues)) return true;
        }
        return false;
    }

    // A timer only delays a search edge. The method catalogue still reports its current status.
    private boolean routingVarPlayersPass(Transport row) {
        if (!varPlayerChecks(row)) return true;
        var timer = TravelCooldowns.timer(row);
        if (timer == null) return false;
        for (var gate : row.getVarRequirements())
            if (gate != timer && gate.isVarPlayer() && !gate.check(varPlayerValues)) return false;
        return true;
    }

    private boolean useTransport(Transport transport) {
        // Alternative-routes exclusion: the user switched this exact method off for the next search.
        if (!excludedMethods.isEmpty() && excludedMethods.contains(transport.method())) return false;

        // Host furniture comes from the guest visit, after the shared world gates have been checked.
        if (HostedHouse.isRoute(transport)) return characterLock(transport, false) == null;

        TransportType type = transport.getType();

        // Config-preference gates (type toggles, consumable/None item rules): bypassed by the
        // alternative-routes "All" family. See PathfinderConfig#bypassItemPossession.
        if (!bypassItemPossession) {
            // Check if transport type is enabled in config
            if (!transportTypeConfig.isEnabled(type)) return false;

            // Boat-location gate: a boarding leg needs the boat AT that mooring, or Summon
            // Boat assumed and castable. With boat state read (logged in) and NO boat
            // owned, no mooring boards at all — sailing is on by default, so boatless
            // accounts get no boarding legs. Aboard legs (origin = open water) pass
            // untouched; the "All" family bypasses above (ownership is a possession).
            if (type == SAILING && boatStateFresh && !assumeSummonBoat && SailingSea.isMooringLand(transport.getOrigin())
                && !boatFocusByMooring.containsKey(transport.getOrigin())) {
                return false;
            }

            // Handle special cases for teleportation items and seasonal transports
            if (usesTeleportItemSetting(type) && !transportTypeConfig.getTeleportationItemSetting().allows(transport.isConsumable())) return false;

        }

        if (planningMode) {
            if (pohBuiltPortals == null) return true;
            // A confirmed house has real exits, even when the player is planning for missing items.
            if (type == TELEPORTATION_PORTAL_POH)
                return transportTypeConfig.isEnabledInConfig(type) && !varbitChecks(transport) && !varPlayerChecks(transport);
            for (var requirement : transport.getVarRequirements())
                if (requirement.isVarbit() && requirement.getId() == VarbitID.POH_HOUSE_LOCATION && !requirement.check(varbitValues))
                    return false;
            return mountBuilt(transport);
        }
        return mountBuilt(transport) && characterLock(transport, true) == null;
    }

    private MethodAvailability characterLock(Transport transport, boolean allowCooldownWait) {
        if (!hasRequiredLevels(transport)) return MISSING_LEVEL;
        if (!completedQuests(transport)) return MISSING_QUEST;
        if (fossilLocked(transport) || varbitChecks(transport)
            || (allowCooldownWait ? !routingVarPlayersPass(transport) : varPlayerChecks(transport))) return LOCKED;
        return null;
    }

    /**
     * The ONLY rules allowed to remove a method from the catalog: seasonal content off a
     * seasonal world, and league regions the player hasn't unlocked. Everything else a
     * structural gate rejects stays listed with a lock (the user's rule: rows never vanish).
     */
    private boolean passesCatalogGates(Transport transport) {
        if (SEASONAL_TRANSPORTS.equals(transport.getType()) && !transportTypeConfig.isEnabled(SEASONAL_TRANSPORTS))
            return false;
        return isTransportRegionAllowed(transport);
    }

    private boolean typeSwitchedOff(TransportType type) {
        return type != TELEPORTATION_ITEM && type != TELEPORTATION_BOX && !transportTypeConfig.isEnabledInConfig(type);
    }

    /** The first world-state restriction on a personal route, shared by routing and its catalog explanation. */
    private String worldLock(Transport transport) {
        TransportType type = transport.getType();
        if (lassarRingNeedsSpace && transport.hasVarbit(VarbitID.DT2_LASSAR_TELEPORT)) return "lock.lassarRing";
        if (boatTeleportLocked(transport)) return !useSailing ? "lock.sailingOff" : !boatSeen ? "lock.noBoat" : "lock.boatElsewhere";
        if (type == SAILING && !useSailing) return "lock.sailingOff";
        if (type == TELEPORTATION_PORTAL_POH) {
            // Until the first scan, nexus rows can rely on their own slot varbits.
            if (isNexusRow(transport)) {
                if (pohBuiltPortals != null && !pohNexus) return "lock.noNexus";
            }
            else {
                if (pohBuiltPortals == null) return "lock.scanHouse";
                Integer id = transport.objectId();
                if (id == null || !pohBuiltPortals.contains(id)) return "lock.notBuilt";
            }
        }
        if (PlayerOwnedHouse.touches(transport)) {
            if (!usePoh) return "lock.houseOff";
            if (type == FAIRY_RING && !usePohFairyRing) return "lock.ringOff";
            if (type == SPIRIT_TREE && !usePohSpiritTree) return "lock.treeOff";
            if (type == WILDERNESS_OBELISK && !usePohObelisk) return "lock.obeliskOff";
        }
        if (type == TELEPORTATION_BOX) {
            String object = transport.getObjectInfo();
            if (PohMount.fromObject(object) != null) return usePohMountedItems ? null : "lock.mountsOff";
            if (object == null || pohJewelleryBoxTier == null || !pohJewelleryBoxTier.supports(JewelleryBoxTier.required(object)))
                return "lock.boxTier";
        }
        return (type == SPIRIT_TREE || type == SEASONAL_TRANSPORTS) && !checkPlantedSpiritTrees(transport) ? "lock.unplanted" : null;
    }

    private boolean boatTeleportLocked(Transport transport) {
        return transport.getDisplayInfo() != null && transport.getDisplayInfo().startsWith("Teleport to Boat")
            && (!useSailing || boatFocusByMooring.getOrDefault(transport.getDestination(), 0) < 2);
    }

    private boolean respawnMismatch(Transport row) {
        if (!row.hasDisplayInfo("Respawn") && !row.hasDisplayInfo("Ring of returning (")) return false;
        return selectedRespawn == null || !row.getDisplayInfo().endsWith("(" + selectedRespawn + ")");
    }

    private boolean fossilLocked(Transport transport) {
        return (FossilTravel.required(transport) & ~fossilUnlocks) != 0;
    }

    private boolean checkPlantedSpiritTrees(Transport transport) {
        if (!spiritTreeSmartMode && !HostedHouse.isRoute(transport)) return true;
        // Menu updates belong to the live character config, including for nested planning probes.
        PathfinderConfig source = this;
        while (source.planningSource != null) source = source.planningSource;
        Set<String> available = source.availableSpiritTrees;
        return treeAvailable(transport.getOrigin(), available) && treeAvailable(transport.getDestination(), available);
    }

    private static boolean treeAvailable(int tile, Set<String> available) {
        String patch = getPlantedSpiritTreeName(unpackWorldX(tile), unpackWorldY(tile));
        return patch == null || (available != null && available.contains(patch));
    }

    private static boolean usesTeleportItemSetting(TransportType type) {
        return type == TELEPORTATION_ITEM || type == SEASONAL_TRANSPORTS || type == QUETZAL_WHISTLE;
    }

    private static boolean isNexusRow(Transport transport) {
        return transport.getObjectInfo() != null && transport.getObjectInfo().contains("Portal Nexus");
    }

    /** The house scan: the portal chamber portals seen by object id (null: never scanned) and a nexus. */
    public void setPohPortalScan(Set<Integer> builtPortals, boolean nexus) {
        pohBuiltPortals = builtPortals == null ? null : Set.copyOf(builtPortals);
        pohNexus = nexus;
    }

    /** The portal chamber rows' objects: id to the portal's name, one id per destination and material. */
    public Map<Integer, String> getPohPortalNames() {
        if (pohPortalNames == null) {
            Map<Integer, String> names = new HashMap<>();
            for (var transport : allTransports) {
                Integer id = TELEPORTATION_PORTAL_POH.equals(transport.getType()) && !isNexusRow(transport) && !HostedHouse.isRoute(transport) ? transport.objectId() : null;
                if (id != null && transport.getDisplayInfo() != null)
                    names.put(id, transport.hasDisplayInfo("Respawn Portal (") ? "Respawn Portal" : transport.getDisplayInfo());
            }
            pohPortalNames = Collections.unmodifiableMap(names);
        }
        return pohPortalNames;
    }

    private boolean mountBuilt(Transport transport) {
        if (transport.getType() != TELEPORTATION_BOX) return true;
        PohMount mount = PohMount.fromObject(transport.getObjectInfo());
        return mount == null || builtMounts.contains(mount);
    }

    /**
     * Whether a stat change takes the skill across a level some transport asks for, compared with
     * the boosted level the last refresh read: only then does the usable set change. False before
     * the first refresh (the login flood of stat events has nothing to compare against).
     */
    public boolean levelGateCrossed(Skill skill, int boosted, int base) {
        int i = skill.ordinal();
        if (boostedSkillLevelsAndMore[i] == boosted && baseLevels[i] == base) return false;
        for (var row : allTransports) {
            boolean minigame = row.getType() == TELEPORTATION_MINIGAME;
            int old = minigame ? baseLevels[i] : boostedSkillLevelsAndMore[i];
            int current = minigame ? base : boosted;
            int gate = row.getSkillLevels()[i];
            if (old > 0 && (old < gate) != (current < gate)) return true;
        }
        return false;
    }

    private boolean hasRequiredLevels(Transport transport) {
        return nextMissingLevel(transport, 0) < 0;
    }

    // Seasonal transport requirements skip total level because some skills are unavailable.
    private int nextMissingLevel(Transport transport, int start) {
        return nextMissingLevel(transport.getSkillLevels(), start, leagueModeState.isSeasonal(), transport.getType() == TELEPORTATION_MINIGAME);
    }

    private int nextMissingLevel(int[] required, int start, boolean skipTotal, boolean minigame) {
        for (int i = start; i < required.length && i < boostedSkillLevelsAndMore.length; i++)
            if ((!skipTotal || i != SKILLS.length)
                && (minigame && i < SKILLS.length ? baseLevels[i] : boostedSkillLevelsAndMore[i]) < required[i]) return i;
        return -1;
    }

    /**
     * Checks if the player has all the required equipment and inventory items for the transport
     */
    private boolean hasRequiredItems(Transport transport, boolean checkBank) {
        if (usesStoredSupplies(transport)) return true;
        TeleportationItem setting = transportTypeConfig.getTeleportationItemSetting();
        TeleportationItem mode = setting == null ? null : setting.getMode();
        if (usesTeleportItemSetting(transport.getType())) {
            if (mode == TeleportationItem.NONE) return false;
            if (mode == TeleportationItem.ALL || mode == TeleportationItem.UNLOCKED) return true;
        }

        ItemSource source = checkBank && mode == TeleportationItem.INVENTORY_AND_BANK ? ItemSource.BANK : ItemSource.CARRIED;
        if (transport.getType() == FAIRY_RING && !hasRequiredItems(ringStaff, source, 100)) return false;
        return hasRequiredItems(transport.getItemRequirements(), source, farePercent(transport));
    }

    /** Charge checks need the physical item counts. Route possession checks also count runes in a pouch. */
    private enum ItemSource { CARRIED, BANK, BANK_WITHOUT_POUCH }
    private final Map<ItemSource, Map<Integer, Integer>> itemSnapshots = new EnumMap<>(ItemSource.class);
    private boolean refreshPassActive;

    /** Read each selection once per refresh. Between passes, read the current containers. */
    private Map<Integer, Integer> itemSnapshot(ItemSource source) {
        if (refreshPassActive) {
            var cached = itemSnapshots.get(source);
            if (cached != null) return cached;
        }
        Item[] bank = source == ItemSource.CARRIED ? null : resolveBankItems();
        var items = BankPickupRequirements.collectItems(client, true, true, bank, source != ItemSource.BANK_WITHOUT_POUCH);
        if (refreshPassActive) itemSnapshots.put(source, items);
        return items;
    }

    private boolean hasRequiredItems(TransportItems transportItems, ItemSource source, int coinPercent) {
        if (transportItems == null) return true;
        Map<Integer, Integer> items = itemSnapshot(source);
        List<ItemRequirement> equipmentNeeds = null;
        for (var req : transportItems.getRequirements()) {
            boolean missing = true;
            int requiredQuantity = scaledQuantity(req, coinPercent);
            if (req.getItemIds() != null) {
                for (int itemId : req.getItemIds()) {
                    if (requiredQuantity > 0 && chargeUnconfirmed(itemId)) continue;
                    int quantity = items.getOrDefault(itemId, 0);
                    if (requiredQuantity > 0 && quantity >= requiredQuantity || requiredQuantity == 0 && quantity == 0) {
                        if (CURRENCIES.contains(itemId) && requiredQuantity > currencyThreshold) return false;
                        missing = false;
                        break;
                    }
                }
            }
            if (!missing) continue;
            int[] staves = req.getStaffIds(), offhands = req.getOffhandIds();
            if (requiredQuantity <= 0) {
                if (absentEquipment(staves, items, requiredQuantity) || absentEquipment(offhands, items, requiredQuantity)) continue;
                return false;
            }
            if (staves == null && offhands == null) return false;
            if (equipmentNeeds == null) equipmentNeeds = new ArrayList<>();
            equipmentNeeds.add(req);
        }
        return BankPickupRequirements.equipmentCovers(equipmentNeeds, items);
    }

    private static boolean absentEquipment(int[] ids, Map<Integer, Integer> items, int quantity) {
        if (ids == null) return false;
        int absent = 0;
        for (int id : ids) if (items.getOrDefault(id, 0) == 0) absent++;
        return quantity == 0 ? absent == ids.length : absent > 0;
    }

    /**
     * Calculates the combat level of the player
     */
    private int getCombatLevel() {
        return computeCombatLevel(baseLevels[Skill.ATTACK.ordinal()], baseLevels[Skill.STRENGTH.ordinal()],
            baseLevels[Skill.DEFENCE.ordinal()], baseLevels[Skill.HITPOINTS.ordinal()], baseLevels[Skill.MAGIC.ordinal()],
            baseLevels[Skill.RANGED.ordinal()], baseLevels[Skill.PRAYER.ordinal()]);
    }

}
