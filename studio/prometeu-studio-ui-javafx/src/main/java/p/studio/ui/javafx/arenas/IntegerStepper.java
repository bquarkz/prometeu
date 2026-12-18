package p.studio.ui.javafx.arenas;

import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class IntegerStepper extends HBox {
    private static final double DRAG_DISTANCE_PER_STEP = 4;
    private final TextField field;
    private final int minimum;
    private final int maximum;
    private double dragStartX;
    private Integer dragStartValue;

    static HBox axis(String axis, TextField field, AppearanceContext context) {
        return axis(axis, field, context, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    static HBox axis(
            String axis, TextField field, AppearanceContext context, int minimum, int maximum) {
        var label = new Label(axis);
        label.setId(field.getId() + "-axis");
        label.getStyleClass().add(axis.equals("X") ? "arena-axis-x" : "arena-axis-y");
        label.getStyleClass().add("arena-position-handle");
        label.setMaxHeight(Double.MAX_VALUE);
        var stepper = new IntegerStepper(label, field, minimum, maximum, context);
        var row = new HBox(3, label, stepper);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setMinWidth(0);
        HBox.setHgrow(stepper, Priority.ALWAYS);
        return row;
    }

    IntegerStepper(
            Label label, TextField field, int minimum, int maximum, AppearanceContext context) {
        super(3);
        this.field = field;
        this.minimum = minimum;
        this.maximum = maximum;
        label.setLabelFor(field);
        label.setCursor(Cursor.H_RESIZE);
        var hint = new Tooltip();
        hint.textProperty()
                .bind(
                        Bindings.createStringBinding(
                                () -> context.text("arenas.dragAxis", label.getText()),
                                context.settingsProperty(),
                                label.textProperty()));
        label.setTooltip(hint);
        label.setOnMousePressed(event -> {
            if (event.getButton() == MouseButton.PRIMARY) {
                dragStartX = event.getScreenX();
                dragStartValue = value();
                field.requestFocus();
                event.consume();
            }
        });
        label.setOnMouseDragged(event -> {
            if (event.isPrimaryButtonDown() && dragStartValue != null) {
                long steps = (long) ((event.getScreenX() - dragStartX) / DRAG_DISTANCE_PER_STEP);
                setValue(dragStartValue + steps);
                event.consume();
            }
        });
        label.setOnMouseReleased(event -> dragStartValue = null);

        var plus = button("+", 1, "increase", label, context);
        var minus = button("−", -1, "decrease", label, context);
        Runnable updateLimits =
                () -> {
                    Integer current = value();
                    plus.setDisable(current == null || current >= maximum);
                    minus.setDisable(current == null || current <= minimum);
                };
        field.textProperty().addListener((o, old, next) -> updateLimits.run());
        updateLimits.run();
        field.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (event.getCode() == KeyCode.UP || event.getCode() == KeyCode.DOWN) {
                        step(event.getCode() == KeyCode.UP ? 1 : -1);
                        event.consume();
                    }
                });
        var steps = new VBox(plus, minus);
        steps.setId(field.getId() + "-steps");
        // At narrow widths retain room for the value; arrow keys and axis dragging remain
        // available.
        steps.visibleProperty().bind(widthProperty().greaterThanOrEqualTo(76));
        steps.managedProperty().bind(steps.visibleProperty());
        field.setMinWidth(0);
        getChildren().addAll(steps, field);
        setAlignment(Pos.CENTER_LEFT);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(field, Priority.ALWAYS);
    }

    private Button button(
            String text, int delta, String action, Label label, AppearanceContext context) {
        var button = new Button(text);
        button.setId(field.getId() + "-" + action);
        button.getStyleClass().add("arena-integer-step");
        button.accessibleTextProperty()
                .bind(
                        Bindings.createStringBinding(
                                () -> context.text("arenas." + action, label.getText()),
                                context.settingsProperty(),
                                label.textProperty()));
        button.setMaxHeight(Double.MAX_VALUE);
        button.setOnAction(event -> {
            step(delta);
            field.requestFocus();
        });
        VBox.setVgrow(button, Priority.ALWAYS);
        return button;
    }

    private Integer value() {
        try {
            return Integer.valueOf(field.getText().strip());
        } catch (NumberFormatException invalidDraft) {
            return null;
        }
    }

    private void step(int delta) {
        Integer current = value();
        if (current != null) setValue((long) current + delta);
    }

    private void setValue(long requested) {
        field.setText(Integer.toString(Math.clamp(requested, minimum, maximum)));
    }
}
