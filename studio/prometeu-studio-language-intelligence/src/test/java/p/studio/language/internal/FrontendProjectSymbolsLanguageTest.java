package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendStructureResult;
import p.studio.compiler.services.FrontendStructureStatus;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.services.FrontendSymbolPresentation;
import p.studio.compiler.services.FrontendWorkspaceSymbol;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.HighlightSource;

class FrontendProjectSymbolsLanguageTest {
    @Test
    void mapsByteOffsetsAndRejectsRangesOutsideCapturedSource() {
        var source =
                new HighlightSource(Path.of("live.pbs"), "🐧name", "PROJECT", "live", "pbs", false);
        var language =
                new FrontendProjectSymbolsLanguage((sources, query, cancelled) ->
                        new FrontendStructureResult<>(
                                FrontendStructureStatus.COMPLETE,
                                List.of(
                                        new FrontendWorkspaceSymbol(
                                                "name",
                                                FrontendSymbolKind.FUNCTION,
                                                "",
                                                "",
                                                sources.getFirst().path(),
                                                4,
                                                8,
                                                new FrontendSymbolPresentation(
                                                        "name(): Unit", "operation", "override")),
                                        new FrontendWorkspaceSymbol(
                                                "invalid",
                                                FrontendSymbolKind.FUNCTION,
                                                "",
                                                "",
                                                sources.getFirst().path(),
                                                1,
                                                8))));

        var result = language.resolve(List.of(source), "", true, () -> false);

        assertEquals(DeclarationStatus.PARTIAL, result.status());
        var target = result.symbols().getFirst().target();
        assertEquals(source.path(), target.sourceKey());
        assertEquals("name", source.text().substring(target.startUtf16(), target.endUtf16()));
        assertEquals(1, result.symbols().size());
        var presentation = result.symbols().getFirst().presentation();
        assertEquals("name(): Unit", presentation.declaration());
        assertEquals("operation", presentation.kindLabel());
        assertEquals("override", presentation.modifier());
    }

    @Test
    void keepsUnavailableScopeDistinctFromAnEmptySearch() {
        var language =
                new FrontendProjectSymbolsLanguage((sources, query, cancelled) ->
                        new FrontendStructureResult<>(FrontendStructureStatus.COMPLETE, List.of()));

        assertEquals(
                DeclarationStatus.NO_RESULT,
                language.resolve(List.of(), "", true, () -> false).status());
        assertEquals(
                DeclarationStatus.PARTIAL,
                language.resolve(List.of(), "", false, () -> false).status());
    }
}
