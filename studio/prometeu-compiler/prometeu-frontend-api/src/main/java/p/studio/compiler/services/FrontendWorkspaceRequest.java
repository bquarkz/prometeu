package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendWorkspaceRequest(
        Path projectRoot,
        String query) {

    public FrontendWorkspaceRequest {
        projectRoot = Objects.requireNonNull(projectRoot, "projectRoot").toAbsolutePath().normalize();
        query = query == null ? "" : query;
    }
}
