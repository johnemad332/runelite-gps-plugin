package gps.transport;

import java.util.*;

import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import lombok.experimental.Tolerate;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import gps.*;
import gps.leagues.*;
import gps.transport.parser.*;
import gps.transport.requirement.*;

/**
 * This class represents a travel point between two WorldPoints.
 */
@Slf4j public class Transport {
    public static final int UNDEFINED_ORIGIN = WorldPointUtil.UNDEFINED;
    public static final int UNDEFINED_DESTINATION = WorldPointUtil.UNDEFINED;
    /**
     * A location placeholder different from null to use for permutation transports
     */
    public static final int LOCATION_PERMUTATION = WorldPointUtil.packWorldPoint(-1, -1, 1);
    /** Minimum ticks for an object transport (stairs/door/gate/portal) that carries no explicit duration. */
    private static final int OBJECT_TRANSPORT_MIN_DURATION = 1;
    /**
     * Shared, never-mutated all-zero skill array. Most transports require no skills, so they point
     * at this singleton instead of each allocating their own {@code int[]} (issue #491).
     */
    private static final int[] NO_SKILLS = new int[Skill.values().length + 3];
    /**
     * The skill levels, total level, combat level and quest points required to use
     * this transport. Defaults to {@link #NO_SKILLS} until real requirements are set.
     */
    @Getter private int[] skillLevels;
    /**
     * Variable requirements (varbits and varplayers) for the transport to be valid.
     * All must pass.
     */
    // Defaults to a shared immutable empty set; only transports that actually declare var
    // requirements pay for a real Set. Most transports declare none, so this avoids ~one
    // HashSet (+ its HashMap) per transport (issue #491).
    @Getter private Set<VarRequirement> varRequirements;
    /**
     * The starting point of this transport
     */
    @Getter private int origin;
    /**
     * The ending point of this transport
     */
    @Getter private int destination;

    /**
     * Catalog identity of this row, computed once (plan step N3). Per-search availability rebuilds
     * test every usable transport for membership in the exclusion set, and building a fresh
     * {@link TeleportMethod} for each test was the bulk of a rebuild's allocation. Reset when the
     * destination is remapped, the only identity input that changes after parsing.
     */
    private TeleportMethod method;

    public void setDestination(int destination) {
        this.destination = destination;
        this.method = null;
    }

    public TeleportMethod method() {
        TeleportMethod cached = method;
        if (cached == null) {
            cached = TeleportMethod.fromTransport(this);
            method = cached;
        }
        return cached;
    }

    /**
     * The quests required to use this transport
     */
    // Shared immutable empty set by default; see varRequirements above.
    @Getter private Set<Quest> quests;
    /**
     * The item requirements to use this transport
     */
    @Getter private TransportItems itemRequirements;
    /**
     * The type of transport
     */
    @Getter private TransportType type;
    /**
     * The travel waiting time in number of ticks
     */
    @Getter private int duration;
    /**
     * Info to display for this transport. For spirit trees, fairy rings,
     * and others, this is the destination option to pick.
     */
    @Getter private String displayInfo;
    /**
     * If this is an item transport, this tracks if it is consumable (as opposed to
     * having infinite uses)
     */
    @Getter private boolean isConsumable;
    /**
     * The maximum wilderness level that the transport can be used in
     */
    @Getter private int maxWildernessLevel;
    /**
     * Object information for this transport
     */
    @Getter private String objectInfo;

