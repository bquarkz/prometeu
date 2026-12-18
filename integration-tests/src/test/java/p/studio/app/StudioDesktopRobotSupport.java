package p.studio.app;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.input.MouseButton;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;

final class StudioDesktopRobotSupport {
    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    static void focus(Stage stage) throws Exception {
        fx(() -> {
            stage.setIconified(false);
            stage.toFront();
            stage.requestFocus();
            var header = stage.getScene().lookup("#studio-header");
            var bounds = header.getBoundsInLocal();
            var point = header.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            var robot = new Robot();
            robot.mouseMove(point);
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        Thread.sleep(150);
    }

    static void dragDivider(Point2D start, Point2D end) throws Exception {
        // Drain the initial MOUSE_MOVED before pressing; a late move ends JavaFX's drag capture.
        var robot = fx(Robot::new);
        fx(() -> {
            robot.mouseMove(start);
            return null;
        });
        Thread.sleep(150);
        fx(() -> {
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        try {
            Thread.sleep(80);
            for (int i = 1; i <= 24; i++) {
                double t = i / 24.;
                fx(() -> {
                    robot.mouseMove(
                            start.getX() + (end.getX() - start.getX()) * t,
                            start.getY() + (end.getY() - start.getY()) * t);
                    return null;
                });
                Thread.sleep(15);
            }
        } finally {
            fx(() -> {
                robot.mouseRelease(MouseButton.PRIMARY);
                return null;
            });
        }
        Thread.sleep(150);
    }
}
