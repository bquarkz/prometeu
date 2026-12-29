package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;

@Tag("integration")
class CodeCurrentLineDesktopTest {
    @BeforeAll
    static void start() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> ready.complete(null));
        ready.get(15, TimeUnit.SECONDS);
        Platform.setImplicitExit(false);
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    @Test
    void highlightFollowsTheFocusedCaret() throws Exception {
        var area =
                fx(() -> {
                    var editor = new StudioEditorArea(4);
                    editor.replaceText("first\nsecond\nthird");
                    var stage = new Stage();
                    stage.setScene(new Scene(editor, 500, 300));
                    stage.show();
                    editor.moveTo(6);
                    editor.requestFocus();
                    return editor;
                });
        try {
            var current = PseudoClass.getPseudoClass("code-current-line");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean highlighted = false;
            while (System.nanoTime() < deadline) {
                highlighted =
                        fx(() ->
                                area.isFocused()
                                        && area.getParagraphGraphic(1) != null
                                        && area.getParagraphGraphic(1)
                                                .getParent()
                                                .getPseudoClassStates()
                                                .contains(current));
                if (highlighted) break;
                Thread.sleep(20);
            }
            assertTrue(highlighted, "The caret line must be highlighted");
            fx(() -> {
                area.moveTo(0);
                return null;
            });
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean moved = false;
            while (System.nanoTime() < deadline) {
                moved =
                        fx(() ->
                                area.getParagraphGraphic(0)
                                                .getParent()
                                                .getPseudoClassStates()
                                                .contains(current)
                                        && !area.getParagraphGraphic(1)
                                                .getParent()
                                                .getPseudoClassStates()
                                                .contains(current));
                if (moved) break;
                Thread.sleep(20);
            }
            assertTrue(moved, "The highlight must follow the caret");
        } finally {
            fx(() -> {
                ((Stage) area.getScene().getWindow()).close();
                area.dispose();
                return null;
            });
        }
    }
}
