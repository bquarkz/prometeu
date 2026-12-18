package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsStackQueueEditorialTest {
    @Test
    void aliasesShowConcretePublicApiConstructorsAndOriginalSdkDefinitions() throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var sdkId = new FileId(1);
        String sdk;
        try (var stream =
                getClass().getResourceAsStream("/game/stdlib/1/sdk/collections/main.pbs")) {
            assertNotNull(stream);
            sdk = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        var library =
                PbsParser.parse(
                        PbsLexer.lex(sdk, sdkId, diagnostics),
                        sdkId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        for (String type : List.of("stack", "queue")) {
            String insert = type.equals("stack") ? "push" : "enqueue",
                    remove = type.equals("stack") ? "pop" : "dequeue";
            String source =
                    "import {"
                            + type
                            + " as Values} from @sdk:collections;fn f(values:Values<int>){let x:Values<int>=new Values();values."
                            + insert
                            + "(42);values.storage;}";
            var id = new FileId(2);
            var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
            var declarations = new ArrayList<PbsAst.TopDecl>(library.topDecls().stream().toList());
            var origin =
                    library.topDecls().stream()
                            .filter(d -> d instanceof PbsAst.StructDecl s && s.name().equals(type))
                            .findFirst()
                            .orElseThrow();
            declarations.add(new PbsAst.TypeBindingDecl("Values", origin, ast.span()));
            var supplemental = ReadOnlyList.wrap(declarations);
            var service = new PbsEditorialSupportService();
            int offset = source.indexOf("values." + insert) + 7;
            assertEquals(
                    Set.of(
                            insert,
                            remove,
                            "peek",
                            "size",
                            "capacity",
                            "isEmpty",
                            "clear",
                            "cursor"),
                    service.completion(source, ast, supplemental, offset).stream()
                            .map(c -> c.label())
                            .collect(Collectors.toSet()));
            assertTrue(
                    service.hover(source, ast, supplemental, offset)
                            .orElseThrow()
                            .signatures()
                            .getFirst()
                            .label()
                            .contains("int"));
            assertEquals(
                    sdkId,
                    service.definition(source, ast, supplemental, offset)
                            .getFirst()
                            .span()
                            .getFileId());
            var constructors =
                    service.signatureHelp(
                                    source, ast, supplemental, source.indexOf("new Values(") + 11)
                            .orElseThrow()
                            .signatures();
            assertEquals(2, constructors.size());
            assertTrue(
                    constructors.stream().anyMatch(c -> c.label().contains("capacity: long")),
                    constructors.toString());
            assertTrue(
                    constructors.stream()
                            .noneMatch(c ->
                                    c.label().contains("storage")
                                            || c.label().contains("$generic$")));
            int hidden = source.indexOf("values.storage") + 7;
            assertTrue(service.hover(source, ast, supplemental, hidden).isEmpty());
            assertTrue(service.definition(source, ast, supplemental, hidden).isEmpty());
        }
        assertFalse(diagnostics.hasErrors(), diagnostics.toString());
    }
}
