package p.studio.compiler.source.diagnostics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.*;

class ConsumedSourceProjectionTest {
    @Test
    void observationAccessNeverRereadsProviderAndDetectsMixedBytes() {
        var reads = new AtomicInteger();
        var handle =
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("main.pbs"),
                        Path.of("/fixture/main.pbs"),
                        0,
                        0,
                        path ->
                                () ->
                                        (reads.incrementAndGet() == 1 ? "first" : "changed")
                                                .getBytes(StandardCharsets.UTF_8));
        assertNull(handle.observedSha256());
        assertTrue(handle.observedText().isEmpty());
        assertEquals(0, reads.get());
        handle.readBytes();
        String first = handle.observedSha256();
        assertEquals("first", handle.observedText().orElseThrow());
        assertEquals(1, reads.get());
        handle.readBytes();
        assertNotEquals(first, handle.observedSha256());
        assertTrue(handle.mixedRevisions());
        assertEquals("changed", handle.observedText().orElseThrow());
        assertEquals(2, reads.get());
    }

    @Test
    void malformedObservedUtf8DoesNotSupplyInventedTextForRangeConversion() {
        var handle =
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("main.pbs"),
                        Path.of("/fixture/main.pbs"),
                        1,
                        0,
                        path -> () -> new byte[] {(byte) 0xff});
        handle.readBytes();
        assertNotNull(handle.observedSha256());
        assertTrue(handle.observedText().isEmpty());
    }

    @Test
    void unicodeRangesRequireMatchingObservedRevisionAndFileIdIsAnalysisLocal() {
        var root = Path.of("/fixture");
        var id = new FileId(7);
        String text = "// á 😀\r\nfn x() {}\n";
        int start = text.substring(0, text.indexOf("x")).getBytes(StandardCharsets.UTF_8).length;
        var issue =
                BuildingIssue.fromDiagnostic(
                        new Diagnostic(
                                Severity.Error,
                                "E_SEM_TEST",
                                "observed",
                                new Span(id, start, start + 1),
                                List.of()));
        var first =
                new SourceReference(7, 0, "/fixture/main.pbs", "main.pbs", "first-digest", false);
        var value =
                CompilerDiagnosticProjection.issues(
                                List.of(issue),
                                Map.of(7, first),
                                Map.of(7, text),
                                root,
                                "analysis-a")
                        .getFirst();
        var origin = (Map<?, ?>) value.get("origin");
        var range = (Map<?, ?>) origin.get("range");
        assertEquals(Map.of("line", 1, "character", 3), range.get("start"));
        assertEquals("first-digest", origin.get("revision"));
        var second =
                new SourceReference(7, 1, "/fixture/other.pbs", "other.pbs", "second-digest", true);
        var other =
                CompilerDiagnosticProjection.issues(
                                List.of(issue),
                                Map.of(7, second),
                                Map.of(7, text),
                                root,
                                "analysis-b")
                        .getFirst();
        assertNotEquals(value.get("issueId"), other.get("issueId"));
        assertEquals("file:///fixture/other.pbs", ((Map<?, ?>) other.get("origin")).get("uri"));
        assertNull(((Map<?, ?>) other.get("origin")).get("range"));
        var missing =
                BuildingIssue.fromDiagnostic(
                        new Diagnostic(
                                Severity.Error,
                                "E_SEM_TEST",
                                "locationless",
                                Span.none(),
                                List.of()));
        assertNull(
                ((Map<?, ?>)
                                CompilerDiagnosticProjection.issues(
                                                List.of(missing), Map.of(), Map.of(), root, "c")
                                        .getFirst()
                                        .get("origin"))
                        .get("range"));
    }
}
