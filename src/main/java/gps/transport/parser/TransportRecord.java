package gps.transport.parser;

import java.util.*;
import java.util.function.Consumer;

import lombok.Getter;

/**
 * Represents a single row from a TSV transport file.
 * Provides a clean interface to access field values by name.
 */
@Getter public class TransportRecord {

    /**
     * -- GETTER --
     * Gets the underlying field map.
     */
    private final Map<String, String> fields;

    public TransportRecord(Map<String, String> fields) { this.fields = Map.copyOf(fields); }

    /**
     * Gets a field value by name, or null if not present.
     */
    public String get(String fieldName) { return fields.get(fieldName); }

    /** Applies the decoder to a supplied, non-empty cell. Returns whether it was present. */
    public boolean ifPresent(String field, Consumer<String> parse) {
        String value = get(field);
        if (value == null || value.isEmpty()) return false;
        parse.accept(value);
        return true;
    }

    /**
     * Checks if a field key exists in the record (may have empty value).
     */
    public boolean hasKey(String fieldName) { return fields.containsKey(fieldName); }
}
