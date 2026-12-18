package p.studio.ui.javafx.assets;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.shape.*;
import p.studio.api.assets.WavLibrary;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

final class WavPlayer extends BorderPane {
    private final WaveView wave = new WaveView();
    private final Button listen = new Button();
    private final ToggleButton loop = new ToggleButton();
    private final Slider seek = new Slider();
    private final Label time = new Label();
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final AppearanceContext context;
    private final javafx.scene.Node playIcon, pauseIcon;
    private final AnimationTimer clock =
            new AnimationTimer() {
                @Override
                public void handle(long now) {
                    if (scrubbing || audition == null) return;
                    try {
                        int frame = audition.frame();
                        if (!audition.running()) {
                            release();
                            position(wave.data.frames());
                        } else position(frame);
                    } catch (RuntimeException error) {
                        stop();
                        report.accept(error);
                    }
                }
            };
    private WavLibrary.Audition audition;
    private Supplier<WavLibrary.Audition> open;
    private long generation;
    private boolean playing, updating, scrubbing;
    private String duration;

    WavPlayer(AppearanceContext context, Executor worker, Consumer<Throwable> report) {
        this.context = context;
        this.worker = worker;
        this.report = report;
        playIcon = CodeIcon.PLAY.graphic(context);
        pauseIcon = CodeIcon.PAUSE.graphic(context);
        listen.setId("assets-wav-listen");
        listen.getStyleClass().add("code-icon-button");
        listen.setTooltip(new Tooltip());
        listen.getTooltip().textProperty().bind(listen.accessibleTextProperty());
        listen.setOnAction(e -> {
            if (playing) pause();
            else play();
        });
        var stop = new Button();
        stop.setId("assets-wav-stop");
        StudioIconButton.configure(stop, CodeIcon.STOP, context, "assets.wav.stop");
        stop.setOnAction(e -> stop());
        loop.setId("assets-wav-loop");
        StudioIconButton.configure(loop, CodeIcon.LOOP, context, "assets.wav.loop");
        loop.setOnAction(e -> {
            if (playing && audition != null) startPlayback();
        });
        seek.setId("assets-wav-seek");
        seek.setMinWidth(32);
        seek.setBlockIncrement(1);
        seek.valueProperty()
                .addListener((o, old, frame) -> {
                    if (updating || wave.data == null) return;
                    display(frame.intValue());
                    if (!scrubbing && playing && audition != null) startPlayback();
                });
        seek.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> scrubbing = true);
        seek.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> finishScrub());
        wave.setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            scrubbing = true;
            seekAt(e.getX());
        });
        wave.setOnMouseDragged(e -> {
            if (scrubbing) seekAt(e.getX());
        });
        wave.setOnMouseReleased(e -> {
            if (scrubbing) {
                seekAt(e.getX());
                finishScrub();
            }
        });
        time.setId("assets-wav-time");
        time.setMinWidth(Region.USE_PREF_SIZE);
        var buttons = new HBox(listen, stop, loop);
        buttons.setAlignment(Pos.CENTER_LEFT);
        buttons.getStyleClass().addAll("code-toolbar-group", "wav-transport-buttons");
        var transport = new HBox(8, buttons, seek, time);
        transport.getStyleClass().add("bank-toolbar");
        transport.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(seek, Priority.ALWAYS);
        setCenter(wave);
        setTop(transport);
        BorderPane.setMargin(wave, new Insets(8, 0, 0, 0));
        context.observe(() -> {
            seek.setAccessibleText(context.text("assets.wav.seek"));
            playbackLabel();
        });
    }

    void load(WavLibrary.Waveform data, Supplier<WavLibrary.Audition> open) {
        clear();
        this.open = open;
        duration = timestamp(data.frames(), data.rate());
        wave.data = data;
        seek.setMax(data.frames());
        seek.setBlockIncrement(Math.max(1, Math.min(data.rate() / 10, data.frames() / 100)));
        position(0);
        wave.requestLayout();
    }

    void clear() {
        stop();
        open = null;
        wave.data = null;
        wave.requestLayout();
    }

    void stop() {
        release();
        scrubbing = false;
        position(0);
    }

    private void release() {
        generation++;
        clock.stop();
        playing = false;
        if (audition != null) {
            audition.close();
            audition = null;
        }
        playbackLabel();
    }

    private void pause() {
        generation++;
        clock.stop();
        playing = false;
        if (audition != null) {
            audition.pause();
            position(audition.frame());
        }
        playbackLabel();
    }

    private void play() {
        if (open == null) return;
        if (seek.getValue() >= seek.getMax()) position(0);
        playing = true;
        playbackLabel();
        if (audition != null) {
            startPlayback();
            return;
        }
        long request = ++generation;
        try {
            CompletableFuture.supplyAsync(open, worker)
                    .whenComplete((audio, failure) ->
                            Platform.runLater(() -> {
                                if (request != generation) {
                                    if (audio != null) audio.close();
                                } else if (failure != null) {
                                    stop();
                                    report.accept(failure);
                                } else {
                                    audition = audio;
                                    startPlayback();
                                }
                            }));
        } catch (RuntimeException error) {
            stop();
            report.accept(error);
        }
    }

    private void startPlayback() {
        try {
            if (seek.getValue() >= seek.getMax()) {
                release();
                return;
            }
            audition.play((int) seek.getValue(), loop.isSelected());
            clock.start();
        } catch (RuntimeException error) {
            stop();
            report.accept(error);
        }
    }

    private void playbackLabel() {
        listen.setGraphic(playing ? pauseIcon : playIcon);
        listen.setAccessibleText(context.text(playing ? "assets.wav.pause" : "assets.wav.listen"));
    }

    private void seekAt(double x) {
        if (wave.getWidth() > 0) seek.setValue(seek.getMax() * x / wave.getWidth());
    }

    private void finishScrub() {
        scrubbing = false;
        if (playing && audition != null) startPlayback();
    }

    private void position(int frame) {
        updating = true;
        try {
            seek.setValue(frame);
        } finally {
            updating = false;
        }
        display(frame);
    }

    private void display(int frame) {
        if (wave.data == null) return;
        wave.cursor.setTranslateX(wave.getWidth() * frame / wave.data.frames());
        time.setText(timestamp(frame, wave.data.rate()) + " / " + duration);
    }

    private static String timestamp(int frame, int rate) {
        long ms = Math.round(frame * 1000.0 / rate);
        return "%d:%02d.%03d".formatted(ms / 60000, ms / 1000 % 60, ms % 1000);
    }

    private final class WaveView extends Region {
        private final Path shape = new Path();
        private final Path grid = new Path();
        private final Line cursor = new Line();
        private WavLibrary.Waveform data;

        WaveView() {
            setMinSize(0, 0);
            getStyleClass().add("asset-waveform");
            grid.setManaged(false);
            grid.getStyleClass().add("asset-waveform-grid");
            shape.setManaged(false);
            shape.getStyleClass().add("asset-waveform-peaks");
            cursor.setManaged(false);
            cursor.setMouseTransparent(true);
            cursor.getStyleClass().add("asset-waveform-cursor");
            getChildren().addAll(grid, shape, cursor);
        }

        @Override
        protected void layoutChildren() {
            cursor.setEndY(getHeight());
            cursor.setTranslateX(getWidth() * seek.getValue() / Math.max(1, seek.getMax()));
            grid.getElements().clear();
            shape.getElements().clear();
            if (data == null || getWidth() < 1 || getHeight() < 1) return;
            int channels = data.channels(), bins = data.peaks().length / (channels * 2);
            int columns = Math.min(bins, Math.max(1, (int) getWidth()));
            double band = getHeight() / channels;
            for (int tick = 1; tick < 8; tick++) {
                double x = tick * getWidth() / 8;
                grid.getElements().addAll(new MoveTo(x, 0), new LineTo(x, getHeight()));
            }
            var lines = new java.util.ArrayList<PathElement>();
            for (int c = 0; c < channels; c++) {
                double mid = band * (c + .5);
                lines.add(new MoveTo(0, mid));
                grid.getElements().addAll(new MoveTo(0, mid), new LineTo(getWidth(), mid));
                double[] bottom = new double[columns];
                for (int col = 0; col < columns; col++) {
                    int low = 0, high = 0;
                    for (int b = col * bins / columns; b < (col + 1) * bins / columns; b++) {
                        int i = 2 * (b * channels + c);
                        low = Math.min(low, data.peaks()[i]);
                        high = Math.max(high, data.peaks()[i + 1]);
                    }
                    double x = (col + .5) * getWidth() / columns;
                    lines.add(new LineTo(x, mid - high * band * .46 / 32768));
                    bottom[col] = mid - low * band * .46 / 32768;
                }
                lines.add(new LineTo(getWidth(), mid));
                for (int col = columns - 1; col >= 0; col--)
                    lines.add(new LineTo((col + .5) * getWidth() / columns, bottom[col]));
                lines.add(new ClosePath());
            }
            shape.getElements().setAll(lines);
        }
    }
}
