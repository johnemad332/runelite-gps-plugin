package gps.transport.parser;

import net.runelite.api.*;

/**
 * Parses skill level requirements from TSV field values.
 *
 * <p>
 * Format: {@code level skillName} (space-separated), multiple separated by
 * semicolons
 * </p>
 * <p>
 * Example: {@code 70 Agility;50 Strength}
 * </p>
 * <p>
 * Special skills: "Total level", "Combat level", "Quest points"
 * </p>
 */
public class SkillRequirementParser implements FieldParser<int[]> {
    private static final Skill[] SKILLS = Skill.values();
    private static final String[] EXTRA = {"total", "combat", "quest"};

    @Override public int[] parse(String value) {
        var skillLevels = new int[SKILLS.length + EXTRA.length];

        if (value == null) return skillLevels;

        try {
            for (var requirement : value.split(";")) {
                if (requirement.isEmpty()) continue;
                String[] levelAndSkill = requirement.split(" ");
                if (levelAndSkill.length != 2) {
                    ParseErrors.record("skill", requirement);
                    continue;
                }

                int level = Integer.parseInt(levelAndSkill[0]);
                String name = levelAndSkill[1];
                for (Skill skill : SKILLS) if (skill.getName().equals(name)) skillLevels[skill.ordinal()] = level;
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                for (int i = 0; i < EXTRA.length; i++) if (lower.startsWith(EXTRA[i])) skillLevels[SKILLS.length + i] = level;
            }
        }
        catch (NumberFormatException e) {
            ParseErrors.record("skill", value);
        }

        return skillLevels;
    }
}
