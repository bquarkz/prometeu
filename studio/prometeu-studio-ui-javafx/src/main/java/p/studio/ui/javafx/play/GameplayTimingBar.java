package p.studio.ui.javafx.play;

import javafx.beans.value.ObservableValue;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import p.studio.api.execution.GameplayTimingSummary;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Durations and proportional widths refer to the same reception window. */
public final class GameplayTimingBar extends VBox {
    private final Label audioLabel = new Label();
    private final javafx.scene.control.ProgressBar audioTrack =
            new javafx.scene.control.ProgressBar(0);
    private final Label total = new Label();
    private final Label[] legend = {new Label(), new Label(), new Label()};
    private final String[] keys = {"prepare", "blit", "remaining"};
    private final Region[] segments = {new Region(), new Region(), new Region()};
    private final double[] fractions = new double[3];
    private final Pane track =
            new Pane() {
                @Override
                protected void layoutChildren() {
                    double x = 0;
                    for (int i = 0; i < segments.length; i++) {
                        double width = getWidth() * fractions[i];
                        segments[i].resizeRelocate(x, 0, width, getHeight());
                        x += width;
                    }
                }
            };

    public GameplayTimingBar(
            AppearanceContext context, ObservableValue<GameplayTimingSummary> timing) {
        setId("gameplay-frame-timing");
        setPadding(new Insets(4, 10, 8, 10));
        setSpacing(4);
        var labels = new FlowPane(14, 2, total);
        String[] colors = {"#287eca", "#c37618", "#808792"};
        for (int i = 0; i < segments.length; i++) {
            segments[i].setStyle("-fx-background-color: " + colors[i]);
            segments[i].setManaged(false);
            var swatch = new Rectangle(8, 8, javafx.scene.paint.Color.web(colors[i]));
            legend[i].setGraphic(swatch);
            labels.getChildren().add(legend[i]);
        }
        track.getChildren().addAll(segments);
        track.setMinHeight(6);
        track.setPrefHeight(6);
        audioLabel.setId("gameplay-audio-timing");
        audioTrack.setMaxWidth(Double.MAX_VALUE);
        audioTrack.setMinHeight(5);
        audioTrack.setPrefHeight(5);
        audioTrack.setMaxHeight(5);
        audioTrack.setStyle("-fx-accent: #38a589;");
        getChildren().addAll(labels, track, audioLabel, audioTrack);
        var hint = new Tooltip();
        Tooltip.install(this, hint);
        Runnable refresh =
                () -> {
                    var sample = timing.getValue();
                    boolean available = sample != null;
                    total.setText(
                            available
                                    ? context.text(
                                            "gameplay.timing.total",
                                            sample.total() / 1e6,
                                            sample.peak() / 1e6)
                                    : context.text("gameplay.timing.unavailable"));
                    double[] times =
                            available
                                    ? new double[] {
                                        sample.preparation(), sample.blit(), sample.remaining()
                                    }
                                    : null;
                    for (int i = 0; i < legend.length; i++) {
                        legend[i].setVisible(available);
                        legend[i].setManaged(available);
                        fractions[i] = available ? (double) times[i] / sample.total() : 0;
                        if (available)
                            legend[i].setText(
                                    context.text(
                                            "gameplay.timing.value",
                                            context.text("gameplay.timing." + keys[i]),
                                            fractions[i] * 100,
                                            times[i] / 1e6));
                    }
                    track.setVisible(available);
                    track.setManaged(available);
                    track.requestLayout();
                    var audio = available ? sample.audio() : null;
                    audioLabel.setVisible(available);
                    audioLabel.setManaged(available);
                    audioTrack.setVisible(audio != null);
                    audioTrack.setManaged(audio != null);
                    if (audio == null) {
                        audioLabel.setText(context.text("gameplay.timing.audio.unavailable"));
                    } else {
                        double overlap = audio.overlap() / audio.frameTotal();
                        audioTrack.setProgress(overlap);
                        audioLabel.setText(
                                context.text(
                                        "gameplay.timing.audio",
                                        overlap * 100,
                                        audio.overlap() / 1e6,
                                        audio.deadlinePercent(),
                                        audio.voices()));
                    }
                };
        timing.addListener((o, previous, next) -> refresh.run());
        context.observe(() -> {
            hint.setText(context.text("gameplay.timing.hint"));
            refresh.run();
        });
    }
}
