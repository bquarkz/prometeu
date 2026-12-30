package p.studio.core.shipper;

import static p.studio.api.shipper.ShipperLogSeverity.ERROR;
import static p.studio.api.shipper.ShipperLogSeverity.INFO;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackerOperationStatus;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.ValidatePackWorkspaceRequest;
import p.studio.api.automation.BuildSelection;
import p.studio.api.execution.LogValue;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.operation.OperationHandle;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.Shipper;
import p.studio.api.shipper.ShipperLogEntry;
import p.studio.api.shipper.ShipperLogSource;
import p.studio.api.shipper.ShipperPreparationStatus;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.core.project.ScenePlayCompositionFiles;

public final class StudioShipperService implements Shipper, SavedProjectPreparation {
    private static final java.util.regex.Pattern COMPILER_LEVEL =
            java.util.regex.Pattern.compile("^\\[(TRACE|DEBUG|INFO|WARN|WARNING|ERR|ERROR)\\]\\s*");
    private static final java.util.regex.Pattern COMPILER_COMPONENT =
            java.util.regex.Pattern.compile("^\\[(DEPS|BUILD)\\]\\s*:?\\s*");

    @Override
    public Shipper.Draft loadDraft(ProjectReference project) throws IOException {
        Path path = project.rootPath().resolve(".studio/ship.properties");
        var properties = new java.util.Properties();
        if (Files.isRegularFile(path))
            try (var input = Files.newInputStream(path)) {
                properties.load(input);
            }
        return new Shipper.Draft(
                properties.getProperty("developer", ""), properties.getProperty("description", ""));
    }

    private static Path coverPath(ProjectReference project) {
        return project.rootPath().resolve("cartridge/cover.png");
    }

    @Override
    public Shipper.CoverStatus coverStatus(ProjectReference project) throws IOException {
        Path path = coverPath(project);
        boolean exists = Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if (exists
                && (!Files.isRegularFile(path)
                        || !path.toRealPath().startsWith(project.rootPath().toRealPath())))
            throw new IOException("Cartridge cover is not a regular file inside the project");
        return new Shipper.CoverStatus(exists, path);
    }

