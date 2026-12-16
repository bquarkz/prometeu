package p.studio.api.preferences;

import p.studio.api.project.ProjectReference;

import java.util.List;

public interface ProjectActivityHistoryStore {
    List<ProjectActivityRecord> load(ProjectReference projectReference);

    void save(ProjectReference projectReference, List<ProjectActivityRecord> entries);
}
