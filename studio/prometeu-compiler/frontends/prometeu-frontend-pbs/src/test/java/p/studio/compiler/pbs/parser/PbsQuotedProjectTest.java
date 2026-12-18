package p.studio.compiler.pbs.parser;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsQuotedProjectTest {
    @Test
    void roundTripsProjectIdentityAndUtf8Spans() {
        for (var name :
                new String[] {
                    "game",
                    "zelda-1",
                    "physics-2d",
                    "fn",
                    "équipe-1",
                    "a\\n",
                    "a\"b",
                    "a\nb\rc\td",
                    " padded "
                }) {
            for (var named : new boolean[] {true, false}) {
                var source =
                        "// é\nimport "
                                + (named ? "{ X as Y } from " : "")
                                + "@"
                                + PbsSourceNames.project(name)
                                + ":world/items;";
                var diagnostics = DiagnosticSink.empty();
                var file = new FileId(0);
                var ast =
                        PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
                assertTrue(diagnostics.isEmpty(), name + ": " + diagnostics.asCollection());
                var ref = ast.imports().getFirst().moduleRef();
                assertEquals(name, ref.project());
                assertEquals(List.of("world", "items"), ref.pathSegments().asList());
                assertEquals(
                        source.substring(0, source.indexOf('@'))
                                .getBytes(StandardCharsets.UTF_8)
                                .length,
                        ref.span().getStart());
                assertEquals(
                        source.substring(0, source.indexOf(';'))
                                .getBytes(StandardCharsets.UTF_8)
                                .length,
                        ref.span().getEnd());
            }
        }
    }

    @Test
    void quotedIdentifierRetainsDecodedName() {
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex("import @\"game\":items;", file, diagnostics),
                        file,
                        diagnostics);
        assertTrue(diagnostics.isEmpty());
        assertEquals("game", ast.imports().getFirst().moduleRef().project());
    }

    @Test
    void rejectsBlankMalformedAndUnquotedHyphenNamesAndQuotedPaths() {
        for (var source :
                new String[] {
                    "import @\"\":src;",
                    "import @\" \\t\":src;",
                    "import @\"bad\\q\":src;",
                    "import @\"unterminated:src;",
                    "import @zelda-1:src;",
                    "import @game:\"src\";",
                    "import @\"\"\"game\"\"\":src;"
                }) {
            var diagnostics = DiagnosticSink.empty();
            var file = new FileId(0);
            PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
            assertFalse(diagnostics.isEmpty(), source);
        }
    }
}
