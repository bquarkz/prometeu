package p.studio.core.runtime;

import java.util.Map;
import java.util.function.Consumer;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.ShipperPrepareResult;

/** Neutral runtime port. The process adapter owns protocol, effective limits and supervision. */
public interface HeadlessGateway {
    Session boot(ProjectReference project, String buildId, ShipperPrepareResult build)
            throws Exception;

    /** Must negotiate log_read before executing any test guest. Each call owns a fresh process. */
    default Session bootTest(
            ProjectReference project,
            String buildId,
            ShipperPrepareResult build,
            Map<String, Object> options)
            throws Exception {
        throw new AutomationException(
                AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                "Structured guest tests require negotiated log_read");
    }

    default Session boot(
            ProjectReference project,
            String buildId,
            ShipperPrepareResult build,
            Map<String, Object> options)
            throws Exception {
        if (!options.isEmpty())
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                    "Runtime boot options unavailable");
        return boot(project, buildId, build);
    }

    interface Session extends ManagedHeadlessSession {
        default GuestTests.LogPage logs(java.math.BigInteger afterSequence, int limit)
                throws Exception {
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                    "Native log reads are unavailable");
        }

        long maxFramesPerAdvance();

        /**
         * The state already confirmed by boot; do not execute a second command to manufacture it.
         */
        default TaskTools.HeadlessReply bootReply() {
            var observed = observation();
            var values = new java.util.LinkedHashMap<String, Object>();
            values.put("sessionId", sessionId());
            values.put("buildId", observed.buildId());
            for (var key : java.util.List.of("state", "runtimeVersion", "limits", "capabilities"))
                if (observed.nativeDetails().containsKey(key))
                    values.put(key, observed.nativeDetails().get(key));
            values.put("observation", observed);
            return new TaskTools.HeadlessReply(values, null);
        }

        TaskTools.HeadlessReply call(TaskTools.HeadlessAction action, Map<String, Object> input)
                throws Exception;

        AutomationOutcome advance(long frames, Consumer<TrackedOperation.Progress> progress)
                throws Exception;

        default java.util.concurrent.CompletionStage<TaskTools.HeadlessReply> stop(
                Map<String, Object> policy) {
            if (!policy.isEmpty())
                return java.util.concurrent.CompletableFuture.failedFuture(
                        new AutomationException(
                                AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                                "Runtime teardown options unavailable"));
            return shutdown()
                    .thenApply(v ->
                            new TaskTools.HeadlessReply(Map.of("sessionId", sessionId()), null));
        }
    }
}
