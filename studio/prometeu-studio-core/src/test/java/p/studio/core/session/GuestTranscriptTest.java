package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;
import p.studio.api.execution.LogValue;
import p.studio.api.execution.StructuredLogEvent;

class GuestTranscriptTest {
    final Map<String, GuestTests.Event> messages = new HashMap<>();
    int messageId, eventOrdinal;

    GuestTests.Target target(List<String> cases) {
        return new GuestTests.Target(
                "life", "tests/main.pbs", List.of("tests"), List.of(), List.of(), cases, 41000);
    }

    GuestTranscript transcript(List<String> cases) {
        return new GuestTranscript(
                target(cases),
                "12345678-1234-4234-8234-1234deadbeef",
                m -> {
                    var event = messages.get(m);
                    if (event == null) throw new IllegalArgumentException("Malformed JSON");
                    return event;
                });
    }

    GuestTests.Event event(
            GuestTests.EventKind kind, String caseId, String id, Map<String, Object> payload) {
        if (kind == GuestTests.EventKind.suite_start) eventOrdinal = 0;
        var values = new HashMap<>(payload);
        values.put("ordinal", eventOrdinal++);
        if (kind == GuestTests.EventKind.suite_end) values.put("eventCount", eventOrdinal);
        return new GuestTests.Event(1, "suite", caseId, id, kind, values);
    }

    GuestTests.LogEvent nativeEvent(int seq, GuestTests.Event event) {
        String key = "event-" + messageId++;
        messages.put(key, event);
        return report(BigInteger.valueOf(seq), BigInteger.ONE, BigInteger.valueOf(100L + seq), key);
    }

    GuestTests.LogEvent report(BigInteger seq, BigInteger frame, BigInteger time, String value) {
        var body =
                StructuredLogEvent.local(
                        "test.report",
                        "test",
                        "Rendered independently",
                        Map.of("report", new LogValue("string", value)));
        return new GuestTests.LogEvent(
                seq,
                frame,
                time,
                "info",
                "app",
                "12345678-1234-4234-8234-1234deadbeef",
                41000,
                body.message(),
                body);
    }

    List<GuestTests.LogEvent> complete(boolean passed) {
        var events =
                List.of(
                        event(GuestTests.EventKind.suite_start, null, "suite-start", Map.of()),
                        event(GuestTests.EventKind.case_start, "a", "a-start", Map.of()),
                        event(
                                GuestTests.EventKind.assertion,
                                "a",
                                "a-assert",
                                Map.of(
                                        "name",
                                        "health",
                                        "message",
                                        "public state",
                                        "expected",
                                        10,
                                        "actual",
                                        passed ? 10 : 9,
                                        "passed",
                                        passed)),
                        event(GuestTests.EventKind.case_end, "a", "a-end", Map.of()),
                        event(GuestTests.EventKind.case_start, "b", "b-start", Map.of()),
                        event(
                                GuestTests.EventKind.assertion,
                                "b",
                                "b-assert",
                                Map.of("name", "save", "message", "reopened", "passed", true)),
                        event(GuestTests.EventKind.case_end, "b", "b-end", Map.of()),
                        event(GuestTests.EventKind.suite_end, null, "suite-end", Map.of()));
        var nativeEvents = new ArrayList<GuestTests.LogEvent>();
        for (int i = 0; i < events.size(); i++) nativeEvents.add(nativeEvent(i, events.get(i)));
        return nativeEvents;
    }

    GuestTests.LogPage page(List<GuestTests.LogEvent> records, int newest) {
        return new GuestTests.LogPage(
                "session",
                BigInteger.ZERO,
                records,
                BigInteger.ZERO,
                BigInteger.valueOf(newest),
                records.isEmpty() ? null : records.getLast().sequence(),
                false,
                false);
    }

    GuestTests.RunResult result(GuestTranscript t, GuestTests.Completion completion) {
        return t.result("run", "build", "operation", "request", completion, null);
    }

