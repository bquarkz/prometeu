package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.PBSDefinitions;
import p.studio.compiler.models.FrontendSourceTemplate;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsSourceTemplatesTest {
    @Test
    void compilesSourceStructAndServiceAndParsesTheFixedModuleSurface() {
        var templates = PBSDefinitions.PBS.getSourceTemplates();
        assertEquals(
                List.of("source", "module", "struct", "service"),
                templates.stream().map(FrontendSourceTemplate::id).toList());
        var compiler = new PbsFrontendCompiler();
        var id = new FileId(0);
        for (var template : templates) {
            var diagnostics = DiagnosticSink.empty();
            if (template.id().equals("module")) {
                assertTrue(template.fixedBasename());
                assertEquals("mod", template.suggestedBasename());
                assertEquals("barrel", template.extension());
                assertThrows(IllegalArgumentException.class, () -> template.render("other"));
                var tokens = PbsLexer.lex(template.render("mod"), id, diagnostics);
                assertTrue(PbsBarrelParser.parse(tokens, id, diagnostics).items().isEmpty());
            } else {
                assertEquals("pbs", template.extension());
                compiler.compileFile(id, template.render("7 ação de jogo"), diagnostics);
            }
            assertTrue(diagnostics.isEmpty(), template.id() + " starter reported diagnostics");
        }
    }
}
