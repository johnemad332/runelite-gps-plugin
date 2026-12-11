package gps.transport.requirement;

import java.util.*;
import java.util.function.Function;

import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * Represents all item requirements for a transport.
 * All requirements must be satisfied.
 */
@Getter @EqualsAndHashCode public class TransportItems {
    private final List<ItemRequirement> requirements;

    public TransportItems(List<ItemRequirement> requirements) { this.requirements = List.copyOf(requirements); }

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
