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

        var workArea = workArea("arenas-work-area");
        inspector = new GameObjectInspector(context, dialogContext, worker, report, false);
        project.glyphBanks().ifPresent(inspector::glyphBanks);
        hierarchy =
                new ArenaHierarchy(
                        context, dialogContext, project, worker, report, inspector, openPrefab);
        var split =
                new ProjectSplit(
                        context,
                        project,
                        worker,
                        report,
                        ProjectLocalStudioState::arenaLayout,
                        ProjectLocalStudioState::withArenaLayout,
                        workArea,
                        panel(context, "arenas.hierarchy", hierarchy, hierarchy.commands()),
                        panel(context, "arenas.inspector", inspector, null));
        setContent(split);
        selectedProperty()
                .addListener((obs, before, selected) -> {
                    if (selected) {
                        split.restore();
                        hierarchy.discover();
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
