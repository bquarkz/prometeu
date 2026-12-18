package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.LinkedHashMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.test.PbxInspector;

/** Production producers; results are independently checked by the native verifier. */
@Tag("integration")
class PbsResultTest {

    @Test
    void completeResultGroupsAndControlFlowReachProductionPbx() throws Exception {
        var fixtures = new LinkedHashMap<String, String>();
        String errors = "declare error E { bad; other; } declare error F { retry; abort; }\n";
        fixtures.put("unit-ok", "fn main() -> result<E> { return ok(()); }");
        fixtures.put("unit-err", "fn main() -> result<E> { return err(E.other); }");
        fixtures.put("scalar", "fn main() -> result<E> int { return ok(42); }");
        fixtures.put("error", "fn main() -> result<E> long { return err(E.bad); }");
        fixtures.put(
                "tuple",
                "fn main() -> result<E> (a: long, b: int) { return ok((a: 9007199254740993, b: 42)); }");
        fixtures.put("reference", "fn main() -> result<E> array<int> { return err(E.other); }");
        fixtures.put(
                "propagate",
                "fn source() -> result<E> int { return err(E.other); } fn main() -> result<E> (a: long, b: str) { let v = Probe.source()!; return ok((a: v as long, b: \"unused\")); }");
        fixtures.put(
                "nested",
                "fn source() -> result<E> int { return err(E.other); } fn main() -> result<E> int { return ok(100 + Probe.source()!); }");
        fixtures.put(
                "recover",
                "fn source() -> result<E> int { return err(E.bad); } fn main() -> result<F> int { let v = handle Probe.source() { E.bad -> { ok(42) }, E.other -> F.abort }; return ok(v); }");
        fixtures.put(
                "remap",
                "fn source() -> result<E> int { return err(E.other); } fn main() -> result<F> int { let v = handle Probe.source() { E.bad -> { ok(42) }, E.other -> F.abort }; return ok(v); }");
        fixtures.put(
                "success",
                "fn source() -> result<E> int { return ok(42); } fn main() -> result<F> int { let v = handle Probe.source() { _ -> { ok(99) } }; return ok(v); }");
        fixtures.put("trait", "fn main() -> result<E> Reader { return err(E.bad); }");
        fixtures.put("fn", "fn main() -> result<E> Fn() -> int { return err(E.bad); }");
        fixtures.put(
                "once",
                "fn source() -> result<E> int { calls=calls+1; return err(E.bad); } fn unused() -> int { calls=calls+100; return 99; } fn main() -> result<F> int { let value=handle Probe.source() { E.bad -> { ok(42) }, E.other -> { ok(Probe.unused()) } }; if calls!=1 { let fail=1/0; } return ok(value); }");
        fixtures.put(
                "block-remap",
                "fn source() -> result<E> int { return err(E.bad); } fn main() -> result<F> int { let value=handle Probe.source() { E.bad -> { err(F.abort) }, _ -> { ok(42) } }; return ok(value); }");
        fixtures.put(
                "reference-ok",
                "fn source() -> result<E> array<int> { return ok([42]); } fn main() -> result<E> int { let values=Probe.source()!; return ok(values[0] else 0); }");
        fixtures.put(
                "fn-ok",
                "fn source() -> result<E> Fn() -> int { return ok(answer); } fn main() -> result<E> int { let f=Probe.source()!; return ok(f()); }");
        fixtures.put(
                "trait-ok",
                "fn source() -> result<E> Fallible { return ok(new ReaderValue(42)); } fn main() -> result<E> int { let reader=Probe.source()!; return ok(reader.read()!); }");
        fixtures.put("color-ok", "fn main() -> result<E> Color { return ok(Color.from_raw(42)); }");
        fixtures.put("color-err", "fn main() -> result<E> Color { return err(E.bad); }");
        fixtures.put(
                "trap",
                "fn source() -> result<E> int { let fail=1/0; return ok(1); } fn main() -> result<F> int { let value=handle Probe.source() { _ -> { ok(42) } }; return ok(value); }");
        String color;
        try (var input =
                PbsFrontendCompiler.class.getResourceAsStream(
                        "/game/stdlib/1/core/color/main.pbs")) {
            assertNotNull(input);
            color = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        String support =
                "declare global calls: int=0; fn answer() -> int { return 42; } declare contract Fallible { fn read() -> result<E> int; } declare struct ReaderValue(pub value:int); implements Fallible for ReaderValue using reader { fn read() -> result<E> int { return ok(reader.value); } }\n";
        var manifest = new StringBuilder();
        for (var entry : fixtures.entrySet())
            for (var suffix : new String[] {""}) {
                var source =
                        errors
                                + support
                                + color
                                + "declare contract Reader { fn read() -> int; }\n"
                                + entry.getValue().replace("Probe.", "");
                var module =
                        PbsRuntimeAlignmentTest.compile(
                                "result-" + entry.getKey() + suffix,
                                source,
                                SourceKind.SDK_INTERFACE,
                                "main");
                var inspected = PbxInspector.inspect(module);
                var statusType =
                        inspected.path("functions").get(0).path("resultTypes").get(0).asInt();
                assertEquals(
                        "Builtin(BuiltinId(16))",
                        inspected.path("types").get(statusType).path("kind").asText());
                manifest.append(entry.getKey()).append(suffix).append('\n');
            }
        Files.writeString(
                Path.of(System.getProperty("pbs.registryConformanceDirectory"))
                        .resolve("pbs-result-manifest.txt"),
                manifest);
    }
}
