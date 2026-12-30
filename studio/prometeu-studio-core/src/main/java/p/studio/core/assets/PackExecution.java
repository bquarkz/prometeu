package p.studio.core.assets;

import java.nio.file.Path;
import java.util.Map;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackWorkspaceResult;
import p.studio.api.project.ProjectLocalStudioSetup;

/** Publishes a validated asset workspace through the selected native toolchain. */
@FunctionalInterface
public interface PackExecution {
    PackWorkspaceResult pack(PackWorkspaceRequest request, ProjectLocalStudioSetup setup);

    default PackWorkspaceResult pack(
            PackWorkspaceRequest request,
            ProjectLocalStudioSetup setup,
            Map<Path, String> capturedScenes) {
        if (capturedScenes != null)
            throw new UnsupportedOperationException(
                    "Captured Scenes are not supported by this packer");
        return pack(request, setup);
    }
}
