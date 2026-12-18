package p.studio.app.assets;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.i18n.Messages;

/** Exercises the installed library set with JavaFX on the module path. */
public final class InstalledIconProbe {
    public static void main(String[] args) throws Exception {
        var result = new CompletableFuture<String>();
        Platform.startup(() -> {
            try {
                var context =
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.US),
                                Messages.load(s -> {}),
                                FontResources.load(s -> {}),
                                value -> {});
                var graphic = CodeIcon.SAVE.graphic(context);
                var root = new StackPane(graphic);
                new Scene(root);
                root.applyCss();
                var group = (Group) graphic.getChildren().getFirst();
                var glyph = (SVGPath) group.getChildren().getFirst();
                if (glyph.getContent().isBlank() || glyph.getLayoutBounds().isEmpty())
                    throw new AssertionError("Pixel icon path did not load");
                if (!glyph.getStyleClass().contains("studio-icon-glyph"))
                    throw new AssertionError("Icon styling is missing");
                result.complete("Pixelarticons SVG path");
                context.close();
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        try {
            System.out.println("Installed icon: " + result.get(20, TimeUnit.SECONDS));
        } finally {
            Platform.exit();
        }
    }
}
