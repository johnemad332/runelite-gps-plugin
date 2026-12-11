package gps;

import com.google.gson.*;
import gps.transport.*;
import java.util.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.config.*;

import static gps.AlternativeRoutesMode.*;

/**
 * The persisted user choices (plan step L15, out of the plugin class): the excluded methods, the
 * routes mode, the search history and the favourite destinations, each as one config value.
 * The plugin owns the live copies; this is where they are read at startup and written on change.
 */
@Slf4j @RequiredArgsConstructor final class ChoiceStore {
    static final String CONFIG_KEY_EXCLUSIONS = "alternativeRoutesExclusions";
    static final String CONFIG_KEY_MODE = "alternativeRoutesMode";
    static final String CONFIG_KEY_BANK_MODE = "previousBankRoutesMode";
    // The search box's recent selections (most recent first).
    static final String CONFIG_KEY_SEARCH_HISTORY = "searchHistory";
    static final String CONFIG_KEY_FAVORITES = "favoriteDestinations";
    static final int FAVORITES_LIMIT = 100;

    // Suppliers: the plugin's injected services arrive after its fields initialise.
    private final Supplier<ConfigManager> configManager;
    private final Supplier<Gson> gson;
    private final String configGroup;

    private String get(String key) { return configManager.get().getConfiguration(configGroup, key); }

    private void put(String key, String value) { configManager.get().setConfiguration(configGroup, key, value); }

    void saveSeconds(String key, int value) { configManager.get().setConfiguration(configGroup, key, value); }

    int seconds(String key) {
        return Objects.requireNonNullElse(configManager.get().getConfiguration(configGroup, key, Integer.class), 0);
    }

    void saveJson(String key, Object value) {
        try {
            put(key, gson.get().toJson(value));
        }
        catch (Exception e) {
            log.warn("Failed to save {}", key, e);
        }
    }

    <T> List<T> loadList(String key, Class<T[]> type) {
        try {
            T[] saved = gson.get().fromJson(get(key), type);
            if (saved != null) return Arrays.asList(saved);
        }
        catch (Exception e) {
            log.warn("Failed to load {}", key, e);
        }
        return List.of();
    }

    void saveExclusions(Set<TeleportMethod> exclusions) { saveJson(CONFIG_KEY_EXCLUSIONS, exclusions); }

    /**
     * The persisted exclusion set. Entries without a type are dropped, and so are seasonal
     * methods: they used to be seeded here as the "disabled by default" mechanism and are gated by
     * the "Enable seasonal transports" toggle now, so any a prior version persisted would linger
     * in the set (and in debug captures) forever. The cleaned set is written back once.
     */
    Set<TeleportMethod> loadExclusions() {
        Set<TeleportMethod> exclusions = new HashSet<>();
        boolean changed = false;
        for (var method : loadList(CONFIG_KEY_EXCLUSIONS, TeleportMethod[].class)) {
            if (method == null || method.getType() == null || method.getType() == TransportType.SEASONAL_TRANSPORTS)
                changed = true;
            else {
                var current = method.currentSavedIdentity();
                exclusions.add(current);
                changed |= current != method;
            }
        }
        if (changed) saveExclusions(exclusions);
        return exclusions;
    }

    void saveMode(String key, AlternativeRoutesMode mode) { put(key, mode.name()); }

    boolean rememberedMissingGear() { return Boolean.parseBoolean(get("includeMissingGear")); }

    void rememberMissingGear(boolean include) { put("includeMissingGear", String.valueOf(include)); }

    AlternativeRoutesMode loadMode(String key) { return decodeRoutesMode(get(key)); }

    /** A mode by name, the legacy 3-mode names mapped onto the Owned/All split, else null. */
    static AlternativeRoutesMode decodeRoutesMode(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return AlternativeRoutesMode.valueOf(value);
        }
        catch (IllegalArgumentException e) {
            switch (value) {
                case "AVAILABLE":
                    return OWNED_INVENTORY;
                case "AVAILABLE_WITH_BANK":
                    return OWNED_WITH_BANK;
                case "ALL_TELEPORTS":
                case "ALL_UNLOCKED":
                    // The unlocked-only middle mode was folded into All.
                    return ALL_EVERYTHING;
                default:
                    log.warn("Unknown alternative-routes mode '{}'", value);
                    return null;
            }
        }
    }

    void saveDestinations(String key, List<Destinations.Entry> entries) {
        put(key, SearchHistory.serialize(entries));
    }

    List<Destinations.Entry> loadDestinations(String key, int limit) {
        return SearchHistory.deserialize(get(key), limit);
    }
}
