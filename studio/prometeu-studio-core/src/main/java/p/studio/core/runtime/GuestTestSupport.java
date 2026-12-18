package p.studio.core.runtime;

import java.nio.file.Path;
import java.util.Map;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.ShipperPrepareResult;

/**
 * Application IO over the common manifest parser, isolated run files and existing evidence store.
 */
public interface GuestTestSupport {
    GuestTests.Catalog targets(ProjectReference project);

    GuestTests.Target targetAtBuild(
            ProjectReference project, ShipperPrepareResult build, String targetId) throws Exception;

    String applicationId(ShipperPrepareResult build) throws Exception;

    Map<String, Object> media(
            ProjectReference project, String runId, GuestTestTools.Request request)
            throws Exception;

    void completed(ProjectReference project, String runId, GuestTests.RunResult result)
            throws Exception;

    boolean admitsCheckpoint(Path root, String artifactId);

    String retainCapture(
            Path root, String runId, String operationId, String requestId, CanonicalCapture capture)
            throws Exception;
}
