package p.studio.compiler.models;

import lombok.Builder;
import lombok.Getter;

import java.nio.file.Path;

@Builder
@Getter
public final class ProjectInfo {
    public final Path rootDirectory;
    public final Path manifestPath;
    public final PrometeuManifest manifest;
}
