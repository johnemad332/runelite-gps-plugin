package gps;

import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.Sets;
import static gps.transport.parser.TsvParser.resourceRows;
import java.util.*;
import static java.util.Collections.disjoint;
import java.util.function.IntPredicate;
import gps.transport.Transport;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import static net.runelite.api.gameval.ObjectID.*;

/**
 * Maps the furniture object ids seen in a scanned player-owned house to the config declarations
 * they imply. Pure logic over object ids (the plugin supplies them from the live scene), so the
 * mapping is unit-testable.
 * <p>
 * Furniture with a stable object id is auto-detected: the jewellery box (its tier), fairy ring,
 * spirit tree and obelisk, which map 1:1 to a config declaration, and the portal chamber's
 * portals, read by the ids the portal rows name (one per destination and material), so only the
 * built ones are routed through. A portal nexus is recognised as present (the teleports it holds
 * are its rows' own slot varbits). Wall and floor mounts are tracked by their built object variants.
 */
public final class PohScanner {
    /** What a house scan found: the present 1:1 features, and the jewellery-box tier. */
    @EqualsAndHashCode @RequiredArgsConstructor(access = AccessLevel.PACKAGE) public static final class Detected {
        final boolean fairyRing;
        final boolean spiritTree;
        final boolean obelisk;
        final JewelleryBoxTier jewelleryBox;
        /** The portal chamber portals seen, by object id (see {@code PathfinderConfig.getPohPortalNames}). */
        final Set<Integer> portals;
        final boolean nexus;
        final Set<PohMount> mounts;

        boolean any() {
            return fairyRing || spiritTree || obelisk || jewelleryBox != JewelleryBoxTier.NONE || !portals.isEmpty() || nexus || !mounts.isEmpty();
        }

        void forEachSetting(PohDetectionService.Declarations declarations) {
            declarations.set("usePohFairyRing", fairyRing);
            declarations.set("usePohSpiritTree", spiritTree);
            declarations.set("usePohObelisk", obelisk);
            declarations.set("pohJewelleryBoxTier", jewelleryBox);
            for (PohMount mount : PohMount.values()) declarations.set(mount.key, mounts.contains(mount));
        }

        /** A passive visit supplies positive evidence only. A requested rescan replaces the whole snapshot. */
        Detected including(Detected observed) {
            return new Detected(fairyRing || observed.fairyRing, spiritTree || observed.spiritTree,
                obelisk || observed.obelisk, Collections.max(List.of(jewelleryBox, observed.jewelleryBox)),
                Sets.union(portals, observed.portals).immutableCopy(), nexus || observed.nexus,
                Sets.immutableEnumSet(Sets.union(mounts, observed.mounts)));
        }
    }

    /**
     * Serializes a scan result for cross-session storage: the jewellery-box tier followed by the
     * present feature flags and the portals' object ids, comma-separated (e.g.
     * {@code "ORNATE,fairyRing,obelisk,nexus,portal:60790"}).
     */
    public static String encode(Detected detected) {
        if (detected == null) return null;
        var sb = new StringBuilder(detected.jewelleryBox.name());
        if (detected.fairyRing) sb.append(",fairyRing");
        if (detected.spiritTree) sb.append(",spiritTree");
        if (detected.obelisk) sb.append(",obelisk");
        if (detected.nexus) sb.append(",nexus");
        for (int id : new TreeSet<>(detected.portals)) sb.append(",portal:").append(id);
        for (PohMount mount : detected.mounts) sb.append(",mount:").append(mount.name());
        return sb.toString();
    }

    /** Parses {@link #encode}'s format. Null on missing or malformed data (treated as "never scanned"). */
    public static Detected decode(String encoded) {
        if (encoded == null || encoded.isEmpty()) return null;
        String[] parts = encoded.split(",", -1);
        Set<String> flags = new HashSet<>(Arrays.asList(parts));
        try {
            JewelleryBoxTier tier = JewelleryBoxTier.valueOf(parts[0]);
            Set<Integer> portals = new HashSet<>();
            for (String flag : flags)
                if (flag.startsWith("portal:")) portals.add(Integer.parseInt(flag.substring(7)));
            return new Detected(flags.contains("fairyRing"), flags.contains("spiritTree"),
                flags.contains("obelisk"), tier, portals, flags.contains("nexus"),
                PohMount.matching(mount -> flags.contains("mount:" + mount.name())));
        }
        catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static final ImmutableSetMultimap<String, Integer> FURNITURE;
    private static final Set<Integer> RECOGNISED;

    static {
        var variants = ImmutableSetMultimap.<String, Integer>builder();
        for (String[] row : resourceRows("/poh/furniture.tsv")) {
            int id = Integer.parseInt(row[0]);
            for (String feature : row[1].split(" ")) variants.put(feature, id);
        }
        FURNITURE = variants.build();
        RECOGNISED = Set.copyOf(FURNITURE.values());
    }

    static Set<Integer> variants(String feature) { return FURNITURE.get(feature); }

    /** The physical variants that perform a virtual house departure in the player's actual layout. */
    static IntPredicate exitObjects(Transport exit, int target, Map<Integer, String> portals) {
        if (target == POH_EXIT_PORTAL) return id -> id == target || id == POH_EXIT_PORTAL_WILDERNESS;
        switch (exit.getType()) {
            case TELEPORTATION_PORTAL_POH:
                if (exit.getObjectInfo().contains("Portal Nexus")) return variants("NEXUS")::contains;
                if (exit.hasDisplayInfo("Respawn Portal (")) return id -> "Respawn Portal".equals(portals.get(id));
                return id -> {
                    String name = portals.get(id);
                    return name != null && (exit.getOrigin() == HostedHouse.LANDING ? HostedHouse.PREFIX + name : name).equals(exit.getDisplayInfo());
                };
            case SPIRIT_TREE:
                return variants("SPIRIT_TREE")::contains;
            case FAIRY_RING:
                return variants("FAIRY_RING")::contains;
            case TELEPORTATION_BOX:
                PohMount mount = PohMount.fromObject(exit.getObjectInfo());
                if (mount != null) return mount::matches;
                JewelleryBoxTier required = JewelleryBoxTier.required(exit.getObjectInfo());
                Set<Integer> boxes = new HashSet<>();
                for (var tier : JewelleryBoxTier.values()) if (tier.supports(required)) boxes.add(tier.getSceneId());
                return boxes::contains;
            default:
                return id -> id == target;
        }
    }

    /**
     * Whether this object id is POH furniture the scanner recognises, {@code portalIds} being the
     * portal rows' objects. These ids only exist inside player-owned houses, so one spawning is
     * also proof the loaded scene is a house.
     */
    public static boolean isRecognised(int objectId, Set<Integer> portalIds) {
        return RECOGNISED.contains(objectId) || portalIds.contains(objectId);
    }

    public static Detected detect(Set<Integer> objectIds, Set<Integer> portalIds) {
        // Tiers are cumulative (each includes the ones below); pick the highest built.
        JewelleryBoxTier box = JewelleryBoxTier.NONE;
        for (var tier : JewelleryBoxTier.values()) if (objectIds.contains(tier.getSceneId())) box = tier;
        return new Detected(!disjoint(objectIds, variants("FAIRY_RING")), !disjoint(objectIds, variants("SPIRIT_TREE")),
            objectIds.contains(POH_WILDERNESS_OBELISK), box, Sets.intersection(objectIds, portalIds).immutableCopy(),
            !disjoint(objectIds, variants("NEXUS")), PohMount.matching(mount -> mount.seenIn(objectIds)));
    }
}
