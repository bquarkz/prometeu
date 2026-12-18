package p.studio.ui.javafx.components;

import javafx.css.PseudoClass;
import javafx.scene.AccessibleAttribute;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;

public final class StudioFeedback extends VBox {
    private final Label message = new Label();
    private final ProgressBar progress = new ProgressBar();
    private final Label progressLabel = new Label();
    private final HBox progressRow = new HBox(12, progress, progressLabel);
    private final AppearanceContext context;
    private String key;
    private Object[] arguments = new Object[0];

    public StudioFeedback(AppearanceContext context) {
        this.context = context;
        getStyleClass().add("studio-feedback");
        message.getStyleClass().add("feedback-message");
        setSpacing(10);
        message.setWrapText(true);
        message.setAccessibleRole(AccessibleRole.TEXT);
        progress.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progress, Priority.ALWAYS);
        progressRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        progressRow.setVisible(false);
        progressRow.setManaged(false);
        getChildren().addAll(message, progressRow);
        context.observe(() -> {
            if (key != null) message.setText(context.text(key, arguments));
            updateProgressLabel();
        });
    }

    public void show(String key, boolean error, Object... arguments) {
        this.key = key;
        this.arguments = arguments.clone();
        message.setText(context.text(key, arguments));
        pseudoClassStateChanged(PseudoClass.getPseudoClass("error"), error);
        message.notifyAccessibleAttributeChanged(AccessibleAttribute.TEXT);
    }

    public void setProgress(double value) {
        progress.setProgress(value);
        progressRow.setManaged(true);
        progressRow.setVisible(true);
        updateProgressLabel();
    }

    private void updateProgressLabel() {
        String label =
                progress.getProgress() < 0
                        ? context.text("feedback.busy")
                        : context.text("feedback.progress", progress.getProgress());
        progressLabel.setText(label);
        progress.setAccessibleText(label);
    }

    public String message() {
        return message.getText();
    }
}
