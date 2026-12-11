package gps.transport.parser;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.*;

/**
 * Parses TSV file contents into TransportRecord objects.
 *
 * <p>
 * TSV files should have a header line (optionally starting with #)
 * followed by data lines. Empty lines and lines starting with # are ignored.
 * </p>
 */
public class TsvParser {
    private static final String DELIM_COLUMN = "\t";
    private static final String PREFIX_COMMENT = "#";

    /** Index a named game-data table by its first column, retaining file order. */
    public static <T> Map<String, T> resourceIndex(String path, Function<String[], T> value) {
        Map<String, T> rows = new LinkedHashMap<>();
        for (String[] row : resourceRows(path)) rows.put(row[0], value.apply(row));
        return rows;
    }

    /** A game slot stores two values in separate varbits, listed in slot order. */
    public static int[][] slotVarbits(String path) {
        return resourceRows(path).stream().map(row -> new int[]{Integer.parseInt(row[1]), Integer.parseInt(row[2])})
            .toArray(int[][]::new);
    }

    /** Plain-header game data tables. Leading comments are allowed and trailing empty cells are significant. */
    public static List<String[]> resourceRows(String path) {
        var rows = new ArrayList<String[]>();
        try {
            forEachResourceRow(path, rows::add);
        }
        catch (IOException e) {
            throw new UncheckedIOException(path, e);
        }
        return rows;
    }

    /** Streams large registries so the caller only retains the parsed entries it needs. */
    public static void forEachResourceRow(String path, Consumer<String[]> visit) throws IOException {
        forEachResourceRow(path, true, visit);
    }

    /** Some zone tables label their columns in a comment, so their first non-comment line is data. */
    public static void forEachResourceRow(String path, boolean header, Consumer<String[]> visit) throws IOException {
        InputStream in = TsvParser.class.getResourceAsStream(path);
        if (in == null) throw new FileNotFoundException(path);
        try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || line.startsWith("#")) continue;
                if (header) header = false;
                else visit.accept(line.split("\t", -1));
            }
        }
    }

    /** Transport and destination files name their columns in the first line, often behind '#'. */
    public static List<TransportRecord> resourceRecords(String path) {
        var in = Objects.requireNonNull(TsvParser.class.getResourceAsStream(path), path);
        try (var scanner = new Scanner(in, StandardCharsets.UTF_8)) {
            var records = readRecords(scanner);
            if (scanner.ioException() != null) throw new UncheckedIOException(path, scanner.ioException());
            return records;
        }
    }

    public List<TransportRecord> parse(String contents) {
        try (var scanner = new Scanner(contents)) {
            return readRecords(scanner);
        }
    }

    private static List<TransportRecord> readRecords(Scanner scanner) {
        List<TransportRecord> records = new ArrayList<>();
        if (!scanner.hasNextLine()) return records;
        String[] headers = scanner.nextLine().replaceFirst("^# ?", "").split(DELIM_COLUMN);
        while (scanner.hasNextLine()) {
            String line = scanner.nextLine();
            if (line.startsWith(PREFIX_COMMENT) || line.isBlank()) continue;
            String[] cells = line.split(DELIM_COLUMN, -1);
            Map<String, String> fields = new HashMap<>();
            for (int i = 0; i < Math.min(headers.length, cells.length); i++) fields.put(headers[i], cells[i]);
            records.add(new TransportRecord(fields));
        }
        return records;
    }
}
