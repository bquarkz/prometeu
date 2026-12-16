package p.studio.api.project;

@FunctionalInterface
public interface ProjectWorkspaceInitializer {
    void initialize(ProjectReference project);
}
