package p.studio.ui.javafx.code;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import javafx.beans.binding.Bindings;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TextInputDialog;
import javafx.stage.Window;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Editor prompts for saving documents. */
final class CodeSaveDialogs implements AutoCloseable {
    private final AppearanceContext appearance;
    private final Runnable availabilityChanged;
    private TextInputDialog destinationDialog;

    CodeSaveDialogs(AppearanceContext appearance, Runnable availabilityChanged) {
        this.appearance = appearance;
        this.availabilityChanged = availabilityChanged;
    }

    boolean choosingDestination() {
        return destinationDialog != null;
    }

    Optional<String> chooseDestination(
            Window owner, Supplier<AppearanceContext> dialogs, String tabTitle, String path) {
        if (owner == null || !owner.isShowing() || appearance.isClosed()) return Optional.empty();
        var dialog = new TextInputDialog();
        destinationDialog = dialog;
        dialog.initOwner(owner);
        dialog.setTitle(appearance.text("code.documents.saveAs.title"));
        dialog.setHeaderText(appearance.text("code.documents.saveAs.prompt", tabTitle));
        dialog.setContentText(appearance.text("code.documents.saveAs.path"));
        dialog.getEditor().getStyleClass().add("studio-field");
        dialog.getEditor()
                .setPromptText(
                        path == null || path.isBlank()
                                ? appearance.text("code.documents.saveAs.example")
                                : path);
        var pane = dialog.getDialogPane();
        pane.setId("code-document-save-as-dialog");
        var save = (Button) pane.lookupButton(ButtonType.OK);
        save.setId("code-document-save-as-confirm");
        save.setText(appearance.text("code.documents.close.save"));
        save.disableProperty()
                .bind(
                        Bindings.createBooleanBinding(
                                () -> dialog.getEditor().getText().isBlank(),
                                dialog.getEditor().textProperty()));
        var cancel = (Button) pane.lookupButton(ButtonType.CANCEL);
        cancel.setId("code-document-save-as-cancel");
        cancel.setText(appearance.text("settings.cancel"));
        var child = dialogs == null ? null : dialogs.get();
        if (child != null) child.attach(pane);
        availabilityChanged.run();
        try {
            return dialog.showAndWait().filter(value -> !value.isBlank());
        } finally {
            if (child != null) child.close();
            destinationDialog = null;
            if (!appearance.isClosed()) availabilityChanged.run();
        }
    }

    boolean confirmLineEndings(
            Window owner, Supplier<AppearanceContext> dialogs, List<String> paths) {
        if (owner == null || !owner.isShowing()) return false;
        var dialog = new Alert(Alert.AlertType.CONFIRMATION);
        dialog.initOwner(owner);
        dialog.getDialogPane().setId("code-document-line-endings-dialog");
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .setId("code-document-line-endings-confirm");
        dialog.getDialogPane()
                .lookupButton(ButtonType.CANCEL)
                .setId("code-document-line-endings-cancel");
        dialog.setTitle(appearance.text("code.documents.lineEndings.title"));
        dialog.setHeaderText(appearance.text("code.documents.lineEndings.prompt"));
        dialog.setContentText(String.join("\n", paths));
        var child = dialogs == null ? null : dialogs.get();
        if (child != null) child.attach(dialog.getDialogPane());
        try {
            return dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
        } finally {
            if (child != null) child.close();
        }
    }

    @Override
    public void close() {
        if (destinationDialog != null) destinationDialog.close();
    }
}
