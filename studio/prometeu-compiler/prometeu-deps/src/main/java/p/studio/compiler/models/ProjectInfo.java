package p.studio.compiler.models;

import java.nio.file.Path;
import lombok.Builder;
import lombok.Getter;

@Builder
@Getter
public final class ProjectInfo {
    public final Path rootDirectory;
    public final Path manifestPath;
    public final PrometeuManifest manifest;
}
