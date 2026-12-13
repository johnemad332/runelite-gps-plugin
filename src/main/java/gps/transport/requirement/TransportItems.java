package gps.transport.requirement;

import java.util.*;
import static net.runelite.api.gameval.ItemID.AETHERRUNE;
import java.util.function.Function;

import lombok.*;

/**
 * Represents all item requirements for a transport.
 * All requirements must be satisfied.
 */
@Getter @EqualsAndHashCode @AllArgsConstructor(access = AccessLevel.PRIVATE) public class TransportItems {
    private final List<ItemRequirement> requirements;

    @With private final boolean swap;

    public TransportItems(List<ItemRequirement> requirements) { this(List.copyOf(requirements), false); }

    // Swap and the destination spell are separate casts. An aether used for cosmic
    // cannot also cover soul. Within one cast the usual combination rule still applies.
    public List<ItemRequirement> forStock(Map<Integer, Integer> held, Map<Integer, Integer> bank, Map<Integer, Integer> pouch) {
        if (!swap || !held.containsKey(AETHERRUNE) && !bank.containsKey(AETHERRUNE) && !pouch.containsKey(AETHERRUNE)) return requirements;
        int aether = 0;
        for (var req : requirements) {
            if (usesAether(req)) aether += Math.max(0, req.getQuantity() - held.getOrDefault(req.getItemIds()[0], 0));
        }
        var needs = new ArrayList<ItemRequirement>();
        for (var req : requirements) {
            if (!usesAether(req)) {
                needs.add(req);
                continue;
            }
            int id = req.getItemIds()[0];
            int pure = Math.min(req.getQuantity(), held.getOrDefault(id, 0));
            int extra = Math.min(req.getQuantity() - pure, Math.max(0, aether - held.getOrDefault(AETHERRUNE, 0)));
            int take = Math.min(extra, bank.getOrDefault(id, 0) + pouch.getOrDefault(id, 0));
            aether -= take;
            if (pure + take > 0) needs.add(new ItemRequirement(new int[]{id}, null, null, pure + take));
        }
        if (aether > 0) needs.add(new ItemRequirement(new int[]{AETHERRUNE}, null, null, aether));
        return needs;
    }

    private boolean usesAether(ItemRequirement req) {
        int[] ids = req.getItemIds();
        return ids != null && ids.length == 2 && ids[1] == AETHERRUNE;
    }

    /** A single real item must be absent from the character. Slot groups and rune substitutes use other rules. */
    public boolean requiresAbsentItem() {
        if (requirements.size() != 1) return false;
        ItemRequirement req = requirements.get(0);
        return req.getQuantity() == 0 && req.getItemIds() != null && req.getItemIds().length == 1
            && req.getStaffIds() == null && req.getOffhandIds() == null;
    }

    /**
     * Merges two TransportItems, combining all requirements from both.
     * If either is null, returns the other.
     */
    public static TransportItems merge(TransportItems first, TransportItems second) {
        if (first == null) return second;
        if (second == null) return first;
        List<ItemRequirement> merged = new ArrayList<>();
        merged.addAll(first.requirements);
        merged.addAll(second.requirements);
        return new TransportItems(merged);
    }

    /**
     * Gets the number of item requirements.
     */
    public int size() { return requirements.size(); }

    private Object[] column(Function<ItemRequirement, ?> value) {
        return requirements.stream().map(value).toArray();
    }

    @Override public String toString() {
        return Arrays.deepToString(new Object[]{column(ItemRequirement::getItemIds), column(ItemRequirement::getStaffIds),
            column(ItemRequirement::getOffhandIds), column(ItemRequirement::getQuantity)});
    }
}
