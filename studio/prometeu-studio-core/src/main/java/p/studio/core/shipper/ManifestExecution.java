package p.studio.core.shipper;

import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import java.nio.file.Path;
import java.util.List;

/** Prepares the runtime cartridge manifest using the configured native toolchain. */
@FunctionalInterface
public interface ManifestExecution {
    Path prepare(ProjectReference project, Path output, List<String> capabilities, ProjectLocalStudioSetup setup) throws java.io.IOException;
}
