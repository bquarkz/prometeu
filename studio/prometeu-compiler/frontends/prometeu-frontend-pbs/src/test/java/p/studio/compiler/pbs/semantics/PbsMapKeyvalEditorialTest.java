package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsMapKeyvalEditorialTest {
    @Test
    void concretePublicApiAndIndexResultsRetainSdkOrigins() throws Exception {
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
        var source =
                """
                import {map as Maps,keyval as Entry,Cursor} from @sdk:collections;
                fn sample(values:Maps<str,optional int>,entry:Entry<str,optional int>)->optional (optional int){
                    let created:Maps<str,optional int>=new Maps();
                    let association:Entry<str,optional int>=new Entry("a",none);
                    values.put(entry);entry.key();entry.value();return values["a"];
                }
                """;
        var id = new FileId(2);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        var declarations = new ArrayList<PbsAst.TopDecl>(library.topDecls().stream().toList());
        for (var binding : Map.of("map", "Maps", "keyval", "Entry").entrySet()) {
            var origin =
                    library.topDecls().stream()
                            .filter(d ->
                                    d instanceof PbsAst.StructDecl s
                                            && s.name().equals(binding.getKey()))
                            .findFirst()
                            .orElseThrow();
            declarations.add(new PbsAst.TypeBindingDecl(binding.getValue(), origin, ast.span()));
        }
        var supplemental = ReadOnlyList.wrap(declarations);
        var service = new PbsEditorialSupportService();
        assertFalse(diagnostics.hasErrors(), diagnostics.toString());
        int put = source.indexOf("values.put") + 7;
        var methods = service.completion(source, ast, supplemental, put);
        assertEquals(
                Set.of("containsKey", "put", "remove", "clear", "size", "isEmpty", "cursor"),
                methods.stream().map(c -> c.label()).collect(Collectors.toSet()));
        var hover = service.hover(source, ast, supplemental, put).orElseThrow();
        assertTrue(
                hover.signatures().getFirst().label().contains("optional int"), hover.toString());
        assertEquals(
                sdkId,
                service.definition(source, ast, supplemental, put).getFirst().span().getFileId());
        int key = source.indexOf("entry.key") + 6;
        assertEquals(
                Set.of("key", "value"),
                service.completion(source, ast, supplemental, key).stream()
                        .map(c -> c.label())
                        .collect(Collectors.toSet()));
        assertTrue(
                service.hover(source, ast, supplemental, key)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label()
                        .contains("str"));
        int construction = source.indexOf("new Maps(") + 9;
        var ctors =
                service.signatureHelp(source, ast, supplemental, construction)
                        .orElseThrow()
                        .signatures();
        assertEquals(2, ctors.size());
        assertTrue(
                ctors.stream()
                        .noneMatch(s ->
                                s.label().contains("buckets") || s.label().contains("$generic$")));
        var entryCtor =
                service.signatureHelp(source, ast, supplemental, source.indexOf("new Entry(") + 10)
                        .orElseThrow();
        assertTrue(
                entryCtor.signatures().getFirst().label().contains("key: str"),
                entryCtor.toString());
        assertTrue(
                service.rename(source, ast, supplemental, source.indexOf("values:Maps"), "scores")
                        .allowed());
        assertTrue(
                service.references(source, ast, supplemental, source.indexOf("values:Maps")).size()
                        >= 3);
        String invalid = source.replace("entry.key();", "entry.storedKey;entry.key();");
        var invalidAst = PbsParser.parse(PbsLexer.lex(invalid, id, diagnostics), id, diagnostics);
        int hidden = invalid.indexOf("entry.storedKey") + 6;
        assertTrue(service.hover(invalid, invalidAst, supplemental, hidden).isEmpty());
        assertTrue(service.definition(invalid, invalidAst, supplemental, hidden).isEmpty());
    }
}
