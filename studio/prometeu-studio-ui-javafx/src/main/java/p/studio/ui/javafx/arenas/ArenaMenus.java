package p.studio.ui.javafx.arenas;

import java.util.List;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.stage.Modality;
import javafx.stage.Window;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class ArenaMenus {
    private ArenaMenus() {}

    static AppearanceContext prepare(
            Dialog<?> dialog,
            Window owner,
            AppearanceContext child,
            String titleKey,
            String confirmKey) {
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setHeaderText(null);
        dialog.setTitle(child.text("arenas." + titleKey));
        var pane = dialog.getDialogPane();
        child.attach(pane);
        ((Button) pane.lookupButton(ButtonType.OK)).setText(child.text("arenas." + confirmKey));
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setText(child.text("settings.cancel"));
        return child;
    }

    static ContextMenu popup(MenuItem... items) {
        var popup = new ContextMenu(items);
        popup.getStyleClass().add("arena-context-menu");
        return popup;
    }

    static void style(MenuItem item, AppearanceContext context) {
        item.getStyleClass().add("arena-action");
        // Popups otherwise inherit different font sizes from their owning controls.
        item.styleProperty()
                .bind(
                        context.settingsProperty()
                                .map(settings ->
                                        "-fx-font-size: "
                                                + 22 * settings.scale()
                                                + "px; -fx-font-weight: normal;"));
    }

    static MenuItem action(AppearanceContext context, String key, Runnable run) {
        var item = new MenuItem();
        item.setId("arena-" + key);
        item.textProperty()
                .bind(context.settingsProperty().map(settings -> context.text("arenas." + key)));
        item.setGraphic(ArenaIcon.of(key, context));
        style(item, context);
        item.setOnAction(event -> run.run());
        return item;
    }

    static void installTextMenu(TextField field, AppearanceContext context) {
        var undo = action(context, "undo", field::undo);
        var redo = action(context, "redo", field::redo);
        var cut = action(context, "cut", field::cut);
        var copy = action(context, "copy", field::copy);
        var paste = action(context, "paste", field::paste);
        var delete = action(context, "delete", () -> field.replaceSelection(""));
        var selectAll = action(context, "selectAll", field::selectAll);
        var menu = popup(undo, redo, cut, copy, paste, delete, new SeparatorMenuItem(), selectAll);
        menu.setOnShowing(event -> {
            boolean selection = field.getSelection().getLength() > 0;
            for (var edit : List.of(undo, redo, cut, paste, delete))
                edit.setVisible(field.isEditable());
            undo.setDisable(!field.isUndoable());
            redo.setDisable(!field.isRedoable());
            cut.setDisable(!selection);
            copy.setDisable(!selection);
            paste.setDisable(!field.isEditable() || !Clipboard.getSystemClipboard().hasString());
            delete.setDisable(!selection);
        });
        field.setContextMenu(menu);
    }
}
