package p.studio.api.preferences;

import p.studio.api.project.ProjectReference;

import java.util.Optional;

public interface WindowStateStore {
    default Optional<WindowGeometry> loadLauncher() { return Optional.empty(); }

    default void saveLauncher(WindowGeometry geometry) { }

    Optional<WindowGeometry> load(ProjectReference projectReference);

    void save(ProjectReference projectReference, WindowGeometry geometry);
}
