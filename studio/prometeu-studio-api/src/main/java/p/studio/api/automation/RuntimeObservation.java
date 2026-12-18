package p.studio.api.automation;

import java.math.BigInteger;
import java.time.Instant;
import java.util.*;
import p.studio.api.values.ValueMaps;

/** Immutable known facts, never an instruction to retry a command or discard media. */
public record RuntimeObservation(
        String sessionId,
        String buildId,
        Lifecycle lifecycle,
        String source,
        String observedAt,
        TrackedOperation.Progress progress,
        FrameIdentity lastFrame,
        boolean captureStale,
        Map<String, Object> nativeDetails,
        Map<String, Object> context,
        List<UnavailableObservation> unavailable,
        List<RecoveryAction> recovery) {
    public enum Lifecycle {
        ABSENT,
        UNKNOWN,
        UNBOOTED,
        BOOTED,
        GUEST_OBSERVED,
        LOST,
        TERMINATED
    }

    public record FrameIdentity(BigInteger logicalFrameIndex, BigInteger frameId) {
        public FrameIdentity {
            Objects.requireNonNull(logicalFrameIndex);
            Objects.requireNonNull(frameId);
            if (logicalFrameIndex.signum() < 0
                    || logicalFrameIndex.bitLength() > 64
                    || frameId.signum() < 0
                    || frameId.bitLength() > 64)
                throw new IllegalArgumentException("Frame identity must be uint64");
        }
    }

    public record UnavailableObservation(
            String source,
            String code,
            String message,
            Map<String, Object> nativeError,
            Map<String, Object> details,
            String observedAt) {
        public UnavailableObservation(
                String source,
                String code,
                String message,
                Map<String, Object> nativeError,
                Map<String, Object> details) {
            this(source, code, message, nativeError, details, Instant.now().toString());
        }

        public UnavailableObservation {
            nativeError = ValueMaps.object(nativeError);
            details = ValueMaps.object(details);
        }
    }

    public record RecoveryAction(String action, List<String> preconditions, boolean automatic) {
        public RecoveryAction {
            Objects.requireNonNull(action);
            preconditions = List.copyOf(preconditions);
            if (automatic) throw new IllegalArgumentException("Recovery is always explicit");
        }
    }

    public RuntimeObservation {
        Objects.requireNonNull(lifecycle);
        Objects.requireNonNull(source);
        Objects.requireNonNull(observedAt);
        Objects.requireNonNull(progress);
        nativeDetails = ValueMaps.object(nativeDetails);
        context = ValueMaps.object(context);
        unavailable = List.copyOf(unavailable);
        recovery = List.copyOf(recovery);
    }

    public static RuntimeObservation absent() {
        return unknown(null, null).transition(Lifecycle.ABSENT, "studio", Map.of());
    }

    public static RuntimeObservation unknown(String session, String build) {
        return new RuntimeObservation(
                session,
                build,
                Lifecycle.UNKNOWN,
                "unavailable",
                Instant.now().toString(),
                new TrackedOperation.Progress(null, null),
                null,
                true,
                Map.of(),
                Map.of(),
                List.of(),
                List.of());
    }

    public RuntimeObservation transition(Lifecycle next, String origin, Map<String, Object> facts) {
        var details = new LinkedHashMap<>(nativeDetails);
        details.putAll(facts);
        var at = Instant.now().toString();
        // Each native snapshot keeps its own provenance when later commands add other facts.
        for (var key : facts.keySet())
            details.put(key + "Observation", Map.of("source", origin, "observedAt", at));
        boolean stale =
                captureStale
                        || next == Lifecycle.UNBOOTED
                        || next == Lifecycle.LOST
                        || next == Lifecycle.TERMINATED
                        || next == Lifecycle.ABSENT;
        var actions = new ArrayList<RecoveryAction>();
        if (next == Lifecycle.LOST || next == Lifecycle.ABSENT || next == Lifecycle.TERMINATED)
            actions.add(
                    action(
                            "new_session",
                            "explicit boot using a current authorized build",
                            "inspect the original operation before any new advance"));
        else {
            actions.add(
                    action(
                            "inspect_state",
                            "session process is available and no conflicting operation is active"));
            actions.add(
                    action(
                            "inspect_fault",
                            "session process is available and no conflicting operation is active"));
            if (details.containsKey("memcard"))
                actions.add(
                        action(
                                "inspect_memcard",
                                "negotiated memcard capability",
                                "session process is available"));
            if (next == Lifecycle.UNBOOTED)
                actions.add(
                        action(
                                "boot",
                                "explicit boot after reset",
                                "same current authorized build"));
        }
        return new RuntimeObservation(
                sessionId,
                buildId,
                next,
                origin,
                at,
                next == Lifecycle.UNBOOTED ? new TrackedOperation.Progress(null, null) : progress,
                next == Lifecycle.UNBOOTED ? null : lastFrame,
                stale,
                details,
                context,
                unavailable,
                actions);
    }

    public RuntimeObservation withProgress(TrackedOperation.Progress value) {
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                source,
                observedAt,
                value,
                lastFrame,
                captureStale,
                nativeDetails,
                context,
                unavailable,
                recovery);
    }

    public RuntimeObservation beginAdvance(long frames) {
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                "advance_started",
                Instant.now().toString(),
                new TrackedOperation.Progress(frames, null),
                lastFrame,
                true,
                nativeDetails,
                context,
                List.of(),
                recovery);
    }

    public RuntimeObservation markCaptureStale() {
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                source,
                observedAt,
                progress,
                lastFrame,
                true,
                nativeDetails,
                context,
                unavailable,
                recovery);
    }

    public RuntimeObservation withCapture(CanonicalCapture value) {
        if (!Objects.equals(sessionId, value.sessionId())
                || !Objects.equals(buildId, value.buildId()))
            throw new IllegalArgumentException("Capture belongs to another session/build");
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                source,
                observedAt,
                progress,
                new FrameIdentity(value.logicalFrameIndex(), value.frameId()),
                lifecycle == Lifecycle.LOST
                        || lifecycle == Lifecycle.UNBOOTED
                        || lifecycle == Lifecycle.TERMINATED
                        || lifecycle == Lifecycle.ABSENT,
                nativeDetails,
                context,
                unavailable,
                recovery);
    }

    public RuntimeObservation withContext(Map<String, Object> values) {
        var merged = new LinkedHashMap<>(context);
        merged.putAll(values);
        var actions = new ArrayList<>(recovery);
        if (values.containsKey("clientRequestId")
                && actions.stream().noneMatch(a -> a.action().equals("lookup_operation")))
            actions.add(
                    action(
                            "lookup_operation",
                            "use the same clientRequestId or operationId",
                            "current task authority is required",
                            "lookup does not execute advance"));
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                source,
                observedAt,
                progress,
                lastFrame,
                captureStale,
                nativeDetails,
                merged,
                unavailable,
                actions);
    }

    public RuntimeObservation unavailable(String origin, AutomationFailure failure) {
        var missing = new ArrayList<>(unavailable);
        missing.add(
                new UnavailableObservation(
                        origin,
                        failure.code().name(),
                        failure.message(),
                        failure.runtimeError(),
                        failure.details()));
        return new RuntimeObservation(
                sessionId,
                buildId,
                lifecycle,
                source,
                observedAt,
                progress,
                lastFrame,
                captureStale,
                nativeDetails,
                context,
                missing,
                recovery);
    }

    private static RecoveryAction action(String name, String... preconditions) {
        return new RecoveryAction(name, List.of(preconditions), false);
    }

    /** Neutral inspection values shared by adapters; no wire encoding occurs here. */
    public Map<String, Object> toMap() {
        return ValueMaps.fields(
                "sessionId",
                sessionId,
                "buildId",
                buildId,
                "lifecycle",
                lifecycle.name(),
                "source",
                source,
                "observedAt",
                observedAt,
                "progress",
                ValueMaps.fields(
                        "requestedFrames",
                        progress.requestedFrames(),
                        "completedFrames",
                        progress.completedFrames()),
                "lastFrame",
                lastFrame == null
                        ? null
                        : ValueMaps.fields(
                                "logicalFrameIndex",
                                lastFrame.logicalFrameIndex(),
                                "frameId",
                                lastFrame.frameId()),
                "captureStale",
                captureStale,
                "nativeDetails",
                nativeDetails,
                "context",
                context,
                "unavailable",
                unavailable.stream()
                        .map(value ->
                                ValueMaps.fields(
                                        "source",
                                        value.source(),
                                        "code",
                                        value.code(),
                                        "message",
                                        value.message(),
                                        "nativeError",
                                        value.nativeError(),
                                        "details",
                                        value.details(),
                                        "observedAt",
                                        value.observedAt()))
                        .toList(),
                "recovery",
                recovery.stream()
                        .map(value ->
                                ValueMaps.fields(
                                        "action",
                                        value.action(),
                                        "preconditions",
                                        value.preconditions(),
                                        "automatic",
                                        value.automatic()))
                        .toList());
    }
}
