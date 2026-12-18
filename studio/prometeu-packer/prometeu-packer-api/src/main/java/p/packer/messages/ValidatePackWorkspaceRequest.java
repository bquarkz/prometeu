package p.packer.messages;

import java.util.Objects;

public record ValidatePackWorkspaceRequest(
        PackerProjectContext project, Long soundDecodedByteLimit) {
    public ValidatePackWorkspaceRequest(PackerProjectContext project) {
        this(project, null);
    }

    public ValidatePackWorkspaceRequest {
        Objects.requireNonNull(project, "project");
    }
}
