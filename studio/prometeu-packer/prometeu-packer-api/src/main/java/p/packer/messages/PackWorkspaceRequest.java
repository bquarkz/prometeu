package p.packer.messages;

import java.util.Objects;

public record PackWorkspaceRequest(
        PackerProjectContext project,
        java.nio.file.Path outputDirectory, PackCapacityContract capacity, Long soundDecodedByteLimit) {
    public PackWorkspaceRequest(PackerProjectContext project, java.nio.file.Path outputDirectory, PackCapacityContract capacity) {
        this(project, outputDirectory, capacity, null);
    }
    public PackWorkspaceRequest(PackerProjectContext project) { this(project, null,null); }
    public PackWorkspaceRequest(PackerProjectContext project,java.nio.file.Path outputDirectory){this(project,outputDirectory,null);}

    public PackWorkspaceRequest {
        Objects.requireNonNull(project, "project");
        outputDirectory = outputDirectory == null ? null : outputDirectory.toAbsolutePath().normalize();
        if (outputDirectory != null && !outputDirectory.startsWith(project.rootPath()))
            throw new IllegalArgumentException("Pack output must be inside the project");
    }
}
