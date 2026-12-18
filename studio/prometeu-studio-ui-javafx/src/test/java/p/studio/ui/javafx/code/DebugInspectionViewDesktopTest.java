package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import p.studio.api.execution.*;
import p.studio.api.operation.OperationHandle;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.*;

@Tag("integration")
class DebugInspectionViewDesktopTest {
    @BeforeAll
    static void start() throws Exception {
        var ready = new CompletableFuture<Void>();
        Thread.ofPlatform().daemon().start(() -> Platform.startup(() -> ready.complete(null)));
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

    private static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            if (fx(condition)) return;
            Thread.sleep(20);
        }
        fail("Timed out waiting for debugger view");
    }

    @Test
    void frameSelectionRejectsOldMemoryAndResumeClearsTheView() throws Exception {
        var peer = new Peer();
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(s -> fail(s)),
                                    FontResources.load(s -> fail(s)),
                                    v -> {});
                    var view = new DebugInspectionView(context);
                    var root = new HBox(view.stack(), view.memory());
                    context.attach(root);
                    var stage = new Stage();
                    stage.setScene(new Scene(root, 1000, 600));
                    stage.show();
                    view.show(peer, ExecutionState.PAUSED);
                    return new Window(stage, context, view);
                });
        try {
            var frame0 = new DebugInspection.Frame(0, 1, "first", false, 10, 1, null);
            var frame1 = new DebugInspection.Frame(1, 2, "second", false, 20, 1, null);
            peer.frames.complete(new DebugInspection.Frames(0, 16, 16, 2, List.of(frame0, frame1)));
            await(() -> peer.memory.size() == 1);
            assertFalse(peer.domains.getFirst(), "Frame slots are the default memory domain");
            fx(() -> {
                ((ListView<?>) window.stage.getScene().lookup("#debug-frames"))
                        .getSelectionModel()
                        .select(1);
                return null;
            });
            await(() -> peer.memory.size() == 2);
            peer.memory.get(0).complete(page("old"));
            peer.memory.get(1).complete(page("current"));
            await(() ->
                    ((ListView<?>) window.stage.getScene().lookup("#debug-values"))
                                    .getItems()
                                    .size()
                            == 1);
            assertTrue(
                    fx(() ->
                            ((ListView<?>) window.stage.getScene().lookup("#debug-values"))
                                    .getItems()
                                    .getFirst()
                                    .toString()
                                    .contains("current")));
            fx(() -> {
                peer.paused = false;
                window.view.show(peer, ExecutionState.RUNNING);
                return null;
            });
            assertTrue(
                    fx(() ->
                            ((ListView<?>) window.stage.getScene().lookup("#debug-values"))
                                    .getItems()
                                    .isEmpty()));
        } finally {
            fx(() -> {
                window.context.close();
                window.stage.close();
                return null;
            });
        }
    }

    private static DebugInspection.Memory page(String value) {
        return new DebugInspection.Memory(
                "globals",
                0,
                0,
                16,
                16,
                List.of(new DebugInspection.Value("string", value, false)));
    }

    private record Window(Stage stage, AppearanceContext context, DebugInspectionView view) {}

    private static final class Peer implements ExecutionController {
        final CompletableFuture<DebugInspection.Frames> frames = new CompletableFuture<>();
        final CopyOnWriteArrayList<CompletableFuture<DebugInspection.Memory>> memory =
                new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<Boolean> domains = new CopyOnWriteArrayList<>();
        volatile boolean paused = true;
        long identity = 1;

        public OperationHandle<ExecutionSnapshot> play() {
            throw new UnsupportedOperationException();
        }

        public void stop() {}

        public void close() {}

        public Object debugObservationIdentity() {
            return paused ? identity : null;
        }

        public void selectDebugFrame(long frame) {
            identity++;
        }

        public CompletionStage<DebugInspection.Frames> debugFrames(int start, int count) {
            return frames;
        }

        public CompletionStage<DebugInspection.Memory> debugMemory(
                boolean globals, int start, int count) {
            var result = new CompletableFuture<DebugInspection.Memory>();
            domains.add(globals);
            memory.add(result);
            return result;
        }
    }
}
