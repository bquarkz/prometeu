package p.studio.core.session;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;
import p.studio.api.automation.*;
import p.studio.api.values.ValueMaps;

/**
 * Validates observed guest events only; never advances a guest or treats ordinary text as
 * assertions.
 */
public final class GuestTranscript {
    private final GuestTests.Target target;
    private final String appId;
    private final GuestTests.Decoder decoder;
    private final int byteLimit;
    private final Predicate<String> checkpointAdmitted;
    private final Map<BigInteger, GuestTests.LogEvent> nativeEvents = new LinkedHashMap<>();
    private final Map<String, GuestTests.Event> eventIds = new LinkedHashMap<>();
    private final Map<String, Case> cases = new LinkedHashMap<>();
    private final List<GuestTests.TranscriptEvent> transcript = new ArrayList<>();
    private String sessionId, suiteId, problemCode, problem;
    private BigInteger epoch, lastSequence;
    private boolean suiteComplete, loss, suiteRejected, historicalOverflow;
    private int bytes;

    public GuestTranscript(GuestTests.Target target, String appId, GuestTests.Decoder decoder) {
        this(target, appId, decoder, 16 * 1024 * 1024);
    }

    public GuestTranscript(
            GuestTests.Target target, String appId, GuestTests.Decoder decoder, int byteLimit) {
        this(target, appId, decoder, byteLimit, id -> false);
    }

