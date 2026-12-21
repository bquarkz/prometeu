package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsImportIndexTest {
    @Test
    void propagatesPublicConstAndServiceThroughAliasFacade() {
        var id = new FileId(1);
        var diagnostics = DiagnosticSink.empty();
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(
                                "declare const RED: int = 1; declare service Gfx {}",
                                id,
                                diagnostics),
                        id,
                        diagnostics);
        assertFalse(diagnostics.hasErrors());
        Map<String, Map<String, ArrayList<PbsAst.TopDecl>>> index = new HashMap<>();
        var provider = new HashMap<String, ArrayList<PbsAst.TopDecl>>();
        provider.put("RED", new ArrayList<>(List.of(ast.topDecls().get(0))));
        provider.put("Gfx", new ArrayList<>(List.of(ast.topDecls().get(1))));
        index.put("provider", provider);
        index.put("facade", new HashMap<>());
        index.put("consumer", new HashMap<>());
        var edges =
                List.of(
                        new PbsImportEdge<>("facade", "provider", "RED", "COLOR"),
                        new PbsImportEdge<>("consumer", "facade", "COLOR", "COLOR"),
                        new PbsImportEdge<>("facade", "provider", "Gfx", "Graphics"),
                        new PbsImportEdge<>("consumer", "facade", "Graphics", "Graphics"));
        PbsImportIndex.propagate(index, edges, (edge, declaration) -> true, () -> {});
        assertEquals(
                ast.topDecls().get(0).span(), index.get("consumer").get("COLOR").getFirst().span());
        assertEquals(
                ast.topDecls().get(1).span(),
                index.get("consumer").get("Graphics").getFirst().span());
    }
}
