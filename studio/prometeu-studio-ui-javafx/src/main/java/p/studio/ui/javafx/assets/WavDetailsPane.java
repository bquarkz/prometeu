package p.studio.ui.javafx.assets;

import javafx.geometry.HPos;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import p.studio.api.assets.WavLibrary;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class WavDetailsPane extends GridPane {
    private final AppearanceContext context;
    private final Label samples = new Label();
    private final Label size, duration, channels, rate;
    private WavLibrary.Preview preview;

    WavDetailsPane(AppearanceContext context) {
        this.context = context;
        setId("assets-wav-details");
        setMinWidth(0);
        for (int i = 0; i < 2; i++) {
            var column = new ColumnConstraints();
            column.setPercentWidth(50);
            getColumnConstraints().add(column);
        }
        var heading = new Label();
        context.bindText(heading, "assets.wav.sheet");
        heading.getStyleClass().add("wav-details-title");
        samples.getStyleClass().add("wav-details-samples");
        setHalignment(samples, HPos.RIGHT);
        add(heading, 0, 0);
        add(samples, 1, 0);
        size = field("size", 0, 1);
        duration = field("duration", 1, 1);
        channels = field("channels", 0, 2);
        rate = field("rate", 1, 2);
        context.observe(this::render);
    }

    private Label field(String key, int column, int row) {
        var caption = new Label();
        context.bindText(caption, "assets.wav." + key);
        caption.getStyleClass().add("wav-details-caption");
        var value = new Label();
        value.getStyleClass().add("wav-details-value");
        var cell = new VBox(caption, value);
        cell.setMinWidth(0);
        cell.getStyleClass().addAll("wav-details-field", "wav-" + key);
        add(cell, column, row);
        return value;
    }

    void show(WavLibrary.Preview loaded) {
        preview = loaded;
        render();
    }

    private void render() {
        if (preview == null) return;
        var wave = preview.waveform();
        samples.setText(context.text("assets.wav.samplesPerChannel", wave.frames()));
        size.setText(context.text("assets.wav.bytes", preview.sourceBytes()));
        duration.setText(context.text("assets.wav.seconds", wave.frames() / (double) wave.rate()));
        channels.setText(
                context.text(wave.channels() == 1 ? "assets.wav.mono" : "assets.wav.stereo"));
        rate.setText(context.text("assets.wav.hertz", wave.rate()));
    }
}
