package p.packer.messages;

import java.util.Objects;

public record ListAssetsRequest(
        PackerProjectContext project, boolean deepSync, boolean refreshReadOnly) {

    public ListAssetsRequest {
        Objects.requireNonNull(project, "project");
    }

    public ListAssetsRequest(PackerProjectContext project, boolean deepSync) {
        this(project, deepSync, false);
    }

    public ListAssetsRequest(PackerProjectContext project) {
        this(project, false);
    }
}
