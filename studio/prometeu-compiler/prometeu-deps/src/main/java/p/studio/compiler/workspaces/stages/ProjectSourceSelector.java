package p.studio.compiler.workspaces.stages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.ProjectOrganization.SourceLocation;
import p.studio.utilities.structures.ReadOnlySet;

/** Selects filesystem sources for an effective descriptor without reading their content. */
public final class ProjectSourceSelector {
    private ProjectSourceSelector() {}

    public record AdmittedFile(SourceLocation location, long size, long lastModifiedMillis) {}

    public record Selection(
            List<AdmittedFile> files, List<BuildingIssue> diagnostics, boolean observedRoot) {
        public Selection {
            files = List.copyOf(files);
            diagnostics = List.copyOf(diagnostics);
        }
    }

    public static Selection select(
            ProjectDescriptor project, FrontendSpec spec, Runnable checkCancelled) {
        return select(project, spec, checkCancelled, ignored -> {});
    }

    public static Selection select(
            ProjectDescriptor project,
            FrontendSpec spec,
            Runnable checkCancelled,
            Consumer<Path> onSourceRoot) {
        checkCancelled.run();
        final var issues = BuildingIssueSink.empty();
        final var allowedExtensions = normalize(spec.getAllowedExtensions());
        final var selected = new TreeSet<Path>();
        boolean observedRoot = false;
        for (final var root : project.getSourceRoots()) {
            checkCancelled.run();
            onSourceRoot.accept(root);
            final var matches = new ArrayList<Path>();
            try {
                Files.walkFileTree(
                        root, new SourceCrawler(allowedExtensions, matches, checkCancelled));
                observedRoot = true;
            } catch (IOException failure) {
                issues.report(builder ->
                        builder.error(true)
                                .message("Failed to load project [ " + project.getName() + " ]")
                                .exception(failure));
            }
            selected.addAll(matches);
        }

        if (project.getTestTarget() != null) {
            for (final var exclusion : project.getTestTarget().exclusions()) {
                checkCancelled.run();
                final Path declared = project.getRootPath().resolve(exclusion);
                try {
                    if (!selected.contains(declared.toRealPath())) {
                        issues.report(b ->
                                b.error(true)
                                        .code("TEST_TARGET_EXCLUSION_INVALID")
                                        .message(
                                                "Exact test exclusion is not an eligible selected source: "
                                                        + declared));
                    }
                } catch (IOException failure) {
                    issues.report(b ->
                            b.error(true)
                                    .code("TEST_TARGET_EXCLUSION_INVALID")
                                    .message("Missing exact test exclusion: " + declared));
                }
            }
        }
        selected.removeIf(path -> {
            checkCancelled.run();
            return project.getExcludedSources().asList().contains(path)
                    || project.getExcludedSourceRoots().stream().anyMatch(path::startsWith);
        });
        if (project.getEntrypoint() != null && !selected.contains(project.getEntrypoint())) {
            issues.report(b ->
                    b.error(true)
                            .code("TEST_TARGET_ENTRYPOINT_INVALID")
                            .message(
                                    "Selected entrypoint was not admitted: "
                                            + project.getEntrypoint()));
        }

        final var files = new ArrayList<AdmittedFile>(selected.size());
        for (final var path : selected) {
            checkCancelled.run();
            try {
                final var attributes = Files.readAttributes(path, BasicFileAttributes.class);
                final var location =
                        new SourceLocation(path, project.getRootPath().relativize(path));
                files.add(
                        new AdmittedFile(
                                location,
                                attributes.size(),
                                attributes.lastModifiedTime().toMillis()));
            } catch (IOException failure) {
                issues.report(builder ->
                        builder.error(true)
                                .message("Failed to read attributes for file: " + path)
                                .exception(failure));
            }
        }
        checkCancelled.run();
        return new Selection(files, List.copyOf(issues.asCollection()), observedRoot);
    }

    private static ReadOnlySet<String> normalize(ReadOnlySet<String> extensions) {
        return ReadOnlySet.wrap(
                extensions
                        .map(String::toLowerCase)
                        .map(extension ->
                                extension.startsWith(".") ? extension.substring(1) : extension)
                        .collect(Collectors.toSet()));
    }
}