    @Test
    void paginatedSequenceZeroRequeryAndKnownFailureProduceCompleteDistinctVerdicts() {
        var records = complete(true);
        var t = transcript(List.of("a", "b"));
        var first = page(records.subList(0, 4), 7);
        t.accept(first);
        assertEquals(BigInteger.valueOf(3), t.cursor());
        assertEquals(
                GuestTests.CaseState.not_run, result(t, GuestTests.Completion.running).verdict());
        t.accept(first);
        t.accept(page(records.subList(4, 8), 7));
        var passed = result(t, GuestTests.Completion.completed);
        assertEquals(GuestTests.CaseState.passed, passed.verdict());
        assertEquals(8, passed.transcript().size());
        assertEquals(BigInteger.ZERO, passed.transcript().getFirst().nativeEvent().sequence());
        assertTrue(passed.cases().getFirst().assertions().getFirst().expectedAvailable());
        assertFalse(passed.cases().get(1).assertions().getFirst().expectedAvailable());
        var failed = transcript(List.of("a", "b"));
        failed.accept(page(complete(false), 7));
        var rejected = result(failed, GuestTests.Completion.completed);
        assertEquals(GuestTests.CaseState.failed, rejected.verdict());
        assertEquals(GuestTests.CaseState.failed, rejected.cases().getFirst().state());
        assertNull(rejected.failure());
        assertEquals(9, rejected.cases().getFirst().assertions().getFirst().actual());
        var running = transcript(List.of("a", "b"));
        running.accept(page(records.subList(0, 3), 7));
        var active = result(running, GuestTests.Completion.running).cases().getFirst();
        assertTrue(active.started());
        assertFalse(active.completed());
        assertNull(active.state());
    }

    @Test
    void unreadGapsAndStreamOrSessionCursorChangesAreInfrastructureFailures() {
        {
            var t = transcript(List.of("a"));
            t.accept(
                    new GuestTests.LogPage(
                            "session", BigInteger.ZERO, List.of(), null, null, null, true, true));
            var r = result(t, GuestTests.Completion.infrastructure_failure);
            assertEquals(GuestTests.CaseState.infrastructure_failure, r.verdict());
            assertTrue(r.lossDetected());
        }
        for (String session : List.of("session", "other")) {
            var t = transcript(List.of("a"));
            var record =
                    nativeEvent(
                            0,
                            event(GuestTests.EventKind.suite_start, null, "suite-start", Map.of()));
            t.accept(page(List.of(record), 0));
            t.accept(
                    new GuestTests.LogPage(
                            session,
                            BigInteger.ONE,
                            List.of(record),
                            BigInteger.ZERO,
                            BigInteger.ZERO,
                            BigInteger.ZERO,
                            false,
                            false));
            assertTrue(t.failedInfrastructure());
            assertTrue(result(t, GuestTests.Completion.infrastructure_failure).lossDetected());
        }
    }

    @Test
    void historicalOverflowWithoutUnreadLossDoesNotRejectAPromptReader() {
        var records = complete(true);
        var t = transcript(List.of("a", "b"));
        t.accept(page(records.subList(0, 4), 7));
        t.accept(
                new GuestTests.LogPage(
                        "session",
                        BigInteger.ZERO,
                        records.subList(4, 8),
                        BigInteger.valueOf(4),
                        BigInteger.valueOf(7),
                        BigInteger.valueOf(7),
                        false,
                        true));
        var result = result(t, GuestTests.Completion.completed);
        assertEquals(GuestTests.CaseState.passed, result.verdict());
        assertFalse(result.lossDetected());
        assertEquals(true, result.context().get("historicalOverflow"));
    }

