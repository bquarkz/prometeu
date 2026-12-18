package p.studio.lsp.services.protocol.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.Test;
import p.studio.lsp.messages.BaselineCodeAction;
import p.studio.lsp.messages.BaselineCodeActions;
import p.studio.lsp.messages.BaselineCompletion;
import p.studio.lsp.messages.BaselineCompletionItem;
import p.studio.lsp.messages.BaselineCompletionItemKind;
import p.studio.lsp.messages.BaselineDefinition;
import p.studio.lsp.messages.BaselineDefinitionLocation;
import p.studio.lsp.messages.BaselineDocumentAnalysis;
import p.studio.lsp.messages.BaselineDocumentIssue;
import p.studio.lsp.messages.BaselineDocumentLink;
import p.studio.lsp.messages.BaselineDocumentLinks;
import p.studio.lsp.messages.BaselineDocumentSymbol;
import p.studio.lsp.messages.BaselineDocumentSymbolKind;
import p.studio.lsp.messages.BaselineDocumentSymbols;
import p.studio.lsp.messages.BaselineEditorPalette;
import p.studio.lsp.messages.BaselineIssueSeverity;
import p.studio.lsp.messages.BaselineReferences;
import p.studio.lsp.messages.BaselineSemanticHostProjection;
import p.studio.lsp.messages.BaselineSemanticHostProjectionEntry;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.BaselineSignature;
import p.studio.lsp.messages.BaselineSignatureHelp;
import p.studio.lsp.messages.BaselineTokenStyle;
import p.studio.lsp.messages.BaselineVisualTheme;
import p.studio.lsp.messages.BaselineWorkspaceSymbol;
import p.studio.lsp.messages.BaselineWorkspaceSymbols;

final class Lsp4jProtocolMessageMapperTest {

    @Test
    void initializeResultPublishesCanonicalKeysAndHostProjectionPayload() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var description =
                new BaselineServerDescription(
                        "demo",
                        "1",
                        "pbs",
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        List.of("demo-keyword"),
                        List.of(
                                new BaselineSemanticHostProjection(
                                        "sample-host",
                                        List.of(
                                                new BaselineSemanticHostProjectionEntry(
                                                        "demo-keyword",
                                                        "keyword",
                                                        List.of("declaration"),
                                                        "variable",
                                                        List.of())))),
                        List.of(
                                new BaselineVisualTheme(
                                        "demo-default",
                                        "Demo Default",
                                        new BaselineEditorPalette(
                                                "#111111", "#222222", "#333333", "#444444",
                                                "#555555", "#666666", "#777777"),
                                        List.of(
                                                new BaselineTokenStyle(
                                                        "demo-keyword",
                                                        "#888888",
                                                        false,
                                                        false,
                                                        false))),
                                new BaselineVisualTheme(
                                        "demo-light",
                                        "Demo Light",
                                        new BaselineEditorPalette(
                                                "#111111", "#eeeeee", "#eeeeee", "#222222",
                                                "#eeeeee", "#444444", "#222222"),
                                        List.of(
                                                new BaselineTokenStyle(
                                                        "demo-keyword",
                                                        "#444444",
                                                        false,
                                                        false,
                                                        false)),
                                        BaselineVisualTheme.ThemeTone.LIGHT)),
                        "demo-default");

        final InitializeResult result = mapper.mapInitializeResult(description);

        assertEquals(
                List.of("."),
                result.getCapabilities().getCompletionProvider().getTriggerCharacters());
        assertEquals(
                List.of("(", ","),
                result.getCapabilities().getSignatureHelpProvider().getTriggerCharacters());
        assertEquals(Boolean.TRUE, result.getCapabilities().getDefinitionProvider().getLeft());
        assertEquals(Boolean.TRUE, result.getCapabilities().getReferencesProvider().getLeft());
        assertEquals(Boolean.TRUE, result.getCapabilities().getDocumentSymbolProvider().getLeft());
        assertEquals(Boolean.TRUE, result.getCapabilities().getWorkspaceSymbolProvider().getLeft());
        assertEquals(
                Boolean.TRUE,
                result.getCapabilities().getRenameProvider().getRight().getPrepareProvider());
        assertEquals(
                List.of(CodeActionKind.QuickFix),
                result.getCapabilities().getCodeActionProvider().getRight().getCodeActionKinds());
        assertEquals(
                Boolean.FALSE,
                result.getCapabilities().getCodeActionProvider().getRight().getResolveProvider());
        assertEquals(
                Boolean.FALSE,
                result.getCapabilities().getDocumentLinkProvider().getResolveProvider());
        assertEquals(Boolean.TRUE, result.getCapabilities().getFoldingRangeProvider().getLeft());
        assertEquals(Boolean.TRUE, result.getCapabilities().getSelectionRangeProvider().getLeft());
        assertEquals(
                Boolean.TRUE, result.getCapabilities().getDocumentFormattingProvider().getLeft());
        assertNull(result.getCapabilities().getDocumentRangeFormattingProvider());
        assertNull(result.getCapabilities().getDocumentOnTypeFormattingProvider());
        assertEquals(Boolean.TRUE, result.getCapabilities().getCallHierarchyProvider().getLeft());
        assertNull(result.getCapabilities().getTypeHierarchyProvider());

