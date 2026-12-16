package p.packer.repositories;

import p.packer.messages.PackerProjectContext;
import p.packer.models.PackerRuntimeSnapshot;

@FunctionalInterface
public interface PackerRuntimeSnapshotLoader {
    PackerRuntimeSnapshot load(PackerProjectContext project, long generation);
}
