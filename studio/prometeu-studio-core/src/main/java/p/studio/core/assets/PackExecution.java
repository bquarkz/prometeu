package p.studio.core.assets;

import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackWorkspaceResult;
import p.studio.api.project.ProjectLocalStudioSetup;

/** Publishes a validated asset workspace through the selected native toolchain. */
@FunctionalInterface
public interface PackExecution {
    PackWorkspaceResult pack(PackWorkspaceRequest request, ProjectLocalStudioSetup setup);
}
