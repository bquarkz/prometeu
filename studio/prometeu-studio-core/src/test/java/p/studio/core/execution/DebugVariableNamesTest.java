package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.DebugInspection;
import p.studio.api.execution.ExecutionSources;

final class DebugVariableNamesTest {
    @Test
    void onlyNamesTheVariableInTheSelectedSourceScope() {
        var symbols =
                List.of(
                        new ExecutionSources.FunctionVariables(
                                1,
                                0,
                                100,
                                List.of(
                                        new ExecutionSources.Variable("value", 0, 1, 0, 100, "int"),
                                        new ExecutionSources.Variable("value", 1, 1, 20, 40, "int"),
                                        new ExecutionSources.Variable(
                                                "pair", 2, 2, 10, 90, "vec2"))));
        String text = " ".repeat(100);
        var source =
                new ExecutionSources.Source(
                        1,
                        0,
                        "/test",
                        "test",
                        "source",
                        ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8)),
                        text);
        var capture =
                new ExecutionSources(
                        "build",
                        "",
                        Map.of(1, source),
                        symbols,
                        Map.of(0, "global"),
                        Map.of(0, "int"));
        var values =
                List.of(
                        new DebugInspection.Value("int32", "1", false),
                        new DebugInspection.Value("int32", "2", false),
                        new DebugInspection.Value("int32", "3", false),
                        new DebugInspection.Value("int32", "4", false));
        var page = new DebugInspection.Memory("locals", 0, 0, 4, 16, values);
        var inner =
                new DebugInspection.Frame(
                        0, 1, "f", false, 1, 4, new DebugInspection.Span(1, 25, 26));
        var named = DebugVariableNames.apply(page, capture, inner).values();
        assertNull(named.get(0).name());
        assertEquals("value", named.get(1).name());
        assertTrue(named.get(1).editable());
        assertEquals("pair[0]", named.get(2).name());
        assertFalse(named.get(2).editable());
        assertEquals("pair[1]", named.get(3).name());
        var outside =
                new DebugInspection.Frame(
                        0, 1, "f", false, 1, 4, new DebugInspection.Span(1, 50, 51));
        assertEquals(
                "value", DebugVariableNames.apply(page, capture, outside).values().get(0).name());
        assertNull(DebugVariableNames.apply(page, capture, null).values().get(0).name());
        var global = new DebugInspection.Memory("globals", 0, 0, 1, 16, values.subList(0, 1));
        assertEquals(
                "global",
                DebugVariableNames.apply(global, capture, null).values().getFirst().name());
        assertTrue(DebugVariableNames.apply(global, capture, null).values().getFirst().editable());
    }
}
