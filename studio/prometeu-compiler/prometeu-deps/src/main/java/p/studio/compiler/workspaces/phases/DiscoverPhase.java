package p.studio.compiler.workspaces.phases;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.DependencyContext;
import p.studio.compiler.models.ProjectInfo;
import p.studio.compiler.models.ProjectInfoId;
import p.studio.compiler.utilities.PrometeuManifestUtils;
import p.studio.compiler.workspaces.DependencyPhase;

public class DiscoverPhase implements DependencyPhase {
    @Override
    public BuildingIssueSink run(final DependencyContext ctx) {
        final var projectsSeen = new HashSet<Path>();
        final var issues = BuildingIssueSink.empty();
        // Discovers projects; registers them; adds dependencies to queue
        while (!ctx.pending.isEmpty()) {
            final var rootPathCanon = ctx.pending.pollFirst();
            if (projectsSeen.contains(rootPathCanon)) {
                continue;
            }
            discoverOne(ctx, rootPathCanon, issues)
                    .ifPresent(projectInfoId -> {
                        projectsSeen.add(rootPathCanon);
                        final var projectInfo = ctx.projectInfoTable.get(projectInfoId);
                        projectInfo
                                .manifest
                                .dependencies()
                                .forEach(dep -> ctx.pending.add(dep.canonPath()));
                        ctx.projectNameAndVersions
                                .computeIfAbsent(
                                        projectInfo.manifest.name(), ignored -> new HashSet<>())
                                .add(projectInfo.manifest.version());
                    });
        }
        return issues;
    }

    private Optional<ProjectInfoId> discoverOne(
            final DependencyContext ctx, final Path rootPathCanon, final BuildingIssueSink issues) {
        final var manifestPathCanon =
                PrometeuManifestUtils.canonicalizeManifestPath(rootPathCanon, issues);
        if (manifestPathCanon.isEmpty()) {
            return Optional.empty();
        }
        final var manifest =
                PrometeuManifestUtils.buildManifest(
                        ctx.mainProjectRootPathCanon, manifestPathCanon.get(), issues);
        if (manifest.isEmpty()) {
            return Optional.empty();
        }
        if (rootPathCanon.equals(ctx.mainProjectRootPathCanon)) {
            ctx.rootStdlib = manifest.get().stdlib();
            ctx.target = manifest.get().target();
        }
        final var languageId = manifest.get().language();
        if (ctx.frontendProvider == null) {
            final var provider = ctx.frontendResolver.apply(languageId);
            if (provider.isEmpty()) {
                issues.report(builder ->
                        builder.error(true)
                                .message(
                                        "[DEPS]: unknown language "
                                                + languageId
                                                + " for project "
                                                + manifest.get().name()));
                return Optional.empty();
            }
            ctx.frontendProvider = provider.get();
        } else if (!ctx.frontendProvider.specification().getLanguageId().equals(languageId)) {
            issues.report(builder ->
                    builder.error(true)
                            .message(
                                    String.format(
                                            "[DEPS]: inconsistent language: [ %s ] has \"%s\" but should be \"%s\"",
                                            manifest.get().name(),
                                            languageId,
                                            ctx.frontendProvider.specification().getLanguageId())));
            return Optional.empty();
        }
        final var projectInfo =
                ProjectInfo.builder()
                        .rootDirectory(rootPathCanon)
                        .manifestPath(manifestPathCanon.get())
                        .manifest(manifest.get())
                        .build();
        final var projectInfoId = ctx.projectInfoTable.register(projectInfo);
        return Optional.of(projectInfoId);
    }
}
