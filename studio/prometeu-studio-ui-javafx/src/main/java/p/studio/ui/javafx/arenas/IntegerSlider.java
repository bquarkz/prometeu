package p.studio.ui.javafx.arenas;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

/** The text field owns the draft, including incomplete input until Apply. */
final class IntegerSlider extends HBox {
    private boolean updatingFromText;

    IntegerSlider(Label label, TextField field, int minimum, int maximum, int initial) {
        super(5);
        var slider = new Slider(minimum, maximum, initial);
        slider.getStyleClass().add("arena-integer-slider");
        slider.setId(field.getId() + "-slider");
        slider.accessibleTextProperty().bind(label.textProperty());
        slider.setMinWidth(0);
        slider.setBlockIncrement(1);
        HBox.setHgrow(slider, Priority.ALWAYS);
        field.setPrefColumnCount(3);
        setAlignment(Pos.CENTER_LEFT);
        setMinWidth(0);
        getChildren().addAll(slider, field);

        slider.valueProperty()
                .addListener((o, old, next) -> {
                    if (updatingFromText) return;
                    int whole = (int) Math.round(next.doubleValue());
                    if (whole != next.doubleValue()) {
                        slider.setValue(whole);
                        return;
                    }
                    if (!Integer.toString(whole).equals(field.getText()))
                        field.setText(Integer.toString(whole));
                });
        field.textProperty()
                .addListener((o, old, next) -> {
                    try {
                        int whole = Integer.parseInt(next.strip());
                        if (minimum <= whole && whole <= maximum && slider.getValue() != whole) {
                            updatingFromText = true;
                            try {
                                slider.setValue(whole);
                            } finally {
                                updatingFromText = false;
                            }
                        }
                    } catch (NumberFormatException incomplete) {
                        // Keep the last valid slider position while the user edits the number.
                    }
                });
    }
}
