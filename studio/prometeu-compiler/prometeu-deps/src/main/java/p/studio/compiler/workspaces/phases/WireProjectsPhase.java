package p.studio.compiler.workspaces.phases;

import java.util.ArrayList;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.DependencyContext;
import p.studio.compiler.models.ProjectInfoId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.utilities.PrometeuManifestUtils.SourceManifest;
import p.studio.compiler.workspaces.DependencyPhase;
import p.studio.compiler.workspaces.ProjectDescriptorResolver;

public final class WireProjectsPhase implements DependencyPhase {
    @Override
    public BuildingIssueSink run(final DependencyContext ctx) {
        // to start all over again, we will re-populate the project nodes and
        // dependenciesByProjectId based on the project infos
        ctx.rootProjectId = null;
        ctx.projectIds.clear();
        ctx.projectTable.clear();
        ctx.dependenciesByProject.clear();

        final BuildingIssueSink issues = BuildingIssueSink.empty();

        for (final var projectInfo : ctx.projectInfoTable.values()) {
            final var manifest = projectInfo.manifest;
            final var sourceManifest =
                    new SourceManifest(
                            manifest.name(),
                            manifest.version(),
                            manifest.language(),
                            manifest.target(),
                            manifest.testTargets(),
                            manifest.manifestSha256());
            final var targetId =
                    projectInfo.rootDirectory.equals(ctx.mainProjectRootPathCanon)
                            ? ctx.config.buildTargetId()
                            : "production";
            final var projectDescriptor =
                    ProjectDescriptorResolver.resolve(
                                    projectInfo.rootDirectory,
                                    sourceManifest,
                                    ctx.frontendProvider.specification(),
                                    targetId,
                                    issues,
                                    () -> {})
                            .descriptor();
            final var projectId = ctx.projectTable.register(projectDescriptor);
            ctx.projectIds.add(projectId);
        }

        final var rootProjectId = ctx.projectTable.optionalId(ctx.mainProjectRootPathCanon);
        if (rootProjectId.isEmpty()) {
            return issues.report(builder ->
                    builder.message(
                            "[DEPS]: rootProjectId project dir "
                                    + ctx.mainProjectRootPathCanon
                                    + " was not discovered/materialized"));
        }

        // since it is not ordered, we have to iterate it over again, but now associating
        // dependencies with projectIds
        for (int i = 0; i < ctx.projectInfoTable.size(); i++) {
            final var projectInfo = ctx.projectInfoTable.get(new ProjectInfoId(i));
            final var dependencies = new ArrayList<ProjectId>();
            for (final var dependency : projectInfo.manifest.dependencies()) {
                final var dependencyCanonPath = dependency.canonPath();
                final var projectId = ctx.projectTable.optionalId(dependencyCanonPath);
                if (projectId.isEmpty()) {
                    issues.report(builder ->
                            builder.error(true)
                                    .message(
                                            "[DEPS]: dependency not found: "
                                                    + dependencyCanonPath));
                    continue;
                }
                dependencies.add(projectId.get());
            }
            ctx.dependenciesByProject.add(dependencies);
        }

        ctx.rootProjectId = rootProjectId.get();

        return issues;
    }
}
