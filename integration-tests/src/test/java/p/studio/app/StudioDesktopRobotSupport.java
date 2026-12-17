package p.studio.app;

import javafx.stage.Stage;
import javafx.scene.input.MouseButton;
import javafx.application.Platform;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

final class StudioDesktopRobotSupport {
    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
    static void focus(Stage stage)throws Exception{fx(()->{stage.setIconified(false);stage.toFront();stage.requestFocus();
        var header=stage.getScene().lookup("#studio-header");var bounds=header.getBoundsInLocal();
        var point=header.localToScreen(bounds.getCenterX(),bounds.getCenterY());
        var robot=new javafx.scene.robot.Robot();robot.mouseMove(point);robot.mouseClick(MouseButton.PRIMARY);return null;});Thread.sleep(150);}
    static void dragDivider(javafx.geometry.Point2D start, javafx.geometry.Point2D end)throws Exception{
        // Drain the initial MOUSE_MOVED before pressing; a late move ends JavaFX's drag capture.
        var robot=fx(javafx.scene.robot.Robot::new);fx(()->{robot.mouseMove(start);return null;});Thread.sleep(150);
        fx(()->{robot.mousePress(MouseButton.PRIMARY);return null;});
        try{Thread.sleep(80);for(int i=1;i<=24;i++){
            double t=i/24.;fx(()->{robot.mouseMove(start.getX()+(end.getX()-start.getX())*t,start.getY()+(end.getY()-start.getY())*t);return null;});Thread.sleep(15);
        }}finally{fx(()->{robot.mouseRelease(MouseButton.PRIMARY);return null;});}
        Thread.sleep(150);
    }
}
