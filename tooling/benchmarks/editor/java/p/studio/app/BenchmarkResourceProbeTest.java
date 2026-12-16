package p.studio.app;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkResourceProbeTest {
    @TempDir Path temp;

    @Test void recordsNativeClockBracketsCoverageAndSamplerCostWithoutDesktop() throws Exception {
        Path output = temp.resolve("resources.tsv");
        try (var probe = new BenchmarkResourceProbe(output)) { }
        var rows = Files.readAllLines(output);
        assertTrue(rows.stream().anyMatch(r -> r.startsWith("clock\t") && r.endsWith("\tstart")));
        assertTrue(rows.stream().anyMatch(r -> r.startsWith("clock\t") && r.endsWith("\tend")));
        var sample = rows.stream().filter(r -> r.startsWith("resource\t")).findFirst();
        // A platform access failure is explicit; it must not fabricate a zero CPU/memory sample.
        if (sample.isEmpty()) assertTrue(rows.stream().anyMatch(r -> r.startsWith("sample_error\t")));
        else {
            var fields = sample.get().split("\t");
            assertEquals(13, fields.length);
            assertTrue(Long.parseLong(fields[2]) >= Long.parseLong(fields[1]));
            assertTrue(Long.parseLong(fields[12]) >= -1);
            assertTrue(rows.stream().anyMatch(r -> r.startsWith("process_cpu\t")));
        }
        String coverage = Files.readString(temp.resolve("resources.tsv.coverage.txt"));
        assertTrue(coverage.contains("pressure=unavailable"));
        assertTrue(coverage.contains("dropped=0"));
        assertTrue(coverage.contains("alignmentErrorNs="));
    }
}
