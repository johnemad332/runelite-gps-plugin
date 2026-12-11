package gps.transport.parser;

/**
 * Interface for parsing string field values into typed objects.
 * Used by TransportRecord to parse TSV field values.
 *
 * @param <T> The type of object produced by this parser
 */
public interface FieldParser<T> {
    // These decoders have no per-row state. Destination and transport data use the same grammar.
    SkillRequirementParser SKILLS = new SkillRequirementParser();
    ItemRequirementParser ITEMS = new ItemRequirementParser();
    QuestParser QUESTS = new QuestParser();
    WorldPointParser POINT = new WorldPointParser();
    VarRequirementParser VARBITS = new VarRequirementParser(VarRequirement.VarType.VARBIT);
    VarRequirementParser VARPLAYERS = new VarRequirementParser(VarRequirement.VarType.VARPLAYER);

    /**
     * Parses a string value into the target type.
     *
     * @param value The string value to parse, may be null or empty
     * @return The parsed value
     */
    T parse(String value);
}
