package gps;

import java.util.*;

import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import gps.transport.parser.*;
import static gps.transport.Transport.LOCATION_PERMUTATION;

/**
 * Utility loader for destination coordinate sets grouped by feature category.
 * <p>
 * Destination data is stored in tab-separated value (TSV) resources under
 * {@code /destinations/**}. Each file's
 * first non-empty line is treated as a header (leading comment markers
 * {@code #} or {@code # } are stripped) and
 * defines column names. Rows beginning with {@code #} or blank lines are
 * ignored. Columns named "Destination" are
 * parsed as space-delimited triples {@code (x y plane)} that are packed into
 * single {@code int} values via
 * {@link WorldPointUtil#packWorldPoint(int, int, int)}.
 */
@Slf4j public class Destination {
    private static final String BANK_PATH = "/destinations/game_features/bank.tsv";

    private static int coordinate(TransportRecord row) {
        try {
            return FieldParser.POINT.parse(row.get("Destination"));
        }
        catch (NumberFormatException e) {
            log.error("Invalid destination coordinate '{}'", row.get("Destination"), e);
            return LOCATION_PERMUTATION;
        }
    }

    private static void addDestinations(Map<String, Set<Integer>> destinations, String path) {
        String category = path.substring(path.lastIndexOf('/') + 1, path.lastIndexOf('.'));
        for (var row : TsvParser.resourceRecords(path)) {
            int packed = coordinate(row);
            if (packed != LOCATION_PERMUTATION)
                destinations.computeIfAbsent(category, k -> new HashSet<>()).add(packed);
        }
    }

    /**
     * Loads a predefined subset of destination categories from bundled TSV resources.
     *
     * @return a map from destination category key to a set of packed world point integers.
     */
    public static Map<String, Set<Integer>> loadAllFromResources() {
        Map<String, Set<Integer>> destinations = new HashMap<>(10);
        addDestinations(destinations, "/destinations/game_features/altar.tsv");
        addDestinations(destinations, BANK_PATH);
        addDestinations(destinations, "/destinations/training/anvil.tsv");
        addDestinations(destinations, "/destinations/shopping/apothecary.tsv");
        return destinations;
    }

    /**
     * Per-packed-point requirements for bank tiles, parsed from {@code bank.tsv} columns
     * Skills, Quests, Varbits, and VarPlayers (same TSV format as transports).
     * Tiles with no requirement rows behave as {@link DestinationRequirements#EMPTY}.
     */
    public static Map<Integer, DestinationRequirements> loadBankRequirementsFromResources() {
        Map<Integer, DestinationRequirements> requirements = new HashMap<>();
        for (var row : TsvParser.resourceRecords(BANK_PATH)) {
            int packed = coordinate(row);
            if (packed == LOCATION_PERMUTATION) continue;
            var atTile = new DestinationRequirements(FieldParser.SKILLS.parse(row.get("Skills")), FieldParser.QUESTS.parse(row.get("Quests")),
                FieldParser.VARBITS.parse(row.get("Varbits")), FieldParser.VARPLAYERS.parse(row.get("VarPlayers")));
            requirements.merge(packed, atTile, DestinationRequirements::merge);
        }
        return requirements;
    }
}
