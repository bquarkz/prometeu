package p.studio.ui.javafx.play;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.*;

class ExecutionLogConsoleTest {
    private ExecutionLogEntry event(
            long local, long nativeSequence, String session, String message) {
        var nativeContext =
                new NativeLogContext(
                        session,
                        "app",
                        BigInteger.ZERO,
                        BigInteger.valueOf(nativeSequence),
                        BigInteger.ONE,
                        BigInteger.ONE,
                        "12345678-1234-4234-8234-1234deadbeef");
        var body =
                new StructuredLogEvent(
                        "game.tick",
                        "game",
                        "{text}",
                        message,
                        "0",
                        Map.of("text", new LogValue("string", message)),
                        nativeContext);
        return new ExecutionLogEntry(
                local,
                Instant.EPOCH,
                ExecutionLogSource.RUNTIME,
                ExecutionLogSeverity.INFO,
                message,
                body);
    }

    @Test
    void repeatsRequireBothOriginalAndNativeAdjacencyAndKeepMultiline() {
        var first = event(1, 10, "session", "line one\nline two");
        var row = new LogConsoleProjection.Row(first, 2, 2);
        assertTrue(row.canAppend(event(3, 12, "session", first.message())));
        assertFalse(row.canAppend(event(4, 13, "session", first.message())));
        assertFalse(row.canAppend(event(3, 13, "session", first.message())));
        assertFalse(row.canAppend(event(3, 12, "other-session", first.message())));
        assertFalse(row.canAppend(event(3, 12, "session", "different")));
        assertTrue(LogConsoleProjection.describe(row).contains("line one\nline two"));
        assertTrue(LogConsoleProjection.describe(row).contains("repetitions: 2 [1..2]"));
    }

    @Test
    void filteringDoesNotTurnSeparatedEventsIntoARepeat() {
        var before = event(1, 10, "session", "keep");
        var hidden = event(2, 11, "session", "omit");
        var after = event(3, 12, "session", "keep");
        var query =
                new ExecutionLogQuery(0, 128, Set.of(), Set.of(), "keep", Map.of(), "game.tick");
        var page =
                ExecutionLogPage.query(List.of(before, hidden, after), query, LogHealth.EMPTY, 0);
        assertEquals(List.of(before, after), page.entries());
        assertFalse(new LogConsoleProjection.Row(before, 1, 1).canAppend(after));
    }

    @Test
    void partialEvictionPreservesRunAndNewFirstOriginal() {
        var first = event(1, 10, "session", "same");
        var retained = event(2, 11, "session", "same");
        var clipped =
                new LogConsoleProjection.Row(first, 130, 130)
                        .retainedFrom(2, sequence -> sequence == 2 ? retained : null);
        assertSame(retained, clipped.entry());
        assertEquals(129, clipped.count());
        assertEquals(130, clipped.lastSequence());
        assertTrue(clipped.canAppend(event(131, 140, "session", "same")));
    }

    @Test
    void refreshCadenceSkipsMissedSlotsAndAppliesFiltersImmediately() {
        var cadence = new LogConsoleProjection.RefreshCadence(0);
        assertTrue(cadence.shouldRefresh(0, false));
        assertFalse(cadence.shouldRefresh(20_000_000L, false));
        assertTrue(cadence.shouldRefresh(20_000_000L, true));
        assertFalse(cadence.shouldRefresh(49_999_999L, false));
        assertTrue(cadence.shouldRefresh(50_000_000L, false));
        assertTrue(cadence.shouldRefresh(176_000_000L, false));
        assertFalse(cadence.shouldRefresh(176_000_000L, false));
        assertFalse(cadence.shouldRefresh(199_999_999L, false));
        assertTrue(cadence.shouldRefresh(200_000_000L, false));
    }

    @Test
    void filterValuesPreserveExactIntegersAndNull() {
        var maximum = LogConsoleProjection.parseValue("uint64", "18446744073709551615");
        assertEquals(new BigInteger("18446744073709551615"), maximum.value());
        assertNull(LogConsoleProjection.parseValue("null", "").value());
        assertEquals("null", LogConsoleProjection.parseValue("string", "null").value());
        assertThrows(
                IllegalArgumentException.class,
                () -> LogConsoleProjection.parseValue("uint64", "-1"));
        assertThrows(
                IllegalArgumentException.class,
                () -> LogConsoleProjection.parseValue("boolean", "yes"));
        assertThrows(
                IllegalArgumentException.class,
                () -> LogConsoleProjection.parseValue("float64", "NaN"));
    }
}
