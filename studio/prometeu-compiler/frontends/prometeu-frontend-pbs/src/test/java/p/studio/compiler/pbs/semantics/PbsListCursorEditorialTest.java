package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

class PbsListCursorEditorialTest {
    @ParameterizedTest
    @ValueSource(strings = {"list", "linked", "set"})
    void iterateBindingExposesElementMembers(String collection) throws Exception {
        var diagnostics = DiagnosticSink.empty();
        String sdk;
        try (var stream =
                getClass().getResourceAsStream("/game/stdlib/1/sdk/collections/main.pbs")) {
            assertNotNull(stream);
            sdk = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        var sdkId = new FileId(1);
        var library =
                PbsParser.parse(
                        PbsLexer.lex(sdk, sdkId, diagnostics),
                        sdkId,
                        diagnostics,
                        PbsParser.ParseMode.INTERFACE_MODULE);
        var declaration =
                library.topDecls().stream()
                        .filter(d ->
                                d instanceof PbsAst.StructDecl s && s.name().equals(collection))
                        .findFirst()
                        .orElseThrow();
        String source =
                """
                declare struct Enemy(pub hp: int);
                fn main(values: Values<Enemy>) {
                    iterate values using enemy { let value = enemy.hp; }
                }
                """;
        var file = new FileId(2);
        var ast = PbsParser.parse(PbsLexer.lex(source, file, diagnostics), file, diagnostics);
        var all = new ArrayList<PbsAst.TopDecl>(library.topDecls().asList());
        all.add(new PbsAst.TypeBindingDecl("Values", declaration, ast.span()));
        var supplemental = ReadOnlyList.wrap(all);
        int member = source.indexOf("enemy.hp") + "enemy.".length();
        var candidates =
                new PbsEditorialSupportService().completion(source, ast, supplemental, member);
        assertTrue(candidates.stream().anyMatch(c -> c.label().equals("hp")), candidates::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"list", "linked", "set"})
    void concreteApiHidesStorageAndKeepsSdkDefinitionOrigins(String collection) throws Exception {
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
        var list =
                library.topDecls().stream()
                        .filter(d ->
                                d instanceof PbsAst.StructDecl s && s.name().equals(collection))
                        .findFirst()
                        .orElseThrow();
        var cursor =
                library.topDecls().stream()
                        .filter(d ->
                                d instanceof PbsAst.ContractDecl c && c.name().equals("Cursor"))
                        .findFirst()
                        .orElseThrow();
        var source =
                """
                import {list as Values,Cursor} from @sdk:collections;
                fn sample(values:Values<int>,cursor:Cursor<int>)->optional int {
                    let created:Values<int>=new Values(0);
                    values.add(42); cursor.hasNext(); return cursor.current();
                }
                """
                        .replace("{list as", "{" + collection + " as")
                        .replace(
                                "new Values(0)",
                                collection.equals("list") ? "new Values(0)" : "new Values()");
        var id = new FileId(2);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        assertFalse(diagnostics.hasErrors());
        var supplemental =
                ReadOnlyList.<PbsAst.TopDecl>from(
                        new PbsAst.TypeBindingDecl("Values", list, ast.span()), cursor);
        var service = new PbsEditorialSupportService();
        int member = source.indexOf("values.add") + 7;
        var typeHover =
                service.hover(source, ast, supplemental, source.indexOf("Values<int>"))
                        .orElseThrow();
        assertFalse(typeHover.signatures().stream().anyMatch(s -> s.label().startsWith("_")));
        var constructors =
                service.signatureHelp(source, ast, supplemental, source.indexOf("new Values(") + 11)
                        .orElseThrow()
                        .signatures();
        assertEquals(collection.equals("linked") ? 1 : 2, constructors.size());
        assertTrue(
                constructors.stream()
                        .allMatch(s ->
                                !s.label().contains("storage")
                                        && !s.label().contains("$generic$")));
        var completions = service.completion(source, ast, supplemental, member);
        assertTrue(
                completions.stream()
                        .anyMatch(c -> c.label().equals("add") && c.detail().contains("int")));
        assertFalse(
                completions.stream()
                        .anyMatch(c ->
                                Set.of(
                                                "storage",
                                                "length",
                                                "head",
                                                "tail",
                                                "buckets",
                                                "strategy",
                                                "busy",
                                                "_at",
                                                "_put",
                                                "_node",
                                                "_hash",
                                                "_find",
                                                "_begin",
                                                "_rehash")
                                        .contains(c.label())));
        var definition = service.definition(source, ast, supplemental, member);
        assertEquals(sdkId, definition.getFirst().span().getFileId());
        int current = source.indexOf("cursor.current") + 7;
        assertTrue(
                service.hover(source, ast, supplemental, current)
                        .orElseThrow()
                        .signatures()
                        .getFirst()
                        .label()
                        .contains("optional int"));
        var methods = service.completion(source, ast, supplemental, current);
        assertEquals(
                Set.of("hasNext", "next", "current"),
                methods.stream().map(c -> c.label()).collect(Collectors.toSet()));
        assertFalse(service.definition(source, ast, supplemental, current).isEmpty());
        var rename =
                service.rename(source, ast, supplemental, source.indexOf("values:Values"), "items");
        assertTrue(rename.allowed());
        assertEquals(2, rename.sites().size());
        assertTrue(
                service.references(source, ast, supplemental, source.indexOf("values:Values"))
                                .size()
                        >= 2);
    }
}
