package p.studio.api.project;

import java.util.List;

public interface KnownProjects {
    List<ProjectReference> listKnownProjects();

    void remember(ProjectReference projectReference);

    void forget(ProjectReference projectReference);
}
