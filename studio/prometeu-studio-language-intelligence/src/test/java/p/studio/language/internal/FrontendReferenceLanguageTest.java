package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.*;
import p.studio.language.api.*;

class FrontendReferenceLanguageTest {
    private DeclarationSnapshot snapshot() {
        var source =
                new HighlightSource(
                        Path.of("main.pbs"), "foo", "PROJECT", "main.pbs", "pbs", false);
        return new DeclarationSnapshot(
                new HighlightSnapshot(source, List.of(source), "v1"), 0, true);
    }

    @Test
    void preservesSelectionAndLocationsAcrossAdapter() {
        var target =
                new DeclarationTarget(
                        Path.of("main.pbs"), 0, 3, "foo", DeclarationTargetKind.DECLARATION);
        var language =
                new FrontendReferenceLanguage((request, selected, cancelled) -> {
                    assertEquals("v1", request.sources().contextIdentity());
                    assertEquals(target.sourceKey(), selected.orElseThrow().sourceKey());
                    return new FrontendUsagesResult(
                            FrontendUsagesStatus.COMPLETE,
                            List.of(selected.orElseThrow()),
                            List.of(new FrontendUsageLocation(target.sourceKey(), 4, 7)));
                });
        var result = language.search(snapshot(), Optional.of(target), () -> false);
        assertEquals(ReferenceStatus.COMPLETE, result.status());
        assertEquals(List.of(target), result.declarations());
        assertEquals(List.of(new ReferenceLocation(target.sourceKey(), 4, 7)), result.usages());
    }

    @Test
    void reportsCancellationAndFailure() {
        var cancelled =
                new FrontendReferenceLanguage((request, selected, stop) -> {
                    throw new CancellationException();
                });
        var failed =
                new FrontendReferenceLanguage((request, selected, stop) -> {
                    throw new IllegalStateException();
                });
        assertEquals(
                ReferenceStatus.CANCELLED,
                cancelled.search(snapshot(), Optional.empty(), () -> false).status());
        assertEquals(
                ReferenceStatus.CANCELLED,
                failed.search(snapshot(), Optional.empty(), () -> true).status());
        assertEquals(
                ReferenceStatus.FAILED,
                failed.search(snapshot(), Optional.empty(), () -> false).status());
    }
}
