package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectHighlightSource;
import p.vfs.api.VfsSnapshot;

final class ProjectHighlightCapturedViewTest {
    @Test
    void copiesCollectionsUsedByValidation() {
        var sources = new ArrayList<ProjectHighlightSource>();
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
                        Optional.empty(),
                        null,
                        List.of(),
                        versions,
                        0,
                        Map.of());

        versions.clear();
        assertEquals(1, view.versions().size());
        assertThrows(UnsupportedOperationException.class, () -> view.versions().clear());
        assertThrows(UnsupportedOperationException.class, () -> view.sources().clear());
    }
}
