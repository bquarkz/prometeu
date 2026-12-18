package p.studio.core.project;

import java.util.Objects;
import p.packer.PackerWorkspaceService;
import p.packer.messages.InitWorkspaceRequest;
import p.packer.messages.PackerProjectContext;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectWorkspaceInitializer;

public final class PackerProjectWorkspaceInitializer implements ProjectWorkspaceInitializer {
    private final PackerWorkspaceService packer;

    public PackerProjectWorkspaceInitializer(PackerWorkspaceService packer) {
        this.packer = Objects.requireNonNull(packer, "packer");
    }

    @Override
    public void initialize(ProjectReference project) {
        final ProjectReference safeProject = Objects.requireNonNull(project, "project");
        packer.initWorkspace(
                new InitWorkspaceRequest(
                        new PackerProjectContext(safeProject.name(), safeProject.rootPath())));
    }
}
