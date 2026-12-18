package p.studio.ui.javafx.window;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import p.studio.api.ai.AcpSettings;
import p.studio.api.ai.AgentConnection;
import p.studio.api.preferences.AgentSettingsStore;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.EditorTypeface;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.preferences.SettingsStore;

/** Exercises actual preference windows on the JavaFX thread. */
public final class SettingsDialogsDesktopFixture {
    private SettingsDialogsDesktopFixture() {}

    @SuppressWarnings("unchecked")
    public static CompletableFuture<Void> verify(AppearanceContext parent) {
        var result = new CompletableFuture<Void>();
        var initial = parent.settings();
        var owner = new Stage();
        owner.setScene(new Scene(new StackPane(), 800, 600));
        owner.show();
        var store =
                new SettingsStore() {
                    public PresentationSettings load() {
                        return initial;
                    }

                    public void save(PresentationSettings value) {}
                };
        var resources = new WindowResources(initial, store);
        var runtimeSaved = new AtomicReference<String>();
        RuntimeSettingsStore runtime =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String value) {
                        runtimeSaved.set(value);
                    }
                };
        AgentSettingsStore agent =
                new AgentSettingsStore() {
                    public AcpSettings load() {
                        return AcpSettings.defaults();
                    }

                    public void save(AcpSettings value) {}
                };
        try {
            Stage preferences =
                    SettingsDialogs.preferences(
                            owner,
                            resources,
                            parent,
                            null,
                            false,
                            runtime,
                            Runnable::run,
                            value -> {},
                            value -> {},
                            AcpSettings.defaults(),
                            agent,
                            AgentConnection.unavailable(),
                            value -> {});
            var scene = preferences.getScene();
            capture(scene, "settings-studio-categories");
            assertTrue(scene.lookup("#settings-page-appearance").isVisible());
            assertFalse(scene.lookup("#settings-page-editor").isVisible());
            ((ComboBox<Theme>) scene.lookup("#theme-select")).setValue(Theme.LIGHT);
            ((ToggleButton) scene.lookup("#settings-category-editor")).fire();
            assertTrue(scene.lookup("#settings-page-editor").isVisible());
            assertFalse(scene.lookup("#settings-page-appearance").isVisible());
            ((ComboBox<EditorTypeface>) scene.lookup("#editor-typeface-select"))
                    .setValue(EditorTypeface.JETBRAINS);
            ((ToggleButton) scene.lookup("#settings-category-runtime")).fire();
            ((TextField) scene.lookup("#global-runtime-path"))
                    .setText("/tmp/studio-fixture-runtime");
            ((ToggleButton) scene.lookup("#settings-category-appearance")).fire();
            assertEquals(Theme.LIGHT, ((ComboBox<Theme>) scene.lookup("#theme-select")).getValue());
            ((Button) scene.lookup("#settings-apply")).fire();
            Platform.runLater(() -> {
                try {
                    assertFalse(preferences.isShowing());
                    assertEquals(Theme.LIGHT, parent.settings().theme());
                    assertEquals(EditorTypeface.JETBRAINS, parent.settings().editorTypeface());
                    assertEquals("/tmp/studio-fixture-runtime", runtimeSaved.get());
                    Stage cancelled =
                            SettingsDialogs.preferences(
                                    owner,
                                    resources,
                                    parent,
                                    null,
                                    false,
                                    runtime,
                                    Runnable::run,
                                    value -> {},
                                    value -> {},
                                    AcpSettings.defaults(),
                                    agent,
                                    AgentConnection.unavailable(),
                                    value -> {});
                    var cancelledScene = cancelled.getScene();
                    ((ComboBox<Theme>) cancelledScene.lookup("#theme-select")).setValue(Theme.DARK);
                    ((ToggleButton) cancelledScene.lookup("#settings-category-editor")).fire();
                    ((ComboBox<EditorTypeface>) cancelledScene.lookup("#editor-typeface-select"))
                            .setValue(EditorTypeface.ROBOTO);
                    ((Button) cancelledScene.lookup("#settings-cancel")).fire();
                    assertEquals(Theme.LIGHT, parent.settings().theme());
                    assertEquals(EditorTypeface.JETBRAINS, parent.settings().editorTypeface());
                    var project =
                            new ProjectReference(
                                    "Fixture",
                                    "1",
                                    "pbs",
                                    1,
                                    ProjectTarget.Game,
                                    Path.of("/tmp"),
                                    null,
                                    null,
                                    1);
                    var saved = new AtomicReference<SettingsDialogs.ProjectSettings>();
                    Stage projectStage =
                            SettingsDialogs.project(
                                    owner,
                                    resources,
                                    parent,
                                    project,
                                    ProjectLocalStudioSetup.defaults(),
                                    false,
                                    null,
                                    runtime,
                                    (reference, setup) -> {},
                                    Runnable::run,
                                    saved::set,
                                    value -> {},
                                    true);
                    Platform.runLater(() -> {
                        try {
                            var projectScene = projectStage.getScene();
                            capture(projectScene, "settings-project-categories");
                            assertTrue(projectScene.lookup("#settings-page-saving").isVisible());
                            assertTrue(
                                    ((CheckBox) projectScene.lookup("#disposable-save"))
                                            .isWrapText());
                            assertFalse(
                                    projectScene.lookup("#settings-page-execution").isVisible());
                            ((TextField) projectScene.lookup("#memcard-path"))
                                    .setText("/tmp/test-save");
                            ((ToggleButton) projectScene.lookup("#settings-category-execution"))
                                    .fire();
                            ((ToggleButton) projectScene.lookup("#settings-category-saving"))
                                    .fire();
                            assertEquals(
                                    "/tmp/test-save",
                                    ((TextField) projectScene.lookup("#memcard-path")).getText());
                            ((Button) projectScene.lookup("#settings-apply")).fire();
                            Platform.runLater(() -> {
                                try {
                                    assertNotNull(saved.get());
                                    assertEquals(
                                            "/tmp/test-save", saved.get().setup().memcardPath());
                                    result.complete(null);
                                } catch (Throwable failure) {
                                    result.completeExceptionally(failure);
                                } finally {
                                    projectStage.close();
                                    owner.close();
                                    resources.close();
                                }
                            });
                        } catch (Throwable failure) {
                            projectStage.close();
                            owner.close();
                            resources.close();
                            result.completeExceptionally(failure);
                        }
                    });
                } catch (Throwable failure) {
                    owner.close();
                    resources.close();
                    result.completeExceptionally(failure);
                }
            });
        } catch (Throwable failure) {
            owner.close();
            resources.close();
            result.completeExceptionally(failure);
        }
        return result;
    }

    private static void capture(Scene scene, String name) throws Exception {
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var image = scene.snapshot(null);
        var directory =
                Path.of(System.getProperty("studio.ui.captureDir", "build/desktop-captures"));
        Files.createDirectories(directory);
        ImageIO.write(
                SwingFXUtils.fromFXImage(image, null),
                "png",
                directory.resolve(name + ".png").toFile());
    }
}
