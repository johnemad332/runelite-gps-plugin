package gps;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;

/**
 * The ranking preferences (plan step L14, out of the plugin class): per-method tiers (see
 * MethodPriority), the walk preference and the bank bias, and the effective order they produce.
 * Preferences re-rank the routes a generation found; they never touch the search. Exclusion is
 * not a tier here: it lives in the plugin's exclusion set (it affects the search) and reads back
 * as EXCLUDED, a mask over the stored tier so re-including restores the user's tuning.
 */
@RequiredArgsConstructor final class RoutePreferences {
    static final String CONFIG_KEY_PRIORITIES = "methodPriorities";
    static final String CONFIG_KEY_WALK_PREFERENCE = "walkPreferenceSeconds";
    static final String CONFIG_KEY_BANK_PREFERENCE = "bankPreferenceSeconds";

    /** One serialized priority entry (method identity + tier), for the config JSON. */
    @RequiredArgsConstructor private static final class PriorityEntry {
        final TeleportMethod method;
        final MethodPriority priority;
    }

    // Method -> ranking-bias tier. EXCLUDED and NORMAL never appear here.
    private final Map<TeleportMethod, MethodPriority> priorities = new ConcurrentHashMap<>();
    // The plugin's live exclusion set, read for the EXCLUDED mask.
    private final Set<TeleportMethod> exclusions;
    private final BooleanSupplier keepSailingFirst;
    private final ChoiceStore store;

    private volatile int walkPreferenceSeconds;
    private volatile int bankPreferenceSeconds;

    /** The method's tier: EXCLUDED when in the exclusion set, else its stored tier or NORMAL. */
    MethodPriority priorityOf(TeleportMethod method) {
        if (exclusions.contains(method)) return MethodPriority.EXCLUDED;
        return priorities.getOrDefault(method, MethodPriority.NORMAL);
    }

    /** Stores a ranking tier (NORMAL removes the entry) and persists. EXCLUDED is not a stored tier. */
    void setTier(TeleportMethod method, MethodPriority tier) {
        if (tier == MethodPriority.EXCLUDED) throw new IllegalArgumentException("exclusion is not a stored tier");
        if (tier == MethodPriority.NORMAL) priorities.remove(method);
        else priorities.put(method, tier);
        save();
    }

    /** The walk-preference bias in seconds (negative effective ETA for the pure-walk route). */
    int walkPreferenceSeconds() { return walkPreferenceSeconds; }

    void setWalkPreferenceSeconds(int seconds) {
        store.saveSeconds(CONFIG_KEY_WALK_PREFERENCE, seconds);
        walkPreferenceSeconds = seconds;
    }

    /** The bank-detour bias in seconds: positive prefers via-bank routes, negative avoids them. */
    int bankPreferenceSeconds() { return bankPreferenceSeconds; }

    void setBankPreferenceSeconds(int seconds) {
        store.saveSeconds(CONFIG_KEY_BANK_PREFERENCE, seconds);
        bankPreferenceSeconds = seconds;
    }

    /**
     * The route's ranking adjustment in seconds: the sum of its methods' tiers, less the bank
     * bias for a via-bank route; or, for the pure-walk route, minus the walk preference (walking
     * wins ties up to that many seconds).
     */
    int adjustmentSeconds(RouteOption route) {
        if (route.getMethods().isEmpty()) return -walkPreferenceSeconds;
        int seconds = 0;
        for (var method : route.getMethods())
            seconds += priorities.getOrDefault(method, MethodPriority.NORMAL).adjustSeconds;
        if (route.isViaBank()) seconds -= bankPreferenceSeconds;
        return seconds;
    }

    /** Keep the fastest usable recommendation first. Apply arrival and preference ordering to the remaining options. */
    private Comparator<RouteOption> effectiveOrder(Predicate<RouteOption> reaches) {
        return Comparator.<RouteOption, Boolean>comparing(r -> !reaches.test(r)).thenComparing(r -> !r.isUsableNow())
            .thenComparing(r -> r.needsHost())
            // At the helm, routes that STAY ON THE WATER outrank disembark-and-teleport chains
            // (capture 20260829-204334: every offer abandoned the boat at the nearest mooring
            // because the tick math favors teleports; a sailor mid-task wants the sea route
            // first, the land chains listed below). Sailing-section toggle, on by default.
            .thenComparingInt(r -> keepSailingFirst.getAsBoolean() && !r.isPureSail() ? 1 : 0)
            .thenComparingInt(r -> r.getTotalCost() + MethodPriority.unitsFromSeconds(adjustmentSeconds(r)))
            .thenComparing(RouteOption.FEWER_STOPS);
    }

    /** A copy of the routes in effective order (stable). */
    List<RouteOption> sorted(List<RouteOption> routes) { return sorted(routes, RouteOption::isReached); }

    List<RouteOption> sorted(List<RouteOption> routes, Predicate<RouteOption> reaches) {
        List<RouteOption> sorted = new ArrayList<>(routes);
        sorted.sort(effectiveOrder(reaches));
        return sorted;
    }

    private void save() {
        List<PriorityEntry> entries = new ArrayList<>();
        priorities.forEach((method, tier) -> entries.add(new PriorityEntry(method, tier)));
        store.saveJson(CONFIG_KEY_PRIORITIES, entries);
    }

    /** Loads the persisted tiers and biases at plugin start or profile change. */
    void load() {
        priorities.clear();
        Map<TeleportMethod, MethodPriority> migrated = new HashMap<>();
        for (var entry : store.loadList(CONFIG_KEY_PRIORITIES, PriorityEntry[].class)) {
            if (entry != null && entry.method != null && entry.method.getType() != null && entry.priority != null
                && entry.priority != MethodPriority.NORMAL && entry.priority != MethodPriority.EXCLUDED) {
                var current = entry.method.currentSavedIdentity();
                if (current == entry.method) priorities.put(current, entry.priority);
                else migrated.put(current, entry.priority);
            }
        }
        if (!migrated.isEmpty()) {
            migrated.forEach(priorities::putIfAbsent);
            save();
        }
        walkPreferenceSeconds = store.seconds(CONFIG_KEY_WALK_PREFERENCE);
        bankPreferenceSeconds = store.seconds(CONFIG_KEY_BANK_PREFERENCE);
    }
}