        final var experimental =
                assertInstanceOf(Map.class, result.getCapabilities().getExperimental());
        final var visuals = assertInstanceOf(Map.class, experimental.get("prometeuVisualThemes"));
        assertEquals("demo-default", visuals.get("activeVisualThemeId"));
        final var themes = assertInstanceOf(List.class, visuals.get("visualThemes"));
        assertEquals("UNSPECIFIED", assertInstanceOf(Map.class, themes.getFirst()).get("tone"));
        assertEquals("LIGHT", assertInstanceOf(Map.class, themes.getLast()).get("tone"));
        final var semanticPayload =
                assertInstanceOf(Map.class, experimental.get("prometeuSemanticHostProjections"));
        assertEquals("pbs", semanticPayload.get("frontendLanguageId"));
        assertEquals(List.of("demo-keyword"), semanticPayload.get("semanticKeys"));

        final var hostProjectionPayloads =
                assertInstanceOf(List.class, semanticPayload.get("hostProjections"));
        final var firstHostProjection =
                assertInstanceOf(Map.class, hostProjectionPayloads.getFirst());
        assertEquals("sample-host", firstHostProjection.get("hostId"));

        final var tokenProjectionPayloads =
                assertInstanceOf(List.class, firstHostProjection.get("tokenProjections"));
        final var firstTokenProjection =
                assertInstanceOf(Map.class, tokenProjectionPayloads.getFirst());
        assertEquals("demo-keyword", firstTokenProjection.get("semanticKey"));
        assertEquals("keyword", firstTokenProjection.get("hostTokenType"));
        assertEquals(List.of("declaration"), firstTokenProjection.get("hostTokenModifiers"));
        assertEquals("variable", firstTokenProjection.get("fallbackTokenType"));
    }

    @Test
    void completionAndSignatureHelpMapToLspPayloads() {
        final var mapper = new Lsp4jProtocolMessageMapper();

        final var completion =
                mapper.mapCompletion(
                        new BaselineCompletion(
                                false,
                                List.of(
                                        new BaselineCompletionItem(
                                                "blend",
                                                BaselineCompletionItemKind.METHOD,
                                                "blend(dx: int, dy: int) -> int",
                                                "method docs"))));
        assertEquals(1, completion.getItems().size());
        assertEquals("blend", completion.getItems().getFirst().getLabel());
        assertEquals(
                "blend(dx: int, dy: int) -> int", completion.getItems().getFirst().getDetail());
        assertFalse(completion.getItems().getFirst().getDetail().contains("arg0"));
        final var documentation =
                assertInstanceOf(Either.class, completion.getItems().getFirst().getDocumentation());
        assertTrue(documentation.isRight());

        final var signatureHelp =
                mapper.mapSignatureHelp(
                        new BaselineSignatureHelp(
                                List.of(
                                        new BaselineSignature(
                                                "mix(left: int, right: int) -> int",
                                                List.of("left: int", "right: int"),
                                                "")),
                                0,
                                1));
        assertEquals(1, signatureHelp.getSignatures().size());
        assertEquals(
                "mix(left: int, right: int) -> int",
                signatureHelp.getSignatures().getFirst().getLabel());
        assertFalse(signatureHelp.getSignatures().getFirst().getLabel().contains("arg0"));
        assertEquals(
                "left: int",
                signatureHelp
                        .getSignatures()
                        .getFirst()
                        .getParameters()
                        .getFirst()
                        .getLabel()
                        .getLeft());
        assertEquals(1, signatureHelp.getActiveParameter());
    }

    @Test
    void definitionMapsPhysicalFileLocations() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var locations =
                mapper.mapDefinition(
                        new BaselineDefinition(
                                List.of(
                                        new BaselineDefinitionLocation(
                                                "file:///tmp/demo.pbs", 2, 3, 2, 9))));
        assertEquals(1, locations.size());
        assertEquals("file:///tmp/demo.pbs", locations.getFirst().getUri());
        assertEquals(2, locations.getFirst().getRange().getStart().getLine());
        assertEquals(3, locations.getFirst().getRange().getStart().getCharacter());
        assertEquals(9, locations.getFirst().getRange().getEnd().getCharacter());
        assertTrue(mapper.mapDefinition(BaselineDefinition.empty()).isEmpty());
    }

    @Test
    void referencesMapsPhysicalFileLocations() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var locations =
                mapper.mapReferences(
                        new BaselineReferences(
                                List.of(
                                        new BaselineDefinitionLocation(
                                                "file:///tmp/demo.pbs", 2, 3, 2, 9))));
        assertEquals(1, locations.size());
        assertEquals("file:///tmp/demo.pbs", locations.getFirst().getUri());
        assertEquals(3, locations.getFirst().getRange().getStart().getCharacter());
        assertTrue(mapper.mapReferences(BaselineReferences.empty()).isEmpty());
    }

    @Test
    void documentSymbolsMapToHierarchicalDocumentSymbolTrees() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var mapped =
                mapper.mapDocumentSymbols(
                        new BaselineDocumentSymbols(
                                List.of(
                                        new BaselineDocumentSymbol(
                                                "Mode",
                                                BaselineDocumentSymbolKind.ENUM,
                                                "",
                                                0,
                                                0,
                                                0,
                                                28,
                                                0,
                                                14,
                                                0,
                                                18,
                                                List.of(
                                                        new BaselineDocumentSymbol(
                                                                "Idle",
                                                                BaselineDocumentSymbolKind.ENUM,
                                                                "0",
                                                                0,
                                                                19,
                                                                0,
                                                                23,
                                                                0,
                                                                19,
                                                                0,
                                                                23,
                                                                List.of()))),
                                        new BaselineDocumentSymbol(
                                                "Point",
                                                BaselineDocumentSymbolKind.STRUCT,
                                                "",
                                                1,
                                                0,
                                                4,
                                                1,
                                                1,
                                                15,
                                                1,
                                                20,
                                                List.of(
                                                        new BaselineDocumentSymbol(
                                                                "x",
                                                                BaselineDocumentSymbolKind.FIELD,
                                                                "int",
                                                                1,
                                                                21,
                                                                1,
                                                                27,
                                                                1,
                                                                21,
                                                                1,
                                                                22,
                                                                List.of()))))));

        assertEquals(2, mapped.size());
        assertEquals("Mode", mapped.getFirst().getName());
        assertEquals(SymbolKind.Enum, mapped.getFirst().getKind());
        assertEquals("Idle", mapped.getFirst().getChildren().getFirst().getName());
        assertEquals(SymbolKind.EnumMember, mapped.getFirst().getChildren().getFirst().getKind());
        assertEquals("Point", mapped.get(1).getName());
        assertEquals(SymbolKind.Struct, mapped.get(1).getKind());
        assertEquals("x", mapped.get(1).getChildren().getFirst().getName());
        assertEquals(SymbolKind.Field, mapped.get(1).getChildren().getFirst().getKind());
        assertTrue(mapper.mapDocumentSymbols(BaselineDocumentSymbols.empty()).isEmpty());
    }

    @Test
    void workspaceSymbolsMapToFlatSymbolInformation() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var mapped =
                mapper.mapWorkspaceSymbols(
                        new BaselineWorkspaceSymbols(
                                List.of(
                                        new BaselineWorkspaceSymbol(
                                                "blend",
                                                BaselineDocumentSymbolKind.METHOD,
                                                "(dx: int, dy: int) -> int",
                                                "Vec",
                                                "file:///tmp/demo.pbs",
                                                3,
                                                2,
                                                3,
                                                7),
                                        new BaselineWorkspaceSymbol(
                                                "Idle",
                                                BaselineDocumentSymbolKind.ENUM,
                                                "0",
                                                "Mode",
                                                "file:///tmp/demo.pbs",
                                                0,
                                                19,
                                                0,
                                                23))));

        assertEquals(2, mapped.size());
        assertEquals("blend", mapped.getFirst().getName());
        assertEquals("Vec", mapped.getFirst().getContainerName());
        assertEquals(SymbolKind.Method, mapped.getFirst().getKind());
        assertEquals("file:///tmp/demo.pbs", mapped.getFirst().getLocation().getUri());
        assertEquals(2, mapped.getFirst().getLocation().getRange().getStart().getCharacter());
        assertEquals("Idle", mapped.get(1).getName());
        assertEquals(SymbolKind.EnumMember, mapped.get(1).getKind());
        assertTrue(mapper.mapWorkspaceSymbols(BaselineWorkspaceSymbols.empty()).isEmpty());
    }

    @Test
    void diagnosticsPublishStableCodeAndQuickFixesAreEditsNotCommands() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var published =
                mapper.mapDiagnostics(
                        "file:///tmp/demo.pbs",
                        new BaselineDocumentAnalysis(
                                List.of(
                                        new BaselineDocumentIssue(
                                                1,
                                                2,
                                                1,
                                                18,
                                                BaselineIssueSeverity.ERROR,
                                                "pbs",
                                                "Duplicate Doc attribute on the same declaration surface",
                                                "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE"))));
        final var diagnostic = published.getDiagnostics().getFirst();
        assertEquals("pbs", diagnostic.getSource());
        assertEquals("E_SEM_DUPLICATE_RESERVED_ATTRIBUTE", diagnostic.getCode().getLeft());
        assertNull(diagnostic.getData());
        assertTrue(
                diagnostic.getRelatedInformation() == null
                        || diagnostic.getRelatedInformation().isEmpty());

        final var mapped =
                mapper.mapCodeActions(
                        new BaselineCodeActions(
                                List.of(
                                        new BaselineCodeAction(
                                                "Remove duplicate reserved attribute",
                                                "E_SEM_DUPLICATE_RESERVED_ATTRIBUTE",
                                                "file:///tmp/demo.pbs",
                                                1,
                                                2,
                                                1,
                                                18,
                                                ""))),
                        List.of(diagnostic));

        assertEquals(1, mapped.size());
        assertTrue(mapped.getFirst().isRight());
        assertFalse(mapped.getFirst().isLeft());
        final var action = mapped.getFirst().getRight();
        assertEquals(CodeActionKind.QuickFix, action.getKind());
        assertNull(action.getCommand());
        assertEquals(
                "",
                action.getEdit().getChanges().get("file:///tmp/demo.pbs").getFirst().getNewText());
        assertEquals(1, action.getDiagnostics().size());
        assertEquals(diagnostic, action.getDiagnostics().getFirst());
    }

    @Test
    void documentLinksMapRangeAndTargetWithoutResolve() {
        final var mapper = new Lsp4jProtocolMessageMapper();
        final var unsupported = mapper.mapInitializeResult(serverDescription(false));
        assertNull(unsupported.getCapabilities().getDocumentLinkProvider());
        assertNull(unsupported.getCapabilities().getFoldingRangeProvider());
        assertNull(unsupported.getCapabilities().getSelectionRangeProvider());

        final var mapped =
                mapper.mapDocumentLinks(
                        new BaselineDocumentLinks(
                                List.of(
                                        new BaselineDocumentLink(
                                                "file:///tmp/a/source.pbs", 0, 19, 0, 25))));
        assertEquals(1, mapped.size());
        assertEquals("file:///tmp/a/source.pbs", mapped.getFirst().getTarget());
        assertEquals(0, mapped.getFirst().getRange().getStart().getLine());
        assertEquals(19, mapped.getFirst().getRange().getStart().getCharacter());
        assertEquals(25, mapped.getFirst().getRange().getEnd().getCharacter());
        assertNull(mapped.getFirst().getData());
        assertTrue(mapper.mapDocumentLinks(BaselineDocumentLinks.empty()).isEmpty());
    }

    private static BaselineServerDescription serverDescription(
            final boolean documentLinksSupported) {
        return new BaselineServerDescription(
                "demo",
                "1",
                "pbs",
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                true,
                documentLinksSupported,
                documentLinksSupported,
                documentLinksSupported,
                documentLinksSupported,
                documentLinksSupported,
                List.of("demo-keyword"),
                List.of(
                        new BaselineSemanticHostProjection(
                                "sample-host",
                                List.of(
                                        new BaselineSemanticHostProjectionEntry(
                                                "demo-keyword",
                                                "keyword",
                                                List.of(),
                                                "variable",
                                                List.of())))),
                List.of(
                        new BaselineVisualTheme(
                                "demo-default",
                                "Demo Default",
                                new BaselineEditorPalette(
                                        "#111111", "#222222", "#333333", "#444444", "#555555",
                                        "#666666", "#777777"),
                                List.of(
                                        new BaselineTokenStyle(
                                                "demo-keyword", "#888888", false, false, false)))),
                "demo-default");
    }
}
