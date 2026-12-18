package p.studio.api.preferences;

import java.util.List;
import p.studio.api.project.ProjectReference;

public interface ProjectActivityHistoryStore {
    List<ProjectActivityRecord> load(ProjectReference projectReference);

    void save(ProjectReference projectReference, List<ProjectActivityRecord> entries);
}
