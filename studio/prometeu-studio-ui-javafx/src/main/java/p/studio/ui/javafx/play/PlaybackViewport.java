package p.studio.ui.javafx.play;

import java.util.*;
import java.util.function.Supplier;
import javafx.animation.AnimationTimer;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import p.studio.api.execution.*;

/** Adaptable presentation surface. Reception never waits for the JavaFX pulse. */
public final class PlaybackViewport extends BorderPane implements AutoCloseable {
    private final javafx.beans.property.ReadOnlyObjectWrapper<GameplayTimingSummary> timing =
            new javafx.beans.property.ReadOnlyObjectWrapper<>();

    public javafx.beans.property.ReadOnlyObjectProperty<GameplayTimingSummary>
            gameplayTimingProperty() {
        return timing.getReadOnlyProperty();
    }

    private final javafx.scene.control.Label spriteDiagnostics = new javafx.scene.control.Label();
    private final ImageView image = new ImageView();
    private final StackPane surface = new StackPane(image);
    private final ScrollPane scroll = new ScrollPane(surface);
    private final ReadOnlyDoubleWrapper scale = new ReadOnlyDoubleWrapper(0);
    private final Supplier<ExecutionController> controller;
    private final Supplier<ExecutionState> state;
    private final EnumSet<KeyCode> pressed = EnumSet.noneOf(KeyCode.class);
    private final AnimationTimer timer;
    private WritableImage writable;
    private int width = 0, height = 0, touchX = -1, touchY = -1;
    private boolean manual;
    private double requestedScale = 1;
    private boolean touching;
    private long painted, lastFrame;
    private final long[] latencies = new long[2048];
    private int latencyCount;

    public PlaybackViewport(
            Supplier<ExecutionController> controller, Supplier<ExecutionState> state) {
        this.controller = controller;
        this.state = state;
        setId("play-viewport");
        image.setId("game-image");
        image.setSmooth(false);
        image.setPreserveRatio(false);
        surface.setId("game-surface");
        surface.setFocusTraversable(true);
        surface.setStyle("-fx-background-color: #080a0a;");
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setMinSize(0, 0);
        setCenter(scroll);
        setMinSize(0, 0);
        spriteDiagnostics.setId("sprite-diagnostics");
        spriteDiagnostics.setVisible(false);
        spriteDiagnostics.setManaged(false);
        setBottom(spriteDiagnostics);
        scroll.viewportBoundsProperty().addListener((o, a, b) -> resizeImage());
        resizeImage();
        surface.addEventFilter(KeyEvent.KEY_PRESSED, e -> key(e, true));
        surface.addEventFilter(KeyEvent.KEY_RELEASED, e -> key(e, false));
        surface.focusedProperty()
                .addListener((o, a, b) -> {
                    if (!b) neutralize();
                });
        image.setOnMousePressed(e -> {
            surface.requestFocus();
            touch(e, true);
        });
        image.setOnMouseDragged(e -> touch(e, true));
        image.setOnMouseExited(e -> {
            if (touching) {
                touching = false;
                touchX = touchY = -1;
                send();
            }
        });
        surface.addEventFilter(
                MouseEvent.MOUSE_RELEASED,
                e -> {
                    if (e.getButton() == MouseButton.PRIMARY) touch(e, false);
                });
        timer =
                new AnimationTimer() {
                    @Override
                    public void handle(long now) {
                        paint();
                    }
                };
        timer.start();
    }

    public ReadOnlyDoubleProperty scaleProperty() {
        return scale.getReadOnlyProperty();
    }

    public double scale() {
        return scale.get();
    }

    public boolean manual() {
        return manual;
    }

    public void setManual(boolean value) {
        if (value && !manual)
            requestedScale = Math.max(.25, Math.min(4, scale.get() > 0 ? scale.get() : 1));
        manual = value;
        resizeImage();
    }

    public void setScale(double value) {
        if (!Double.isFinite(value) || value < .25 || value > 4)
            throw new IllegalArgumentException("Scale must be between 25% and 400%");
        requestedScale = value;
        resizeImage();
    }

