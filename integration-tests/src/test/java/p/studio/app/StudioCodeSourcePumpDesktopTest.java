package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.text.Text;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.session.*;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.window.*;

/** Source read scheduling and navigation desktop scenarios. */
@Tag("integration")
final class StudioCodeSourcePumpDesktopTest {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    @Test
    void codeSourcePumpCoalescesLatestIntentAndRespectsManualSelection() throws Exception {
        var reader = new ControlledSourceReader();
        reader.firstDocumentText.set("Rendered source text\n".repeat(150));
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            var first = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            first.awaitStart();
            var second = reader.holdNext();
            openDocumentLeaf(files, "queue-01.txt");
            openDocumentLeaf(files, "queue-00.txt");
            assertEquals(1, reader.requests.size());
            first.release.countDown();
            second.awaitStart();
            await(() -> fx(() -> activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")));
            fx(() -> {
                var scene = h.stage().getScene();
                var editor = activeDocumentEditor(h.stage());
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertSame(editor, scene.getFocusOwner());
                assertTrue(editor.getLayoutBounds().getHeight() > 0);
                assertTrue(
                        editor.lookupAll(".paragraph-text .text").stream()
                                .anyMatch(node ->
                                        node instanceof Text text
                                                && text.getText()
                                                        .contains("Rendered source text")));
                return null;
            });
            second.release.countDown();
            await(() -> fx(() -> openDocumentTabs(h.stage()).getTabs().size() == 2));
            assertTrue(fx(() -> activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")));
            assertEquals(
                    List.of(
                            new ProjectSourceReader.FileEntry("queue-00.txt"),
                            new ProjectSourceReader.FileEntry("queue-01.txt")),
                    reader.requests);

            var original =
                    fx(() -> {
                        var editor = activeDocumentEditor(h.stage());
                        selectEditorRange(editor, 2, 8);
                        return editor;
                    });
            var viewport = fx(() -> original.getParent());
            fx(() -> {
                h.stage().getScene().getRoot().layout();
                original.getClass().getMethod("showParagraphAtTop", int.class).invoke(original, 12);
                return null;
            });
            await(() -> fx(() -> editorScrollY(original) > 20));
            var before =
                    fx(() -> {
                        h.stage().getScene().getRoot().layout();
                        return viewport.localToScene(viewport.getLayoutBounds());
                    });
            double scroll = fx(() -> editorScrollY(original));
            assertTrue(scroll > 20);
            var third = reader.holdNext();
            openDocumentLeaf(files, "queue-02.txt");
            third.awaitStart();
            fx(() -> {
                var scene = h.stage().getScene();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertSame(original, activeDocumentEditor(h.stage()));
                assertSame(viewport, original.getParent());
                assertSame(scene, viewport.getScene());
                assertEquals(before, viewport.localToScene(viewport.getLayoutBounds()));
                assertEquals(2, editorCall(original, "getAnchor"));
                assertEquals(8, editorCall(original, "getCaretPosition"));
                assertEquals(scroll, editorScrollY(original), .5);
                assertTrue(documentNoticeContains(h.stage(), "Opening document"));
                assertNull(scene.lookup("#code-documents-notice"));
                var tabs = openDocumentTabs(h.stage());
                tabs.getSelectionModel()
                        .select(
                                tabs.getTabs().stream()
                                        .filter(tab -> tab.getText().equals("queue-01.txt"))
                                        .findFirst()
                                        .orElseThrow());
                return null;
            });
            third.release.countDown();
            await(() -> fx(() -> openDocumentTabs(h.stage()).getTabs().size() == 3));
            assertTrue(fx(() -> activeDocumentIs(h.stage(), "queue-01.txt", "Consultation")));
        }
    }

    @Test
    void codeSourcePumpDiscardsClosedAliasesAndRereadsOnExplicitReopen() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")));
            var editor =
                    fx(() -> {
                        var active = activeDocumentEditor(h.stage());
                        selectEditorRange(active, 1, 4);
                        return active;
                    });
            fire(h.stage(), "code-show-solution");
            var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
            filterDocumentTree(solution, "queue-00.txt");
            await(() -> fx(() -> hasSourceRow(solution, "queue-00.txt")));
            fx(() -> {
                var occurrences =
                        solution.lookupAll(".tree-cell").stream()
                                .filter(TreeCell.class::isInstance)
                                .map(node -> (TreeCell<?>) node)
                                .filter(cell -> "queue-00.txt".equals(cell.getText()))
                                .map(TreeCell::getIndex)
                                .sorted()
                                .toList();
                assertEquals(2, occurrences.size());
                solution.getSelectionModel().select(occurrences.getFirst().intValue());
                enterSource(solution);
                return null;
            });
            await(() -> fx(() -> h.stage().getScene().getFocusOwner() == editor));
            fx(() -> {
                assertEquals(1, openDocumentTabs(h.stage()).getTabs().size());
                assertEquals(4, editorCall(editor, "getCaretPosition"));
                return null;
            });

            var oldAlias = reader.holdNext();
            fx(() -> {
                var secondOccurrence =
                        solution.lookupAll(".tree-cell").stream()
                                .filter(TreeCell.class::isInstance)
                                .map(node -> (TreeCell<?>) node)
                                .filter(cell -> "queue-00.txt".equals(cell.getText()))
                                .mapToInt(TreeCell::getIndex)
                                .max()
                                .orElseThrow();
                solution.getSelectionModel().select(secondOccurrence);
                enterSource(solution);
                return null;
            });
            oldAlias.awaitStart();
            assertEquals(
                    new ProjectSourceReader.SolutionSource("admitted-source"),
                    reader.requests.getLast());
            fx(() -> {
                closeActiveDocument(h.stage());
                return null;
            });
            files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-01.txt");
            oldAlias.release.countDown();
            await(() -> fx(() -> activeDocumentIs(h.stage(), "queue-01.txt", "Consultation")));
            fx(() -> {
                assertEquals(
                        1,
                        openDocumentTabs(h.stage()).getTabs().size(),
                        "Closed alias must stay closed");
                return null;
            });

            openDocumentLeaf(files, "queue-00.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")));
            var oldVersion = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            oldVersion.awaitStart();
            fx(() -> {
                closeActiveDocument(h.stage());
                return null;
            });
            reader.firstDocumentText.set("fresh after close\n");
            long readsBeforeReopen =
                    reader.requests.stream()
                            .filter(new ProjectSourceReader.FileEntry("queue-00.txt")::equals)
                            .count();
            openDocumentLeaf(files, "queue-00.txt");
            oldVersion.release.countDown();
            await(() ->
                    fx(() ->
                            activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")
                                    && editorText(activeDocumentEditor(h.stage()))
                                            .equals("fresh after close\n")));
            assertEquals(
                    readsBeforeReopen + 1,
                    reader.requests.stream()
                            .filter(new ProjectSourceReader.FileEntry("queue-00.txt")::equals)
                            .count());
            assertEquals(2, fx(() -> openDocumentTabs(h.stage()).getTabs().size()));
        }
    }

    @Test
    void codeRestoringTabsPromotesManualOpenAndRejectsLateAliasOfClosedTab() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader)) {
            var h = fixture.harness();
            var states = new ProjectLocalStudioStateStore(new ObjectMapper());
            var file = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-00.txt");
            var alias = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, "admitted-source");
            var savedActive = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-01.txt");
            var local = states.load(fixture.first());
            states.save(
                    fixture.first(),
                    local.withCodeDocumentsState(
                            new CodeDocumentsState(
                                    List.of(file, alias, savedActive), savedActive)));

            open(h, fixture.first());
            var projectTabs = fx(() -> (TabPane) h.stage().getScene().lookup("#project-tabs"));
            fx(() -> {
                assertNotEquals(
                        "code-tab", projectTabs.getSelectionModel().getSelectedItem().getId());
                assertNull(openDocumentTabs(h.stage()));
                assertTrue(reader.requests.isEmpty());
                return null;
            });
            var first = reader.holdNext();
            fx(() -> {
                h.stage().setWidth(1250);
                h.stage().setHeight(960);
                projectTabs.getSelectionModel().select(tabWithId(projectTabs, "code-tab"));
                return null;
            });
            first.awaitStart();
            var files = showFilesForOpening(h);
            openDocumentLeaf(files, "queue-00.txt");
            var heldAlias = reader.holdNext();
            first.release.countDown();
            heldAlias.awaitStart();
            await(() ->
                    fx(() ->
                            activeDocumentIs(h.stage(), "queue-00.txt", "Consultation")
                                    && h.stage().getScene().getFocusOwner()
                                            == activeDocumentEditor(h.stage())));
            assertEquals(
                    List.of(
                            new ProjectSourceReader.FileEntry("queue-00.txt"),
                            new ProjectSourceReader.SolutionSource("admitted-source")),
                    reader.requests);
            fx(() -> {
                closeActiveDocument(h.stage());
                return null;
            });
            openDocumentLeaf(files, "queue-02.txt");
            heldAlias.release.countDown();
            await(() ->
                    fx(() ->
                            activeDocumentIs(h.stage(), "queue-02.txt", "Consultation")
                                    && openDocumentTabs(h.stage()).getTabs().size() == 2));
            fx(() -> {
                assertEquals(
                        List.of("queue-01.txt", "queue-02.txt"),
                        openDocumentTabs(h.stage()).getTabs().stream().map(Tab::getText).toList());
                assertEquals(
                        new CodeDocumentsState(
                                List.of(
                                        savedActive,
                                        new CodeDocumentRef(
                                                CodeDocumentRef.Kind.FILE, "queue-02.txt")),
                                new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-02.txt")),
                        h.window().projectSession().projectLocalStudioState().codeDocumentsState());
                return null;
            });
            assertEquals(
                    List.of(
                            new ProjectSourceReader.FileEntry("queue-00.txt"),
                            new ProjectSourceReader.SolutionSource("admitted-source"),
                            new ProjectSourceReader.FileEntry("queue-02.txt"),
                            new ProjectSourceReader.FileEntry("queue-01.txt")),
                    reader.requests);
        }
    }

    @Test
    void codeRestoresPinFromEquivalentSavedAlias() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader)) {
            var h = fixture.harness();
            var states = new ProjectLocalStudioStateStore(new ObjectMapper());
            var file = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-00.txt");
            var alias = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, "admitted-source");
            var local = states.load(fixture.first());
            states.save(
                    fixture.first(),
                    local.withCodeDocumentsState(
                            new CodeDocumentsState(List.of(file, alias), alias, List.of(alias))));

            openCode(h, fixture.first());
            var expected = new CodeDocumentsState(List.of(file), file, List.of(file));
            await(() ->
                    fx(() ->
                            expected.equals(
                                    h.window()
                                            .projectSession()
                                            .projectLocalStudioState()
                                            .codeDocumentsState())));
            fx(() -> {
                assertEquals(List.of("queue-00.txt"), documentTabNames(h.stage()));
                assertTrue(
                        documentTab(h.stage(), "queue-00.txt")
                                .getGraphic()
                                .lookup(".code-document-pin")
                                .isVisible());
                return null;
            });
            assertEquals(
                    List.of(
                            new ProjectSourceReader.FileEntry("queue-00.txt"),
                            new ProjectSourceReader.SolutionSource("admitted-source")),
                    reader.requests);
            closeProject(h);
            assertEquals(expected, states.load(fixture.first()).codeDocumentsState());
        }
    }

    @Test
    void codeSourcePumpBoundsPendingReadsAndDropsResultsFromAClosedProject() throws Exception {
        var reader = new ControlledSourceReader();
        try (var fixture = new StudioSourcePumpSupport(temporary).sourcePumpFixture(reader)) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var files = showFilesForOpening(h);
            var retired = reader.holdNext();
            openDocumentLeaf(files, "queue-00.txt");
            retired.awaitStart();
            for (int i = 1; i <= 8; i++) {
                openDocumentLeaf(files, "queue-0" + i + ".txt");
                assertTrue(fx(() -> documentNoticeContains(h.stage(), "Opening document")));
            }
            openDocumentLeaf(files, "queue-09.txt");
            assertTrue(fx(() -> documentNoticeContains(h.stage(), "opening queue is full")));
            assertEquals(1, reader.requests.size());
            var oldCanvas = fx(() -> h.stage().getScene().lookup("#code-canvas"));
            closeProject(h);
            assertTrue(retired.cancelled.get().getAsBoolean());

            openCode(h, fixture.second());
            var current = showFilesForOpening(h);
            openDocumentLeaf(current, "second.txt");
            await(() -> fx(() -> activeDocumentIs(h.stage(), "second.txt", "Consultation")));
            retired.release.countDown();
            assertTrue(retired.completionPosted.await(10, TimeUnit.SECONDS));
            fx(() -> {
                assertTrue(activeDocumentIs(h.stage(), "second.txt", "Consultation"));
                assertEquals(1, openDocumentTabs(h.stage()).getTabs().size());
                assertNull(oldCanvas.lookup("#code-document-tabs"));
                return null;
            });
            closeProject(h);
            assertEquals(
                    List.of(
                            new ProjectSourceReader.FileEntry("queue-00.txt"),
                            new ProjectSourceReader.FileEntry("second.txt")),
                    reader.requests);
        }
    }

    @Test
    void codeRevealWaitsForLazyFilesAndYieldsWhenUserChangesNavigator() throws Exception {
        var reader = new ControlledSourceReader();
        var scanStarted = new CountDownLatch(1);
        var releaseScan = new CountDownLatch(1);
        try (var fixture =
                new StudioSourcePumpSupport(temporary)
                        .sourcePumpFixture(
                                reader,
                                ref ->
                                        cancelled -> {
                                            scanStarted.countDown();
                                            try {
                                                assertTrue(releaseScan.await(10, TimeUnit.SECONDS));
                                            } catch (InterruptedException interrupted) {
                                                Thread.currentThread().interrupt();
                                                throw new AssertionError(interrupted);
                                            }
                                            return new ProjectFileTree(ref.rootPath())
                                                    .scan(cancelled);
                                        })) {
            try {
                var h = fixture.harness();
                var states = new ProjectLocalStudioStateStore(new ObjectMapper());
                var ref = fixture.first();
                var target = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "queue-01.txt");
                states.save(
                        ref,
                        states.load(ref)
                                .withCodeDocumentsState(
                                        new CodeDocumentsState(List.of(target), target)));
                openCode(h, ref);
                var solution = awaitDocumentTree(h, "code-sources-tree", "solution");
                await(() -> fx(() -> activeDocumentIs(h.stage(), "queue-01.txt", "Consultation")));
                var editor =
                        fx(() -> {
                            var active = activeDocumentEditor(h.stage());
                            selectEditorRange(active, 1, 5);
                            return active;
                        });

                fire(h.stage(), "code-reveal-source");
                assertTrue(scanStarted.await(10, TimeUnit.SECONDS));
                var filesRefresh = fx(() -> h.stage().getScene().lookup("#code-files-refresh"));
                assertTrue(fx(filesRefresh::isDisabled));
                fire(h.stage(), "code-show-solution");
                var selected = selectDocumentLeaf(solution, "queue-00.txt");
                releaseScan.countDown();
                await(() -> fx(() -> !filesRefresh.isDisabled()));
                fx(() -> {
                    assertSame(solution, h.stage().getScene().getFocusOwner());
                    assertSame(
                            selected.getTreeItem(), solution.getSelectionModel().getSelectedItem());
                    assertTrue(
                            ((ToggleButton) h.stage().getScene().lookup("#code-show-solution"))
                                    .isSelected());
                    assertSame(editor, activeDocumentEditor(h.stage()));
                    return null;
                });

                fire(h.stage(), "code-reveal-source");
                var files = awaitDocumentTree(h, "code-sources-tree", "files");
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 1, false);
                assertEquals(
                        List.of(new ProjectSourceReader.FileEntry("queue-01.txt")),
                        reader.requests);

                var heldOpen = reader.holdNext();
                openDocumentLeaf(files, "queue-02.txt");
                heldOpen.awaitStart();
                fire(h.stage(), "code-reveal-source");
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 1, false);
                heldOpen.release.countDown();
                await(() -> fx(() -> openDocumentTabs(h.stage()).getTabs().size() == 2));
                assertSourceRevealed(h, files, "queue-01.txt", editor, 5, 1, 2, false);

                Files.delete(ref.rootPath().resolve("queue-01.txt"));
                fire(h.stage(), "code-files-refresh");
                await(() -> fx(() -> !filesRefresh.isDisabled()));
                fire(h.stage(), "code-reveal-source");
                fx(() -> {
                    assertTrue(documentNoticeContains(h.stage(), "could not locate this source"));
                    assertSame(editor, activeDocumentEditor(h.stage()));
                    assertEquals(5, editorCall(editor, "getCaretPosition"));
                    assertEquals(2, openDocumentTabs(h.stage()).getTabs().size());
                    return null;
                });
                assertEquals(
                        List.of(
                                new ProjectSourceReader.FileEntry("queue-01.txt"),
                                new ProjectSourceReader.FileEntry("queue-02.txt")),
                        reader.requests);
            } finally {
                releaseScan.countDown();
            }
        }
    }
}
