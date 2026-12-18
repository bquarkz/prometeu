package p.studio.core.project;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

public final class ProjectCatalogService implements ProjectCatalog {
    private static final String MANIFEST_FILE_NAME = "prometeu.json";
    private final Path projectsRoot;
    private final ObjectMapper mapper;
    private final ProjectLocalStudioSetupStore setupStore;
    private final p.studio.api.automation.AgentIntegrationPreparation integration;
    private final UnaryOperator<String> manifestLanguageId;

    public ProjectCatalogService(
            Path projectsRoot, ObjectMapper mapper, ProjectLocalStudioSetupStore setupStore) {
        this(
                projectsRoot,
                mapper,
                setupStore,
                p.studio.api.automation.AgentIntegrationPreparation.unavailable());
    }

    public ProjectCatalogService(
            Path projectsRoot,
            ObjectMapper mapper,
            ProjectLocalStudioSetupStore setupStore,
            p.studio.api.automation.AgentIntegrationPreparation integration) {
        this(projectsRoot, mapper, setupStore, integration, UnaryOperator.identity());
    }

    public ProjectCatalogService(
            Path projectsRoot,
            ObjectMapper mapper,
            ProjectLocalStudioSetupStore setupStore,
            p.studio.api.automation.AgentIntegrationPreparation integration,
            UnaryOperator<String> manifestLanguageId) {
        this.manifestLanguageId = Objects.requireNonNull(manifestLanguageId, "manifestLanguageId");
        this.integration = Objects.requireNonNull(integration);
        this.projectsRoot =
                Objects.requireNonNull(projectsRoot, "projectsRoot").toAbsolutePath().normalize();
        this.mapper =
                Objects.requireNonNull(mapper, "mapper")
                        .copy()
                        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        this.setupStore = Objects.requireNonNull(setupStore, "setupStore");
    }

    @Override
    public Path projectsRoot() {
        return projectsRoot;
    }

    @Override
    public Optional<Path> existingProjectsRoot() {
        return Files.isDirectory(projectsRoot) ? Optional.of(projectsRoot) : Optional.empty();
    }