    @Test
    void producerDropBeforeNativeSequenceAllocationCannotTurnIntoAPass() {
        var records = complete(true);
        var t = transcript(List.of("a", "b"));
        var dropped = new ArrayList<GuestTests.LogEvent>();
        for (int index = 0; index < records.size(); index++) {
            if (index == 2) continue;
            var old = records.get(index);
            dropped.add(
                    new GuestTests.LogEvent(
                            BigInteger.valueOf(dropped.size()),
                            old.frame(),
                            old.timestampMs(),
                            old.level(),
                            old.source(),
                            old.appId(),
                            old.tag(),
                            old.message(),
                            old.event()));
        }
        t.accept(page(dropped, 6));
        assertTrue(t.failedInfrastructure());
        assertEquals(
                GuestTests.CaseState.infrastructure_failure,
                result(t, GuestTests.Completion.completed).verdict());
    }

    @Test
    void conflictingEventIdsAndChangedNativeSequencesDoNotReapplyResults() {
        var t = transcript(List.of("a", "b"));
        var records = complete(true);
        t.accept(page(records.subList(0, 3), 7));
        var conflict =
                nativeEvent(
                        3,
                        event(
                                GuestTests.EventKind.assertion,
                                "a",
                                "a-assert",
                                Map.of("name", "health", "message", "conflict", "passed", false)));
        t.accept(page(List.of(conflict), 7));
        assertTrue(t.failedInfrastructure());
        assertEquals(
                1,
                result(t, GuestTests.Completion.infrastructure_failure)
                        .cases()
                        .getFirst()
                        .assertions()
                        .size());
        var changed = transcript(List.of("a", "b"));
        changed.accept(page(records.subList(0, 1), 7));
        changed.accept(
                page(
                        List.of(
                                nativeEvent(
                                        0,
                                        event(
                                                GuestTests.EventKind.suite_start,
                                                null,
                                                "different",
                                                Map.of()))),
                        7));
        assertTrue(changed.failedInfrastructure());
    }

    @Test
    void emptyUnassertedMissingAndOutOfOrderCasesNeverPass() {
        var empty = transcript(List.of());
        empty.accept(
                page(
                        List.of(
                                nativeEvent(
                                        0,
                                        event(
                                                GuestTests.EventKind.suite_start,
                                                null,
                                                "s",
                                                Map.of())),
                                nativeEvent(
                                        1,
                                        event(
                                                GuestTests.EventKind.suite_end,
                                                null,
                                                "e",
                                                Map.of()))),
                        1));
        assertEquals(
                GuestTests.CaseState.infrastructure_failure,
                result(empty, GuestTests.Completion.completed).verdict());
        var missing = transcript(List.of("a", "b"));
        var records = complete(true);
        missing.accept(page(records.subList(0, 4), 7));
        missing.accept(
                page(
                        List.of(
                                nativeEvent(
                                        4,
                                        event(
                                                GuestTests.EventKind.suite_end,
                                                null,
                                                "end-early",
                                                Map.of()))),
                        7));
        var r = result(missing, GuestTests.Completion.completed);
        assertEquals(GuestTests.CaseState.infrastructure_failure, r.verdict());
        assertEquals(GuestTests.CaseState.not_run, r.cases().get(1).state());
        var none = transcript(List.of("a"));
        none.accept(
                page(
                        List.of(
                                nativeEvent(
                                        0,
                                        event(
                                                GuestTests.EventKind.suite_start,
                                                null,
                                                "s2",
                                                Map.of())),
                                nativeEvent(
                                        1,
                                        event(
                                                GuestTests.EventKind.case_start,
                                                "a",
                                                "as",
                                                Map.of())),
                                nativeEvent(
                                        2,
                                        event(GuestTests.EventKind.case_end, "a", "ae", Map.of())),
                                nativeEvent(
                                        3,
                                        event(
                                                GuestTests.EventKind.suite_end,
                                                null,
                                                "e2",
                                                Map.of()))),
                        3));
        assertTrue(none.failedInfrastructure());
        var order = transcript(List.of("a"));
        order.accept(
                page(
                        List.of(
                                nativeEvent(
                                        0,
                                        event(
                                                GuestTests.EventKind.case_start,
                                                "a",
                                                "as2",
                                                Map.of()))),
                        0));
        assertTrue(order.failedInfrastructure());
    }

