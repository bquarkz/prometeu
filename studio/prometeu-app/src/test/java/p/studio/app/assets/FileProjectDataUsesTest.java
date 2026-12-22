package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.PackerWorkspaceService;
import p.studio.api.assets.AssetSourceOperations;
import p.studio.api.assets.AssetSourceRelocation;
import p.studio.api.assets.AssetSourceStatus;
import p.studio.api.assets.ProjectData;
import p.studio.api.automation.ProjectAccess;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectSession;

final class FileProjectDataUsesTest {
    @TempDir Path root;

    @Test
    void usesIncludesSavedAndOpenOverlayReferencesAndDeduplicatesPaths() {
        var edit = new ProjectDocuments.WorkspaceTextEdit(0, 1, "x");
        var overlay =
                new ProjectDocuments.WorkspaceEdit(
                        List.of(),
                        List.of(
                                new ProjectDocuments.WorkspaceFileEdit(
                                        "src/open.pbs", "a", List.of(edit)),
                                new ProjectDocuments.WorkspaceFileEdit(
                                        "src/shared.pbs", "a", List.of(edit)),
                                new ProjectDocuments.WorkspaceFileEdit(
                                        "src/empty.pbs", "a", List.of())),
                        ignored -> true);
        var relocation =
                new AssetSourceRelocation(
                        AssetSourceStatus.READY,
                        "",
                        overlay,
                        List.of(
                                new ProjectDocuments.WorkspaceFileEdit(
                                        "src/closed.pbs", "a", List.of(edit)),
                                new ProjectDocuments.WorkspaceFileEdit(
                                        "src/shared.pbs", "a", List.of(edit))));
        var language =
                proxy(
                        AssetSourceOperations.class,
                        (method, args) -> {
                            if (method.equals("relocateAsset"))
                                return CompletableFuture.completedFuture(relocation);
                            throw new AssertionError(method);
                        });
        var reference = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
        var session =
                proxy(
                        ProjectSession.class,
                        (method, args) ->
                                switch (method) {
                                    case "projectReference" -> reference;
                                    case "assetSources" -> language;
                                    default -> throw new AssertionError(method);
                                });
        var packer =
                proxy(
                        PackerWorkspaceService.class,
                        (method, args) -> {
                            if (method.equals("romEntries")) return List.of();
                            throw new AssertionError(method);
                        });
        ProjectAccess access = ignored -> () -> {};
        var data = new FileProjectData(session, packer, access);
        var entry =
                new ProjectData.Entry(
                        "rom/test", "12345678-1234-1234-1234-123456789abc", 1, "test", "model");

        assertEquals(List.of("src/closed.pbs", "src/open.pbs", "src/shared.pbs"), data.uses(entry));
    }

    @Test
    void usesFailsClosedWhenLanguageReferencesAreUnavailable() {
        var reference = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
        var session =
                proxy(
                        ProjectSession.class,
                        (method, args) ->
                                switch (method) {
                                    case "projectReference" -> reference;
                                    case "assetSources" -> AssetSourceOperations.unavailable();
                                    default -> throw new AssertionError(method);
                                });
        var packer =
                proxy(
                        PackerWorkspaceService.class,
                        (method, args) -> {
                            if (method.equals("romEntries")) return List.of();
                            throw new AssertionError(method);
                        });
        var data = new FileProjectData(session, packer, ignored -> () -> {});
        var entry =
                new ProjectData.Entry(
                        "rom/test", "12345678-1234-1234-1234-123456789abc", 1, "test", "model");

        assertThrows(IllegalStateException.class, () -> data.uses(entry));
    }

    private interface Call {
        Object invoke(String method, Object[] args);
    }

    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (instance, method, args) -> call.invoke(method.getName(), args)));
    }
}
