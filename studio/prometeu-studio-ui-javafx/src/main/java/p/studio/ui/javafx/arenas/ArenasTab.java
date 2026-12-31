package p.studio.ui.javafx.arenas;

import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Tab;
import javafx.scene.layout.*;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.StudioText;

public final class ArenasTab extends Tab {
    private final ArenaHierarchy hierarchy;
    private final GameObjectInspector inspector;

    public ArenasTab(
            AppearanceContext context,
            Supplier<AppearanceContext> dialogContext,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report,
            Consumer<p.studio.api.project.EditorScene.PrefabLink> openPrefab) {
        setId("arenas-tab");
        setClosable(false);
        context.observe(() -> setText(context.text("arenas.title")));

        var workArea = new SceneViewPanel(context, project, worker, report);
        inspector = new GameObjectInspector(context, dialogContext, worker, report, false);
        project.glyphBanks().ifPresent(inspector::glyphBanks);
        hierarchy =
                new ArenaHierarchy(
                        context, dialogContext, project, worker, report, inspector, openPrefab);
        inspector.onDraftCleared(hierarchy::refreshPendingSources);
        hierarchy.sceneView(workArea);
        project.documents()
                .ifPresent(documents -> {
                    documents.setSceneOperationBarrier(() ->
                            workArea.pendingFill()
                                    .thenCompose(ignored -> hierarchy.pendingWrite()));
                    context.onClose(() ->
                            documents.setSceneOperationBarrier(() ->
                                    java.util.concurrent.CompletableFuture.completedFuture(null)));
                });
        workArea.onRowsChanged(hierarchy::sceneViewChanged);
        workArea.onSelection(hierarchy::selectFromSceneView);
        workArea.onMove(hierarchy::moveFromSceneView);
        workArea.onHistory(hierarchy::history);
        workArea.disableProperty().bind(hierarchy.writingProperty());
        var authoring = new AuthoringLog(context, project, worker, report, false, workArea);
        hierarchy.onDiagnosticBlocked(authoring::draft);
        workArea.onDiagnostics(authoring::setScenes, authoring::updating, authoring::unavailable);
        authoring.onRefresh(workArea::reload);
        authoring.onNavigate(issue -> {
            if (inspector.hasPendingEdits()) {
                authoring.draft();
                return;
            }
            hierarchy.selectDiagnostic(issue);
        });
        authoring.onOpenSource(issue -> {
            if (inspector.hasPendingEdits()) {
                authoring.draft();
                return;
            }
            if (issue.prefab() != null) openPrefab.accept(issue.prefab());
        });
        var split =
                new ProjectSplit(
                        context,
                        project,
                        worker,
                        report,
                        ProjectLocalStudioState::arenaLayout,
                        ProjectLocalStudioState::withArenaLayout,
                        authoring,
                        panel(context, "arenas.hierarchy", hierarchy, hierarchy.commands()),
                        panel(context, "arenas.inspector", inspector, null));
        setContent(split);
        split.addEventFilter(
                javafx.scene.input.KeyEvent.KEY_PRESSED,
                event -> {
                    if (!event.isShortcutDown()) return;
                    if (event.getCode() == javafx.scene.input.KeyCode.S) {
                        workArea.saveScenes();
                        event.consume();
                    } else if (event.getTarget() instanceof javafx.scene.control.TextInputControl) {
                        return;
                    } else if (event.getCode() == javafx.scene.input.KeyCode.Z) {
                        hierarchy.history(event.isShiftDown());
                        event.consume();
                    } else if (event.getCode() == javafx.scene.input.KeyCode.Y) {
                        hierarchy.history(true);
                        event.consume();
                    }
                });
        selectedProperty()
                .addListener((obs, before, selected) -> {
                    if (selected) {
                        split.restore();
                        hierarchy.discover();
                        workArea.reload();
                        workArea.reload();
                    }
                });
    }

    public void onOpenBehaviourSource(java.util.function.BiConsumer<String, String> open) {
        inspector.onOpenBehaviourSource(open);
    }

    public void refreshInstances() {
        hierarchy.refreshInstances();
    }

    static Region workArea(String id) {
        var area = new Region();
        area.setId(id);
        area.getStyleClass().add("arena-work-area");
        area.setMinWidth(64);
        return area;
    }

    static VBox panel(AppearanceContext context, String key, Region body, Node menu) {
        var title = new StudioText(context, key);
        title.getStyleClass().add("studio-arenas-panel-title");
        title.setWrapText(false);
        title.setMinWidth(Region.USE_PREF_SIZE);
        var head = new HBox(title);
        head.setAlignment(Pos.CENTER_LEFT);
        head.getStyleClass().add("arena-panel-head");
        if (menu != null) {
            var space = new Region();
            HBox.setHgrow(space, Priority.ALWAYS);
            head.getChildren().addAll(space, menu);
        }
        var panel = new VBox(head, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        panel.getStyleClass().add("studio-arenas-panel");
        return panel;
    }
}
