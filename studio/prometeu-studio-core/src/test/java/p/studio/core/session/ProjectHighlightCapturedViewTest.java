package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectHighlightResource;
import p.studio.api.session.ProjectHighlightSource;
import p.vfs.api.VfsSnapshot;

final class ProjectHighlightCapturedViewTest {
    @Test
    void copiesCollectionsUsedByValidation() {
        var sources = new ArrayList<ProjectHighlightSource>();
        var resources = new ArrayList<ProjectHighlightResource>();
        resources.add(
                new ProjectHighlightResource(
                        "opaque",
                        "core",
                        List.of("color"),
                        "i18n/pt.properties",
                        "before",
                        new SourceRevision(UUID.randomUUID(), 1)));
        var versions = new HashMap<String, VfsSnapshot>();
        versions.put("project", new VfsSnapshot(1, Map.of(), false, 0));
        var view =
                new ProjectHighlightCapturedView(
                        null,
                        0,
                        0,
                        null,
                        null,
                        sources,
                        resources,
                        List.of(),
                        new DependencyIndexInventory.Snapshot(
                                true, Optional.of(List.of()), List.of()),
                        false,
                        Optional.empty(),
                        null,
                        new ProjectHighlightModuleInventory(false, Set.of(), Map.of()),
                        false,
                        Set.of(),
                        Optional.empty(),
                        Set.of(),
                        Set.of(),
                        Optional.of(Set.of()),
                        List.of(),
                        versions,
                        0,
                        Map.of());

        versions.clear();
        resources.clear();
        assertEquals("before", view.installedResources().getFirst().text());
        assertThrows(UnsupportedOperationException.class, () -> view.installedResources().clear());
        assertEquals(1, view.versions().size());
        assertThrows(UnsupportedOperationException.class, () -> view.versions().clear());
        assertThrows(UnsupportedOperationException.class, () -> view.sources().clear());
    }
}
