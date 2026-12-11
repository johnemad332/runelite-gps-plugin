package gps.transport.parser;

import java.util.*;
import lombok.RequiredArgsConstructor;

/**
 * Parses variable requirement strings into VarRequirement objects.
 * Supports both varbit and varplayer requirements.
 *
 * <p>
 * Format: {@code <id><check><value>} where check is one of: = > < & @
 * </p>
 * <p>
 * Multiple requirements are separated by semicolons.
 * </p>
 * <p>
 * Example: {@code 1234=1;5678>10}
 * </p>
 */
@RequiredArgsConstructor public class VarRequirementParser implements FieldParser<Set<VarRequirement>> {
    private final VarRequirement.VarType varType;

    @Override public Set<VarRequirement> parse(String value) {
        Set<VarRequirement> result = new HashSet<>();
        if (value == null || value.isEmpty()) return result;

        try {
            for (var requirement : value.split(";")) {
                if (requirement.isEmpty()) continue;

                List<VarRequirement> clauses = new ArrayList<>();
                for (var clause : requirement.split("\\|\\|")) {
                    VarRequirement parsed = parseRequirement(clause);
                    if (parsed == null) {
                        clauses.clear();
                        break;
                    }
                    clauses.add(parsed);
                }
                if (!clauses.isEmpty()) result.add(VarRequirement.anyOf(clauses));
            }
        }
        catch (NumberFormatException e) {
            ParseErrors.record("var", value);
        }
        return result;
    }

    private VarRequirement parseRequirement(String requirement) {
        for (var checkType : VarCheckType.values()) {
            String[] parts = requirement.split(checkType.getCode());
            if (parts.length == 2) {
                int id = Integer.parseInt(parts[0]);
                int val = Integer.parseInt(parts[1]);
                return new VarRequirement(varType, id, val, checkType);
            }
        }

        ParseErrors.record("var", requirement);
        return null;
    }
}
