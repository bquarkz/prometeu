package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

class PbsStackQueueTest {
    private DiagnosticSink compile(String source) throws Exception {
        String sdk;
        try (var stream =
                getClass().getResourceAsStream("/game/stdlib/1/sdk/collections/main.pbs")) {
            assertNotNull(stream);
            sdk = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendCompiler()
                .compileFile(
                        new FileId(0), sdk + "\n" + source, diagnostics, SourceKind.SDK_INTERFACE);
        return diagnostics;
    }

    @Test
    void capacitiesContextAndOptionalFieldsUseOrdinaryGenericRules() throws Exception {
        var diagnostics =
                compile(
                        """
                        declare struct Item(pub value:optional int);
                        fn sample(){
                            let n:int=0;let wide:long=4;
                            let s:stack<int>=new stack(n);let q:queue<int>=new queue<>(wide);
                            let defaultStack:stack<int>=new stack();let defaultQueue:queue<int>=new queue<>();
                            let maybe:optional (stack<Item>)=some(new stack());
                            let nested=new queue<array<int>>();nested.enqueue(new array<int>(0));
                            let items=new stack<Item>();items.push(new Item(none));
                            s.push(42);q.enqueue(42);s.pop();q.dequeue();s.peek();q.peek();s.clear();q.clear();
                        }
                        """);
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void optionalInvariancePrivacyAndUnsupportedSurfacesAreRejected() throws Exception {
        for (String type : List.of("stack", "queue")) {
            for (String optional : List.of("optional int", "(optional int)")) {
                var d = compile("fn f(){let x=new " + type + "<" + optional + ">();}");
                assertTrue(
                        d.stream()
                                .anyMatch(i ->
                                        i.getCode()
                                                .contains(
                                                        type.toUpperCase() + "_OPTIONAL_ELEMENT")),
                        d.toString());
            }
            for (String statement :
                    List.of(
                            "let x=new " + type + "();",
                            "let x:" + type + "<long>=new " + type + "<int>();",
                            "let x=new " + type + "<int>(true);",
                            "let x=new " + type + "<int>();let y=x[0];",
                            "let x=new " + type + "<int>();x.reserve(10);",
                            "let x=new " + type + "<int>();x.trim();",
                            "let x=new " + type + "<int>();let y=x.storage;")) {
                assertTrue(compile("fn f(){" + statement + "}").hasErrors(), statement);
            }
            String insert = type.equals("stack") ? "push" : "enqueue";
            assertTrue(
                    compile(
                                    "fn f(){let x=new "
                                            + type
                                            + "<long>();let n:int=1;x."
                                            + insert
                                            + "(n);}")
                            .hasErrors());
        }
        assertTrue(compile("fn f(){let q=new queue<int>();let hidden=q.start;}").hasErrors());
    }

    @Test
    void projectHomonymsDoNotAcquireTrustedSdkBehavior() {
        for (String type : List.of("stack", "queue")) {
            var d = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            "declare struct "
                                    + type
                                    + "<T>(pub value:T);fn f(){let x=new "
                                    + type
                                    + "<optional int>(none);}",
                            d);
            assertFalse(d.hasErrors(), d.toString());
            var forged = DiagnosticSink.empty();
            new PbsFrontendCompiler()
                    .compileFile(
                            new FileId(0),
                            "[Sdk"
                                    + (type.equals("stack") ? "Stack" : "Queue")
                                    + "]declare struct "
                                    + type
                                    + "<T>(value:T);",
                            forged);
            assertTrue(forged.hasErrors());
        }
    }
}
