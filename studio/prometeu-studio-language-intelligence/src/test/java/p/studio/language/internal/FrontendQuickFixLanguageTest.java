package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendQuickFixProvider.Repair;
import p.studio.compiler.services.FrontendQuickFixProvider.Result;
import p.studio.compiler.services.FrontendQuickFixProvider.Status;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.DiagnosticLocation;
import p.studio.language.api.HighlightSource;

class FrontendQuickFixLanguageTest {
    @Test
    void repairStaysTiedToOneDiagnosticWhenCodeAndRangeAreShared() {
        var source =
                new HighlightSource(Path.of("live.pbs"), "😀name", "PROJECT", "live", "pbs", false);
        var first = diagnostic(source, "syntax", "syntax.issue", "first");
        var second = diagnostic(source, "linking", "linking.issue", "second");
        var language =
                new FrontendQuickFixLanguage((capture, problems, cancelled) -> {
                    assertEquals(2, problems.size());
                    var target = problems.getLast();
                    assertEquals("second", target.identity());
                    assertEquals("linking", target.phase());
                    assertEquals("linking.issue", target.messageTemplate());
                    return new Result(
                            Status.COMPLETE, List.of(new Repair(target, "Fix second", 2, 6, "ok")));
                });
        var result = language.resolve(source, List.of(first, second), () -> false);
        assertEquals(
                List.of(second), result.fixes().stream().map(fix -> fix.diagnostic()).toList());
    }

    private static Diagnostic diagnostic(
            HighlightSource source, String phase, String template, String id) {
        return new Diagnostic(
                Optional.of(new DiagnosticLocation(source.path(), 2, 6)),
                "ERROR",
                "shared",
                phase,
                template,
                Map.of(),
                "message",
                source.path(),
                source.origin(),
                id,
                List.of());
    }
}
