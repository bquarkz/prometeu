package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.PbsFrontendLanguageService;
import p.studio.compiler.PbsSemanticTokenProvider;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsSemanticTokenOverlayTest {

    @Test
    void resolvedFunctionUseReplacesTheIdentifierBaseline() {
        final String source =
                """
                fn helper() -> int {
                  return 1;
                }

                fn main() -> int {
                  return helper;
                }
                """;
        final PbsAst.File ast =
                PbsParser.parse(
                        PbsLexer.lex(source, FileId.none(), DiagnosticSink.empty()),
                        FileId.none(),
                        DiagnosticSink.empty());
        final var service = new PbsFrontendLanguageService();
        final var tokens =
                service.semanticTokens(
                        new FrontendDocumentRequest(Path.of("."), Path.of("demo.pbs"), source),
                        new FrontendEditorialContext(
                                ast, ReadOnlyList.empty(), FESurfaceContext.empty()));

        assertEquals(
                PbsSemanticKind.FUNCTION.semanticKey(), keyAt(source, tokens, "return helper"));
        assertTrue(
                tokens.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.KEYWORD.semanticKey())));
    }

    @Test
    void distinguishesParameterAndLocalBindingsAcrossAShadowAndClassifiesFields() {
        final String source =
                """
                declare struct Box(pub field: int);
                fn main(value: int) -> int {
                  let box: Box = new Box(value);
                  let outer = value;
                  if true {
                    let value: int = 2;
                    let inside = value;
                  }
                  return box.field + value;
                }
                """;
        final PbsAst.File ast =
                PbsParser.parse(
                        PbsLexer.lex(source, FileId.none(), DiagnosticSink.empty()),
                        FileId.none(),
                        DiagnosticSink.empty());
        final var service = new PbsFrontendLanguageService();
        final var request = new FrontendDocumentRequest(Path.of("."), Path.of("demo.pbs"), source);
        final var overlaid =
                service.semanticTokens(
                        request,
                        new FrontendEditorialContext(
                                ast, ReadOnlyList.empty(), FESurfaceContext.empty()));

        assertRole(source, overlaid, "pub field:", "field", PbsSemanticKind.FIELD);
        assertRole(source, overlaid, "main(value:", "value", PbsSemanticKind.PARAMETER);
        assertRole(source, overlaid, "let outer = value", "value", PbsSemanticKind.PARAMETER);
        assertRole(source, overlaid, "let value:", "value", PbsSemanticKind.LOCAL);
        assertRole(source, overlaid, "let inside = value", "value", PbsSemanticKind.LOCAL);
        assertRole(source, overlaid, "box.field + value", "box", PbsSemanticKind.LOCAL);
        assertRole(source, overlaid, "box.field + value", "field", PbsSemanticKind.FIELD);
        assertRole(source, overlaid, "box.field + value", "value", PbsSemanticKind.PARAMETER);
    }

    @Test
    void usesParsedAttributesRomAndModuleNamesWithoutRecoloringContentOrDelimiters() {
        final String source =
                "// português 😀\r\nimport { Behaviour } from @core:scene/arena;\r"
                        + "import @\"package-name\":demo/controls;\n[Behaviour(name = \"Demo\")]\r\n"
                        + "rom Demo { [Doc(markdown = \"Campo\")] setting: int; }\n"
                        + "[Doc(markdown = \"Example\")]\nfn probe() -> int { let rom = 1; return rom; }\n"
                        + "implements Updatable for Demo using demo { fn on_update() {} }\n";
        final var tokens = new PbsSemanticTokenProvider().tokenize(source);

        assertRole(source, tokens, "@core:scene/arena", "core", PbsSemanticKind.MODULE);
        assertRole(source, tokens, "@core:scene/arena", "scene", PbsSemanticKind.MODULE);
        assertRole(source, tokens, "@core:scene/arena", "arena", PbsSemanticKind.MODULE);
        assertRole(source, tokens, "@core:scene/arena", "@", PbsSemanticKind.PUNCTUATION);
        assertRole(source, tokens, "@core:scene/arena", "/", PbsSemanticKind.OPERATOR);
        assertRole(
                source,
                tokens,
                "@\"package-name\":demo/controls",
                "\"package-name\"",
                PbsSemanticKind.STRING);
        assertRole(
                source,
                tokens,
                "@\"package-name\":demo/controls",
                "controls",
                PbsSemanticKind.MODULE);
        assertRole(source, tokens, "[Behaviour(name", "Behaviour", PbsSemanticKind.ATTRIBUTE);
        assertRole(source, tokens, "[Behaviour(name", "name", PbsSemanticKind.ATTRIBUTE_ARGUMENT);
        assertRole(source, tokens, "[Doc(markdown", "Doc", PbsSemanticKind.ATTRIBUTE);
        assertRole(source, tokens, "[Doc(markdown", "markdown", PbsSemanticKind.ATTRIBUTE_ARGUMENT);
        assertRole(source, tokens, "markdown = \"Campo\"", "\"Campo\"", PbsSemanticKind.STRING);
        assertRole(source, tokens, "rom Demo", "rom", PbsSemanticKind.KEYWORD);
        assertRole(source, tokens, "rom Demo", "Demo", PbsSemanticKind.STRUCT);
        assertRole(source, tokens, "setting: int", "setting", PbsSemanticKind.FIELD);
        assertRole(source, tokens, "let rom =", "rom", PbsSemanticKind.LOCAL);
        assertRole(source, tokens, "return rom", "rom", PbsSemanticKind.IDENTIFIER);
        assertRole(
                source, tokens, "implements Updatable", "implements", PbsSemanticKind.IMPLEMENTS);
    }

    @Test
    void brokenTextStillKeepsTheLexicalBaseline() {
        final String broken = "fn main( {";
        final List<FrontendSemanticToken> baseline =
                new PbsSemanticTokenProvider().tokenize(broken);
        final List<FrontendSemanticToken> withoutContext =
                new PbsFrontendLanguageService()
                        .semanticTokens(
                                new FrontendDocumentRequest(
                                        Path.of("."), Path.of("broken.pbs"), broken));
        assertEquals(baseline, withoutContext);
        assertTrue(
                withoutContext.stream()
                        .anyMatch(token ->
                                token.semanticKey().equals(PbsSemanticKind.KEYWORD.semanticKey())));
    }

    private static void assertRole(
            String source,
            List<FrontendSemanticToken> tokens,
            String marker,
            String name,
            PbsSemanticKind role) {
        final int markerOffset = source.indexOf(marker);
        final int localOffset = marker.indexOf(name);
        assertTrue(markerOffset >= 0 && localOffset >= 0, marker);
        final int start =
                source.substring(0, markerOffset + localOffset)
                        .getBytes(StandardCharsets.UTF_8)
                        .length;
        final int end = start + name.getBytes(StandardCharsets.UTF_8).length;
        final var token =
                tokens.stream()
                        .filter(value -> value.startOffset() == start && value.endOffset() == end)
                        .findFirst()
                        .orElseThrow(() ->
                                new AssertionError("Missing token for " + name + " in " + marker));
        assertEquals(role.semanticKey(), token.semanticKey(), marker);
    }

    private static String keyAt(
            final String source, final List<FrontendSemanticToken> tokens, final String marker) {
        final int nameOffset = source.indexOf(marker) + marker.lastIndexOf(' ') + 1;
        final int byteOffset =
                source.substring(0, nameOffset).getBytes(StandardCharsets.UTF_8).length;
        return tokens.stream()
                .filter(token -> token.startOffset() == byteOffset)
                .map(FrontendSemanticToken::semanticKey)
                .findFirst()
                .orElseThrow();
    }
}