    private void resizeImage() {
        scroll.setHbarPolicy(
                manual ? ScrollPane.ScrollBarPolicy.AS_NEEDED : ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(
                manual ? ScrollPane.ScrollBarPolicy.AS_NEEDED : ScrollPane.ScrollBarPolicy.NEVER);
        double factor =
                manual
                        ? requestedScale
                        : ViewportTransform.fit(
                                width,
                                height,
                                scroll.getViewportBounds().getWidth(),
                                scroll.getViewportBounds().getHeight());
        if (width <= 0 || height <= 0 || factor <= 0) return;
        image.setFitWidth(width * factor);
        image.setFitHeight(height * factor);
        surface.setMinSize(manual ? width * factor : 0, manual ? height * factor : 0);
        surface.setPrefSize(manual ? width * factor : 0, manual ? height * factor : 0);
        scale.set(factor);
    }

    private void paint() {
        var current = state.get();
        boolean active =
                current == ExecutionState.RUNNING
                        || current == ExecutionState.PAUSED
                        || current == ExecutionState.PAUSING
                        || current == ExecutionState.RESUMING;
        if (!active) {
            timing.set(null);
            spriteDiagnostics.setVisible(false);
            spriteDiagnostics.setManaged(false);
        }
        ExecutionController c = controller.get();
        if (c == null) {
            timing.set(null);
            return;
        }
        if (active) timing.set(c.gameplayTimingSummary());
        try (ExecutionFrame frame = c.acquireLatestFrame()) {
            if (frame == null) return;
            if (writable == null || width != frame.width() || height != frame.height()) {
                width = frame.width();
                height = frame.height();
                writable = new WritableImage(width, height);
                image.setImage(writable);
                resizeImage();
            }
            writable.getPixelWriter()
                    .setPixels(
                            0,
                            0,
                            width,
                            height,
                            PixelFormat.getByteBgraPreInstance(),
                            frame.pixels(),
                            width * 4);
            var sprites = frame.spriteMetrics();
            spriteDiagnostics.setVisible(sprites != null);
            spriteDiagnostics.setManaged(sprites != null);
            if (sprites != null)
                spriteDiagnostics.setText(
                        "Sprites: "
                                + sprites.submitted()
                                + " submitted · "
                                + sprites.invalid()
                                + " invalid · "
                                + sprites.candidateOverflow()
                                + " rejected · "
                                + sprites.culled()
                                + " culled · "
                                + sprites.visible()
                                + " visible · "
                                + sprites.admitted()
                                + " admitted · "
                                + sprites.visibleOverflow()
                                + " overflow");
            lastFrame = frame.frameId();
            painted++;
            latencies[latencyCount++ % latencies.length] =
                    System.nanoTime() - frame.receivedAtNanos();
        }
    }

    private void key(KeyEvent event, boolean down) {
        if (bit(event.getCode()) < 0) return;
        if (event.isControlDown() || event.isMetaDown() || event.isAltDown()) {
            neutralize();
            return;
        }
        if (down && state.get() != ExecutionState.RUNNING) return;
        if (down) pressed.add(event.getCode());
        else pressed.remove(event.getCode());
        send();
        event.consume();
    }

    private static int bit(KeyCode code) {
        return switch (code) {
            case UP -> 0;
            case DOWN -> 1;
            case LEFT -> 2;
            case RIGHT -> 3;
            case A -> 4;
            case D -> 5;
            case W -> 6;
            case S -> 7;
            case Q -> 8;
            case E -> 9;
            case Z -> 10;
            case SHIFT -> 11;
            default -> -1;
        };
    }

    private void touch(MouseEvent event, boolean down) {
        if (down && !event.isPrimaryButtonDown()) return;
        // After leaving the image, dragging back with the button held cannot recapture.
        if (down && !touching && event.getEventType() != MouseEvent.MOUSE_PRESSED) return;
        var p = image.sceneToLocal(event.getSceneX(), event.getSceneY());
        var bounds = image.getBoundsInLocal();
        int x = ViewportTransform.coordinate(p.getX() - bounds.getMinX(), bounds.getWidth(), width);
        int y =
                ViewportTransform.coordinate(
                        p.getY() - bounds.getMinY(), bounds.getHeight(), height);
        touching =
                down
                        && state.get() == ExecutionState.RUNNING
                        && x >= 0
                        && y >= 0
                        && x < width
                        && y < height;
        touchX = touching ? x : -1;
        touchY = touching ? y : -1;
        send();
        event.consume();
    }

    private void send() {
        ExecutionController c = controller.get();
        if (c == null) return;
        int mask = 0;
        for (KeyCode key : pressed) mask |= 1 << bit(key);
        if (touching) mask |= 1 << 12;
        c.input(new ExecutionInput(mask, touchX, touchY));
    }

    public void neutralize() {
        pressed.clear();
        touching = false;
        touchX = touchY = -1;
        send();
    }

    public void focusGame() {
        surface.requestFocus();
    }

    public long paintedFrames() {
        return painted;
    }

    public long lastFrameId() {
        return lastFrame;
    }

    public double latencyP95Millis() {
        int n = Math.min(latencyCount, latencies.length);
        if (n == 0) return 0;
        long[] sample = Arrays.copyOf(latencies, n);
        Arrays.sort(sample);
        return sample[(int) Math.ceil(n * .95) - 1] / 1_000_000.0;
    }

    @Override
    public void close() {
        timer.stop();
        neutralize();
        image.setImage(null);
        writable = null;
    }
}
