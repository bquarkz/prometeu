package p.packer.messages;

import java.util.Objects;

public record PackWorkspaceSummaryRequest(
        PackerProjectContext project) {

    public PackWorkspaceSummaryRequest {
        Objects.requireNonNull(project, "project");
    }
}
