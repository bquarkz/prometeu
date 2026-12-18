package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.components.StudioTabs;
import p.studio.ui.javafx.data.DataTab;
import p.studio.ui.javafx.i18n.Messages;

@Tag("integration")
class StudioDataDesktopTest {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    @Test
    void dataEditsThroughTheFormAndKeepsTheSavedValueOnCancel() throws Exception {
        var root = Files.createDirectory(temporary.resolve("pong-data"));
        DataProbeFixture.copyTo(root);
        try (var app =
                        new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                                .web(WebApplicationType.NONE)
                                .headless(false)
                                .run();
                var workers = Executors.newFixedThreadPool(2);
                var session =
                        app.getBean(ProjectSessionFactory.class)
                                .open(app.getBean(ProjectCatalog.class).openProject(root))) {
            var errors = new CopyOnWriteArrayList<Throwable>();
            var appearance =
                    fx(() ->
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(
                                            message -> errors.add(new AssertionError(message))),
                                    FontResources.load(
                                            message -> errors.add(new AssertionError(message))),
                                    ignored -> {}));
            var stage = fx(Stage::new);
            try {
                var tab =
                        fx(() -> {
                            var data = new DataTab(appearance, session, workers, errors::add);
                            var tabs = new StudioTabs(new Tab("Other"), data);
                            appearance.attach(tabs);
                            stage.setScene(new Scene(tabs, 960, 600));
                            stage.show();
                            tabs.getSelectionModel().select(data);
                            return data;
                        });
                await(() ->
                        fx(() ->
                                ((ListView<?>) stage.getScene().lookup("#data-hierarchy"))
                                                .getItems()
                                                .size()
                                        == 2));
                fx(() -> {
                    ((ListView<?>) stage.getScene().lookup("#data-hierarchy"))
                            .getSelectionModel()
                            .selectLast();
                    return null;
                });
                await(() ->
                        fx(() ->
                                stage.getScene().lookup("#data-field-hp") instanceof TextField field
                                        && field.getText().equals("2")));
                await(() ->
                        fx(() ->
                                ((ListView<?>) stage.getScene().lookup("#data-uses"))
                                        .getItems().stream()
                                                .anyMatch(value ->
                                                        value.toString()
                                                                .contains("Exemplo.json"))));
                fx(() -> {
                    ((TextField) stage.getScene().lookup("#data-field-hp")).setText("19");
                    return null;
                });
                fire(stage, "data-cancel");
                await(() ->
                        fx(() ->
                                stage.getScene().lookup("#data-field-hp") instanceof TextField field
                                        && field.getText().equals("2")));
                fx(() -> {
                    ((TextField) stage.getScene().lookup("#data-field-hp")).setText("14");
                    return null;
                });
                fire(stage, "data-save");
                await(() ->
                        fx(() ->
                                stage.getScene().lookup("#data-field-hp") instanceof TextField field
                                        && field.getText().equals("14")
                                        && !field.isDisabled()
                                        && stage.getScene().lookup("#data-save").isDisabled()));
                assertEquals(
                        14,
                        new ObjectMapper()
                                .readTree(root.resolve("assets/data/turtle/asset.json").toFile())
                                .at("/values/hp")
                                .asInt());
                fx(() -> {
                    Platform.runLater(() -> {
                        var pane =
                                (DialogPane)
                                        Window.getWindows().stream()
                                                .filter(Window::isShowing)
                                                .map(window -> window.getScene().getRoot())
                                                .filter(DialogPane.class::isInstance)
                                                .findFirst()
                                                .orElseThrow();
                        var name = (TextField) pane.lookup("#data-new-name");
                        name.setText("enemies.moblin");
                        ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    });
                    ((Button) stage.getScene().lookup("#data-new")).fire();
                    return null;
                });
                await(() ->
                        fx(() ->
                                stage.getScene().lookup("#data-field-hp") instanceof TextField field
                                        && field.getText().equals("8")));
                assertFalse(Files.exists(root.resolve("assets/data/enemies/moblin/asset.json")));
                fire(stage, "data-save");
                await(() ->
                        fx(() ->
                                ((ListView<?>) stage.getScene().lookup("#data-hierarchy"))
                                                .getItems()
                                                .size()
                                        == 3));
                assertTrue(
                        tab.footerInformationProperty()
                                .get()
                                .endsWith("assets.data.enemies.moblin"));
                assertTrue(errors.isEmpty(), errors.toString());
            } finally {
                fx(() -> {
                    appearance.close();
                    stage.close();
                    return null;
                });
            }
        }
    }
}
