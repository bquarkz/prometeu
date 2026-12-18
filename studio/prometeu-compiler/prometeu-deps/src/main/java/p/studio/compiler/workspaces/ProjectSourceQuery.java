package p.studio.compiler.workspaces;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.utilities.PrometeuManifestUtils;
import p.studio.compiler.utilities.PrometeuManifestUtils.SourceManifest;
import p.studio.compiler.workspaces.stages.ProjectSourceSelector;
import p.studio.compiler.workspaces.stages.ProjectSourceSelector.AdmittedFile;

/** Observes the admitted sources of one local project without preparing a build. */
public final class ProjectSourceQuery {
    private ProjectSourceQuery() {}

    public enum State {
        COMPLETE,
        PARTIAL,
        UNAVAILABLE
    }

    public record Diagnostic(boolean error, String code, String message, Optional<String> detail) {
        private static Diagnostic from(BuildingIssue issue) {
            return new Diagnostic(
                    issue.isError(),
                    issue.getCode(),
                    issue.getMessage(),
                    Optional.ofNullable(issue.getException()).map(Throwable::getMessage));
        }
    }

    /**
     * The observation ID identifies this query result, and the digest identifies only the manifest
     * bytes.
     */
    public record Observation(
            UUID id,
            Path projectRoot,
            String projectName,
            String languageId,
            String manifestSha256,
            List<String> availableTargets) {
        public Observation {
            availableTargets = List.copyOf(availableTargets);
        }
    }

    /**
     * A known target can retain descriptor metadata in its inventory when source admission is
     * unavailable.
     */
    public record TargetSources(
            String targetId,
            State state,
            Optional<ProjectOrganization.Inventory> inventory,
            List<AdmittedFile> files,
            List<Diagnostic> diagnostics) {
        public TargetSources {
            files = List.copyOf(files);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public record Result(
            Optional<Observation> observation,
            List<TargetSources> targets,
            List<Diagnostic> diagnostics) {
        public Result {
            targets = List.copyOf(targets);
            diagnostics = List.copyOf(diagnostics);
        }

        public State state() {
            if (observation.isEmpty()
                    || targets.stream().allMatch(target -> target.state() == State.UNAVAILABLE)) {
                return State.UNAVAILABLE;
            }
            return targets.stream().allMatch(target -> target.state() == State.COMPLETE)
                    ? State.COMPLETE
                    : State.PARTIAL;
        }
    }

    /** Observes production followed by the test targets in declaration order. */
    public static Result inspectAll(Path projectRoot, Runnable checkCancelled) {
        return inspect(projectRoot, Optional.empty(), checkCancelled);
    }

    /** Observes the requested targets in order, coalescing repeated IDs. */
    public static Result inspect(
            Path projectRoot, List<String> targetIds, Runnable checkCancelled) {
        if (targetIds.isEmpty()) {
            throw new IllegalArgumentException("Expected at least one requested target");
        }
        return inspect(
                projectRoot, Optional.of(targetIds.stream().distinct().toList()), checkCancelled);
    }

    private static Result inspect(
            Path projectRoot, Optional<List<String>> targetIds, Runnable checkCancelled) {
        checkCancelled.run();
        final var issues = BuildingIssueSink.empty();
        final Path root;
        try {
            root = projectRoot.toRealPath();
        } catch (IOException failure) {
            issues.report(builder ->
                    builder.error(true)
                            .code("PROJECT_SOURCE_ROOT_UNAVAILABLE")
                            .message("Cannot resolve project root " + projectRoot)
                            .exception(failure));
            return unavailable(issues, checkCancelled);
        }

        final var manifest =
                PrometeuManifestUtils.canonicalizeManifestPath(root, issues)
                        .flatMap(path -> {
                            checkCancelled.run();
                            return PrometeuManifestUtils.readSourceManifest(path, issues);
                        });
        if (manifest.isEmpty()) {
            return unavailable(issues, checkCancelled);
        }

        final var sourceManifest = manifest.orElseThrow();
        final var spec = FrontendRegistryService.getFrontendSpec(sourceManifest.language());
        if (spec.isEmpty()) {
            issues.report(builder ->
                    builder.error(true)
                            .code("PROJECT_SOURCE_LANGUAGE_UNAVAILABLE")
                            .message(
                                    "Unknown language "
                                            + sourceManifest.language()
                                            + " for project "
                                            + sourceManifest.name()));
            return unavailable(issues, checkCancelled);
        }

        final var available = new ArrayList<String>();
        available.add("production");
        sourceManifest.testTargets().targets().forEach(target -> available.add(target.id()));
        final var targets = new ArrayList<TargetSources>();
        for (final var targetId : targetIds.orElse(available)) {
            targets.add(
                    inspectTarget(
                            root, sourceManifest, spec.orElseThrow(), targetId, checkCancelled));
        }
        final var observation =
                new Observation(
                        UUID.randomUUID(),
                        root,
                        sourceManifest.name(),
                        sourceManifest.language(),
                        sourceManifest.manifestSha256(),
                        available);
        checkCancelled.run();
        return new Result(Optional.of(observation), targets, diagnostics(issues));
    }

    private static TargetSources inspectTarget(
            Path root,
            SourceManifest manifest,
            FrontendSpec spec,
            String targetId,
            Runnable checkCancelled) {
        final var issues = BuildingIssueSink.empty();
        final var resolved =
                ProjectDescriptorResolver.resolve(
                        root, manifest, spec, targetId, issues, checkCancelled);
        if (!resolved.knownTarget()) {
            return new TargetSources(
                    targetId, State.UNAVAILABLE, Optional.empty(), List.of(), diagnostics(issues));
        }
        resolved.missingOptionalRoots().forEach(issues::add);
        final var selection =
                ProjectSourceSelector.select(resolved.descriptor(), spec, checkCancelled);
        selection.diagnostics().forEach(issues::add);
        final var inventory =
                ProjectOrganization.fromLocations(
                        resolved.descriptor(),
                        selection.files().stream().map(AdmittedFile::location).toList(),
                        checkCancelled);
        final State state;
        if (!issues.hasErrors()) {
            state = State.COMPLETE;
        } else if (selection.observedRoot() || !selection.files().isEmpty()) {
            state = State.PARTIAL;
        } else {
            state = State.UNAVAILABLE;
        }
        return new TargetSources(
                targetId, state, Optional.of(inventory), selection.files(), diagnostics(issues));
    }

    private static Result unavailable(BuildingIssueSink issues, Runnable checkCancelled) {
        checkCancelled.run();
        return new Result(Optional.empty(), List.of(), diagnostics(issues));
    }

    private static List<Diagnostic> diagnostics(BuildingIssueSink issues) {
        return issues.stream().map(Diagnostic::from).toList();
    }
}
