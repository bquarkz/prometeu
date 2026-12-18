package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.ExecutionSources;

final class BreakpointResolverTest {
    @Test
    void resolvesLinesWithCrAndCrLfAndUtf8Bom() {
        String text = "\ufeffa\rb\r\nc\n";
        String sha = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source = new ExecutionSources.Source(7, 0, "/x", "x", "source", sha, text);
        assertEquals(
                new BreakpointResolver.Result(BreakpointResolver.Status.RESOLVED, 10),
                BreakpointResolver.resolve(
                        source, sha, 2, List.of(new BreakpointResolver.Mapping(10, 7, 5, 6))));
        assertEquals(
                new BreakpointResolver.Result(BreakpointResolver.Status.RESOLVED, 20),
                BreakpointResolver.resolve(
                        source, sha, 3, List.of(new BreakpointResolver.Mapping(20, 7, 8, 9))));
    }

    @Test
    void resolvesOnlyAnUnambiguousSpanInTheCapturedRevision() {
        String text = "é\nabc\n";
        String sha = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source = new ExecutionSources.Source(7, 0, "/x", "x", "source", sha, text);
        var a = new BreakpointResolver.Mapping(30, 7, 3, 5);
        var b = new BreakpointResolver.Mapping(20, 7, 3, 5);
        var c = new BreakpointResolver.Mapping(40, 7, 4, 6);
        assertEquals(
                new BreakpointResolver.Result(BreakpointResolver.Status.RESOLVED, 20),
                BreakpointResolver.resolve(source, sha, 2, List.of(a, b)));
        assertEquals(
                BreakpointResolver.Status.AMBIGUOUS,
                BreakpointResolver.resolve(source, sha, 2, List.of(a, c)).status());
        assertEquals(
                BreakpointResolver.Status.AMBIGUOUS,
                BreakpointResolver.resolve(
                                source,
                                sha,
                                2,
                                List.of(a, new BreakpointResolver.Mapping(30, 8, 0, 1)))
                        .status());
        assertEquals(
                BreakpointResolver.Status.AMBIGUOUS,
                BreakpointResolver.resolve(
                                source,
                                sha,
                                2,
                                List.of(
                                        a,
                                        new BreakpointResolver.Mapping(35, 8, 0, 1),
                                        new BreakpointResolver.Mapping(40, 7, 3, 5)))
                        .status());
        assertEquals(
                BreakpointResolver.Status.SOURCE_CHANGED,
                BreakpointResolver.resolve(source, "different", 2, List.of(a)).status());
        assertEquals(
                BreakpointResolver.Status.NO_SYMBOLS,
                BreakpointResolver.resolve(source, sha, 2, null).status());
        assertEquals(
                BreakpointResolver.Status.NO_CODE,
                BreakpointResolver.resolve(source, sha, 1, List.of(a)).status());
        assertEquals(
                BreakpointResolver.Status.INVALID_SYMBOLS,
                BreakpointResolver.resolve(
                                source, sha, 1, List.of(new BreakpointResolver.Mapping(1, 7, 1, 2)))
                        .status());
    }

    @Test
    void resolvesOneStatementWithNestedExpressionSpansToItsFirstInstruction() {
        String text = " let v = outer();\n";
        String sha = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source = new ExecutionSources.Source(7, 0, "/x", "x", "source", sha, text);
        assertEquals(
                new BreakpointResolver.Result(BreakpointResolver.Status.RESOLVED, 34),
                BreakpointResolver.resolve(
                        source,
                        sha,
                        1,
                        List.of(
                                new BreakpointResolver.Mapping(34, 7, 9, 16),
                                new BreakpointResolver.Mapping(40, 7, 1, 17))));
    }
}
