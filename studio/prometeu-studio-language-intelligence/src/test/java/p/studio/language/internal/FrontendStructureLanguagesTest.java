package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendFoldingRegion;
import p.studio.compiler.services.FrontendStructuralSelectionRange;
import p.studio.compiler.services.FrontendStructureResult;
import p.studio.compiler.services.FrontendStructureStatus;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.language.api.StructuralSelectionRange;
import p.studio.language.api.StructureDocument;
import p.studio.language.api.StructureStatus;

class FrontendStructureLanguagesTest {
    @Test
    void structuralSelectionConvertsBothEndpointsAndRejectsCrossingOrSplitRanges() {
        var document = new StructureDocument(Path.of("source"), "🌳foo rest", "PROJECT", false);
        var provider = new FrontendLanguageProvider("test", Optional.empty());
        assertTrue(provider.structuralSelection().isEmpty());
        provider.withStructuralSelection(
                Optional.of((input, anchor, caret, cancelled) -> {
                    assertEquals(6, anchor);
                    assertEquals(5, caret);
                    return new FrontendStructureResult<>(
                            FrontendStructureStatus.COMPLETE,
                            List.of(
                                    new FrontendStructuralSelectionRange(1, 7),
                                    new FrontendStructuralSelectionRange(4, 7),
                                    new FrontendStructuralSelectionRange(5, 9),
                                    new FrontendStructuralSelectionRange(0, 12)));
                }));
        var selection = provider.structuralSelection().orElseThrow();
        var result = selection.analyze(document, 4, 3, () -> false);
        assertEquals(StructureStatus.PARTIAL, result.status());
        assertEquals(
                List.of(new StructuralSelectionRange(2, 5), new StructuralSelectionRange(0, 10)),
                result.items());
        assertEquals(
                StructureStatus.FAILED, selection.analyze(document, 1, 1, () -> false).status());
    }

    @Test
    void independentlyAdaptsOnlyAdvertisedCapabilities() {
        var document = new StructureDocument(Path.of("source"), "🌳\nfoo", "PROJECT", false);
        var provider = new FrontendLanguageProvider("test", Optional.empty());
        assertTrue(provider.documentSymbols().isEmpty());
        assertTrue(provider.folding().isEmpty());

        provider.withStructure(
                Optional.of((input, cancelled) ->
                        new FrontendStructureResult<>(
                                FrontendStructureStatus.COMPLETE,
                                List.of(
                                        new FrontendDocumentSymbol(
                                                "foo",
                                                FrontendSymbolKind.FIELD,
                                                "",
                                                5,
                                                8,
                                                5,
                                                8,
                                                List.of(),
                                                true)))),
                Optional.empty());
        assertTrue(provider.folding().isEmpty());
        var result = provider.documentSymbols().orElseThrow().analyze(document, () -> false);
        assertEquals(StructureStatus.COMPLETE, result.status());
        assertEquals(3, result.items().getFirst().selectionStartUtf16());
        assertEquals(6, result.items().getFirst().selectionEndUtf16());
        assertTrue(result.items().getFirst().mutable());

        provider.withStructure(
                Optional.empty(),
                Optional.of((input, cancelled) ->
                        new FrontendStructureResult<>(
                                FrontendStructureStatus.COMPLETE,
                                List.of(
                                        new FrontendFoldingRegion(0, 8, Optional.of("confirmed")),
                                        new FrontendFoldingRegion(1, 8, Optional.empty())))));
        assertTrue(provider.documentSymbols().isEmpty());
        var folds = provider.folding().orElseThrow().analyze(document, () -> false);
        assertEquals(StructureStatus.PARTIAL, folds.status());
        assertEquals(1, folds.items().size());
        assertEquals(6, folds.items().getFirst().endUtf16());
        assertEquals(Optional.of("confirmed"), folds.items().getFirst().identity());
    }
}