    /** Numeric target in the interaction column (scenery and NPCs have separate ID spaces). */
    public Integer objectId() {
        if (objectInfo == null) return null;
        try {
            return Integer.valueOf(objectInfo.substring(objectInfo.lastIndexOf(' ') + 1));
        }
        catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Advisory note shown to the player on the route step ("fire arrow needed", "can fail").
     * Purely informational — never gates the transport out of routing.
     */
    @Getter private String note;
    /**
     * Per-transport seasonal-league region override. When set, the league-mode
     * region gate ({@code PathfinderConfig#isTransportRegionAllowed}) uses
     * this region for the destination chunk instead of the result of
     * {@code LeagueRegionChecker#getRegion(destination)}. Used for shortcuts
     * whose destination tile sits in a chunk that the wiki classifies under
     * a different region (e.g. Trollheim Wilderness climb — destination chunk
     * is Wilderness, but the wiki lists the shortcut under Asgarnia).
     */
    @Getter private LeagueRegion regionOverride;

    /**
     * Creates a new transport from an origin-only transport
     * and a destination-only transport, and merges requirements
     */
    Transport(Transport origin, Transport destination) {
        this(new TransportBuilder().origin(origin.origin).destination(destination.destination).type(origin.type)
            .mergeRequirements(origin).mergeRequirements(destination)
            .displayInfo(destination.displayInfo).objectInfo(origin.objectInfo)
            .note(destination.note != null ? destination.note : origin.note));
    }

    Transport(TransportRecord record, TransportType transportType) { this(parse(record, transportType)); }

    private static TransportBuilder parse(TransportRecord record, TransportType transportType) {
        var builder = new TransportBuilder().type(transportType);

        // Origin/Destination use hasKey because empty string means LOCATION_PERMUTATION
        if (record.hasKey("Origin")) builder.origin(record.get("Origin"));
        if (record.hasKey("Destination")) builder.destination(record.get("Destination"));
        record.ifPresent("Skills", builder::skillLevels);
        record.ifPresent("Items", builder::itemRequirements);
        record.ifPresent("Quests", builder::quests);
        if (!record.ifPresent("Duration", builder::duration) && transportType == TransportType.TRANSPORT)
            // Object transports (stairs, ladders, doors, gates, dungeon portals, passages) without an
            // explicit duration are NOT free: interacting with the object and crossing takes at least a
            // tick. Pricing them at zero let the search treat them as free shortcuts — e.g. hopping out
            // of a dungeon and back through an exit that shares its surface tile (Stronghold of
            // Security). Specific transports still override this with a larger duration in the data.
            builder.duration(OBJECT_TRANSPORT_MIN_DURATION);
        record.ifPresent("Display info", builder::displayInfo);
        record.ifPresent("Consumable", builder::isConsumable);
        record.ifPresent("Wilderness level", builder::maxWildernessLevel);
        record.ifPresent("menuOption menuTarget objectID", builder::objectInfo);
        record.ifPresent("Note", builder::note);
        record.ifPresent("Varbits", builder::varbits);
        record.ifPresent("VarPlayers", builder::varPlayers);
        record.ifPresent("Region override", builder::regionOverride);

        return builder;
    }

    protected Transport(TransportBuilder builder) {
        origin = builder.origin;
        destination = builder.destination;
        type = builder.type;
        skillLevels = Arrays.equals(builder.skillLevels, NO_SKILLS) ? NO_SKILLS : builder.skillLevels.clone();
        quests = builder.quests.isEmpty() ? Collections.emptySet() : EnumSet.copyOf(builder.quests);
        varRequirements = builder.varRequirements.isEmpty() ? Collections.emptySet() : new HashSet<>(builder.varRequirements);
        itemRequirements = builder.itemRequirements;
        duration = type != null && type.isTeleport() ? Math.max(builder.duration, 1) : builder.duration;
        if (type != null) type = type.refine(skillLevels);
        displayInfo = builder.displayInfo;
        isConsumable = builder.isConsumable;
        maxWildernessLevel = builder.maxWildernessLevel;
        objectInfo = builder.objectInfo;
        note = builder.note;
        if (itemRequirements != null && note != null && note.startsWith("Spellbook Swap"))
            itemRequirements = itemRequirements.withSwap(true);
        regionOverride = builder.regionOverride;
    }

    /**
     * Load-time flyweight: replaces this transport's requirement objects with shared canonical
     * instances from the supplied pools, so transports with identical item or var requirements share
     * one {@code TransportItems}/{@code VarRequirement} instance (and the int[] arrays inside them)
     * rather than each holding a distinct copy (issue #491). Identical requirements are extremely
     * common across the permuted transport rows. The pools are local to loading and discarded after.
     */
    void internRequirements(LoadInterner interner) {
        itemRequirements = interner.items.intern(itemRequirements);
        displayInfo = interner.strings.intern(displayInfo);
        objectInfo = interner.strings.intern(objectInfo);
        if (!varRequirements.isEmpty()) {
            Set<VarRequirement> interned = new HashSet<>(varRequirements.size() * 2);
            for (var requirement : varRequirements) interned.add(interner.variables.intern(requirement));
            // Transports with identical var requirements (very common across permutations) share one
            // read-only Set instead of each keeping a copy.
            varRequirements = interner.variableSets.intern(interned);
        }
        if (!quests.isEmpty()) quests = interner.questSets.intern(quests);
    }

    @Override public String toString() {
        return coordinate(origin) + " to " + coordinate(destination);
    }

    private static String coordinate(int tile) {
        return "(" + WorldPointUtil.unpackWorldX(tile) + ", " + WorldPointUtil.unpackWorldY(tile) + ", "
            + WorldPointUtil.unpackWorldPlane(tile) + ")";
    }

    /**
     * Whether the transport has one or more quest requirements
     */
    public boolean isQuestLocked() { return !quests.isEmpty(); }

    /**
     * Whether this transport is of the given type.
     */
    public boolean isType(TransportType type) { return type.equals(this.type); }

    /**
     * Whether this transport's display info contains the given substring.
     * Returns false if displayInfo is null.
     */
    public boolean hasDisplayInfo(String substring) { return displayInfo != null && displayInfo.contains(substring); }

    /**
     * Whether this transport can be used at the given wilderness level.
     */
    public boolean isUsableAtWildernessLevel(int wildernessLevel) {
        return !type.isTeleport() || wildernessLevel <= maxWildernessLevel;
    }

    /**
     * Gets varbit requirements (filtered from varRequirements).
     * For backward compatibility with code that needs separate varbit access.
     */
    public Set<VarRequirement> getVarbits() { return varsOfType(true); }

    /**
     * Whether this transport has a varbit requirement with the given ID.
     */
    public boolean hasVarbit(int varbitId) {
        for (var req : varRequirements) {
            if (req.isVarbit() && req.getId() == varbitId) return true;
        }
        return false;
    }

    /**
     * Gets varplayer requirements (filtered from varRequirements).
     * For backward compatibility with code that needs separate varplayer access.
     */
    public Set<VarRequirement> getVarPlayers() { return varsOfType(false); }

    private Set<VarRequirement> varsOfType(boolean varbit) {
        Set<VarRequirement> result = new HashSet<>();
        for (var req : varRequirements) if (varbit ? req.isVarbit() : req.isVarPlayer()) result.add(req);
        return result;
    }

    @Accessors(fluent = true) public static class TransportBuilder {
        private final int[] skillLevels = new int[NO_SKILLS.length];
        private final Set<VarRequirement> varRequirements = new HashSet<>();
        private final Set<Quest> quests = new HashSet<>();
        @Setter private int origin = UNDEFINED_ORIGIN;
        @Setter private int destination = UNDEFINED_DESTINATION;
        @Setter private TransportItems itemRequirements;
        @Setter private TransportType type;
        private int duration;
        @Setter private String displayInfo;
        private boolean isConsumable;
        private int maxWildernessLevel = -1;
        @Setter private String objectInfo;
        private String note;
        private LeagueRegion regionOverride;

        private TransportBuilder mergeRequirements(Transport endpoint) {
            itemRequirements = TransportItems.merge(itemRequirements, endpoint.itemRequirements);
            return startSkillLevels(endpoint.skillLevels).quests(endpoint.quests).varRequirements(endpoint.varRequirements)
                .duration(endpoint.duration).isConsumable(endpoint.isConsumable)
                .maxWildernessLevel(endpoint.maxWildernessLevel).regionOverride(endpoint.regionOverride);
        }

        @Tolerate public TransportBuilder origin(String value) {
            return origin(FieldParser.POINT.parse(value));
        }

        @Tolerate public TransportBuilder destination(String value) {
            return destination(FieldParser.POINT.parse(value));
        }

        public TransportBuilder skillLevels(String value) {
            int[] parsedSkills = FieldParser.SKILLS.parse(value);
            for (int i = 0; i < skillLevels.length; i++) {
                if (parsedSkills[i] > 0) skillLevels[i] = parsedSkills[i];
            }
            return this;
        }

        public TransportBuilder startSkillLevels(int[] otherSkillLevels) {
            for (int i = 0; i < skillLevels.length; i++)
                this.skillLevels[i] = Math.max(this.skillLevels[i], otherSkillLevels[i]);
            return this;
        }

        public TransportBuilder quests(Set<Quest> quests) {
            this.quests.addAll(quests);
            return this;
        }

        public TransportBuilder quests(String value) { return quests(FieldParser.QUESTS.parse(value)); }

        @Tolerate public TransportBuilder itemRequirements(String value) {
            return itemRequirements(FieldParser.ITEMS.parse(value));
        }

        public TransportBuilder duration(int duration) {
            this.duration = Math.max(this.duration, duration);
            return this;
        }

        public TransportBuilder duration(String value) {
            duration = parseInteger(value, duration, "tick duration");
            return this;
        }

        public TransportBuilder note(String note) {
            this.note = (note == null || note.isEmpty()) ? null : note;
            return this;
        }

        public TransportBuilder isConsumable(boolean isConsumable) {
            this.isConsumable |= isConsumable;
            return this;
        }

        public TransportBuilder isConsumable(String value) {
            this.isConsumable = "T".equals(value) || "yes".equalsIgnoreCase(value);
            return this;
        }

        public TransportBuilder maxWildernessLevel(int maxWildernessLevel) {
            this.maxWildernessLevel = Math.max(this.maxWildernessLevel, maxWildernessLevel);
            return this;
        }

        public TransportBuilder maxWildernessLevel(String value) {
            maxWildernessLevel = parseInteger(value, maxWildernessLevel, "wilderness level");
            return this;
        }

        private static int parseInteger(String text, int fallback, String field) {
            if (text != null && !text.isEmpty()) {
                try {
                    return Integer.parseInt(text);
                }
                catch (NumberFormatException e) {
                    log.error("Invalid {}: {}", field, text);
                }
            }
            return fallback;
        }

        public TransportBuilder regionOverride(LeagueRegion regionOverride) {
            if (regionOverride != null) this.regionOverride = regionOverride;
            return this;
        }

        public TransportBuilder regionOverride(String value) {
            if (value != null && !value.isEmpty()) {
                try {
                    this.regionOverride = LeagueRegion.valueOf(value.trim().toUpperCase());
                }
                catch (IllegalArgumentException e) {
                    log.error("Invalid region override: {}", value);
                }
            }
            return this;
        }

        public TransportBuilder varRequirements(Set<VarRequirement> requirements) {
            this.varRequirements.addAll(requirements);
            return this;
        }

        public TransportBuilder varbits(String value) { return varRequirements(FieldParser.VARBITS.parse(value)); }

        public TransportBuilder varPlayers(String value) {
            return varRequirements(FieldParser.VARPLAYERS.parse(value));
        }

        public Transport build() { return new Transport(this); }
    }
}