    public GuestTranscript(
            GuestTests.Target target,
            String appId,
            GuestTests.Decoder decoder,
            int byteLimit,
            Predicate<String> checkpointAdmitted) {
        this.target = Objects.requireNonNull(target);
        this.appId = appId;
        this.decoder = Objects.requireNonNull(decoder);
        if (appId == null
                || !appId.matches(
                        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || byteLimit < 1)
            throw new IllegalArgumentException("Invalid transcript limits/identity");
        this.byteLimit = byteLimit;
        this.checkpointAdmitted = Objects.requireNonNull(checkpointAdmitted);
        target.cases().forEach(id -> cases.put(id, new Case(id)));
    }

    public synchronized void accept(GuestTests.LogPage page) {
        if (problem != null) return;
        if (sessionId == null) {
            sessionId = page.sessionId();
            epoch = page.logEpoch();
        }
        if (!sessionId.equals(page.sessionId()) || !epoch.equals(page.logEpoch())) {
            fail("session_changed", "Log cursor belongs to another session/log stream", true);
            return;
        }
        historicalOverflow |= page.overflow();
        if (page.gap()) {
            fail("log_loss", "Native log cursor reports unread history loss", true);
            return;
        }
        if (page.events().isEmpty()
                && page.newestSequence() != null
                && (lastSequence == null || page.newestSequence().compareTo(lastSequence) > 0)) {
            fail(
                    "empty_log_page",
                    "Provider returned no events before its available newest sequence",
                    true);
            return;
        }
        for (var nativeEvent : page.events()) {
            var previous = nativeEvents.get(nativeEvent.sequence());
            if (previous != null) {
                if (!previous.equals(nativeEvent))
                    fail(
                            "sequence_conflict",
                            "A previously observed native sequence changed",
                            true);
                if (problem != null) return;
                continue;
            }
            BigInteger expected =
                    lastSequence == null ? BigInteger.ZERO : lastSequence.add(BigInteger.ONE);
            if (!nativeEvent.sequence().equals(expected)) {
                fail("sequence_gap", "Native sequence is missing or reordered", true);
                return;
            }
            var body = nativeEvent.event();
            int size =
                    128
                            + utf8(body.message())
                            + utf8(body.template())
                            + utf8(body.name())
                            + utf8(body.category());
            for (var property : body.properties().entrySet())
                size += 32 + utf8(property.getKey()) + utf8(property.getValue().render());
            if (size > byteLimit - bytes || nativeEvents.size() >= 100_000) {
                fail(
                        "transcript_limit",
                        "Host transcript limit exceeded before applying another event",
                        true);
                return;
            }
            bytes += size;
            nativeEvents.put(nativeEvent.sequence(), nativeEvent);
            lastSequence = nativeEvent.sequence();
            if (nativeEvent.tag() != target.logTag()
                    || !nativeEvent.source().equals("app")
                    || !body.name().equals("test.report")) continue;
            if (nativeEvent.appId() == null || !nativeEvent.appId().equals(appId)) {
                fail("application_changed", "Tagged record belongs to another application", true);
                return;
            }
            final GuestTests.Event event;
            try {
                var report = body.properties().get("report");
                if (report == null || !report.type().equals("string"))
                    throw invalid("Missing string report property");
                event = decoder.decode((String) report.value());
            } catch (RuntimeException invalid) {
                transcript.add(new GuestTests.TranscriptEvent(nativeEvent, null));
                fail(
                        "invalid_event",
                        "Tagged event is invalid: "
                                + Objects.requireNonNullElse(
                                        invalid.getMessage(), invalid.getClass().getSimpleName()),
                        false);
                return;
            }
            if (event == null) {
                fail("invalid_event", "Decoder returned no event", false);
                return;
            }
            transcript.add(new GuestTests.TranscriptEvent(nativeEvent, event));
            var prior = eventIds.putIfAbsent(event.eventId(), event);
            if (prior != null) {
                if (!prior.equals(event))
                    fail("event_conflict", "Duplicate eventId has conflicting content", false);
                if (problem != null) return;
                continue;
            }
            try {
                if (integer(event.payload().get("ordinal")) != eventIds.size() - 1)
                    throw invalid("Missing or discontinuous producer event ordinal");
                apply(event);
            } catch (IllegalArgumentException invalid) {
                fail("invalid_suite", invalid.getMessage(), false);
                return;
            }
        }
    }

    private void apply(GuestTests.Event event) {
        if (suiteComplete) throw invalid("Event follows suite completion");
        if (event.kind() == GuestTests.EventKind.suite_start) {
            if (suiteId != null || event.caseId() != null)
                throw invalid("Invalid duplicate suite start");
            suiteId = event.suiteId();
            return;
        }
        if (suiteId == null || !suiteId.equals(event.suiteId()))
            throw invalid("Event has no matching suite start");
        if (event.kind() == GuestTests.EventKind.suite_end) {
            if (integer(event.payload().get("eventCount")) != eventIds.size())
                throw invalid("Suite final event count disagrees with producer transcript");
            if (event.caseId() != null) throw invalid("Suite completion must not identify a case");
            suiteComplete = true;
            suiteRejected = explicitlyRejected(event);
            if (cases.isEmpty()) throw invalid("Empty suite cannot pass");
            if (cases.values().stream().anyMatch(c -> !c.ended))
                throw invalid("Expected cases did not complete");
            if (cases.values().stream().mapToInt(c -> c.assertions.size()).sum() == 0)
                throw invalid("Suite has no assertions");
            return;
        }
        var current = cases.get(event.caseId());
        if (current == null) throw invalid("Event identifies an undeclared case");
        switch (event.kind()) {
            case case_start -> {
                if (current.started) throw invalid("Case starts more than once");
                current.started = true;
            }
            case assertion -> {
                requireActive(current);
                if (!(event.payload().get("name") instanceof String name)
                        || !(event.payload().get("message") instanceof String message)
                        || !(event.payload().get("passed") instanceof Boolean passed)
                        || name.isBlank())
                    throw invalid("Assertion requires name/message and boolean passed");
                current.assertions.add(
                        new GuestTests.Assertion(
                                name,
                                message,
                                event.payload().get("expected"),
                                event.payload().get("actual"),
                                passed,
                                event.payload().containsKey("expected"),
                                event.payload().containsKey("actual")));
            }
            case checkpoint -> {
                requireActive(current);
                if (!(event.payload().get("artifactId") instanceof String id) || id.isBlank())
                    throw invalid("Checkpoint requires an original retained artifactId");
                if (!checkpointAdmitted.test(id))
                    throw invalid("Checkpoint artifact is not admitted in this project");
                current.checkpoints.add(id);
            }
            case case_end -> {
                requireActive(current);
                current.rejected = explicitlyRejected(event);
                current.ended = true;
            }
            default -> throw invalid("Invalid suite event order");
        }
    }

    private static void requireActive(Case current) {
        if (!current.started || current.ended)
            throw invalid("Case event outside its active lifetime");
    }

    public synchronized boolean finished() {
        return suiteComplete || problem != null;
    }

    public synchronized boolean failedInfrastructure() {
        return problem != null;
    }

    public synchronized BigInteger cursor() {
        return lastSequence;
    }

    public synchronized GuestTests.RunResult result(
            String runId,
            String buildId,
            String operationId,
            String requestId,
            GuestTests.Completion completion,
            AutomationFailure nativeFailure) {
        String issue = problem;
        String code = problemCode;
        if (issue == null
                && completion != GuestTests.Completion.running
                && (!suiteComplete || completion != GuestTests.Completion.completed)) {
            issue = "Run ended without a complete valid suite: " + completion;
            code = "incomplete_run";
        }
        var results =
                cases.values().stream()
                        .map(c ->
                                new GuestTests.CaseResult(
                                        c.id,
                                        !c.started
                                                ? GuestTests.CaseState.not_run
                                                : !c.ended
                                                        ? completion
                                                                        == GuestTests.Completion
                                                                                .running
                                                                ? null
                                                                : GuestTests.CaseState
                                                                        .infrastructure_failure
                                                        : c.rejected
                                                                        || c.assertions.stream()
                                                                                .anyMatch(a ->
                                                                                        !a.passed())
                                                                ? GuestTests.CaseState.failed
                                                                : GuestTests.CaseState.passed,
                                        c.assertions,
                                        c.checkpoints,
                                        c.started,
                                        c.ended))
                        .toList();
        var failure = nativeFailure;
        if (issue != null) {
            var details =
                    new LinkedHashMap<String, Object>(
                            nativeFailure == null ? Map.of() : nativeFailure.details());
            details.put(
                    "transcriptFailure",
                    ValueMaps.fields(
                            "code",
                            code,
                            "message",
                            issue,
                            "lastSequence",
                            lastSequence,
                            "logEpoch",
                            epoch,
                            "retainedBytes",
                            bytes,
                            "byteLimit",
                            byteLimit));
            failure =
                    nativeFailure == null
                            ? new AutomationFailure(
                                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                    issue,
                                    Map.of(),
                                    details)
                            : new AutomationFailure(
                                    nativeFailure.code(),
                                    nativeFailure.message(),
                                    nativeFailure.runtimeError(),
                                    details,
                                    nativeFailure.observation());
        }
        var verdict =
                failure != null
                        ? GuestTests.CaseState.infrastructure_failure
                        : suiteRejected
                                        || results.stream()
                                                .anyMatch(c ->
                                                        c.state() == GuestTests.CaseState.failed)
                                ? GuestTests.CaseState.failed
                                : !suiteComplete || completion == GuestTests.Completion.running
                                        ? GuestTests.CaseState.not_run
                                        : GuestTests.CaseState.passed;
        return new GuestTests.RunResult(
                        runId,
                        target.id(),
                        buildId,
                        sessionId,
                        operationId,
                        requestId,
                        completion,
                        verdict,
                        suiteComplete,
                        loss,
                        results,
                        transcript,
                        failure)
                .withContext(
                        ValueMaps.fields(
                                "historicalOverflow",
                                historicalOverflow,
                                "lastNativeSequence",
                                lastSequence,
                                "logEpoch",
                                epoch));
    }

    private static int utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int integer(Object value) {
        if (!(value instanceof Number) || !value.toString().matches("0|[1-9][0-9]*"))
            throw invalid("Producer count/ordinal must be a nonnegative integer");
        try {
            return new BigInteger(value.toString()).intValueExact();
        } catch (ArithmeticException outside) {
            throw invalid("Producer count/ordinal exceeds host retention bounds");
        }
    }

    private void fail(String code, String message, boolean lost) {
        problemCode = code;
        problem = message;
        loss |= lost;
    }

    private static boolean explicitlyRejected(GuestTests.Event event) {
        var value = event.payload().get("passed");
        if (event.payload().containsKey("passed") && !(value instanceof Boolean))
            throw invalid("Completion passed flag must be boolean");
        return Boolean.FALSE.equals(value);
    }

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException(reason);
    }

    private static final class Case {
        final String id;
        boolean started, ended, rejected;
        final List<GuestTests.Assertion> assertions = new ArrayList<>();
        final List<String> checkpoints = new ArrayList<>();

        Case(String id) {
            this.id = id;
        }
    }
}
