package p.studio.ui.javafx.code;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import javafx.animation.PauseTransition;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.stage.Popup;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;

/** Hover gestures and a selectable, plain-text popup for one editor. */
public final class EditorHoverPopup implements AutoCloseable {
    private final CodeArea area;
    private final BiConsumer<Integer, Boolean> request;
    private final Runnable invalidated;
    private final PauseTransition delay = new PauseTransition(Duration.millis(600));
    private final PauseTransition exitDelay = new PauseTransition(Duration.millis(250));
    private final Popup popup = new Popup();
    private final ScrollPane content = new ScrollPane();
    private Function<String, Node> renderer = text -> new javafx.scene.control.Label(text);
    private int offset = -1;
    private double screenX;
    private double screenY;
    private final EventHandler<MouseEvent> moved = this::moved;
    private final EventHandler<MouseEvent> exited =
            event -> {
                delay.stop();
                exitDelay.playFromStart();
            };
    private final EventHandler<KeyEvent> key = this::key;

    public EditorHoverPopup(
            CodeArea area, BiConsumer<Integer, Boolean> request, Runnable invalidated) {
        this.area = Objects.requireNonNull(area);
        this.request = Objects.requireNonNull(request);
        this.invalidated = Objects.requireNonNull(invalidated);
        content.setId("editor-hover");
        content.setFitToWidth(true);
        content.setPrefSize(460, 180);

        popup.getContent().add(content);
        content.setOnMouseEntered(event -> exitDelay.stop());
        content.setOnMouseExited(event -> exitDelay.playFromStart());
        exitDelay.setOnFinished(event -> cancel());
        popup.setAutoHide(true);
        popup.setOnHidden(event -> invalidated.run());
        popup.setHideOnEscape(true);
        delay.setOnFinished(event -> {
            if (offset >= 0) request.accept(offset, false);
        });
        area.addEventHandler(MouseEvent.MOUSE_MOVED, moved);
        area.addEventHandler(MouseEvent.MOUSE_EXITED, exited);
        area.addEventFilter(KeyEvent.KEY_PRESSED, key);
    }

    private void moved(MouseEvent event) {
        if (popup.isShowing()) {
            // Keep the popup open while the pointer crosses the gap to its actual window.
            double x = event.getScreenX();
            double y = event.getScreenY();
            double left = Math.min(screenX, popup.getX()) - 8;
            double right = Math.max(screenX, popup.getX() + popup.getWidth()) + 8;
            double top = Math.min(screenY - 16, popup.getY()) - 8;
            double bottom = Math.max(screenY - 16, popup.getY() + popup.getHeight()) + 8;
            if (x >= left && x <= right && y >= top && y <= bottom) {
                exitDelay.stop();
                return;
            }
        }
        var hit = area.hit(event.getX(), event.getY()).getCharacterIndex();
        int next = hit.isPresent() && hit.getAsInt() < area.getLength() ? hit.getAsInt() : -1;
        if (next == offset) return;
        cancel();
        offset = next;
        screenX = event.getScreenX();
        screenY = event.getScreenY() + 16;
        if (offset >= 0) delay.playFromStart();
    }

    private void key(KeyEvent event) {
        if (event.getCode() == KeyCode.ESCAPE) {
            cancel();
            return;
        }
        if (event.getCode() == KeyCode.F1) {
            cancel();
            offset = area.getCaretPosition();
            var bounds = area.localToScreen(area.getBoundsInLocal());
            if (bounds != null) {
                screenX = bounds.getMinX() + 20;
                screenY = bounds.getMinY() + 30;
            }
            request.accept(offset, true);
            event.consume();
        }
    }

    public ScrollPane content() {
        return content;
    }

    public void accessibleText(String text) {
        content.setAccessibleText(text);
    }

    public void renderer(Function<String, Node> renderer) {
        this.renderer = Objects.requireNonNull(renderer);
    }

    boolean isShowing() {
        return popup.isShowing();
    }

    public void show(String text) {
        if (area.getScene() == null || area.getScene().getWindow() == null) return;
        content.setAccessibleHelp(text);
        content.setContent(renderer.apply(text));
        if (!popup.isShowing()) popup.show(area, screenX, screenY);
    }

    public void cancel() {
        delay.stop();
        exitDelay.stop();
        popup.hide();
        offset = -1;
        invalidated.run();
    }

    @Override
    public void close() {
        cancel();
        area.removeEventHandler(MouseEvent.MOUSE_MOVED, moved);
        area.removeEventHandler(MouseEvent.MOUSE_EXITED, exited);
        area.removeEventFilter(KeyEvent.KEY_PRESSED, key);
    }
}
