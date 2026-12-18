package p.studio.ui.javafx.ai;

import java.util.function.*;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.*;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.StudioText;

/** Owned, nonblocking project dialogs. Closing the view cancels any pending edit. */
final class AiChatDialogs implements AutoCloseable {
    private final Supplier<AppearanceContext> contexts;
    private Dialog<?> current;
    private boolean closed;

    AiChatDialogs(Supplier<AppearanceContext> contexts) {
        this.contexts = contexts;
    }

    void rename(Window owner, String title, Consumer<String> accepted) {
        if (closed || current != null) return;
        var context = contexts.get();
        var dialog = new TextInputDialog(title);
        prepare(dialog, owner, context, "ai-rename-dialog", "ai.rename.title", "ai.rename");
        dialog.getEditor().setId("ai-rename-title");
        dialog.getEditor().getStyleClass().add("studio-field");
        context.observe(() -> {
            dialog.setContentText(context.text("ai.rename.name"));
            dialog.getEditor().setAccessibleText(context.text("ai.rename.name"));
        });
        var error = new StudioText(context, "ai.rename.required");
        error.setId("ai-rename-error");
        error.getStyleClass().add("project-error");
        error.setVisible(false);
        error.setManaged(false);
        dialog.getDialogPane().setContent(new VBox(8, dialog.getDialogPane().getContent(), error));
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .addEventFilter(
                        ActionEvent.ACTION,
                        event -> {
                            if (dialog.getEditor().getText().strip().isEmpty()) {
                                error.setVisible(true);
                                error.setManaged(true);
                                event.consume();
                                if (dialog.getDialogPane().getScene().getWindow()
                                        instanceof Stage stage) stage.sizeToScene();
                            }
                        });
        dialog.setOnHidden(event -> {
            current = null;
            context.close();
            if (!closed && dialog.getResult() != null) accepted.accept(dialog.getResult());
        });
        dialog.show();
        dialog.getEditor().requestFocus();
        dialog.getEditor().selectAll();
    }

    void delete(Window owner, String title, Runnable accepted) {
        if (closed || current != null) return;
        var context = contexts.get();
        var dialog = new Alert(Alert.AlertType.CONFIRMATION, "", ButtonType.OK, ButtonType.CANCEL);
        prepare(dialog, owner, context, "ai-delete-dialog", "ai.delete.title", "ai.delete");
        context.observe(() -> dialog.setContentText(context.text("ai.delete.confirm", title)));
        dialog.setOnHidden(event -> {
            current = null;
            context.close();
            if (!closed && dialog.getResult() == ButtonType.OK) accepted.run();
        });
        dialog.show();
    }

    private void prepare(
            Dialog<?> dialog,
            Window owner,
            AppearanceContext context,
            String id,
            String titleKey,
            String confirmKey) {
        current = dialog;
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setResizable(true);
        dialog.getDialogPane().setId(id);
        dialog.setHeaderText(null);
        context.attach(dialog.getDialogPane());
        context.observe(() -> dialog.setTitle(context.text(titleKey)));
        var confirm = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        var cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        confirm.setId("ai-dialog-confirm");
        cancel.setId("ai-dialog-cancel");
        confirm.getStyleClass().add("studio-button");
        cancel.getStyleClass().add("studio-button");
        context.bindText(confirm, confirmKey);
        context.bindText(cancel, "settings.cancel");
    }

    @Override
    public void close() {
        closed = true;
        if (current != null) current.close();
    }
}
