package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.assets.*;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.app.assets.SoundAssetFixture;
import p.studio.core.assets.FileImageLibrary;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.assets.AssetsTab;
import p.studio.ui.javafx.i18n.Messages;

/** Actual Assets controls, shared preview/publication, capacity projection and grant inspection. */
@Tag("integration")
class AssetAuthoringDesktopTest {
    @TempDir Path root;

    @BeforeAll
    static void toolkit() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(10, TimeUnit.SECONDS);
    }

    @AfterAll
    static void toolkitStop() {
        Platform.exit();
    }

    static <T> T fx(Supplier<T> work) throws Exception {
        var value = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                value.complete(work.get());
            } catch (Throwable failure) {
                value.completeExceptionally(failure);
            }
        });
        return value.get(10, TimeUnit.SECONDS);
    }

    interface Check {
        boolean get() throws Exception;
    }

    static void await(Check check) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!check.get()) {
            if (System.nanoTime() > end) fail("Assets flow did not finish");
            Thread.sleep(15);
        }
    }

    @Test
    void newAssetsViewPersistsFourGridCropsAndReopensProjectPixels() throws Exception {
        var reference = new ProjectReference("forest", "1", "pbs", 1, ProjectTarget.Game, root);
        var library = new FileImageLibrary(root, path -> () -> {});
        var art = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 32; y++)
            for (int x = 0; x < 32; x++) art.setRGB(x, y, (x < 16 ? 0xff207040 : 0xffa07030));
        var input = root.resolve("floresta.png");
        ImageIO.write(art, "png", input.toFile());
        var source = library.importPng(input, 16);
        var failures = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();
        try (var worker = Executors.newSingleThreadExecutor()) {
            var session =
                    (ProjectSession)
                            Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {ProjectSession.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "projectReference" -> reference;
                                                case "glyphBanks", "waves", "imageDrafts" ->
                                                        Optional.empty();
                                                case "images" ->
                                                        Optional.of(
                                                                new FileImageLibrary(
                                                                        root, path -> () -> {}));
                                                default ->
                                                        throw new UnsupportedOperationException(
                                                                method.getName());
                                            });
            var context =
                    fx(() ->
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(
                                            message -> failures.add(new AssertionError(message))),
                                    FontResources.load(
                                            message -> failures.add(new AssertionError(message))),
                                    value -> {}));
            var stage = fx(() -> new Stage());
            try {
                for (int opening = 0; opening < 2; opening++) {
                    var tab =
                            fx(() -> {
                                var assets = new AssetsTab(context, session, worker, failures::add);
                                var tabs = new TabPane(new Tab("Gameplay"), assets);
                                context.attach(tabs);
                                stage.setScene(new Scene(tabs, 900, 650));
                                stage.show();
                                tabs.getSelectionModel().select(assets);
                                return assets;
                            });
                    await(() ->
                            fx(() ->
                                    tab.getContent().lookup("#assets-sources")
                                                    instanceof javafx.scene.control.ListView<?> list
                                            && !list.getItems().isEmpty()));
                    fx(() -> {
                        ((javafx.scene.control.ListView<?>)
                                        tab.getContent().lookup("#assets-sources"))
                                .getSelectionModel()
                                .selectFirst();
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    tab.getContent().lookup("#assets-grid") instanceof Canvas canvas
                                            && canvas.getWidth() > 0
                                            && !tab.getContent().isDisable()));
                    if (opening == 0) {
                        fx(() -> {
                            ((javafx.scene.control.Button)
                                            tab.getContent().lookup("#assets-edit-import"))
                                    .fire();
                            return null;
                        });
                        await(() ->
                                fx(() ->
                                        Window.getWindows().stream()
                                                .anyMatch(w ->
                                                        w.getScene() != null
                                                                && w.getScene()
                                                                                .lookup(
                                                                                        "#image-import-dialog")
                                                                        != null)));
                        fx(() -> {
                            var dialog =
                                    Window.getWindows().stream()
                                            .map(w -> w.getScene().lookup("#image-import-dialog"))
                                            .filter(Objects::nonNull)
                                            .map(javafx.scene.control.DialogPane.class::cast)
                                            .findFirst()
                                            .orElseThrow();
                            ((javafx.scene.control.Button) dialog.lookup("#import-divide")).fire();
                            var ok =
                                    dialog.getButtonTypes().stream()
                                            .filter(t -> t.getButtonData().isDefaultButton())
                                            .findFirst()
                                            .orElseThrow();
                            ((javafx.scene.control.Button) dialog.lookupButton(ok)).fire();
                            return null;
                        });
                        await(() ->
                                library.get(source.id()).crops().size() == 4
                                        && fx(() ->
                                                tab.getContent().lookup("#assets-grid") != null));
                    }
                    assertEquals(4, library.list().getFirst().crops().size());
                    fx(() -> {
                        var snapshot = stage.getScene().snapshot(null);
                        var destination =
                                Path.of("build/asset-authoring-qualification/assets-library.png");
                        try {
                            Files.createDirectories(destination.getParent());
                            var capture =
                                    new BufferedImage(
                                            (int) snapshot.getWidth(),
                                            (int) snapshot.getHeight(),
                                            BufferedImage.TYPE_INT_ARGB);
                            for (int y = 0; y < capture.getHeight(); y++)
                                for (int x = 0; x < capture.getWidth(); x++)
                                    capture.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                            ImageIO.write(capture, "png", destination.toFile());
                        } catch (Exception failure) {
                            throw new RuntimeException(failure);
                        }
                        return null;
                    });
                }
                assertEquals(source.id(), library.list().getFirst().id());
                assertTrue(failures.isEmpty(), failures.toString());
            } finally {
                fx(() -> {
                    stage.close();
                    context.close();
                    return null;
                });
            }
        }
    }

    @Test
    void selectingImportedWavShowsItsWaveformAndPlaybackControl() throws Exception {
        SoundAssetFixture.copyTo(root);
        try (var app =
                        new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                                .web(WebApplicationType.NONE)
                                .headless(false)
                                .run();
                var worker = Executors.newSingleThreadExecutor();
                var project =
                        app.getBean(ProjectSessionFactory.class)
                                .open(app.getBean(ProjectCatalog.class).openProject(root))) {
            var errors = new CopyOnWriteArrayList<Throwable>();
            var context =
                    fx(() ->
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(s -> errors.add(new AssertionError(s))),
                                    FontResources.load(s -> errors.add(new AssertionError(s))),
                                    ignored -> {}));
            var stage = fx(Stage::new);
            try {
                var tab =
                        fx(() -> {
                            var assets = new AssetsTab(context, project, worker, errors::add);
                            var tabs = new TabPane(new Tab("Gameplay"), assets);
                            context.attach(tabs);
                            stage.setScene(new Scene(tabs, 900, 600));
                            stage.show();
                            tabs.getSelectionModel().select(assets);
                            return assets;
                        });
                await(() ->
                        fx(() -> {
                            var list = (ListView<?>) tab.getContent().lookup("#assets-sources");
                            return list.getItems().size() == 8
                                    && list.getItems().stream()
                                            .allMatch(row -> row.toString().startsWith("sources/"));
                        }));
                fx(() -> {
                    var list = (ListView<?>) tab.getContent().lookup("#assets-sources");
                    list.getSelectionModel()
                            .select(
                                    list.getItems().stream()
                                            .map(Object::toString)
                                            .toList()
                                            .indexOf("sources/22-kick.wav"));
                    return null;
                });
                await(() ->
                        fx(() ->
                                tab.getContent().lookup(".asset-waveform-peaks")
                                                instanceof javafx.scene.shape.Path peaks
                                        && peaks.getElements().size() > 2));
                var originalUses = List.of("assets.sfx.storm_eagle");
                var bothUses = List.of("assets.sfx.preview", "assets.sfx.storm_eagle");
                await(() -> fx(() -> usedBy(tab).equals(originalUses)));
                fx(() -> {
                    var sidebar = (Region) tab.getContent().lookup("#assets-uses");
                    var layout = (Region) tab.getContent().lookup("#assets-layout");
                    assertEquals(layout.getWidth() * .25, sidebar.getWidth(), 1);
                    return null;
                });
                fx(() -> {
                    var listen = (Button) tab.getContent().lookup("#assets-wav-listen");
                    var stop = (Button) tab.getContent().lookup("#assets-wav-stop");
                    var controls = listen.getParent();
                    controls.applyCss();
                    controls.layout();
                    var listenBounds = listen.getBoundsInParent();
                    var stopBounds = stop.getBoundsInParent();
                    assertEquals(listen.getWidth(), stop.getWidth());
                    assertEquals(listen.getWidth(), listen.getHeight());
                    assertTrue(listen.getText().isEmpty() && stop.getText().isEmpty());
                    assertEquals("Listen", listen.getAccessibleText());
                    listen.fire();
                    controls.applyCss();
                    controls.layout();
                    assertEquals("Pause", listen.getTooltip().getText());
                    assertTrue(listen.getText().isEmpty());
                    assertEquals(listenBounds, listen.getBoundsInParent());
                    assertEquals(stopBounds, stop.getBoundsInParent());
                    stop.fire();
                    controls.layout();
                    assertEquals("Listen", listen.getAccessibleText());
                    assertEquals(listenBounds, listen.getBoundsInParent());
                    assertEquals(stopBounds, stop.getBoundsInParent());
                    assertEquals("sources/22-kick.wav", tab.footerInformationProperty().get());
                    var details = tab.getContent().lookup("#assets-wav-details");
                    assertEquals(
                            4L,
                            details.lookupAll(".wav-details-value").stream()
                                    .map(node -> ((Label) node).getTextFill())
                                    .distinct()
                                    .count());
                    var fields =
                            details.lookupAll(".label").stream()
                                    .map(node -> ((Label) node).getText())
                                    .toList();
                    assertTrue(
                            fields.containsAll(
                                    List.of(
                                            "File size",
                                            "8,044 bytes",
                                            "Duration",
                                            "0.125 s",
                                            "Channels",
                                            "Mono (1)",
                                            "Sample rate",
                                            "32,000 Hz",
                                            "4,000 samples/channel")),
                            fields.toString());
                    var waveform = tab.getContent().lookup(".asset-waveform");
                    assertTrue(
                            controls.localToScene(controls.getLayoutBounds()).getMaxY()
                                    <= waveform.localToScene(waveform.getLayoutBounds()).getMinY());
                    assertTrue(
                            waveform.localToScene(waveform.getLayoutBounds()).getMaxY()
                                    <= details.localToScene(details.getLayoutBounds()).getMinY());
                    var preview = tab.getContent().lookup("#assets-wav-preview");
                    assertTrue(
                            preview.lookupAll(".label").stream()
                                    .noneMatch(node ->
                                            node instanceof Label label
                                                    && "sources/22-kick.wav"
                                                            .equals(label.getText())));
                    var seek = (Slider) tab.getContent().lookup("#assets-wav-seek");
                    seek.setValue(seek.getMax() / 2);
                    var time = (Label) tab.getContent().lookup("#assets-wav-time");
                    assertFalse(time.getText().startsWith("0:00.000"));
                    var loop = (ToggleButton) tab.getContent().lookup("#assets-wav-loop");
                    loop.fire();
                    assertTrue(loop.isSelected());
                    ((Button) tab.getContent().lookup("#assets-wav-stop")).fire();
                    assertEquals(0, seek.getValue());
                    ((Button) tab.getContent().lookup("#assets-refresh")).fire();
                    return null;
                });
                await(() -> fx(() -> !tab.getContent().isDisabled()));
                fx(() -> {
                    Platform.runLater(() -> {
                        var dialog =
                                Window.getWindows().stream()
                                        .filter(w -> w.isShowing())
                                        .map(w -> w.getScene().getRoot())
                                        .filter(DialogPane.class::isInstance)
                                        .map(DialogPane.class::cast)
                                        .findFirst()
                                        .orElseThrow();
                        ((TextField) dialog.lookup(".text-field")).setText("sfx.preview");
                        ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                    });
                    ((Button) tab.getContent().lookup("#assets-create-bank")).fire();
                    return null;
                });
                Path bank = root.resolve("assets/sfx/preview/bank.json");
                await(() -> fx(() -> usedBy(tab).equals(bothUses)));
                await(() ->
                        Files.isRegularFile(bank)
                                && fx(() ->
                                        !tab.getContent()
                                                .lookup("#assets-create-bank")
                                                .isDisabled()));
                var json = new ObjectMapper();
                for (String file : List.of("sources/10-synthbass.wav", "sources/23-tom.wav")) {
                    int before = json.readTree(bank.toFile()).required("samples").size();
                    fx(() -> {
                        var list = (ListView<?>) tab.getContent().lookup("#assets-sources");
                        list.getSelectionModel()
                                .select(
                                        list.getItems().stream()
                                                .map(Object::toString)
                                                .toList()
                                                .indexOf(file));
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    tab.getContent().lookup("#assets-destinations")
                                                    instanceof MenuButton choices
                                            && !choices.isDisabled()
                                            && choices.getItems().size() == 1));
                    fx(() -> {
                        var choices = (MenuButton) tab.getContent().lookup("#assets-destinations");
                        choices.show();
                        choices.hide();
                        assertEquals(originalUses, usedBy(tab));
                        assertEquals("Add selection to bank…", choices.getText());
                        assertEquals("assets.sfx.preview", choices.getItems().getFirst().getText());
                        return null;
                    });
                    assertEquals(before, json.readTree(bank.toFile()).required("samples").size());
                    fx(() -> {
                        var choices = (MenuButton) tab.getContent().lookup("#assets-destinations");
                        choices.show();
                        choices.getItems().getFirst().fire();
                        return null;
                    });
                    await(() -> fx(() -> usedBy(tab).equals(bothUses)));
                    assertEquals(
                            before + 1, json.readTree(bank.toFile()).required("samples").size());
                }
                assertTrue(errors.isEmpty(), errors.toString());
            } finally {
                fx(() -> {
                    stage.close();
                    context.close();
                    return null;
                });
            }
        }
    }

    private static List<String> usedBy(Tab tab) {
        var list = (ListView<?>) tab.getContent().lookup("#assets-uses");
        return list == null ? List.of() : list.getItems().stream().map(Object::toString).toList();
    }
}
