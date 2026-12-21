package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;

final class AssetTransactionCallersTest {
    @TempDir Path root;

    @Test
    void glyphMovePassesContextAndRunsPublicationInsideDocumentTransaction() throws Exception {
        var fixture = new Fixture();
        var glyphs = new ProjectGlyphBanks(fixture.session, fixture.authoring);
        glyphs.move(fixture.reference, "new");
        assertEquals(1, fixture.publications.get());
        assertEquals(1, fixture.commits.get());
        assertEquals("Move glyph bank", fixture.context.get().label());
        assertEquals(List.of("assets/old", "assets/new"), fixture.context.get().resourcePaths());
        assertSame(fixture.edit, fixture.prepared.get());
    }

    @Test
    void bankDeletionPassesContextAndPublishesOnce() throws Exception {
        var fixture = new Fixture();
        var removal =
                new ProjectBankRemoval(fixture.session, fixture.authoring, AssetFamily.GLYPH_BANK);
        removal.deleteBank(fixture.reference);
        assertEquals(1, fixture.publications.get());
        assertEquals(1, fixture.commits.get());
        assertEquals("Delete GLYPH_BANK", fixture.context.get().label());
        assertEquals(List.of("assets/old"), fixture.context.get().resourcePaths());
        assertSame(fixture.edit, fixture.prepared.get());
    }

    private final class Fixture {
        final AssetReference reference = AssetReference.forAssetId(1);
        final AtomicInteger publications = new AtomicInteger();
        final AtomicInteger commits = new AtomicInteger();
        final AtomicReference<ResourceEditContext> context = new AtomicReference<>();
        final AtomicReference<ProjectDocuments.WorkspaceEdit> prepared = new AtomicReference<>();
        final ProjectDocuments.WorkspaceEdit edit =
                new ProjectDocuments.WorkspaceEdit(List.of(), List.of(), ignored -> true);
        final Revision revision = new Revision(1, "0".repeat(64), Map.of(), Set.of());
        final ProjectDocuments.WorkspaceEditPreview preview = () -> List.of();
        final ProjectSession session;
        final AssetAuthoringService authoring;

        Fixture() throws Exception {
            var assets = Files.createDirectory(root.resolve("assets"));
            var bank = Files.createDirectory(assets.resolve("old"));
            var summary =
                    new AssetSummary(
                            reference,
                            "old",
                            AssetRegistrationState.REGISTERED,
                            AssetBuildParticipation.INCLUDED,
                            1,
                            AssetFamily.GLYPH_BANK,
                            bank,
                            false,
                            false);
            var documents =
                    proxy(
                            ProjectDocuments.class,
                            (method, args) ->
                                    switch (method) {
                                        case "prepareWorkspaceEdit" -> {
                                            prepared.set((ProjectDocuments.WorkspaceEdit) args[0]);
                                            yield preview;
                                        }
                                        case "publishResourceEdit" -> {
                                            publications.incrementAndGet();
                                            context.set((ResourceEditContext) args[1]);
                                            ((Runnable) args[3]).run();
                                            yield new ProjectDocuments.WorkspaceEditResult(
                                                    ProjectDocuments.WorkspaceEditStatus.APPLIED,
                                                    "",
                                                    List.of());
                                        }
                                        default -> throw new AssertionError(method);
                                    });
            var language =
                    proxy(
                            ProjectLanguageService.class,
                            (method, args) -> {
                                if (method.equals("relocateAsset"))
                                    return CompletableFuture.completedFuture(
                                            new ProjectLanguageService.AssetRelocation(
                                                    ProjectLanguageService.RenameStatus.READY,
                                                    "",
                                                    edit,
                                                    List.of()));
                                throw new AssertionError(method);
                            });
            var snapshot =
                    new AutomationSnapshot(
                            root,
                            ControlState.MANUAL,
                            false,
                            false,
                            0,
                            null,
                            null,
                            null,
                            false,
                            List.of(),
                            List.of());
            var automation =
                    proxy(
                            AutomationSession.class,
                            (method, args) -> {
                                if (method.equals("snapshot")) return snapshot;
                                throw new AssertionError(method);
                            });
            var project = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
            session =
                    proxy(
                            ProjectSession.class,
                            (method, args) ->
                                    switch (method) {
                                        case "projectReference" -> project;
                                        case "automation" -> automation;
                                        case "language" -> language;
                                        case "documents" -> Optional.of(documents);
                                        default -> throw new AssertionError(method);
                                    });
            authoring =
                    proxy(
                            AssetAuthoringService.class,
                            (method, args) ->
                                    switch (method) {
                                        case "catalog" -> List.of(summary);
                                        case "references" -> List.of();
                                        case "revision" -> revision;
                                        case "preview" ->
                                                new Preview(
                                                        "batch",
                                                        "request",
                                                        revision,
                                                        (Request) args[3],
                                                        PreviewState.ready,
                                                        List.of(),
                                                        List.of(),
                                                        List.of(),
                                                        List.of(),
                                                        List.of(),
                                                        List.of());
                                        case "commit" -> {
                                            commits.incrementAndGet();
                                            yield new Result(
                                                    "batch",
                                                    "request",
                                                    CommitState.committed,
                                                    revision,
                                                    revision,
                                                    List.of(),
                                                    List.of(),
                                                    List.of(),
                                                    List.of());
                                        }
                                        case "renameGlyphBank" -> {
                                            commits.incrementAndGet();
                                            yield true;
                                        }
                                        default -> throw new AssertionError(method);
                                    });
        }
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