    @Test
    void ordinaryTextAndWrongSourcesAreIgnoredButMalformedTaggedGuestEventsAreRetainedAsFailure() {
        var t = transcript(List.of("a"));
        var ordinary =
                new GuestTests.LogEvent(
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        "info",
                        "pos",
                        null,
                        41000,
                        "not JSON");
        t.accept(page(List.of(ordinary), 0));
        assertFalse(t.failedInfrastructure());
        var malformed = report(BigInteger.ONE, BigInteger.ZERO, BigInteger.ZERO, "not JSON");
        t.accept(page(List.of(malformed), 1));
        var r = result(t, GuestTests.Completion.infrastructure_failure);
        assertEquals(1, r.transcript().size());
        assertNull(r.transcript().getFirst().event());
        assertEquals(
                "not JSON",
                r.transcript().getFirst().nativeEvent().event().properties().get("report").value());
        assertTrue(t.failedInfrastructure());
    }

    @Test
    void nativeCauseSurvivesIncompleteSuiteAndTimeoutCancellationStaySeparate() {
        var t = transcript(List.of("a"));
        var nativeFailure =
                new AutomationFailure(
                        AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                        "Guest fault",
                        Map.of("code", "guest_fault", "pc", 7));
        var fault =
                t.result(
                        "run",
                        "build",
                        "op",
                        "request",
                        GuestTests.Completion.infrastructure_failure,
                        nativeFailure);
        assertEquals(nativeFailure.runtimeError(), fault.failure().runtimeError());
        assertEquals("Guest fault", fault.failure().message());
        assertEquals(GuestTests.CaseState.infrastructure_failure, fault.verdict());
        for (var completion :
                List.of(GuestTests.Completion.cancelled, GuestTests.Completion.timed_out)) {
            var r = result(transcript(List.of("a")), completion);
            assertEquals(completion, r.completion());
            assertEquals(GuestTests.CaseState.not_run, r.cases().getFirst().state());
            assertNotEquals(GuestTests.CaseState.passed, r.verdict());
        }
    }

    @Test
    void checkpointsRequireProjectAdmissionAndTranscriptBudgetsFailExplicitly() {
        var t = transcript(List.of("a"));
        t.accept(
                page(
                        List.of(
                                nativeEvent(
                                        0,
                                        event(
                                                GuestTests.EventKind.suite_start,
                                                null,
                                                "s",
                                                Map.of())),
                                nativeEvent(
                                        1,
                                        event(GuestTests.EventKind.case_start, "a", "a", Map.of())),
                                nativeEvent(
                                        2,
                                        event(
                                                GuestTests.EventKind.checkpoint,
                                                "a",
                                                "c",
                                                Map.of("artifactId", "unknown")))),
                        2));
        assertTrue(t.failedInfrastructure());
        var limited =
                new GuestTranscript(
                        target(List.of("a")),
                        "12345678-1234-4234-8234-1234deadbeef",
                        messages::get,
                        1);
        limited.accept(page(complete(true).subList(0, 1), 7));
        var r = result(limited, GuestTests.Completion.infrastructure_failure);
        assertTrue(r.lossDetected());
        assertTrue(r.failure().message().contains("limit"));
        var empty = transcript(List.of("a"));
        empty.accept(
                new GuestTests.LogPage(
                        "session",
                        BigInteger.ZERO,
                        List.of(),
                        BigInteger.ZERO,
                        BigInteger.TEN,
                        null,
                        false,
                        false));
        assertTrue(empty.failedInfrastructure());
        assertTrue(result(empty, GuestTests.Completion.infrastructure_failure).lossDetected());
    }
}
