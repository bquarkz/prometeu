package p.studio.compiler.services;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrontendLanguageServiceTest {

    @Test
    void defaultLanguageServiceCapabilitiesAreEmpty() {
        final FrontendLanguageService service = new FrontendLanguageService() {
        };
        final FrontendDocumentRequest request = new FrontendDocumentRequest(
                Path.of("."),
                Path.of("src/main.pbs"),
                "fun main() {}");

        assertTrue(service.semanticTokens(request).isEmpty());
        assertTrue(service.completion(request, 0).isEmpty());
        assertTrue(service.hover(request, 0).isEmpty());
        assertFalse(service.signatureHelpSupported());
        assertTrue(service.signatureHelpTriggerCharacters().isEmpty());
        assertTrue(service.signatureHelpRetriggerCharacters().isEmpty());
        assertEquals(FrontendSignatureHelp.empty(), service.signatureHelp(request, 0));
        assertTrue(service.definition(request, 0).isEmpty());
        assertTrue(service.references(request, 0).isEmpty());
        assertTrue(service.documentSymbols(request).isEmpty());
        assertTrue(service.workspaceSymbols(new FrontendWorkspaceRequest(Path.of("."), "frame")).isEmpty());
        assertTrue(service.prepareEditorialContext(null).isEmpty());
        assertTrue(service.prepareRename(request, 0).isEmpty());
        assertEquals(FrontendRenameResult.Status.UNSUPPORTED, service.rename(request, 0, "renamed").status());
        assertTrue(service.rename(request, 0, "renamed").edits().isEmpty());
        assertFalse(service.documentLinksSupported());
        assertTrue(service.documentLinks(request).isEmpty());
        assertTrue(service.documentLinks(request, null).isEmpty());
        assertFalse(service.foldingRangesSupported());
        assertTrue(service.foldingRanges(request).isEmpty());
        assertTrue(service.foldingRanges(request, null).isEmpty());
        assertFalse(service.callHierarchySupported());
        assertTrue(service.prepareCallHierarchy(request, null, 0).isEmpty());
        assertFalse(service.formattingSupported());
        assertTrue(service.formatDocument(request).isEmpty());
        assertFalse(service.selectionRangesSupported());
        assertTrue(service.selectionRanges(request, List.of(0)).isEmpty());
        assertTrue(service.selectionRanges(request, null, List.of(0)).isEmpty());
        assertFalse(service.codeActionsSupported());
        assertTrue(service.codeActions(request).isEmpty());
        assertTrue(service.codeActions(request, null).isEmpty());
    }

    @Test
    void codeActionAllowsEmptyReplacementAndRejectsBlankIdentity() {
        final Path path = Path.of("src/main.pbs").toAbsolutePath();
        final var action = new FrontendCodeAction(
                " Remove duplicate reserved attribute ",
                " E_SEM_DUPLICATE_RESERVED_ATTRIBUTE ",
                path,
                4,
                12,
                "");
        assertEquals("Remove duplicate reserved attribute", action.title());
        assertEquals("E_SEM_DUPLICATE_RESERVED_ATTRIBUTE", action.diagnosticCode());
        assertEquals("", action.newText());
        assertThrows(IllegalArgumentException.class, () -> new FrontendCodeAction(
                " ",
                "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE",
                path,
                0,
                1,
                ""));
        assertThrows(NullPointerException.class, () -> new FrontendCodeAction(
                "Remove duplicate reserved attribute",
                "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE",
                path,
                0,
                1,
                null));
    }

    @Test
    void documentSymbolRejectsBlankNameAndInvertedRangesAndCopiesChildren() {
        final var child = new FrontendDocumentSymbol(
                "x",
                FrontendSymbolKind.FIELD,
                "int",
                10,
                16,
                10,
                16,
                List.of());
        final var symbol = new FrontendDocumentSymbol(
                " Point ",
                FrontendSymbolKind.STRUCT,
                " ",
                0,
                20,
                8,
                13,
                List.of(child));
        assertEquals("Point", symbol.name());
        assertEquals("", symbol.detail());
        assertEquals(1, symbol.children().size());
        assertEquals("x", symbol.children().getFirst().name());
        assertThrows(UnsupportedOperationException.class, () -> symbol.children().add(child));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDocumentSymbol(
                " ",
                FrontendSymbolKind.FUNCTION,
                "",
                0,
                1,
                0,
                1,
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDocumentSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                -1,
                1,
                0,
                1,
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDocumentSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                5,
                4,
                0,
                1,
                List.of()));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDocumentSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                0,
                1,
                3,
                2,
                List.of()));
    }

    @Test
    void workspaceSymbolNormalizesOptionalTextAndRejectsBlankNameOrInvertedOffsets() {
        final Path path = Path.of("src/main.pbs").toAbsolutePath();
        final var symbol = new FrontendWorkspaceSymbol(
                " blend ",
                FrontendSymbolKind.METHOD,
                " (dx: int) -> int ",
                " Vec ",
                path,
                4,
                9);
        assertEquals("blend", symbol.name());
        assertEquals("(dx: int) -> int", symbol.detail());
        assertEquals("Vec", symbol.containerName());
        assertEquals(path.normalize(), symbol.path());

        assertThrows(IllegalArgumentException.class, () -> new FrontendWorkspaceSymbol(
                " ",
                FrontendSymbolKind.FUNCTION,
                "",
                "",
                path,
                0,
                1));
        assertThrows(NullPointerException.class, () -> new FrontendWorkspaceSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                "",
                null,
                0,
                1));
        assertThrows(IllegalArgumentException.class, () -> new FrontendWorkspaceSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                "",
                path,
                -1,
                0));
        assertThrows(IllegalArgumentException.class, () -> new FrontendWorkspaceSymbol(
                "fn",
                FrontendSymbolKind.FUNCTION,
                "",
                "",
                path,
                5,
                4));
    }

    @Test
    void definitionLocationRejectsBlankPathAndInvertedOffsets() {
        final Path path = Path.of("src/main.pbs").toAbsolutePath();
        final var location = new FrontendDefinitionLocation(path, 4, 9);
        assertEquals(path.normalize(), location.path());
        assertEquals(4, location.startOffset());
        assertEquals(9, location.endOffset());

        assertThrows(NullPointerException.class, () -> new FrontendDefinitionLocation(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDefinitionLocation(path, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new FrontendDefinitionLocation(path, 5, 4));
    }

    @Test
    void completionCandidateNormalizesOptionalText() {
        final var candidate = new FrontendCompletionCandidate(
                " draw ",
                FrontendSymbolKind.FUNCTION,
                " callable ",
                " docs ",
                " stdlib ");

        assertEquals("draw", candidate.label());
        assertEquals("callable", candidate.detail());
        assertEquals("docs", candidate.documentation());
        assertEquals("stdlib", candidate.origin());
    }

    @Test
    void hoverDefaultsToEmptyMarkdownDocumentation() {
        final var hover = new FrontendHover(
                "draw",
                FrontendSymbolKind.FUNCTION,
                null,
                null,
                List.of(new FrontendSignature("draw(x)", List.of("x"), null)),
                null);

        assertEquals("draw", hover.displayName());
        assertTrue(hover.documentation().isBlank());
        assertEquals(FrontendDocumentationFormat.MARKDOWN, hover.documentation().format());
        assertEquals(1, hover.signatures().size());
    }

    @Test
    void signatureHelpRejectsNegativeActiveIndexes() {
        assertThrows(IllegalArgumentException.class, () -> new FrontendSignatureHelp(List.of(), -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new FrontendSignatureHelp(List.of(), 0, -1));
    }
}
