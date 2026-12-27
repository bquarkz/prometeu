package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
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
        var initial =
                versions.project(new VfsSnapshot(1, Map.of(code.path(), code), false, 0), Set.of());
        var state = entry(".studio/state.json", 2);
        var stateChanged =
                versions.project(
                        new VfsSnapshot(
                                2, Map.of(code.path(), code, state.path(), state), false, 0),
                        Set.of());
        assertSame(initial, stateChanged);
        var asset = entry("assets/.studio/data.pbs", 3);
        var withAsset =
                versions.project(
                        new VfsSnapshot(
                                3,
                                Map.of(code.path(), code, state.path(), state, asset.path(), asset),
                                false,
                                0),
                        Set.of());
        assertNotEquals(initial, withAsset);
        var degraded = versions.project(new VfsSnapshot(4, withAsset.entries(), true, 4), Set.of());
        assertTrue(degraded.degraded());
        var recovered =
                versions.project(new VfsSnapshot(5, withAsset.entries(), false, 5), Set.of());
        assertFalse(recovered.degraded());
        assertNotEquals(withAsset, recovered);
        assertSame(
                recovered,
                versions.project(new VfsSnapshot(4, withAsset.entries(), true, 4), Set.of()));
    }

    @Test
    void conservativelyInvalidatesWhenHealthHistoryIsUnknown() {
        var versions = new HighlightProjectSourceVersions();
        var code = entry("main.pbs", 1);
        var entries = Map.of(code.path(), code);
        var initial = versions.project(new VfsSnapshot(1, entries, false), Set.of());
        assertNotEquals(initial, versions.project(new VfsSnapshot(3, entries, false), Set.of()));
    }

    @Test
    void noticesAHealthTransitionEvenWhenOnlyPrivateStateAlsoChanged() {
        var versions = new HighlightProjectSourceVersions();
        var code = entry("main.pbs", 1);
        var state = entry(".studio/state.json", 2);
        var initial =
                versions.project(new VfsSnapshot(1, Map.of(code.path(), code), false, 0), Set.of());
        var recovered =
                versions.project(
                        new VfsSnapshot(
                                4, Map.of(code.path(), code, state.path(), state), false, 3),
                        Set.of());
        assertNotEquals(initial, recovered);
    }

    @Test
    void ignoresOnlyPublishedIndicesOfAdmittedDependencies() {
        var versions = new HighlightProjectSourceVersions();
        var index = entry("dep/authoring-resources-v1.json", 2);
        var unrelated = entry("src/authoring-resources-v1.json", 1);
        var directory =
                new VfsEntry(
                        UUID.randomUUID(),
                        Path.of("dep"),
                        VfsEntryKind.DIRECTORY,
                        1,
                        0,
                        1,
                        "dependency-folder");
        var raw =
                new VfsSnapshot(
                        2,
                        Map.of(
                                index.path(),
                                index,
                                unrelated.path(),
                                unrelated,
                                directory.path(),
                                directory),
                        false,
                        0);
        var initialWithoutPolicy = versions.project(raw, Set.of());
        assertTrue(initialWithoutPolicy.entries().containsKey(index.path()));
        var updatedIndex = entry(index.path().toString(), 3);
        var updatedDirectory =
                new VfsEntry(
                        directory.id(),
                        directory.path(),
                        directory.kind(),
                        3,
                        0,
                        3,
                        directory.fileKey());
        var changed =
                new VfsSnapshot(
                        3,
                        Map.of(
                                index.path(),
                                updatedIndex,
                                unrelated.path(),
                                unrelated,
                                directory.path(),
                                updatedDirectory),
                        false,
                        0);
        assertTrue(versions.change(raw, changed, Set.of(index.path())).isEmpty());
        var initial = versions.project(changed, Set.of(index.path()));
        assertTrue(initial.entries().containsKey(unrelated.path()));
        var admittedSource = entry("dep/main.pbs", 4);
        var updated = new HashMap<>(changed.entries());
        updated.put(admittedSource.path(), admittedSource);
        assertNotEquals(
                initial,
                versions.project(new VfsSnapshot(4, updated, false, 0), Set.of(index.path())));
    }

    private static VfsEntry entry(String path, long revision) {
        return new VfsEntry(
                UUID.randomUUID(), Path.of(path), VfsEntryKind.FILE, revision, 1, revision, null);
    }
}
