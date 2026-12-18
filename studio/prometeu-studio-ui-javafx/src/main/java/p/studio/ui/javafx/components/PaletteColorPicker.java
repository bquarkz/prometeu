package p.studio.ui.javafx.components;

import javafx.scene.Node;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Skin;
import javafx.scene.control.skin.ColorPickerSkin;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** A palette slot that opens the JavaFX picker's own Custom Color link. */
public final class PaletteColorPicker extends ColorPicker {
    private final AppearanceContext context;
    private final PaletteSwatch swatch;
    private Color confirmed;

    public PaletteColorPicker(Color initial, AppearanceContext context) {
        super(initial);
        this.context = context;
        confirmed = initial;
        swatch = new PaletteSwatch(initial, 20);
        getStyleClass().addAll(STYLE_CLASS_BUTTON, "palette-entry");
        setOnAction(event -> {
            confirmed = getValue();
            swatch.setColor(confirmed);
        });
    }

    @Override
    protected Skin<?> createDefaultSkin() {
        return new ColorPickerSkin(this) {
            @Override
            public Node getDisplayNode() {
                return swatch;
            }

            @Override
            public void show() {
                super.show();
                Node content = getPopupContent();
                var link = (Hyperlink) content.lookup(".hyperlink");
                if (link == null) return; // A different skin can still offer its normal palette.
                Window popup = content.getScene().getWindow();
                popup.setOpacity(0);
                link.fire();
                var dialog =
                        Window.getWindows().stream()
                                .filter(Stage.class::isInstance)
                                .map(Stage.class::cast)
                                .filter(stage ->
                                        stage.getOwner() == popup
                                                && stage.getScene()
                                                        .getRoot()
                                                        .getStyleClass()
                                                        .contains("custom-color-dialog"))
                                .findFirst();
                if (dialog.isEmpty()) {
                    popup.setOpacity(1);
                    return;
                }
                var stage = dialog.get();
                var theme = context.child();
                theme.attach(stage.getScene().getRoot());
                stage.getScene().getRoot().applyCss();
                stage.sizeToScene();
                stage.addEventHandler(
                        WindowEvent.WINDOW_HIDDEN,
                        new javafx.event.EventHandler<WindowEvent>() {
                            @Override
                            public void handle(WindowEvent event) {
                                stage.removeEventHandler(WindowEvent.WINDOW_HIDDEN, this);
                                theme.close();
                                // JavaFX also previews unconfirmed changes in valueProperty while
                                // the dialog is open.
                                PaletteColorPicker.this.setValue(confirmed);
                                PaletteColorPicker.this.hide();
                                popup.setOpacity(1);
                            }
                        });
            }
        };
    }
}
