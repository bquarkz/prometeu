package p.studio.compiler.source.diagnostics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;

class ConsumedSourcesTest {
    @Test
    void capturesConsumedBytesWithoutRereadingAndPreservesVirtualOrigins() {
        var reads = new AtomicInteger();
        var files = new FileTable(1);
        var source =
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("@stdlib/core/sample/main.pbs"),
                        Path.of("/virtual/stdlib/core/sample/main.pbs"),
                        0,
                        0,
                        path ->
                                () -> {
                                    reads.incrementAndGet();
                                    return "// á 😀\r\nfn x(){}".getBytes(StandardCharsets.UTF_8);
                                },
                        SourceHandle.Provenance.INSTALLED);
        files.register(source);
        source.readBytes();
        var capture = ConsumedSources.capture(files, 1024, 10, 4096);
        assertEquals(1, reads.get());
        assertEquals("sdk", capture.getFirst().kind());
        assertEquals("// á 😀\r\nfn x(){}", capture.getFirst().text());
        assertThrows(UnsupportedOperationException.class, () -> capture.clear());
    }

    @Test
    void pathPrefixesDoNotOverrideTypedProvenanceOrInternDistinctSources() {
        var owner = new ProjectId(0);
        var relative = Path.of("@generated/play/bootstrap.pbs");
        var canonical = Path.of("/fixture").resolve(relative);
        var ordinary =
                new SourceHandle(owner, relative, canonical, 0, 0, ignored -> () -> new byte[0]);
        var generated =
                new SourceHandle(
                        owner,
                        relative,
                        canonical,
                        0,
                        0,
                        ignored -> () -> new byte[0],
                        SourceHandle.Provenance.GENERATED);
        var files = new FileTable(1);
        var ordinaryId = files.register(ordinary);
        var generatedId = files.register(generated);
        ordinary.readBytes();
        generated.readBytes();

        assertNotEquals(ordinaryId, generatedId);
        assertEquals(
                List.of("source", "generated"),
                ConsumedSources.capture(files, 100, 2, 1024).stream()
                        .map(ConsumedSources.Source::kind)
                        .toList());
        assertEquals(
                SourceHandle.Provenance.GENERATED,
                SourceReference.snapshot(files).get(generatedId.getId()).provenance());
    }

    @Test
    void refusesUncapturedMixedMalformedAndOverBudgetInputs() {
        var files = new FileTable(1);
        var read = new AtomicInteger();
        var source =
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("main.pbs"),
                        Path.of("/fixture/main.pbs"),
                        0,
                        0,
                        path ->
                                () ->
                                        (read.incrementAndGet() == 1 ? "first" : "other")
                                                .getBytes(StandardCharsets.UTF_8));
        files.register(source);
        assertThrows(
                IllegalStateException.class, () -> ConsumedSources.capture(files, 100, 1, 1000));
        source.readBytes();
        assertThrows(IllegalStateException.class, () -> ConsumedSources.capture(files, 4, 1, 1000));
        assertThrows(
                IllegalStateException.class, () -> ConsumedSources.capture(files, 100, 0, 1000));
        assertThrows(IllegalStateException.class, () -> ConsumedSources.capture(files, 100, 1, 1));
        source.readBytes();
        assertThrows(
                IllegalStateException.class, () -> ConsumedSources.capture(files, 100, 1, 1000));
        var invalid = new FileTable(1);
        var malformed =
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("bad.pbs"),
                        Path.of("/fixture/bad.pbs"),
                        1,
                        0,
                        path -> () -> new byte[] {(byte) 255});
        invalid.register(malformed);
        malformed.readBytes();
        assertThrows(
                IllegalStateException.class, () -> ConsumedSources.capture(invalid, 100, 1, 1000));
    }
}
