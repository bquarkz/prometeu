package p.studio.core.shipper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

/** Prepares the runtime cartridge manifest using the configured native toolchain. */
@FunctionalInterface
public interface ManifestExecution {
    Path prepare(
            ProjectReference project,
            Path output,
            List<String> capabilities,
            ProjectLocalStudioSetup setup)
            throws IOException;
}
