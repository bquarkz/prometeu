package p.studio.ui.javafx.window;

import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.beans.value.ChangeListener;
import javafx.stage.*;
import javafx.util.Duration;
import p.studio.api.preferences.WindowGeometry;

/** FX snapshot and worker persistence. Width/height always describe the normal window. */
final class WindowGeometryBinding implements AutoCloseable {
    private final Stage stage;
    private final Executor worker;
    private final Consumer<WindowGeometry> save;
    private final Consumer<Throwable> failure;
    private final PauseTransition settle = new PauseTransition(Duration.millis(220));
    private final PauseTransition activation = new PauseTransition(Duration.millis(250));
    private WindowGeometry normal;
    private boolean restoring, closed, restoreNormal;
    private javafx.event.EventHandler<WindowEvent> shown;
    private final ChangeListener<Number> geometryListener = (o, a, b) -> changed();
    private final ChangeListener<Boolean> maximizeListener =
            (o, a, b) -> {
                if (!restoring) restoreNormal = !b;
                changed();
            };

    WindowGeometryBinding(
            Stage stage,
            WindowGeometry saved,
            double defaultWidth,
            double defaultHeight,
            Executor worker,
            Consumer<WindowGeometry> save,
            Consumer<Throwable> failure) {
        this.stage = stage;
        this.worker = worker;
        this.save = save;
        this.failure = failure;
        normal =
                WindowPlacement.fit(
                        saved,
                        Screen.getScreens().stream().map(Screen::getVisualBounds).toList(),
                        stage.getMinWidth(),
                        stage.getMinHeight(),
                        defaultWidth,
                        defaultHeight);
        restoring = true;
        stage.setMaximized(false);
        var screen =
                Screen.getScreens().stream()
                        .filter(s -> s.getVisualBounds().contains(normal.x(), normal.y()))
                        .findFirst()
                        .orElse(Screen.getPrimary());
        stage.setMinWidth(Math.min(stage.getMinWidth(), screen.getVisualBounds().getWidth()));
        stage.setMinHeight(Math.min(stage.getMinHeight(), screen.getVisualBounds().getHeight()));
        applyNormal();
        stage.setMaximized(normal.maximized());
        stage.xProperty().addListener(geometryListener);
        stage.yProperty().addListener(geometryListener);
        stage.widthProperty().addListener(geometryListener);
        stage.heightProperty().addListener(geometryListener);
        stage.maximizedProperty().addListener(maximizeListener);
        settle.setOnFinished(e -> {
            if (restoreNormal && !stage.isMaximized()) {
                restoring = true;
                applyNormal();
                restoring = false;
                restoreNormal = false;
            }
            snapshot();
        });
        // Native show/geometry notifications can briefly report an unmaximized window.
        // Do not treat those acknowledgements as a user request to restore normal bounds.
        activation.setOnFinished(e -> {
            if (!closed) {
                restoring = false;
                snapshot();
            }
        });
        if (stage.isShowing()) activation.play();
        else {
            shown =
                    new javafx.event.EventHandler<WindowEvent>() {
                        @Override
                        public void handle(WindowEvent event) {
                            stage.removeEventHandler(WindowEvent.WINDOW_SHOWN, this);
                            if (normal.maximized()) stage.setMaximized(true);
                            activation.play();
                        }
                    };
            stage.addEventHandler(WindowEvent.WINDOW_SHOWN, shown);
        }
    }

    private void applyNormal() {
        stage.setX(normal.x());
        stage.setY(normal.y());
        stage.setWidth(normal.width());
        stage.setHeight(normal.height());
    }

    private void changed() {
        if (!closed && !restoring && stage.isShowing()) settle.playFromStart();
    }

    private void snapshot() {
        if (restoring || !stage.isShowing() || stage.isIconified()) return;
        if (!stage.isMaximized())
            normal =
                    new WindowGeometry(
                            stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight(), false);
        var value =
                new WindowGeometry(
                        normal.x(),
                        normal.y(),
                        normal.width(),
                        normal.height(),
                        stage.isMaximized());
        try {
            worker.execute(() -> {
                try {
                    save.accept(value);
                } catch (RuntimeException error) {
                    failure.accept(error);
                }
            });
        } catch (RuntimeException error) {
            failure.accept(error);
        }
    }

    void flush() {
        settle.stop();
        if (restoreNormal && !stage.isMaximized()) {
            restoring = true;
            applyNormal();
            restoring = false;
            restoreNormal = false;
        }
        if (restoring && normal.maximized()) {
            var value = normal;
            try {
                worker.execute(() -> {
                    try {
                        save.accept(value);
                    } catch (RuntimeException error) {
                        failure.accept(error);
                    }
                });
            } catch (RuntimeException error) {
                failure.accept(error);
            }
        } else {
            restoring = false;
            snapshot();
        }
    }

    @Override
    public void close() {
        if (closed) return;
        flush();
        closed = true;
        activation.stop();
        if (shown != null) stage.removeEventHandler(WindowEvent.WINDOW_SHOWN, shown);
        stage.xProperty().removeListener(geometryListener);
        stage.yProperty().removeListener(geometryListener);
        stage.widthProperty().removeListener(geometryListener);
        stage.heightProperty().removeListener(geometryListener);
        stage.maximizedProperty().removeListener(maximizeListener);
    }
}
