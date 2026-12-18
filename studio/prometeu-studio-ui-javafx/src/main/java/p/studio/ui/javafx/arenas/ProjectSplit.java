package p.studio.ui.javafx.arenas;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.input.MouseEvent;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.ArenaLayout;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class ProjectSplit extends SplitPane {
    private final ProjectSession project;
    private final Function<ProjectLocalStudioState, ArenaLayout> readLayout;
    private ArenaLayout preferred = ArenaLayout.DEFAULT;
    private boolean restored;
    private boolean dragging;
    private double layoutWidth = -1;

    ProjectSplit(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report,
            Function<ProjectLocalStudioState, ArenaLayout> readLayout,
            BiFunction<ProjectLocalStudioState, ArenaLayout, ProjectLocalStudioState> writeLayout,
            Node... items) {
        super(items);
        this.project = project;
        this.readLayout = readLayout;
        getStyleClass().add("studio-workspace-split");
        addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                event -> {
                    var node = event.getTarget() instanceof Node target ? target : null;
                    while (node != null
                            && !(node instanceof SplitPane)
                            && !node.getStyleClass().contains("split-pane-divider"))
                        node = node.getParent();
                    if (node == null || node instanceof SplitPane) return;
                    do {
                        node = node.getParent();
                    } while (node != null && !(node instanceof SplitPane));
                    dragging = node == this;
                });
        addEventFilter(
                MouseEvent.MOUSE_RELEASED,
                event -> {
                    if (!dragging) return;
                    dragging = false;
                    var positions = getDividerPositions();
                    preferred = new ArenaLayout(positions[0], positions[1]);
                    project.replaceProjectLocalStudioState(
                            writeLayout.apply(project.projectLocalStudioState(), preferred));
                    CompletableFuture.runAsync(project::saveProjectLocalStudioState, worker)
                            .whenCompleteAsync(
                                    (unused, failure) -> {
                                        if (failure != null && !context.isClosed())
                                            report.accept(failure);
                                    },
                                    Platform::runLater);
                });
    }

    void restore() {
        if (restored) return;
        restored = true;
        preferred = readLayout.apply(project.projectLocalStudioState());
        setDividerPositions(preferred.firstDivider(), preferred.secondDivider());
        layoutWidth = -1;
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        if (getWidth() > 0 && getWidth() != layoutWidth) {
            layoutWidth = getWidth();
            setDividerPositions(preferred.firstDivider(), preferred.secondDivider());
        }
        super.layoutChildren();
    }
}