    @Override
    public List<ProjectReference> listProjects() {
        if (!Files.isDirectory(projectsRoot)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(projectsRoot)) {
            return children.filter(this::isValidProjectRoot)
                    .flatMap(path -> {
                        try {
                            return Stream.of(buildReference(path));
                        } catch (IllegalArgumentException | UncheckedIOException invalidProject) {
                            return Stream.empty();
                        }
                    })
                    .sorted(
                            Comparator.comparing(
                                    ProjectReference::name, String.CASE_INSENSITIVE_ORDER))
                    .toList();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Override
    public ProjectReference openProject(Path projectPath) {
        return openProjectManifest(
                manifestPath(
                        Objects.requireNonNull(projectPath, "projectPath")
                                .toAbsolutePath()
                                .normalize()));
    }

    @Override
    public ProjectReference openProjectManifest(Path manifestPath) {
        final Path normalized =
                Objects.requireNonNull(manifestPath, "manifestPath").toAbsolutePath().normalize();
        if (!normalized.getFileName().toString().equals(MANIFEST_FILE_NAME)
                || !Files.isRegularFile(normalized)) {
            throw new IllegalArgumentException(
                    "project manifest not found: expected " + normalized);
        }
        final Path root = normalized.getParent();
        if (root == null || !Files.isDirectory(root)) {
            throw new IllegalArgumentException("project root does not exist: " + normalized);
        }
        return buildReference(root);
    }

    @Override
    public ProjectReference createProject(ProjectCreationRequest request) {
        Objects.requireNonNull(request, "request");
        final String displayName = requireText(request.projectName(), "project name");
        final String directoryName = sanitizeProjectName(displayName);
        final String languageId = requireText(request.languageId(), "project language");
        if (request.stdlib() <= 0 || request.indentationWidth() <= 0 || request.target() == null) {
            throw new IllegalArgumentException("invalid project configuration");
        }
        final Path sourceRoot = normalizeSourceRoot(request.sourceRoot());
        final Path parent =
                Objects.requireNonNull(request.parentLocation(), "parentLocation")
                        .toAbsolutePath()
                        .normalize();
        if (Files.exists(parent) && !Files.isDirectory(parent)) {
            throw new IllegalArgumentException("project location is not a directory: " + parent);
        }
        final Path root = parent.resolve(directoryName).normalize();
        if (Files.exists(root)) {
            throw new IllegalArgumentException("project already exists: " + directoryName);
        }
        final var identity = p.studio.identity.TitleIdentity.create(request.identityPhrase());
        final ProjectReference project =
                new ProjectReference(
                        displayName,
                        "1.0.0",
                        languageId,
                        request.stdlib(),
                        request.target(),
                        root,
                        identity.appId(),
                        identity.sha256(),
                        null);
        try {
            Files.createDirectories(ProjectStudioPaths.studioRoot(project));
            Files.createDirectories(root.resolve(".workspace"));
            Files.createDirectories(root.resolve(sourceRoot));
            Files.createDirectories(root.resolve("assets"));
            Files.createDirectories(root.resolve("build"));
            Files.createDirectories(root.resolve("cartridge"));
            Files.writeString(manifestPath(root), defaultManifest(project));
            Files.writeString(root.resolve(".gitignore"), defaultGitIgnore());
            setupStore.save(
                    project,
                    new ProjectLocalStudioSetup(
                            request.runtimePath(),
                            new ProjectLocalStudioSetup.EditorIndentationSetup(
                                    "spaces", request.indentationWidth())));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        integration.prepare(
                root); // Readiness is queried by DEV; project creation remains usable on setup
        // failure.
        return openProject(root);
    }

    private ProjectReference buildReference(Path root) {
        final Path normalized = root.toAbsolutePath().normalize();
        final ProjectManifestSummary manifest;
        try {
            manifest =
                    mapper.readValue(
                            manifestPath(normalized).toFile(), ProjectManifestSummary.class);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        final String name = requireText(manifest.name(), "manifest name");
        final String version = requireText(manifest.version(), "manifest version");
        final String language =
                requireText(manifestLanguageId.apply(manifest.language()), "manifest language");
        final int stdlib;
        try {
            stdlib = Integer.parseInt(requireText(manifest.stdlib(), "manifest stdlib"));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(
                    "project manifest invalid stdlib: " + manifestPath(normalized), exception);
        }
        final ProjectTarget target;
        try {
            target = ProjectTarget.valueOf(requireText(manifest.target(), "manifest target"));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "project manifest invalid target: " + manifestPath(normalized), exception);
        }
        final ProjectCartridgeConfiguration cartridge;
        try {
            cartridge =
                    ProjectCartridgeConfiguration.read(
                            mapper.readTree(manifestPath(normalized).toFile()));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return new ProjectReference(
                name,
                version,
                language,
                stdlib,
                target,
                normalized,
                cartridge.appId(),
                cartridge.identitySha256(),
                cartridge.memcardSlots());
    }

    private boolean isValidProjectRoot(Path path) {
        return Files.isDirectory(path) && Files.isRegularFile(manifestPath(path));
    }

    private Path manifestPath(Path root) {
        return root.resolve(MANIFEST_FILE_NAME);
    }

    private Path normalizeSourceRoot(String value) {
        final Path path = Path.of(requireText(value, "project source root")).normalize();
        if (path.isAbsolute() || path.startsWith("..")) {
            throw new IllegalArgumentException(
                    "project source root must be a relative project path");
        }
        return path;
    }

    private String defaultManifest(ProjectReference project) {
        ObjectNode manifest = mapper.createObjectNode();
        manifest.put("manifest_version", 2);
        manifest.put("name", project.name());
        manifest.put("version", project.version());
        manifest.put("language", project.languageId());
        manifest.put("stdlib", Integer.toString(project.stdlibVersion()));
        manifest.put("target", project.target().exportReferenceName());
        manifest.put("app_id", project.appId());
        manifest.put("identity_sha256", project.identitySha256());
        manifest.putArray("dependencies");
        return manifest.toPrettyString();
    }

    private String defaultGitIgnore() {
        return ".studio/\n.workspace/\nbuild/\n\n.DS_Store\n.AppleDouble\n.LSOverride\nThumbs.db\nDesktop.ini\n.directory\n*~\n";
    }

    private String sanitizeProjectName(String value) {
        final String result =
                requireText(value, "project name")
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("^-+", "")
                        .replaceAll("-+$", "");
        if (result.isEmpty()) {
            throw new IllegalArgumentException("project name must contain a letter or number");
        }
        return result;
    }

    private static String requireText(String value, String label) {
        if (value == null) throw new IllegalArgumentException(label + " must not be null");
        final String result = value.trim();
        if (result.isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return result;
    }

    private record ProjectManifestSummary(
            String name, String version, String language, String stdlib, String target) {}
}
