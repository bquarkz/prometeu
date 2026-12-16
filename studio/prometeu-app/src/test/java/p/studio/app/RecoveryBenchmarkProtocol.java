package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Checks every input oracle before desktop activity. */
final class RecoveryBenchmarkProtocol {
    record Action(int index, long dueNs, int document, int revision, int offset, String insert, String hash) {}
    record Cell(String frontend, int kib, String load, String initial, int documents, List<Action> actions) {}

    static String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static boolean successor(String actual, String expected, int insertionEnd) {
        if (insertionEnd < 0 || insertionEnd > expected.length() || actual.length() < expected.length()
                || !actual.startsWith(expected.substring(0, insertionEnd))) return false;
        String suffix = expected.substring(insertionEnd);
        int extraEnd = actual.length() - suffix.length();
        return actual.substring(extraEnd).equals(suffix)
                && actual.substring(insertionEnd, extraEnd).chars().allMatch(c -> c == 'w');
    }

    static Cell read(Path manifest, int cellIndex) throws Exception {
        var root = new ObjectMapper().readTree(Files.readString(manifest));
        if (root.path("schema").asInt() != 1 || !root.path("clockUnit").asText().equals("ns"))
            throw new IllegalArgumentException("Unsupported protocol schema/clock");
        var cell = root.path("cells").path(cellIndex);
        String frontend = cell.path("frontend").asText();
        int kib = cell.path("kib").asInt(), count = cell.path("documentCount").asInt();
        if (!List.of("pbs", "benchmark-fixture").contains(frontend) || (kib != 10 && kib != 100)
                || (count != 1 && count != 3)) throw new IllegalArgumentException("Unsupported cell");
        Path corpus = Path.of(root.path("corpus").asText()).toRealPath();
        Path original = Path.of(cell.path("originalPath").asText()).toRealPath();
        if (!original.startsWith(corpus.resolve(frontend).resolve("src"))) throw new IllegalArgumentException("Original outside corpus");
        byte[] bytes = Files.readAllBytes(original);
        String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if (!actual.equals(cell.path("originalSha256").asText())) throw new IllegalArgumentException("Original hash differs");
        String initial = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n');
        if (initial.startsWith("\uFEFF")) initial = initial.substring(1);
        if (!hash(initial).equals(cell.path("normalizedInitialSha256").asText())) throw new IllegalArgumentException("Normalized hash differs");
        var texts = new StringBuilder[count];
        var revisions = new int[count];
        for (int d = 0; d < count; d++) texts[d] = new StringBuilder(initial);
        var actions = new ArrayList<Action>();
        long previous = -1;
        for (var row : cell.path("actions")) {
            var a = new Action(row.path(0).asInt(-1), row.path(1).asLong(-1), row.path(2).asInt(-1),
                    row.path(3).asInt(-1), row.path(4).asInt(-1), row.path(5).asText(), row.path(6).asText());
            if (row.size() != 7 || a.index() != actions.size() || a.dueNs() < 0 || a.dueNs() < previous
                    || a.document() < 0 || a.document() >= count || !a.insert().equals("w")) throw new IllegalArgumentException("Invalid action " + actions.size());
            int d = a.document();
            if (a.revision() != ++revisions[d] || a.offset() < 0 || a.offset() > texts[d].length()) throw new IllegalArgumentException("Invalid revision/offset " + a.index());
            texts[d].insert(a.offset(), a.insert());
            if (!hash(texts[d].toString()).equals(a.hash())) throw new IllegalArgumentException("Oracle differs at " + a.index());
            previous = a.dueNs();
            actions.add(a);
        }
        if (actions.isEmpty()) throw new IllegalArgumentException("No actions");
        return new Cell(frontend, kib, cell.path("load").asText(), initial, count, List.copyOf(actions));
    }
}
