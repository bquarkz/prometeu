package p.studio.ui.javafx.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.*;

@Tag("integration")
class BankSheetsDesktopTest {
    @BeforeAll
    static void start() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    static <T> T fx(Callable<T> work) throws Exception {
        var task = new FutureTask<>(work);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    @Test
    void commonBankSheetSupportsBanksWithoutSubtypes() throws Exception {
        fx(() -> {
            var context =
                    new AppearanceContext(
                            PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                            Messages.load(s -> {}),
                            FontResources.load(s -> {}),
                            value -> {});
            try {
                var sheetType = Class.forName("p.studio.ui.javafx.assets.BankDetailsSheet");
                var constructor =
                        sheetType.getDeclaredConstructor(AppearanceContext.class, Runnable.class);
                constructor.setAccessible(true);
                var sheet = (VBox) constructor.newInstance(context, (Runnable) () -> {});
                var contentType =
                        Class.forName("p.studio.ui.javafx.assets.BankDetailsSheet$Content");
                var contentConstructor =
                        contentType.getDeclaredConstructor(
                                String.class,
                                String.class,
                                String.class,
                                String.class,
                                boolean.class,
                                boolean.class,
                                boolean.class,
                                boolean.class);
                contentConstructor.setAccessible(true);
                var show = sheetType.getDeclaredMethod("show", contentType);
                show.setAccessible(true);
                show.invoke(
                        sheet,
                        contentConstructor.newInstance(
                                "audio.music",
                                "music",
                                "Descrição",
                                null,
                                true,
                                false,
                                false,
                                true));
                assertFalse(sheet.lookup("#banks-details-subtype-value").isManaged());
                assertEquals(
                        "Preload",
                        ((Label) sheet.lookup("#banks-details-preload-value")).getText());
                assertEquals(
                        "Excluído", ((Label) sheet.lookup("#banks-details-build-value")).getText());
                assertEquals("audio.music", ((Label) sheet.lookup("#banks-address")).getText());
            } finally {
                context.close();
            }
            return null;
        });
    }

    @Test
    void bankPaletteSortsRgbAndWrapsAfterSixteenColors() throws Exception {
        fx(() -> {
            var context =
                    new AppearanceContext(
                            PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                            Messages.load(s -> {}),
                            FontResources.load(s -> {}),
                            value -> {});
            try {
                var type = Class.forName("p.studio.ui.javafx.assets.BankColorsPane");
                var constructor = type.getDeclaredConstructor(AppearanceContext.class);
                constructor.setAccessible(true);
                var pane = (VBox) constructor.newInstance(context);
                var show = type.getDeclaredMethod("show", Set.class);
                show.setAccessible(true);
                var colors = new HashSet<Integer>();
                for (int i = 16; i >= 0; i--) colors.add(0xff000000 | (i << 16));
                show.invoke(pane, colors);
                assertEquals("17", ((Label) pane.lookup("#bank-colors-count")).getText());
                var canvas =
                        (Canvas) ((ScrollPane) pane.lookup("#bank-colors-scroll")).getContent();
                var pixels = canvas.snapshot(null, null).getPixelReader();
                assertEquals(0xff000000, pixels.getArgb(5, 5));
                assertEquals(0xff0f0000, pixels.getArgb(15 * 23 + 5, 5));
                assertEquals(0xff100000, pixels.getArgb(5, (int) (canvas.getHeight() / 2) + 5));
            } finally {
                context.close();
            }
            return null;
        });
    }
}
