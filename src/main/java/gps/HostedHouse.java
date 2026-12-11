package gps;

import gps.transport.Transport;
import gps.transport.TransportType;
import gps.transport.parser.VarRequirement;
import static gps.transport.parser.TsvParser.resourceIndex;
import java.util.*;
import net.runelite.api.*;
import net.runelite.api.vars.AccountType;

import static gps.WorldPointUtil.packWorldPoint;
import static gps.transport.TransportType.*;
import static net.runelite.api.gameval.VarbitID.*;

/** Session-only routing through the Rimmington advertisement board. */
@lombok.EqualsAndHashCode public final class HostedHouse {
    private static final class Nexus extends Transport {
        final int key;
        Nexus(TransportBuilder builder, int key) {
            super(builder);
            this.key = key;
        }
    }

    public static final int BOARD = packWorldPoint(2953, 3221, 0);
    // A blocked upper-plane tile, isolated from walking, sailing and the personal house graph.
    public static final int LANDING = packWorldPoint(2910, 3200, 1);
    public static final int BOARD_ID = net.runelite.api.gameval.ObjectID.POH_BOARD_RIMMINGTON;
    static final String PREFIX = "Host's ";
    static final String LEAVE = "Leave host house";
    static final String ENTER = "Choose an open host with an ornate jewellery box";
    static final TeleportMethod BOARD_ENTRY = new TeleportMethod(TELEPORTATION_PORTAL, ENTER, LANDING);
    private static final PohScanner.Detected EMPTY = PohScanner.detect(Set.of(), Set.of());
    public static final HostedHouse OFF = new HostedHouse(false, false, EMPTY, Set.of(), WorldPointUtil.UNDEFINED);
    // Official House Party worlds across the US, Germany, the UK and Australia.
    private static final Set<Integer> HOUSE_PARTY_WORLDS = Set.of(330, 465, 512, 426);
    private static final Set<WorldType> MEMBERS_WORLDS = Set.of(WorldType.MEMBERS, WorldType.SKILL_TOTAL);

    private final boolean enabled, inside;
    private final int entrance;
    private final Set<Integer> nexus;
    private final PohScanner.Detected furniture;

    public HostedHouse(boolean enabled, boolean inside, PohScanner.Detected furniture, Set<Integer> nexus, int entrance) {
        this.entrance = entrance;
        this.enabled = enabled;
        this.inside = inside;
        this.furniture = furniture == null ? EMPTY : furniture;
        this.nexus = Set.copyOf(nexus);
    }

    public static boolean eligible(Client client) {
        return HOUSE_PARTY_WORLDS.contains(client.getWorld()) && canUseCurrent(client) && client.getAccountType() == AccountType.NORMAL
            && client.getWorldType().size() == 1;
    }

    public static boolean canUseCurrent(Client client) {
        var account = client.getAccountType();
        var flags = client.getWorldType();
        return client.getGameState() == GameState.LOGGED_IN && client.getWorld() > 0
            && flags != null && flags.contains(WorldType.MEMBERS) && MEMBERS_WORLDS.containsAll(flags)
            && account != null && (account == AccountType.NORMAL || account.isGroupIronman());
    }

    public boolean available(Client client) { return enabled && (inside ? canUseCurrent(client) : eligible(client)); }

    public static boolean isRoute(Transport row) {
        return row.getOrigin() == LANDING || row.getDestination() == LANDING;
    }

    public static boolean garden(TransportType type) {
        return type == FAIRY_RING || type == SPIRIT_TREE || type == WILDERNESS_OBELISK;
    }

    public boolean allows(Transport row) {
        if (!enabled) return false;
        if (row.getDestination() == LANDING) return !inside;
        if (row.getType() == TELEPORTATION_PORTAL) return inside && row.getDestination() == entrance;
        if (row.getType() == FAIRY_RING) return inside && furniture.fairyRing;
        if (row.getType() == SPIRIT_TREE) return inside && furniture.spiritTree;
        if (row.getType() == WILDERNESS_OBELISK) return inside && furniture.obelisk;
        if (row.getType() == TELEPORTATION_BOX) {
            var mount = PohMount.fromObject(row.getObjectInfo());
            if (mount != null) return inside && furniture.mounts.contains(mount);
            return (inside ? furniture.jewelleryBox : JewelleryBoxTier.ORNATE).supports(JewelleryBoxTier.required(row.getObjectInfo()));
        }
        return inside && (row instanceof Nexus ? nexus.contains(((Nexus) row).key) : furniture.portals.contains(row.objectId()));
    }

    /** Reuse real furniture destinations and visitor unlocks; personal slots and shortcuts never transfer. */
    public static void addRoutes(Map<Integer, Set<Transport>> rows) {
        var guestGates = resourceIndex("/poh/guest-portal-requirements.tsv", row -> row);
        Set<Transport> exits = new HashSet<>();
        for (var group : rows.values()) for (var row : group) {
            if (!PlayerOwnedHouse.isInside(row.getOrigin())) continue;
            TransportType type = row.getType();
            var exit = new Transport.TransportBuilder().type(type).origin(LANDING).destination(row.getDestination())
                .objectInfo(row.getObjectInfo());
            Set<VarRequirement> requirements = new HashSet<>(row.getVarRequirements());
            if (type == TELEPORTATION_PORTAL && Objects.equals(row.objectId(), net.runelite.api.gameval.ObjectID.POH_EXIT_PORTAL)) {
                exits.add(exit.displayInfo(row.getDisplayInfo().replace("Exit house portal", LEAVE)).duration(row.getDuration()).build());
                continue;
            }
            int key = 0;
            if (type == TELEPORTATION_PORTAL_POH && row.getObjectInfo().contains("Portal Nexus")) {
                for (var gate : row.getVarRequirements()) {
                    if (!gate.isVarbit()) continue;
                    if (gate.getId() == POH_NEXUS_LEFT_CLICK) {
                        key = 0;
                        break;
                    }
                    if (gate.getId() == POH_NEXUS_TELE_1) {
                        key = gate.getValue();
                        requirements.remove(gate);
                    }
                }
                if (key == 0) continue;
            }
            else if (garden(type)) {
                if (PlayerOwnedHouse.isInside(row.getDestination())) continue;
            }
            else if (type != TELEPORTATION_PORTAL_POH && (type != TELEPORTATION_BOX
                || PohMount.fromObject(row.getObjectInfo()) == PohMount.MYTHICAL)) continue;
            exit.displayInfo((garden(type) ? "" : PREFIX) + row.getDisplayInfo()).duration(row.getDuration() + 4)
                .varRequirements(requirements).quests(row.getQuests()).startSkillLevels(row.getSkillLevels())
                .itemRequirements(row.getItemRequirements());
            if (type == TELEPORTATION_PORTAL_POH) {
                String name = row.getDisplayInfo().replace("Portal Nexus: ", "").replace(" Portal", "");
                String[] gate = guestGates.get(name);
                if (gate != null) {
                    exit.quests(gate[1]);
                    if (gate.length > 2) exit.varbits(gate[2]);
                }
            }
            exits.add(key == 0 ? exit.build() : new Nexus(exit, key));
        }
        rows.put(LANDING, exits);
        var enter = new Transport.TransportBuilder().type(TELEPORTATION_PORTAL).origin(BOARD).destination(LANDING)
            .objectInfo("View House Advertisement " + BOARD_ID).displayInfo(ENTER)
            .duration(8).build();
        rows.computeIfAbsent(BOARD, ignored -> new HashSet<>()).add(enter);
    }
}
