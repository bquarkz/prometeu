package p.studio.ui.javafx.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import p.studio.api.ai.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.*;

/**
 * Actual project AI view and controls; controlled agent, no model or personal preference writes.
 */
@Tag("integration")
class AiWorkspaceDesktopTest {
    private static boolean toolkitStarted;

    @BeforeAll
    static void startToolkit() throws Exception {
        var ready = new CompletableFuture<Void>();
        Thread.ofPlatform()
                .daemon()
                .name("ai-view-test-startup")
                .start(() -> {
                    try {
                        Platform.startup(() -> ready.complete(null));
                    } catch (Throwable failure) {
                        ready.completeExceptionally(failure);
                    }
                });
        ready.get(15, TimeUnit.SECONDS);
        toolkitStarted = true;
        Platform.setImplicitExit(false);
    }

    @AfterAll
    static void stopToolkit() {
        if (toolkitStarted) Platform.exit();
    }

    static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    @Test
    void projectViewOpensAndRecoveryLabelsFollowReadinessActivityAndLanguage() throws Exception {
        var agent = new Peer();
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(s -> fail(s)),
                                    FontResources.load(s -> fail(s)),
                                    value -> {});
                    var tabs = new TabPane(new Tab("Gameplay"));
                    var view = new AiWorkspace(context, tabs, () -> context, agent);
                    tabs.getSelectionModel()
                            .select(
                                    tabs.getTabs().stream()
                                            .filter(tab -> "ai-tab".equals(tab.getId()))
                                            .findFirst()
                                            .orElseThrow());
                    context.attach(view);
                    var stage = new Stage();
                    stage.setScene(new Scene(view, 1000, 700));
                    stage.show();
                    return new Window(stage, context, view);
                });
        try {
            for (var language : StudioLanguage.values()) {
                fx(() -> {
                    window.context.update(window.context.settings().withLanguage(language));
                    return null;
                });
                fx(() -> {
                    var button = (Button) window.view.lookup("#ai-recover");
                    assertNotNull(button);
                    assertEquals(window.context.text("ai.recover"), button.getText());
                    return null;
                });
                fx(() -> {
                    agent.ready = false;
                    agent.changed();
                    return null;
                });
                fx(() -> {
                    var button = (Button) window.view.lookup("#ai-recover");
                    assertEquals(window.context.text("ai.tools.retry"), button.getText());
                    assertFalse(button.isDisabled());
                    button.fire();
                    assertEquals(1, agent.recoveries);
                    agent.recoveries = 0;
                    return null;
                });
                fx(() -> {
                    agent.occupied = true;
                    agent.changed();
                    return null;
                });
                fx(() -> {
                    assertEquals(
                            window.context.text("ai.cleanup"),
                            ((Button) window.view.lookup("#ai-recover")).getText());
                    return null;
                });
                fx(() -> {
                    agent.occupied = false;
                    agent.ready = true;
                    agent.changed();
                    return null;
                });
                fx(() -> {
                    assertEquals(
                            window.context.text("ai.recover"),
                            ((Button) window.view.lookup("#ai-recover")).getText());
                    return null;
                });
            }
        } finally {
            fx(() -> {
                window.view.close();
                window.context.close();
                window.stage.close();
                return null;
            });
        }
    }

    record Window(Stage stage, AppearanceContext context, AiWorkspace view) {}

    static final class Peer implements AgentConnection {
        boolean ready = true, occupied;
        int recoveries;
        Consumer<Status> observer = s -> {};

        public boolean available() {
            return true;
        }

        public boolean servicesReady() {
            return ready;
        }

        public boolean busy() {
            return occupied;
        }

        public Status status() {
            return new Status(State.READY, "");
        }

        public AutoCloseable observe(Consumer<Status> listener) {
            observer = listener;
            listener.accept(status());
            return () -> observer = s -> {};
        }

        void changed() {
            observer.accept(status());
        }

        public void events(Consumer<Event> listener) {}

        public void permissions(Function<Permission, CompletionStage<String>> handler) {}

        public CompletionStage<Void> connect(AcpSettings settings) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> login() {
            throw new AssertionError("No login in UI fixture");
        }

        public CompletionStage<String> newSession() {
            throw new AssertionError("No prompt in UI fixture");
        }

        public Turn prompt(String id, String text) {
            throw new AssertionError("No model in UI fixture");
        }

        public CompletionStage<Void> cancel(String id) {
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> recoverActivity() {
            recoveries++;
            return CompletableFuture.completedFuture(null);
        }

        public CompletionStage<Void> closeAsync() {
            return CompletableFuture.completedFuture(null);
        }
    }
}
