package p.studio.compiler.workspaces;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceRoot;
import p.studio.compiler.models.SourceRoot.Role;
import p.studio.compiler.models.TestTargets;
import p.studio.compiler.utilities.PrometeuManifestUtils.SourceManifest;
import p.studio.utilities.structures.ReadOnlyList;

/** Resolves effective source declarations for one physical project and target. */
public final class ProjectDescriptorResolver {
    private ProjectDescriptorResolver() {}

    public record Resolution(
            ProjectDescriptor descriptor,
            boolean knownTarget,
            List<BuildingIssue> missingOptionalRoots) {
        public Resolution {
            missingOptionalRoots = List.copyOf(missingOptionalRoots);
        }
    }

    public static Resolution resolve(
            Path root,
            SourceManifest manifest,
            FrontendSpec spec,
            String targetId,
            BuildingIssueSink issues,
            Runnable checkCancelled) {
        checkCancelled.run();
        final var rootIssues = BuildingIssueSink.empty();
        final var roots = new ArrayList<SourceRoot>();
        final var selected = manifest.testTargets().find(targetId).orElse(null);
        final var knownTarget = selected != null || "production".equals(targetId);
        if (!knownTarget) {
            issues.report(b ->
                    b.error(true)
                            .code("TEST_TARGET_NOT_FOUND")
                            .message(
                                    "[DEPS]: no test target '"
                                            + targetId
                                            + "' in "
                                            + root.resolve("prometeu.json")));
        }
        final var declaredRoots = declaredRoots(spec, selected);
        for (final var entry : declaredRoots.entrySet()) {
            checkCancelled.run();
            final var declared = root.getFileSystem().getPath(entry.getKey());
            final var sourceRootPath = root.resolve(declared);
            try {
                final var canonical = sourceRootPath.toRealPath();
                if (selected != null
                        && (!canonical.startsWith(root) || !Files.isDirectory(canonical))) {
                    throw new IOException(
                            "Test source root escapes the project or is not a directory");
                }
                roots.add(new SourceRoot(Optional.of(declared), canonical, entry.getValue()));
            } catch (IOException failure) {
                rootIssues.report(builder ->
                        builder.error(true)
                                .message(
                                        "[DEPS]: source project canonPath does not exist: "
                                                + sourceRootPath
                                                + " (from "
                                                + root
                                                + ")")
                                .exception(failure));
            }
        }
        final boolean reportMissingRoots = selected != null || roots.isEmpty();
        if (reportMissingRoots) {
            issues.merge(rootIssues);
        }
        final var sourceRoots = roots.stream().map(SourceRoot::canonicalPath).toList();

        Path entrypoint = null;
        final var excludedSources = new ArrayList<Path>();
        final var excludedRoots = new ArrayList<Path>();
        if (selected != null) {
            try {
                entrypoint = admittedFile(root, selected.entrypoint(), sourceRoots);
                for (final var exclusion : selected.exclusions()) {
                    checkCancelled.run();
                    excludedSources.add(admittedFile(root, exclusion, sourceRoots));
                }
                if (excludedSources.contains(entrypoint)) {
                    throw new IOException("Selected entrypoint is excluded");
                }
            } catch (IOException failure) {
                issues.report(b ->
                        b.error(true)
                                .code("TEST_TARGET_SOURCE_INVALID")
                                .message(
                                        "[DEPS]: invalid sources for test target '"
                                                + targetId
                                                + "': "
                                                + failure.getMessage()));
            }
        }
        // Keep another target's declarations isolated, except roots shared with ordinary
        // production.
        for (final var target : manifest.testTargets().targets()) {
            checkCancelled.run();
            if (target.id().equals(targetId)) {
                continue;
            }
            for (final var declared :
                    Stream.concat(target.sourceRoots().stream(), target.supportRoots().stream())
                            .distinct()
                            .toList()) {
                checkCancelled.run();
                if (spec.getSourceRoots().contains(declared)) {
                    continue;
                }
                try {
                    final var candidate = root.resolve(declared).toRealPath();
                    if (candidate.startsWith(root)
                            && sourceRoots.stream().noneMatch(path -> path.startsWith(candidate))) {
                        excludedRoots.add(candidate);
                    }
                } catch (IOException ignored) {
                    // Unselected source existence is checked only when selected.
                }
            }
            try {
                final var candidate = root.resolve(target.entrypoint()).toRealPath();
                if (candidate.startsWith(root)) {
                    excludedSources.add(candidate);
                }
            } catch (IOException ignored) {
                // Unselected entrypoints are optional here.
            }
        }
        if (selected == null) {
            for (final var target : manifest.testTargets().targets()) {
                checkCancelled.run();
                for (final var declared : target.supportRoots()) {
                    checkCancelled.run();
                    try {
                        final var candidate = root.resolve(declared).toRealPath();
                        if (candidate.startsWith(root)) {
                            excludedRoots.add(candidate);
                        }
                    } catch (IOException ignored) {
                        // Support roots under a production root remain test-only.
                    }
                }
            }
        }

        final var descriptor =
                ProjectDescriptor.builder()
                        .rootPath(root)
                        .name(manifest.name())
                        .version(manifest.version())
                        .target(manifest.target())
                        .sourceRootInfo(ReadOnlyList.wrap(roots))
                        .sourceRoots(ReadOnlyList.empty())
                        .buildTargetId(targetId)
                        .testTarget(selected)
                        .entrypoint(entrypoint)
                        .manifestSha256(manifest.manifestSha256())
                        .excludedSources(
                                ReadOnlyList.wrap(excludedSources.stream().distinct().toList()))
                        .excludedSourceRoots(
                                ReadOnlyList.wrap(excludedRoots.stream().distinct().toList()))
                        .build();
        checkCancelled.run();
        return new Resolution(
                descriptor,
                knownTarget,
                reportMissingRoots ? List.of() : List.copyOf(rootIssues.asCollection()));
    }

    private static LinkedHashMap<String, EnumSet<Role>> declaredRoots(
            FrontendSpec spec, TestTargets.Target target) {
        final var roots = new LinkedHashMap<String, EnumSet<Role>>();
        final var sources =
                target == null ? spec.getSourceRoots().asCollection() : target.sourceRoots();
        for (final var source : sources) {
            roots.put(source, EnumSet.of(Role.SOURCE));
        }
        if (target != null) {
            for (final var support : target.supportRoots()) {
                roots.computeIfAbsent(support, ignored -> EnumSet.noneOf(Role.class))
                        .add(Role.SUPPORT);
            }
        }
        return roots;
    }

    private static Path admittedFile(Path root, String relative, List<Path> sourceRoots)
            throws IOException {
        final var file = root.resolve(relative).toRealPath();
        if (!file.startsWith(root)
                || !Files.isRegularFile(file)
                || sourceRoots.stream().noneMatch(file::startsWith)) {
            throw new IOException("Target file is outside its selected source roots: " + relative);
        }
        return file;
    }
}