    @Override
    public Path createCover(ProjectReference project) throws IOException {
        Path path = coverPath(project);
        admitOutput(project.rootPath(), path.getParent());
        Files.createDirectories(path.getParent());
        admitOutput(project.rootPath(), path.getParent());
        if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            coverStatus(project);
            return path;
        }
        try (var source =
                StudioShipperService.class.getResourceAsStream(
                        "/p/studio/core/project/default-cover.png")) {
            if (source == null) throw new IOException("Default cartridge cover is missing");
            Files.copy(source, path);
        }
        return path;
    }

    @Override
    public void validateCover(ProjectReference project) throws IOException {
        coverRgb(project);
    }

    private static byte[] coverRgb(ProjectReference project) throws IOException {
        try (var source = openCover(project);
                var imageInput = javax.imageio.ImageIO.createImageInputStream(source)) {
            if (imageInput == null) throw new Shipper.InvalidCoverException();
            var readers = javax.imageio.ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) throw new Shipper.InvalidCoverException();
            var reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                if (!reader.getFormatName().equalsIgnoreCase("PNG")
                        || reader.getWidth(0) != 192
                        || reader.getHeight(0) != 256) throw new Shipper.InvalidCoverException();
                var image = reader.read(0);
                byte[] rgb = new byte[192 * 256 * 3];
                int offset = 0;
                for (int y = 0; y < 256; y++)
                    for (int x = 0; x < 192; x++) {
                        int pixel = image.getRGB(x, y);
                        if ((pixel >>> 24) != 255) throw new Shipper.InvalidCoverException();
                        rgb[offset++] = (byte) (pixel >>> 16);
                        rgb[offset++] = (byte) (pixel >>> 8);
                        rgb[offset++] = (byte) pixel;
                    }
                return rgb;
            } finally {
                reader.dispose();
            }
        }
    }

    private static java.io.InputStream openCover(ProjectReference project) throws IOException {
        Path path = coverPath(project);
        if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(path)
                    || !path.toRealPath().startsWith(project.rootPath().toRealPath()))
                throw new IOException("Cartridge cover is not a regular file inside the project");
            return Files.newInputStream(path);
        }
        var source =
                StudioShipperService.class.getResourceAsStream(
                        "/p/studio/core/project/default-cover.png");
        if (source == null) throw new IOException("Default cartridge cover is missing");
        return source;
    }

    @Override
    public void saveDraft(ProjectReference project, Shipper.Draft draft) throws IOException {
        Path path = project.rootPath().resolve(".studio/ship.properties");
        Files.createDirectories(path.getParent());
        var properties = new java.util.Properties();
        if (Files.isRegularFile(path))
            try (var input = Files.newInputStream(path)) {
                properties.load(input);
            }
        properties.setProperty("developer", draft.developer());
        properties.setProperty("description", draft.description());
        Path staged = Files.createTempFile(path.getParent(), ".ship-", ".tmp");
        try {
            try (var output = Files.newOutputStream(staged)) {
                properties.store(output, null);
            }
            Files.move(
                    staged,
                    path,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    @Override
    public OperationHandle<Path> publish(
            ProjectReference project,
            p.studio.api.project.ProjectLocalStudioSetup setup,
            int machineRevision,
            Shipper.CollectionDetails details) {
        Objects.requireNonNull(project);
        Objects.requireNonNull(setup);
        return access.submitManual(
                project.rootPath(),
                operations,
                "Publish " + project.name(),
                () -> {
                    Path destination = publicationPath(project);
                    String installation = runtimeResolver.apply(setup.prometeuRuntimePath());
                    String name =
                            System.getProperty("os.name").startsWith("Windows")
                                    ? "prometeu.exe"
                                    : "prometeu";
                    Path executable =
                            Path.of(installation).resolve(name).toAbsolutePath().normalize();
                    if (!Files.isRegularFile(executable) || !Files.isExecutable(executable))
                        throw new IOException("Runtime CLI not found: " + executable);
                    admitOutput(project.rootPath(), destination.getParent());
                    Files.createDirectories(destination.getParent());
                    admitOutput(project.rootPath(), destination.getParent());
                    Path cover = null;
                    try {
                        var command =
                                new ArrayList<String>(
                                        List.of(
                                                executable.toString(),
                                                "ship",
                                                project.rootPath()
                                                        .resolve("build")
                                                        .toAbsolutePath()
                                                        .toString(),
                                                destination.toAbsolutePath().toString(),
                                                "--machine-revision",
                                                Integer.toString(machineRevision)));
                        if (details != null) {
                            cover = Files.createTempFile("prometeu-cover-", ".rgb");
                            Files.write(cover, coverRgb(project));
                            command.addAll(
                                    List.of(
                                            "--developer",
                                            details.developer(),
                                            "--description",
                                            details.description(),
                                            "--cover-rgb",
                                            cover.toString()));
                        }
                        try {
                            var process =
                                    p.infra.process.ProcessExecutor.execute(
                                            new p.infra.process.ProcessExecutor.Request(
                                                    executable,
                                                    command.subList(1, command.size()),
                                                    null,
                                                    java.util.Map.of(),
                                                    java.time.Duration.ofMinutes(2),
                                                    1024 * 1024));
                            if (process.exitCode() != 0)
                                throw new IOException(
                                        "Runtime publication failed: "
                                                + (process.stdout().text()
                                                                + (process.stdout().truncated()
                                                                        ? " [stdout truncated]"
                                                                        : "")
                                                                + process.stderr().text()
                                                                + (process.stderr().truncated()
                                                                        ? " [stderr truncated]"
                                                                        : ""))
                                                        .strip());
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new java.util.concurrent.CancellationException(
                                    "Publication cancelled");
                        }
                        return destination.toAbsolutePath();
                    } finally {
                        if (cover != null) Files.deleteIfExists(cover);
                    }
                });
    }

    static Path publicationPath(ProjectReference project) throws IOException {
        String version = project.version();
        if (!version.matches("[A-Za-z0-9][A-Za-z0-9._+\\-]*") || version.endsWith(".")) {
            throw new IOException(
                    "Project version cannot be used as a cartridge directory: " + version);
        }
        String name =
                project.name()
                        .toLowerCase(java.util.Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("^-+|-+$", "");
        if (name.isEmpty())
            throw new IOException("Project name cannot be used as a cartridge file name");
        return project.rootPath()
                .resolve("cartridge/build")
                .resolve("v" + version)
                .resolve(name + ".pgc");
    }

    private p.studio.core.assets.AssetBuildPreflight assetPreflight;

    public StudioShipperService withAssetPreflight(
            p.studio.core.assets.AssetBuildPreflight preflight) {
        this.assetPreflight = Objects.requireNonNull(preflight);
        return this;
    }

    private java.util.function.Function<String, String> runtimeResolver =
            override -> {
                if (override == null || override.isBlank())
                    throw new IllegalStateException("Runtime installation is missing");
                return override.trim();
            };

    public StudioShipperService withRuntimeResolver(
            java.util.function.Function<String, String> resolver) {
        this.runtimeResolver = Objects.requireNonNull(resolver);
        return this;
    }

    private ManifestExecution manifestExecution;

    public StudioShipperService withManifestExecution(ManifestExecution execution) {
        this.manifestExecution = Objects.requireNonNull(execution);
        return this;
    }

    private p.studio.core.assets.PackExecution packExecution;

    public StudioShipperService withPackExecution(p.studio.core.assets.PackExecution execution) {
        this.packExecution = Objects.requireNonNull(execution);
        return this;
    }

    private java.util.function.Function<
                    p.studio.api.project.ProjectLocalStudioSetup,
                    java.util.Optional<CompilerBuildGateway.NativeSceneTarget>>
            nativeSceneTarget = setup -> java.util.Optional.empty();
    private java.util.function.Function<
                    ProjectReference, p.studio.api.project.ProjectLocalStudioSetup>
            projectSetup = project -> null;

    public StudioShipperService withProjectSetup(
            java.util.function.Function<
                            ProjectReference, p.studio.api.project.ProjectLocalStudioSetup>
                    setup) {
        this.projectSetup = Objects.requireNonNull(setup);
        return this;
    }

    public StudioShipperService withNativeSceneTarget(
            java.util.function.Function<
                            p.studio.api.project.ProjectLocalStudioSetup,
                            java.util.Optional<CompilerBuildGateway.NativeSceneTarget>>
                    target) {
        this.nativeSceneTarget = Objects.requireNonNull(target);
        return this;
    }

    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public StudioShipperService(
            CompilerBuildGateway compiler,
            PackerWorkspaceService packer,
            ObjectMapper mapper,
            OperationExecutor operations,
            p.studio.api.automation.ProjectAccess access) {
        this(compiler, packer, mapper, operations);
        this.access = java.util.Objects.requireNonNull(access);
    }

    private final CompilerBuildGateway compiler;
    private final PackerWorkspaceService packer;
    private final ObjectMapper mapper;
    private final OperationExecutor operations;

    public StudioShipperService(
            CompilerBuildGateway compiler,
            PackerWorkspaceService packer,
            ObjectMapper mapper,
            OperationExecutor operations) {
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        this.packer = Objects.requireNonNull(packer, "packer");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.operations = Objects.requireNonNull(operations, "operations");
    }

    @Override
    public OperationHandle<ShipperPrepareResult> prepare(
            ProjectReference project, Consumer<ShipperLogEntry> sink) {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(sink, "sink");
        return access.submitManual(
                project.rootPath(),
                operations,
                "Build and pack " + project.name(),
                () -> prepareNow(project, sink));
    }

    @Override
    public OperationHandle<ShipperPrepareResult> preparePlay(
            ProjectReference project,
            p.studio.api.project.ProjectLocalStudioSetup setup,
            Consumer<ShipperLogEntry> sink) {
        final var composition =
                ScenePlayCompositionFiles.forPlay(project.rootPath(), project.languageId());
        if (composition.isEmpty()) return prepare(project, setup, sink);
        var selection =
                new p.studio.api.automation.BuildSelection(
                        null, java.util.UUID.randomUUID().toString(), composition.orElseThrow());
        return access.submitManual(
                project.rootPath(),
                operations,
                "Prepare Arena Play",
                () ->
                        preparePublished(
                                project,
                                selection,
                                sink,
                                setup,
                                ".studio/arena-play/build",
                                nativeSceneTarget.apply(setup)));
    }

    @Override
    public OperationHandle<ShipperPrepareResult> prepare(
            ProjectReference project,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup,
            Consumer<ShipperLogEntry> sink) {
        Objects.requireNonNull(effectiveSetup);
        Objects.requireNonNull(sink);
        return access.submitManual(
                project.rootPath(),
                operations,
                "Build and pack " + project.name(),
                () -> {
                    var selection = p.studio.api.automation.BuildSelection.productionBuild();
                    return assetPreflight == null
                            ? prepareUnpublishedProduction(project, selection, sink, effectiveSetup)
                            : prepareProduction(project, selection, sink, effectiveSetup);
                });
    }

    @Override
    public ShipperPrepareResult prepareNow(
            ProjectReference project, Consumer<ShipperLogEntry> sink) {
        return prepareNow(project, p.studio.api.automation.BuildSelection.productionBuild(), sink);
    }

    @Override
    public ShipperPrepareResult prepareNow(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Consumer<ShipperLogEntry> sink) {
        if (selection.production()) {
            var setup = projectSetup.apply(project);
            return assetPreflight == null
                    ? prepareUnpublishedProduction(project, selection, sink, setup)
                    : prepareProduction(project, selection, sink, setup);
        }
        Path stage = null;
        try {
            var targetRoot =
                    project.rootPath().resolve(".studio/test-builds").resolve(selection.targetId());
            admitOutput(project.rootPath(), targetRoot);
            Files.createDirectories(targetRoot);
            var destination = targetRoot.resolve(selection.buildId());
            if (Files.exists(destination))
                throw new IllegalStateException("Immutable test build already exists");
            stage = Files.createTempDirectory(targetRoot, ".staging-" + selection.buildId() + "-");
            // Validate the stored identity before freezing the effective configuration.
            p.studio.core.project.ProjectCartridgeConfiguration.load(project, mapper);
            packer.initWorkspace(
                    new p.packer.messages.InitWorkspaceRequest(
                            new PackerProjectContext(project.name(), project.rootPath())));
            // Complete workspace validation before freezing the input revision.
            packer.validatePackWorkspace(
                    new ValidatePackWorkspaceRequest(
                            new PackerProjectContext(project.name(), project.rootPath())));
            var capturedScenes = captureScenes(project);
            var inputs = inputHashes(project.rootPath(), capturedScenes);
            var result =
                    prepareInto(
                            project,
                            selection,
                            stage,
                            sink,
                            projectSetup.apply(project),
                            java.util.Optional.empty(),
                            capturedScenes);
            if (!result.success()) return result;
            checkCancelled();
            if (!inputs.equals(inputHashes(project.rootPath(), capturedScenes)))
                throw new IllegalStateException(
                        "Test build inputs changed before publication; build is not qualified");
            verifyConsumedSources(result, selection);
            var sourceHashes = result.context().getOrDefault("sourceSha256", java.util.Map.of());
            var provenance =
                    p.studio.api.values.ValueMaps.fields(
                            "targetId",
                            selection.targetId(),
                            "buildId",
                            selection.buildId(),
                            "entrypoint",
                            result.context().get("entrypoint"),
                            "sources",
                            sourceHashes,
                            "dependencyConfigurationSha256",
                            result.context()
                                    .getOrDefault("configurationSha256", java.util.Map.of()),
                            "projectInputSha256",
                            inputs,
                            "configuration",
                            result.context().get("configuration"),
                            "revision",
                            digest(
                                    mapper.writer()
                                            .with(
                                                    com.fasterxml.jackson.databind
                                                            .SerializationFeature
                                                            .ORDER_MAP_ENTRIES_BY_KEYS)
                                            .writeValueAsBytes(
                                                    java.util.Map.of(
                                                            "targetId",
                                                            selection.targetId(),
                                                            "inputs",
                                                            inputs,
                                                            "sources",
                                                            sourceHashes))));
            mapper.writeValue(stage.resolve("build-provenance.json").toFile(), provenance);
            checkCancelled();
            Files.move(stage, destination, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            final Path stagedRoot = stage;
            return new ShipperPrepareResult(
                            result.status(),
                            result.logs(),
                            destination.resolve(stagedRoot.relativize(result.manifestPath())),
                            result.emittedArtifacts().stream()
                                    .map(p -> destination.resolve(stagedRoot.relativize(p)))
                                    .toList(),
                            result.diagnostics(),
                            result.issues(),
                            result.summary(),
                            result.context(),
                            result.executionSources())
                    .withContext(java.util.Map.of("buildProvenance", provenance));
        } catch (java.util.concurrent.CancellationException cancelled) {
            return ShipperPrepareResult.failed(
                            List.of(), List.of("Test build cancelled before publication"))
                    .asCancelled();
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted())
                return ShipperPrepareResult.failed(
                                List.of(), List.of("Test build cancelled before publication"))
                        .asCancelled();
            String message =
                    Objects.requireNonNullElse(
                            failure.getMessage(), "Test build publication failed");
            var issue =
                    p.studio.api.diagnostic.StudioDiagnostic.fromMap(
                            p.studio.api.diagnostic.DiagnosticValues.issue(
                                    "TEST_BUILD_PUBLICATION_FAILED", "ERROR", message));
            return finish(
                    ShipperPreparationStatus.FAILED,
                    List.of(),
                    null,
                    List.of(),
                    List.of(issue),
                    java.util.Map.of("test-publication", "failed"),
                    java.util.Map.of(
                            "targetId",
                            selection.targetId(),
                            "buildAttemptId",
                            selection.buildId()),
                    "failed");
        } finally {
            if (stage != null && Files.exists(stage)) {
                try (var paths = Files.walk(stage)) {
                    for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                        Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    /* Hidden incomplete staging is never a published build. */
                }
            }
        }
    }

    private ShipperPrepareResult prepareProduction(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup) {
        return preparePublished(project, selection, sink, effectiveSetup, "build");
    }

    private BuildSelection effectiveProductionSelection(
            ProjectReference project, BuildSelection selection) {
        if (!selection.production()
                || selection.scenePlay() != null
                || project.target() != p.studio.api.project.ProjectTarget.Game) return selection;
        return ScenePlayCompositionFiles.forPlay(project.rootPath(), project.languageId())
                .map(composition ->
                        new BuildSelection(selection.targetId(), selection.buildId(), composition))
                .orElse(selection);
    }

    private ShipperPrepareResult invalidSceneComposition(RuntimeException failure) {
        String message =
                Objects.requireNonNullElse(failure.getMessage(), "Invalid Scene Play composition");
        var issue =
                p.studio.api.diagnostic.StudioDiagnostic.fromMap(
                        p.studio.api.diagnostic.DiagnosticValues.issue(
                                "STUDIO_SCENE_PLAY_INVALID", "ERROR", message));
        return finish(
                ShipperPreparationStatus.FAILED,
                List.of(),
                null,
                List.of(),
                List.of(issue),
                java.util.Map.of("compiler-build", "failed"),
                java.util.Map.of(),
                "failed");
    }

    private ShipperPrepareResult prepareUnpublishedProduction(
            ProjectReference project,
            BuildSelection selection,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup) {
        final BuildSelection effectiveSelection;
        try {
            effectiveSelection = effectiveProductionSelection(project, selection);
        } catch (RuntimeException failure) {
            return invalidSceneComposition(failure);
        }
        return prepareInto(
                project,
                effectiveSelection,
                project.rootPath().resolve("build"),
                sink,
                effectiveSetup);
    }

    private ShipperPrepareResult preparePublished(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup,
            String destination) {
        return preparePublished(
                project,
                selection,
                sink,
                effectiveSetup,
                destination,
                nativeSceneTarget.apply(effectiveSetup));
    }

    private ShipperPrepareResult preparePublished(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup,
            String destination,
            java.util.Optional<CompilerBuildGateway.NativeSceneTarget> nativeScene) {
        Path stage = null;
        try {
            var home = project.rootPath().resolve(".studio/build-staging");
            admitOutput(project.rootPath(), home);
            Files.createDirectories(home);
            p.studio.core.project.ProjectCartridgeConfiguration.load(project, mapper);
            packer.validatePackWorkspace(
                    new ValidatePackWorkspaceRequest(
                            new PackerProjectContext(project.name(), project.rootPath())));
            packer.initWorkspace(
                    new p.packer.messages.InitWorkspaceRequest(
                            new PackerProjectContext(project.name(), project.rootPath())));
            var capturedScenes = captureScenes(project);
            var inputs = inputHashes(project.rootPath(), capturedScenes);
            stage = Files.createTempDirectory(home, "production-");
            final BuildSelection effectiveSelection;
            try {
                effectiveSelection = effectiveProductionSelection(project, selection);
            } catch (RuntimeException failure) {
                return invalidSceneComposition(failure);
            }
            var result =
                    prepareInto(
                            project,
                            effectiveSelection,
                            stage,
                            sink,
                            effectiveSetup,
                            nativeScene,
                            capturedScenes);
            if (!result.success()) return result;
            verifyConsumedSources(result, effectiveSelection);
            checkCancelled();
            if (nativeScene.isPresent()
                    && !nativeScene.equals(nativeSceneTarget.apply(effectiveSetup)))
                throw new IllegalStateException(
                        "Runtime changed during ScenePlay build; rebuild required");
            final Path candidate = stage;
            return packer.withProject(
                    new PackerProjectContext(project.name(), project.rootPath()),
                    () -> {
                        if (!inputs.equals(inputHashes(project.rootPath(), capturedScenes)))
                            throw new IOException(
                                    "Project assets changed before production publication");
                        var edits =
                                new ArrayList<
                                        p.packer.messages.PublishWorkspaceFilesRequest.Edit>();
                        try (var files = Files.list(candidate)) {
                            for (Path file : files.filter(Files::isRegularFile).toList()) {
                                String relative = destination + "/" + file.getFileName();
                                Path prior = project.rootPath().resolve(relative);
                                edits.add(
                                        new p.packer.messages.PublishWorkspaceFilesRequest.Edit(
                                                relative,
                                                Files.exists(prior)
                                                        ? digest(Files.readAllBytes(prior))
                                                        : null,
                                                Files.readAllBytes(file)));
                            }
                        }
                        checkCancelled();
                        packer.publishWorkspaceFiles(
                                new p.packer.messages.PublishWorkspaceFilesRequest(
                                        new PackerProjectContext(
                                                project.name(), project.rootPath()),
                                        java.util.UUID.randomUUID().toString(),
                                        edits));
                        Path build = project.rootPath().resolve(destination);
                        return new ShipperPrepareResult(
                                result.status(),
                                result.logs(),
                                build.resolve("manifest.json"),
                                result.emittedArtifacts().stream()
                                        .map(p -> build.resolve(candidate.relativize(p)))
                                        .toList(),
                                result.diagnostics(),
                                result.issues(),
                                result.summary(),
                                result.context(),
                                result.executionSources());
                    });
        } catch (Exception failure) {
            if (Thread.currentThread().isInterrupted()
                    || failure instanceof java.util.concurrent.CancellationException)
                return ShipperPrepareResult.failed(
                                List.of(), List.of("Production build cancelled before publication"))
                        .asCancelled();
            return ShipperPrepareResult.failed(
                    List.of(),
                    List.of(
                            Objects.requireNonNullElse(
                                    failure.getMessage(), "Production publication failed")));
        } finally {
            if (stage != null && Files.exists(stage))
                try (var paths = Files.walk(stage)) {
                    for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                        Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
        }
    }

    private ShipperPrepareResult prepareInto(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Path outputRoot,
            Consumer<ShipperLogEntry> sink) {
        return prepareInto(project, selection, outputRoot, sink, null);
    }

    private ShipperPrepareResult prepareInto(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Path outputRoot,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup) {
        return prepareInto(
                project, selection, outputRoot, sink, effectiveSetup, java.util.Optional.empty());
    }

    private ShipperPrepareResult prepareInto(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Path outputRoot,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup,
            java.util.Optional<CompilerBuildGateway.NativeSceneTarget> nativeScene) {
        return prepareInto(
                project,
                selection,
                outputRoot,
                sink,
                effectiveSetup,
                nativeScene,
                captureScenes(project));
    }

    private java.util.Map<Path, String> captureScenes(ProjectReference project) {
        return access instanceof p.studio.core.project.ProjectAccessRegistry registry
                ? registry.captureScenes(project.rootPath())
                : null;
    }

    private ShipperPrepareResult prepareInto(
            ProjectReference project,
            p.studio.api.automation.BuildSelection selection,
            Path outputRoot,
            Consumer<ShipperLogEntry> sink,
            p.studio.api.project.ProjectLocalStudioSetup effectiveSetup,
            java.util.Optional<CompilerBuildGateway.NativeSceneTarget> nativeScene,
            java.util.Map<Path, String> capturedScenes) {
        Objects.requireNonNull(project);
        Objects.requireNonNull(sink);
        var logs = new ArrayList<ShipperLogEntry>();
        var issues = new ArrayList<p.studio.api.diagnostic.StudioDiagnostic>();
        var stages = new java.util.LinkedHashMap<String, String>();
        for (var stage : List.of("compiler-build", "pack-validation", "pack", "manifest"))
            stages.put(stage, "not-run");
        java.util.Map<String, Object> inputs = java.util.Map.of();
        String current = "compiler-build";
        try {
            checkCancelled();
            stages.put(current, "running");
            var build =
                    compiler.compile(
                            project,
                            selection,
                            outputRoot,
                            message -> emit(logs, sink, compilerLog(message, project.rootPath())),
                            nativeScene.isPresent(),
                            effectiveSetup,
                            capturedScenes);
            inputs =
                    build.context().isEmpty()
                            ? java.util.Map.of(
                                    "projectRoot",
                                    project.rootPath().toString(),
                                    "compilerDiagnosticCoverage",
                                    "legacy")
                            : build.context();
            issues.addAll(build.issues());
            var compilerEvaluation =
                    p.studio.api.diagnostic.DiagnosticValues.evaluate(
                            issues.stream()
                                    .map(p.studio.api.diagnostic.StudioDiagnostic::toMap)
                                    .toList());
            if (!"passed".equals(compilerEvaluation)) {
                stages.put(current, compilerEvaluation);
                return finish(
                        ShipperPreparationStatus.FAILED,
                        logs,
                        null,
                        List.of(),
                        issues,
                        stages,
                        inputs,
                        compilerEvaluation);
            }
            stages.put(current, "passed");
            checkCancelled();
            current = "pack-validation";
            stages.put(current, "running");
            var cartridge =
                    p.studio.core.project.ProjectCartridgeConfiguration.load(project, mapper);
            if ((cartridge.memcardSlots() != null)
                    != (build.requiredCapabilities().contains("memcard")
                            || build.requiredCapabilities().contains("all")))
                throw new IllegalArgumentException(
                        "memcard_slots and compiled memcard capability must be declared together");
            if (build.bytecodeArtifact() != null)
                emit(
                        logs,
                        sink,
                        ShipperLogEntry.event(
                                ShipperLogSource.BUILD,
                                INFO,
                                "compiler.bytecode_prepared",
                                "Prepared program bytecode at {displayPath}",
                                java.util.Map.of(
                                        "path",
                                        LogValue.text(build.bytecodeArtifact().toString()),
                                        "displayPath",
                                        LogValue.text(
                                                displayPath(
                                                        project.rootPath(),
                                                        build.bytecodeArtifact())))));
            var context = new PackerProjectContext(project.name(), project.rootPath());
            var validation =
                    packer.validatePackWorkspace(
                            new ValidatePackWorkspaceRequest(
                                    context, p.studio.api.assets.SoundBanks.MAX_DECODED_BYTES));
            emit(
                    logs,
                    sink,
                    logFor(
                            validation.status(),
                            ShipperLogSource.PACK_VALIDATION,
                            validation.summary()));
            int validationIssueStart = issues.size();
            for (var asset : validation.assets())
                for (var diagnostic : asset.diagnostics()) {
                    var facts = new java.util.LinkedHashMap<String, Object>(diagnostic.context());
                    facts.putAll(
                            p.studio.api.values.ValueMaps.fields(
                                    "category",
                                    diagnostic.category().name(),
                                    "blocking",
                                    diagnostic.blocking(),
                                    "assetId",
                                    asset.assetId(),
                                    "assetName",
                                    asset.assetName(),
                                    "assetPath",
                                    asset.assetPath().toString(),
                                    "evidencePath",
                                    diagnostic.evidencePath() == null
                                            ? null
                                            : diagnostic.evidencePath().toString(),
                                    "bankAvailability",
                                    diagnostic.context().containsKey("family")
                                            ? "recorded"
                                            : "not-recorded",
                                    "producerCodeAvailability",
                                    diagnostic.code() == null ? "not-recorded" : "recorded"));
                    issues.add(
                            packerIssue(
                                    Objects.requireNonNullElse(
                                            diagnostic.code(),
                                            "PACKER_" + diagnostic.category().name()),
                                    diagnostic.severity().name(),
                                    diagnostic.message(),
                                    facts,
                                    project,
                                    asset.assetPath()));
                }
            checkCancelled();
            if (validation.status() != PackerOperationStatus.SUCCESS || !validation.canPack()) {
                if (issues.size() == validationIssueStart)
                    issues.add(
                            packerIssue(
                                    "PACKER_BUILD",
                                    "ERROR",
                                    validation.summary(),
                                    java.util.Map.of("blocking", true, "category", "BUILD"),
                                    project,
                                    null));
                stages.put(current, "rejected");
                return finish(
                        ShipperPreparationStatus.FAILED,
                        logs,
                        null,
                        List.of(),
                        issues,
                        stages,
                        inputs,
                        "rejected");
            }
            stages.put(current, "passed");
            checkCancelled();
            current = "pack";
            stages.put(current, "running");
            var capacity =
                    assetPreflight == null
                            ? null
                            : effectiveSetup == null
                                    ? assetPreflight.inspect(project)
                                    : assetPreflight.inspect(project, effectiveSetup);
            if (nativeScene.isPresent()
                    && (capacity == null
                            || !nativeScene
                                    .get()
                                    .profile()
                                    .equals(capacity.qualification().profile())
                            || !nativeScene.equals(nativeSceneTarget.apply(effectiveSetup))))
                throw new IllegalStateException(
                        "Runtime changed during ScenePlay build; rebuild required");
            if (capacity != null) {
                var expanded = new java.util.LinkedHashMap<String, Object>(inputs);
                expanded.put("assetCapacity", mapper.convertValue(capacity, java.util.Map.class));
                inputs = expanded;
                for (var diagnostic : capacity.diagnostics())
                    issues.add(assetIssue(diagnostic, project));
                if (!capacity.buildAllowed()) {
                    stages.put(current, "rejected");
                    return finish(
                            ShipperPreparationStatus.FAILED,
                            logs,
                            null,
                            List.of(),
                            issues,
                            stages,
                            inputs,
                            "rejected");
                }
            }
            var packed =
                    Objects.requireNonNull(packExecution, "Native pack execution is not configured")
                            .pack(
                                    new PackWorkspaceRequest(
                                            context,
                                            outputRoot,
                                            AssetBuildQualification.contract(capacity),
                                            p.studio.api.assets.SoundBanks.MAX_DECODED_BYTES),
                                    effectiveSetup,
                                    capturedScenes);
            checkCancelled();
            emit(logs, sink, logFor(packed.status(), ShipperLogSource.PACK, packed.summary()));
            if (packed.status() != PackerOperationStatus.SUCCESS) {
                for (var diagnostic : packed.diagnostics())
                    issues.add(
                            packerIssue(
                                    Objects.requireNonNullElse(diagnostic.code(), "PACKER_BUILD"),
                                    diagnostic.severity().name(),
                                    diagnostic.message(),
                                    diagnostic.context(),
                                    project,
                                    diagnostic.evidencePath()));
                issues.add(
                        packerIssue(
                                "PACKER_BUILD",
                                "ERROR",
                                packed.summary(),
                                java.util.Map.of("category", "BUILD", "blocking", true),
                                project,
                                null));
                stages.put(current, "rejected");
                return finish(
                        ShipperPreparationStatus.FAILED,
                        logs,
                        null,
                        List.of(),
                        issues,
                        stages,
                        inputs,
                        "rejected");
            }
            stages.put(current, "passed");
            var artifacts =
                    packed.result().emittedArtifacts().stream()
                            .map(value -> value.path().toAbsolutePath().normalize())
                            .toList();
            artifacts.forEach(path ->
                    emit(
                            logs,
                            sink,
                            ShipperLogEntry.event(
                                    ShipperLogSource.PACK,
                                    INFO,
                                    "packer.artifact_emitted",
                                    "Emitted {displayPath}",
                                    java.util.Map.of(
                                            "path",
                                            LogValue.text(path.toString()),
                                            "displayPath",
                                            LogValue.text(
                                                    displayPath(project.rootPath(), path))))));
            current = "manifest";
            stages.put(current, "running");
            checkCancelled();
            var manifest =
                    Objects.requireNonNull(
                                    manifestExecution,
                                    "Native manifest execution is not configured")
                            .prepare(
                                    project,
                                    outputRoot,
                                    build.requiredCapabilities(),
                                    effectiveSetup);
            emit(
                    logs,
                    sink,
                    ShipperLogEntry.event(
                            ShipperLogSource.MANIFEST,
                            INFO,
                            "studio.manifest_generated",
                            "Generated manifest at {displayPath}",
                            java.util.Map.of(
                                    "path",
                                    LogValue.text(manifest.toString()),
                                    "displayPath",
                                    LogValue.text(displayPath(project.rootPath(), manifest)))));
            checkCancelled();
            stages.put(current, "passed");
            AssetBuildQualification.write(
                    mapper,
                    outputRoot,
                    capacity,
                    build.requiredCapabilities().contains("scene")
                            ? nativeScene
                            : java.util.Optional.empty());
            return finish(
                            ShipperPreparationStatus.SUCCESS,
                            logs,
                            manifest,
                            artifacts,
                            issues,
                            stages,
                            inputs,
                            "passed")
                    .withExecutionSources(build.executionSources());
        } catch (java.util.concurrent.CancellationException cancelled) {
            stages.put(current, "cancelled");
            return finish(
                    ShipperPreparationStatus.CANCELLED,
                    logs,
                    null,
                    List.of(),
                    issues,
                    stages,
                    inputs,
                    "cancelled");
        } catch (CompilerBuildFailure failure) {
            issues.addAll(failure.issues());
            inputs = failure.context();
            if (Thread.currentThread().isInterrupted()) {
                stages.put(current, "cancelled");
                return finish(
                        ShipperPreparationStatus.CANCELLED,
                        logs,
                        null,
                        List.of(),
                        issues,
                        stages,
                        inputs,
                        "cancelled");
            }
            var evaluation =
                    failure.payloadAvailable()
                            ? p.studio.api.diagnostic.DiagnosticValues.evaluate(
                                    issues.stream()
                                            .map(p.studio.api.diagnostic.StudioDiagnostic::toMap)
                                            .toList())
                            : "failed";
            if ("passed".equals(evaluation) || "failed".equals(inputs.get("validationStatus")))
                evaluation = "failed";
            if (issues.isEmpty()) {
                var unknown =
                        new java.util.LinkedHashMap<>(
                                p.studio.api.diagnostic.DiagnosticValues.issue(
                                        "STUDIO_COMPILER_FAILURE", "ERROR", failure.getMessage()));
                unknown.put(
                        "limitations",
                        List.of(
                                p.studio.api.diagnostic.DiagnosticValues.limitation(
                                        "DIAGNOSTICS_UNAVAILABLE",
                                        "Compiler did not provide structured issues")));
                issues.add(p.studio.api.diagnostic.StudioDiagnostic.fromMap(unknown));
            }
            stages.put(current, "rejected".equals(evaluation) ? "rejected" : "failed");
            var originalReason =
                    Objects.requireNonNullElse(failure.getMessage(), "Compiler failed");
            emit(
                    logs,
                    sink,
                    ShipperLogEntry.event(
                            ShipperLogSource.BUILD,
                            ERROR,
                            "compiler.failed",
                            "{reason}",
                            java.util.Map.of(
                                    "reason",
                                    LogValue.text(
                                            compilerLog(originalReason, project.rootPath())
                                                    .message()),
                                    "originalReason",
                                    LogValue.text(originalReason))));
            return finish(
                    ShipperPreparationStatus.FAILED,
                    logs,
                    null,
                    List.of(),
                    issues,
                    stages,
                    inputs,
                    evaluation);
        } catch (IOException | RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) {
                stages.put(current, "cancelled");
                return finish(
                        ShipperPreparationStatus.CANCELLED,
                        logs,
                        null,
                        List.of(),
                        issues,
                        stages,
                        inputs,
                        "cancelled");
            }
            String message =
                    Objects.requireNonNullElse(
                            failure.getMessage(), failure.getClass().getSimpleName());
            var value =
                    new java.util.LinkedHashMap<>(
                            p.studio.api.diagnostic.DiagnosticValues.issue(
                                    "STUDIO_BUILD_FAILED", "ERROR", message));
            value.put(
                    "producer",
                    p.studio.api.values.ValueMaps.fields(
                            "component", "studio", "owner", "studio", "languageId", null));
            value.put("stageId", current);
            value.put("phase", current);
            value.put(
                    "failureKind",
                    failure instanceof IOException || failure.getCause() instanceof IOException
                            ? "infrastructure-failure"
                            : "unknown");
            issues.add(p.studio.api.diagnostic.StudioDiagnostic.fromMap(value));
            stages.put(current, "failed");
            emit(
                    logs,
                    sink,
                    ShipperLogEntry.event(
                            ShipperLogSource.BUILD,
                            ERROR,
                            "studio.preparation_failed",
                            "{stage}: {reason}",
                            java.util.Map.of(
                                    "stage",
                                    LogValue.text(current),
                                    "reason",
                                    LogValue.text(
                                            compilerLog(message, project.rootPath()).message()),
                                    "originalReason",
                                    LogValue.text(message))));
            return finish(
                    ShipperPreparationStatus.FAILED,
                    logs,
                    null,
                    List.of(),
                    issues,
                    stages,
                    inputs,
                    "failed");
        }
    }

    private ShipperPrepareResult finish(
            ShipperPreparationStatus status,
            List<ShipperLogEntry> logs,
            Path manifest,
            List<Path> artifacts,
            List<p.studio.api.diagnostic.StudioDiagnostic> issues,
            java.util.Map<String, String> stages,
            java.util.Map<String, Object> context,
            String evaluation) {
        var view =
                p.studio.core.shipper.DiagnosticViews.view(
                        issues.stream()
                                .map(p.studio.api.diagnostic.StudioDiagnostic::toMap)
                                .toList(),
                        "build",
                        evaluation,
                        stages.entrySet().stream()
                                .map(entry ->
                                        p.studio.api.diagnostic.DiagnosticValues.stage(
                                                entry.getKey(), entry.getValue()))
                                .toList(),
                        "partial");
        var summary = new java.util.LinkedHashMap<>(view.summary());
        var coverage =
                new java.util.LinkedHashMap<>(
                        (java.util.Map<String, Object>) summary.get("coverage"));
        var limitations =
                new ArrayList<>((List<java.util.Map<String, Object>>) coverage.get("limitations"));
        if ("legacy".equals(context.get("compilerDiagnosticCoverage"))) {
            summary.put(
                    "counts",
                    p.studio.api.values.ValueMaps.fields(
                            "errors", null, "warnings", null, "infos", null));
            coverage.put("details", issues.isEmpty() ? "unavailable" : "partial");
            limitations.add(
                    p.studio.api.diagnostic.DiagnosticValues.limitation(
                            "LEGACY_COMPILER_DIAGNOSTICS",
                            "Compiler gateway did not supply a structured diagnostic collection"));
        }
        if (status == ShipperPreparationStatus.CANCELLED) {
            coverage.put("details", "partial");
            limitations.add(
                    p.studio.api.diagnostic.DiagnosticValues.limitation(
                            "CANCELLED_EVALUATION",
                            "Only observations collected before cancellation are available"));
        }
        coverage.put("limitations", limitations);
        summary.put("coverage", coverage);
        return new ShipperPrepareResult(
                status,
                logs,
                manifest,
                artifacts,
                issues.stream().map(p.studio.api.diagnostic.StudioDiagnostic::message).toList(),
                view.issues().stream()
                        .map(p.studio.api.diagnostic.StudioDiagnostic::fromMap)
                        .toList(),
                summary,
                context);
    }

    private p.studio.api.diagnostic.StudioDiagnostic packerIssue(
            String code,
            String severity,
            String message,
            java.util.Map<String, Object> facts,
            ProjectReference project,
            Path path) {
        var value =
                new java.util.LinkedHashMap<>(
                        p.studio.api.diagnostic.DiagnosticValues.issue(code, severity, message));
        value.put(
                "producer",
                p.studio.api.values.ValueMaps.fields(
                        "component", "packer", "owner", "packer", "languageId", null));
        value.put("phase", "pack");
        value.put("facts", facts);
        value.put("failureKind", "program-rejection");
        value.put(
                "origin",
                p.studio.api.values.ValueMaps.fields(
                        "uri",
                        path != null && path.startsWith(project.rootPath())
                                ? path.toUri().toString()
                                : null,
                        "span",
                        null,
                        "range",
                        null,
                        "availability",
                        path == null ? "unavailable" : "partial"));
        return p.studio.api.diagnostic.StudioDiagnostic.fromMap(value);
    }

    private p.studio.api.diagnostic.StudioDiagnostic assetIssue(
            p.studio.api.assets.AssetBatches.Diagnostic diagnostic, ProjectReference project) {
        var facts = new java.util.LinkedHashMap<String, Object>(diagnostic.context());
        if (diagnostic.used() != null) facts.put("used", diagnostic.used());
        if (diagnostic.required() != null) facts.put("required", diagnostic.required());
        if (diagnostic.limit() != null) facts.put("limit", diagnostic.limit());
        facts.put("blocking", diagnostic.blocking());
        var issue =
                new java.util.LinkedHashMap<String, Object>(
                        packerIssue(
                                        diagnostic.code(),
                                        diagnostic.severity(),
                                        diagnostic.message(),
                                        facts,
                                        project,
                                        diagnostic.path() == null
                                                ? null
                                                : Path.of(diagnostic.path()))
                                .toMap());
        issue.put(
                "producer",
                p.studio.api.values.ValueMaps.fields(
                        "component",
                        diagnostic.producer(),
                        "owner",
                        diagnostic.producer(),
                        "languageId",
                        null));
        return p.studio.api.diagnostic.StudioDiagnostic.fromMap(issue);
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted())
            throw new java.util.concurrent.CancellationException("Build cancelled");
    }

    private static void admitOutput(Path root, Path output) throws IOException {
        Path parent = output;
        while (parent != null && !Files.exists(parent, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            parent = parent.getParent();
        if (parent == null || !parent.toRealPath().startsWith(root.toRealPath()))
            throw new IOException("Build output escapes the project");
    }

    private java.util.Map<String, String> inputHashes(
            Path root, java.util.Map<Path, String> capturedScenes) throws IOException {
        Path canonicalRoot = root.toRealPath();
        var hashes = new java.util.TreeMap<String, String>();
        hashes.put("prometeu.json", digest(Files.readAllBytes(root.resolve("prometeu.json"))));
        var registry = root.resolve(".prometeu/index.json");
        if (Files.isRegularFile(registry))
            hashes.put(".prometeu/index.json", digest(Files.readAllBytes(registry)));
        var assets = root.resolve("assets");
        if (Files.isDirectory(assets))
            try (var paths = Files.walk(assets)) {
                for (var file : paths.filter(Files::isRegularFile).sorted().toList()) {
                    if (!file.toRealPath().startsWith(canonicalRoot))
                        throw new IOException("Asset input escapes project scope");
                    if (root.relativize(file).toString().equals("assets/.prometeu/cache.json"))
                        continue;
                    hashes.put(root.relativize(file).toString(), digest(Files.readAllBytes(file)));
                }
            }
        for (String folder : List.of("scenes", "behaviours", "prefabs")) {
            if (capturedScenes != null && folder.equals("scenes")) continue;
            var directory = root.resolve(folder);
            if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            try (var files = Files.newDirectoryStream(directory, "*.json")) {
                for (Path file : files) {
                    if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        hashes.put(
                                root.relativize(file).toString(), digest(Files.readAllBytes(file)));
                }
            }
        }
        if (capturedScenes != null)
            capturedScenes.forEach((path, value) ->
                    hashes.put(
                            path.toString(),
                            digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        return java.util.Collections.unmodifiableMap(hashes);
    }

    private static void verifyConsumedSources(ShipperPrepareResult result, BuildSelection selection)
            throws IOException {
        var context = result.context();
        if (!(context.get("diskSourceSha256") instanceof java.util.Map<?, ?> hashes))
            throw new IOException("Compiler did not report file-backed source hashes");
        if (hashes.isEmpty()) {
            var captured = result.executionSources().sources().values();
            boolean generatedArena =
                    selection.scenePlay() != null
                            && captured.stream()
                                    .anyMatch(source -> source.kind().equals("generated"))
                            && captured.stream()
                                    .allMatch(source ->
                                            source.kind().equals("generated")
                                                    || source.kind().equals("sdk"));
            if (!generatedArena)
                throw new IOException("Compiler did not supply consumed-source hashes");
        }
        for (var entry : hashes.entrySet()) {
            var path = Path.of((String) entry.getKey());
            if (!path.equals(path.toRealPath())
                    || !digest(Files.readAllBytes(path)).equals(entry.getValue()))
                throw new IOException("Consumed source changed before publication: " + path);
        }
        if (!(context.get("configurationSha256") instanceof java.util.Map<?, ?> configuration)
                || configuration.isEmpty())
            throw new IOException("Compiler did not supply consumed configuration hashes");
        for (var entry : configuration.entrySet())
            if (!digest(Files.readAllBytes(Path.of((String) entry.getKey())))
                    .equals(entry.getValue()))
                throw new IOException(
                        "Resolved dependency configuration changed before publication: "
                                + entry.getKey());
    }

    private static String digest(byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private ShipperLogEntry logFor(
            PackerOperationStatus status, ShipperLogSource source, String message) {
        String name =
                source == ShipperLogSource.PACK
                        ? "packer.pack_summary"
                        : "packer.validation_summary";
        return ShipperLogEntry.event(
                source,
                status == PackerOperationStatus.SUCCESS ? INFO : ERROR,
                name,
                "{summary}",
                java.util.Map.of(
                        "status", LogValue.text(status.name()), "summary", LogValue.text(message)));
    }

    private void emit(
            List<ShipperLogEntry> logs, Consumer<ShipperLogEntry> sink, ShipperLogEntry entry) {
        logs.add(entry);
        sink.accept(entry);
    }

    static ShipperLogEntry compilerLog(String message, Path projectRoot) {
        String text =
                message == null || message.isBlank() ? "(empty build log entry)" : message.strip();
        var severity = INFO;
        var level = COMPILER_LEVEL.matcher(text);
        if (level.find()) {
            severity =
                    switch (level.group(1)) {
                        case "TRACE" -> p.studio.api.shipper.ShipperLogSeverity.TRACE;
                        case "DEBUG" -> p.studio.api.shipper.ShipperLogSeverity.DEBUG;
                        case "WARN", "WARNING" -> p.studio.api.shipper.ShipperLogSeverity.WARN;
                        case "ERR", "ERROR" -> ERROR;
                        default -> INFO;
                    };
            text = text.substring(level.end());
        }
        var component = COMPILER_COMPONENT.matcher(text);
        var fields = new java.util.LinkedHashMap<String, LogValue>();
        if (component.find()) {
            fields.put("component", LogValue.text(component.group(1)));
            text = text.substring(component.end());
        }
        String original = text.isBlank() ? "(empty build log entry)" : text;
        text = relativeMessage(original, projectRoot);
        fields.put("text", LogValue.text(text));
        if (!text.equals(original)) fields.put("originalText", LogValue.text(original));
        return ShipperLogEntry.event(
                ShipperLogSource.BUILD, severity, "compiler.output", "{text}", fields);
    }

    static String displayPath(Path projectRoot, Path path) {
        if (!path.isAbsolute()) return path.normalize().toString();
        var root = projectRoot.toAbsolutePath().normalize();
        var absolute = path.toAbsolutePath().normalize();
        if (!absolute.startsWith(root)) return absolute.toString();
        var relative = root.relativize(absolute).toString();
        return relative.isEmpty() ? "." : relative;
    }

    static String relativeMessage(String message, Path projectRoot) {
        var roots = new java.util.LinkedHashSet<Path>();
        roots.add(projectRoot.toAbsolutePath().normalize());
        try {
            roots.add(projectRoot.toRealPath());
        } catch (IOException ignored) {
        }
        String result = message;
        for (var root : roots) {
            if (root.getParent() == null) continue;
            var prefix =
                    java.util.regex.Pattern.compile(
                            "(?<![A-Za-z0-9_./\\\\-])"
                                    + java.util.regex.Pattern.quote(root.toString())
                                    + "(?=$|[/\\\\\\s\\]\\),:])");
            result = prefix.matcher(result).replaceAll(".");
        }
        return result;
    }
}
