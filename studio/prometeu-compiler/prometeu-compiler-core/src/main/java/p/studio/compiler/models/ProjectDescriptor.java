package p.studio.compiler.models;

import java.nio.file.Path;
import lombok.Builder;
import lombok.Getter;
import p.studio.AppMode;
import p.studio.utilities.structures.ReadOnlyList;

@Builder
@Getter
public final class ProjectDescriptor {
    private final Path rootPath; // canon root path
    private final String name; // project name
    private final String version; // project version
    private final AppMode target; // project target (Game or System)
    private final ReadOnlyList<Path> sourceRoots; // canonical paths supplied by existing callers
    @Builder.Default private final ReadOnlyList<SourceRoot> sourceRootInfo = ReadOnlyList.empty();
    @Builder.Default private final String buildTargetId = "production";
    private final TestTargets.Target testTarget;
    private final Path entrypoint;
    private final String manifestSha256;
    @Builder.Default private final ReadOnlyList<Path> excludedSources = ReadOnlyList.empty();
    @Builder.Default private final ReadOnlyList<Path> excludedSourceRoots = ReadOnlyList.empty();
    @Builder.Default private final SourceKind sourceKind = SourceKind.PROJECT;

    public ReadOnlyList<Path> getSourceRoots() {
        return sourceRootInfo.isEmpty()
                ? sourceRoots
                : ReadOnlyList.wrap(
                        sourceRootInfo.stream().map(SourceRoot::canonicalPath).toList());
    }

    public ReadOnlyList<SourceRoot> getSourceRootInfo() {
        return sourceRootInfo.isEmpty()
                ? ReadOnlyList.wrap(sourceRoots.stream().map(SourceRoot::unclassified).toList())
                : sourceRootInfo;
    }
}
