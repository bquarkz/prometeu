package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.core.runtime.HeadlessGateway;

/** Configured-installation-only headless launcher; independent of desktop Debug. */
public final class HeadlessProcessGateway implements HeadlessGateway {
    private final ObjectMapper mapper;
    private final Function<ProjectReference, ProjectLocalStudioSetup> setup;
    private final HeadlessLimits limits;

    public HeadlessProcessGateway(
            ObjectMapper mapper, Function<ProjectReference, ProjectLocalStudioSetup> setup) {
        this(mapper, setup, HeadlessLimits.defaults());
    }

    public HeadlessProcessGateway(
            ObjectMapper mapper,
            Function<ProjectReference, ProjectLocalStudioSetup> setup,
            HeadlessLimits limits) {
        this.mapper = mapper;
        this.setup = setup;
        this.limits = limits;
    }

    @Override
    public Session boot(ProjectReference project, String buildId, ShipperPrepareResult build)
            throws Exception {
        return boot(project, buildId, build, Map.of());
    }

    @Override
    public Session boot(
            ProjectReference project,
            String buildId,
            ShipperPrepareResult build,
            Map<String, Object> options)
            throws Exception {
        return boot(project, buildId, build, options, false);
    }

    @Override
    public Session bootTest(
            ProjectReference project,
            String buildId,
            ShipperPrepareResult build,
            Map<String, Object> options)
            throws Exception {
        return boot(project, buildId, build, options, true);
    }

    private Session boot(
            ProjectReference project,
            String buildId,
            ShipperPrepareResult build,
            Map<String, Object> options,
            boolean test)
            throws Exception {
        var localSetup = setup.apply(project);
        String installation = localSetup.prometeuRuntimePath();
        if (installation == null)
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_UNAVAILABLE,
                    "Configure the project runtime installation first");
        Path executable =
                Path.of(installation)
                        .resolve(
                                System.getProperty("os.name").startsWith("Windows")
                                        ? "prometeu.exe"
                                        : "prometeu")
                        .toAbsolutePath()
                        .normalize();
        if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_UNAVAILABLE,
                    "Configured runtime executable is unavailable");
        if (!build.success()
                || build.manifestPath() == null
                || !Files.isRegularFile(build.manifestPath()))
            throw new AutomationException(
                    AutomationFailure.Code.BUILD_NOT_FOUND,
                    "Successful build manifest is unavailable");
        Path root = project.rootPath().toRealPath(), manifest = build.manifestPath().toRealPath();
        if (!manifest.startsWith(root))
            throw new AutomationException(
                    AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE,
                    "Build manifest is outside the project");
        new p.studio.app.assets.ManagedAssetGuard(mapper)
                .require(root, manifest.getParent(), localSetup);
        var command = new ArrayList<String>();
        command.add(executable.toString());
        command.addAll(limits.arguments());
        final Process process;
        try {
            process = new ProcessBuilder(command).directory(root.toFile()).start();
        } catch (java.io.IOException unavailable) {
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_UNAVAILABLE,
                    "Cannot launch the configured runtime");
        }
        var session = new HeadlessProcessSession(process, mapper, limits, buildId);
        session.bootAdmission(() ->
                new p.studio.app.assets.ManagedAssetGuard(mapper)
                        .require(root, manifest.getParent(), setup.apply(project)));
        try {
            session.initializeAndBoot(
                    manifest.getParent(),
                    root,
                    project.memcardSlots() != null || !options.isEmpty(),
                    options,
                    localSetup.memcardPath() == null
                            ? root.resolve(".studio/memcard.pmc")
                            : p.studio.core.project.ProjectCartridgeConfiguration.selectedImage(
                                    project, localSetup),
                    test);
            return session;
        } catch (Exception failure) {
            session.abort("Headless startup failed");
            if (failure instanceof AutomationException domain) {
                var original = domain.failure();
                throw new AutomationException(
                        new AutomationFailure(
                                original.code(),
                                original.message(),
                                original.runtimeError(),
                                original.details(),
                                session.observation()));
            }
            throw failure;
        }
    }
}
