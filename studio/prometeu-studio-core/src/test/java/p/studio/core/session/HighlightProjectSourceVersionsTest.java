package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.vfs.api.VfsEntry;
import p.vfs.api.VfsEntryKind;
import p.vfs.api.VfsSnapshot;

final class HighlightProjectSourceVersionsTest {
    @Test
    void ignoresOnlyRootStudioStateAndPreservesRelevantChanges() {
        var versions = new HighlightProjectSourceVersions();
        var code = entry("main.pbs", 1);
        var initial = versions.project(new VfsSnapshot(1, Map.of(code.path(), code), false, 0));
        var state = entry(".studio/state.json", 2);
        var stateChanged =
                versions.project(
                        new VfsSnapshot(
                                2, Map.of(code.path(), code, state.path(), state), false, 0));
        assertSame(initial, stateChanged);
        var asset = entry("assets/.studio/data.pbs", 3);
        var withAsset =
                versions.project(
                        new VfsSnapshot(
                                3,
                                Map.of(code.path(), code, state.path(), state, asset.path(), asset),
                                false,
                                0));
        assertNotEquals(initial, withAsset);
        var degraded = versions.project(new VfsSnapshot(4, withAsset.entries(), true, 4));
        assertTrue(degraded.degraded());
        var recovered = versions.project(new VfsSnapshot(5, withAsset.entries(), false, 5));
        assertFalse(recovered.degraded());
        assertNotEquals(withAsset, recovered);
        assertSame(recovered, versions.project(new VfsSnapshot(4, withAsset.entries(), true, 4)));
    }

    @Test
    void conservativelyInvalidatesWhenHealthHistoryIsUnknown() {
        var versions = new HighlightProjectSourceVersions();
        var code = entry("main.pbs", 1);
        var entries = Map.of(code.path(), code);
        var initial = versions.project(new VfsSnapshot(1, entries, false));
        assertNotEquals(initial, versions.project(new VfsSnapshot(3, entries, false)));
    }

    @Test
    void noticesAHealthTransitionEvenWhenOnlyPrivateStateAlsoChanged() {
        var versions = new HighlightProjectSourceVersions();
        var code = entry("main.pbs", 1);
        var state = entry(".studio/state.json", 2);
        var initial = versions.project(new VfsSnapshot(1, Map.of(code.path(), code), false, 0));
        var recovered =
                versions.project(
                        new VfsSnapshot(
                                4, Map.of(code.path(), code, state.path(), state), false, 3));
        assertNotEquals(initial, recovered);
    }

    private static VfsEntry entry(String path, long revision) {
        return new VfsEntry(
                UUID.randomUUID(), Path.of(path), VfsEntryKind.FILE, revision, 1, revision, null);
    }
}
