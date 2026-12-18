package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.assets.GlyphDesktopSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.event.Event;
import javafx.geometry.Pos;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.api.assets.*;
import p.studio.api.assets.BankIndex;
import p.studio.api.assets.SoundBanks.Layer;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.ImageDraftStore;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.assets.*;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioTabs;
import p.studio.ui.javafx.i18n.*;
import p.studio.ui.javafx.shell.TabStatusFooter;

@Tag("integration")
class GlyphBanksIntegrationDesktopTest {
    @TempDir Path temp;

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

    @SuppressWarnings({"rawtypes", "unchecked"})
    static void selectFirstBank(TabPane tabs) throws Exception {
        await(() ->
                fx(() ->
                        tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                                && tree.getRoot() != null
                                && !tree.getRoot().getChildren().isEmpty()
                                && !tree.isDisabled()));
        fx(() -> {
            var tree = (TreeView) tabs.lookup("#banks-tree");
            tree.getSelectionModel().select((TreeItem) tree.getRoot().getChildren().getFirst());
            return null;
        });
    }

    static VBox bankRow(TabPane tabs, String address) {
        for (var node : tabs.lookupAll(".bank-tree-row")) {
            var row = (VBox) node;
            var top = (HBox) row.getChildren().getFirst();
            if (address.equals(((Label) top.getChildren().get(1)).getText())) return row;
        }
        throw new AssertionError("Missing bank row: " + address);
    }

    static void answerLeave(ButtonBar.ButtonData choice) {
        Platform.runLater(() -> {
            var dialog = openDialog("banks-leave-confirm");
            var type =
                    dialog.getButtonTypes().stream()
                            .filter(button -> button.getButtonData() == choice)
                            .findFirst()
                            .orElseThrow();
            ((Button) dialog.lookupButton(type)).fire();
        });
    }

    @Test
    void imageDraftReviewMovesOneLayerAndSharesTheRevision() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var drafts = new ImageDraftStore(fixture.images);
        var colors = List.of("00000000", "FFFFFFFF", "FF0000FF");
        var base = new ImageLibrary.Bitmap(1, 2, 1, colors, List.of(List.of(1, 1)));
        var glow = new ImageLibrary.Bitmap(1, 1, 1, colors, List.of(List.of(2)));
        var image =
                fixture.images.confirm(
                        new ImageLibrary.Source(
                                UUID.randomUUID().toString(),
                                null,
                                2,
                                1,
                                1,
                                List.of(),
                                null,
                                base,
                                "Base",
                                new ImageLibrary.Provenance("test", "1", null, null, null)));
        var composition =
                new ImageComposition(
                        2,
                        1,
                        colors,
                        0,
                        List.of(
                                new ImageComposition.Frame(
                                        150,
                                        List.of(
                                                new ImageComposition.Layer(null, null, 0, 0, base),
                                                new ImageComposition.Layer(
                                                        null, null, 1, 0, glow)))));
        var draft =
                drafts.create(
                        "Glow",
                        new ImageLibrary.Provenance("Pixelbolt", "0.23.0", null, null, null),
                        composition);
        var failures = new CopyOnWriteArrayList<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "images" -> Optional.of(fixture.images);
                                            case "imageDrafts" -> Optional.of(drafts);
                                            case "waves" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(fixture.banks);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new AssetsTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1000, 700));
                        stage.show();
                        return pane;
                    });
            Platform.runLater(() -> ((Button) tabs.lookup("#assets-review-drafts")).fire());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-chooser") != null)));
            Platform.runLater(() -> confirmDialog(openDialog("image-draft-chooser")));
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-review") != null)));
            Platform.runLater(() -> {
                var pane = openDialog("image-draft-review");
                ((ComboBox<?>) pane.lookup("#image-draft-layer")).getSelectionModel().select(1);
                ((Button) pane.lookup("#image-draft-move-0")).fire();
            });
            await(() -> drafts.get(draft.id()).revision() == 2);
            var updated = drafts.get(draft.id());
            assertEquals(List.of(2, 1), updated.frames().getFirst().rows().getFirst());
            assertEquals(List.of(1, 1), base.rows().getFirst());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-review") != null)));
            Platform.runLater(() ->
                    ((Button)
                                    openDialog("image-draft-review")
                                            .lookup("#image-draft-duplicate-frame"))
                            .fire());
            await(() -> drafts.get(draft.id()).revision() == 3);
            assertEquals(2, drafts.get(draft.id()).composition().frames().size());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-review") != null)));
            Platform.runLater(() ->
                    ((Button) openDialog("image-draft-review").lookup("#image-draft-add-layer"))
                            .fire());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-add-choice") != null)));
            Platform.runLater(() -> confirmDialog(openDialog("image-draft-add-choice")));
            await(() -> drafts.get(draft.id()).revision() == 4);
            assertEquals(
                    image.id(),
                    drafts.get(draft.id())
                            .composition()
                            .frames()
                            .getFirst()
                            .layers()
                            .getLast()
                            .sourceId());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-review") != null)));
            Platform.runLater(() -> confirmDialog(openDialog("image-draft-review")));
            await(() -> drafts.list().isEmpty());
            await(() ->
                    fx(() ->
                            tabs.lookup("#assets-edit-composition") instanceof Button button
                                    && !button.isDisabled()));
            Platform.runLater(() -> ((Button) tabs.lookup("#assets-edit-composition")).fire());
            await(() -> drafts.list().size() == 1);
            assertEquals(2, drafts.list().getFirst().composition().frames().size());
            await(() ->
                    fx(() ->
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .anyMatch(s -> s.lookup("#image-draft-review") != null)));
            fx(() -> {
                openDialog("image-draft-review").getScene().getWindow().hide();
                return null;
            });
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void selectsSoundBankAndPreviewsItsSamples() throws Exception {
        SoundAssetFixture.copyTo(temp);
        SoundAssetFixture.writeMonoPcm16(temp.resolve("sources/00-overdriveguitar.wav"), 1 << 20);
        Files.writeString(
                temp.resolve("src/main.pbs"),
                """
                declare global selected: int = 0;
                [Frame]
                fn frame() -> void {
                    selected = @@assets.sfx.storm_eagle/sound:kick;
                }
                """);
        try (var app =
                        new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                                .web(WebApplicationType.NONE)
                                .headless(false)
                                .run();
                var workers = Executors.newSingleThreadExecutor();
                var project =
                        app.getBean(ProjectSessionFactory.class)
                                .open(app.getBean(ProjectCatalog.class).openProject(temp))) {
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
                var tabs =
                        fx(() -> {
                            var pane =
                                    new TabPane(
                                            new Tab("Other"),
                                            new BanksTab(context, project, workers, errors::add));
                            context.attach(pane);
                            stage.setScene(new Scene(pane, 1024, 720));
                            stage.show();
                            pane.getSelectionModel().select(1);
                            return pane;
                        });
                selectBank(tabs, "sfx.storm_eagle");
                await(() ->
                        fx(() ->
                                tabs.lookup("#sound-bank-layers") instanceof ListView<?> list
                                        && list.getItems().size() == 8));
                fx(() -> {
                    var list = (ListView<?>) tabs.lookup("#sound-bank-layers");
                    list.getSelectionModel().select(3);
                    var kick = (Layer) list.getSelectionModel().getSelectedItem();
                    assertEquals("kick", kick.publicName());
                    assertEquals(
                            "sfx.storm_eagle", ((Label) tabs.lookup("#banks-address")).getText());
                    tabs.applyCss();
                    tabs.layout();
                    var type = (Label) bankRow(tabs, "sfx.storm_eagle").lookup(".bank-tree-type");
                    assertEquals("SFX", ((Text) type.lookup(".text")).getText());
                    assertEquals(type.getMinWidth(), type.getMaxWidth());
                    assertNull(tabs.lookup("#banks-atlas"));
                    return null;
                });
                await(() ->
                        fx(() ->
                                tabs.lookup(".asset-waveform-peaks")
                                                instanceof javafx.scene.shape.Path peaks
                                        && peaks.getElements().size() > 2));
                var over = PseudoClass.getPseudoClass("over-limit");
                fx(() -> {
                    var meter = (ProgressBar) tabs.lookup("#banks-capacity");
                    assertEquals(1.0, meter.getProgress());
                    assertTrue(meter.getPseudoClassStates().contains(over));
                    tabs.applyCss();
                    var fill =
                            ((javafx.scene.layout.Region) meter.lookup(".bar"))
                                    .getBackground()
                                    .getFills()
                                    .getFirst()
                                    .getFill();
                    assertEquals(Color.web("#d84b45"), fill);
                    var first =
                            tabs.lookupAll(".list-cell").stream()
                                    .filter(n ->
                                            n instanceof ListCell<?> cell
                                                    && cell.getIndex() == 0
                                                    && cell.getItem() instanceof Layer)
                                    .findFirst()
                                    .orElseThrow();
                    ((Button) first.lookup(".sound-layer-inclusion")).fire();
                    return null;
                });
                await(() ->
                        fx(() -> {
                            var meter = (ProgressBar) tabs.lookup("#banks-capacity");
                            return meter.getProgress() > 0
                                    && meter.getProgress() < 1
                                    && !meter.getPseudoClassStates().contains(over);
                        }));
                fx(() -> {
                    for (var theme : Theme.values()) {
                        context.update(context.settings().withTheme(theme));
                        tabs.applyCss();
                        tabs.layout();
                        var sheet = (Label) tabs.lookup("#banks-details-build-value");
                        var hierarchy =
                                (Label) bankRow(tabs, "sfx.storm_eagle").lookup(".bank-tree-build");
                        var included = (Button) tabs.lookup(".sound-layer-inclusion:included");
                        var excluded = (Button) tabs.lookup(".sound-layer-inclusion:excluded");
                        assertEquals(sheet.getTextFill(), hierarchy.getTextFill());
                        assertEquals(sheet.getTextFill(), included.getTextFill());
                        assertEquals(
                                sheet.getBackground().getFills().getFirst().getFill(),
                                included.getBackground().getFills().getFirst().getFill());
                        assertNotEquals(included.getTextFill(), excluded.getTextFill());
                        assertNotEquals(
                                included.getBackground().getFills().getFirst().getFill(),
                                excluded.getBackground().getFills().getFirst().getFill());
                    }
                    return null;
                });
                var bankFile = temp.resolve("assets/sfx/storm_eagle/bank.json");
                var originalBytes = Files.readAllBytes(bankFile);
                fx(() -> {
                    var list = (ListView<?>) tabs.lookup("#sound-bank-layers");
                    list.getSelectionModel().select(3);
                    ((Button) tabs.lookup("#sound-bank-up")).fire();
                    assertEquals(2, list.getSelectionModel().getSelectedIndex());
                    assertEquals(
                            1,
                            ((SoundBanks.Layer) list.getSelectionModel().getSelectedItem())
                                    .index());
                    assertArrayEquals(originalBytes, Files.readAllBytes(bankFile));
                    assertTrue(((Label) tabs.lookup("#banks-address")).getText().endsWith(" *"));
                    answerLeave(ButtonBar.ButtonData.CANCEL_CLOSE);
                    ((BanksTab) tabs.getTabs().get(1))
                            .beforeLeaving(() -> fail("Discarded a pending SFX order"));
                    assertEquals(2, list.getSelectionModel().getSelectedIndex());
                    ((Button) tabs.lookup("#sound-bank-cancel")).fire();
                    assertEquals(3, list.getSelectionModel().getSelectedIndex());
                    assertArrayEquals(originalBytes, Files.readAllBytes(bankFile));
                    ((Button) tabs.lookup("#sound-bank-down")).fire();
                    ((Button) tabs.lookup("#sound-bank-save")).fire();
                    return null;
                });
                await(() ->
                        fx(() ->
                                tabs.lookup("#sound-bank-save").isDisabled()
                                        && !tabs.lookup("#sound-bank-workarea").isDisabled()));
                assertEquals(
                        "kick",
                        new ObjectMapper()
                                .readTree(bankFile.toFile())
                                .at("/samples/4/public_name")
                                .asText());
                var sounds = project.soundBanks().orElseThrow();
                var original = sounds.list().getFirst();
                var reference = AssetReference.forAssetUuid(original.id());
                assertTrue(
                        sounds.dependencies(reference).stream()
                                .anyMatch(path -> path.endsWith("main.pbs")));
                assertThrows(IllegalStateException.class, () -> sounds.deleteBank(reference));
                var sample = sounds.layers(original.id()).getFirst();
                sounds.create("disposable", sample.sourceId());
                var glyph = project.glyphBanks().orElseThrow().createEmpty("disposable", 8);
                assertEquals(
                        "assets.glyph.disposable",
                        glyph.address(project.projectReference().rootPath().resolve("assets")));
                assertThrows(
                        IllegalArgumentException.class,
                        () -> sounds.create("assets.sfx.disposable", sample.sourceId()));
                fx(() -> {
                    ((Button) tabs.lookup("#banks-reload")).fire();
                    return null;
                });
                var disposable =
                        sounds.list().stream()
                                .filter(bank -> bank.address().endsWith(".disposable"))
                                .findFirst()
                                .orElseThrow();
                var disposableRef = AssetReference.forAssetUuid(disposable.id());
                var arena = temp.resolve("scenes/Test.json");
                Files.createDirectories(arena.getParent());
                var source = temp.resolve("src/main.pbs");
                var originalSource = Files.readString(source);
                Files.writeString(source, "");
                var module = Files.createDirectories(temp.resolve("src/sound"));
                Files.writeString(
                        module.resolve("mod.barrel"),
                        "pub struct PlaySoundBehaviour; pub rom Settings;");
                Files.writeString(
                        module.resolve("play.pbs"),
                        """
                        import { SfxDef } from @core:assets;
                        import { Behaviour } from @core:scene/arena;
                        import { GameObject } from @core:scene/arena;
                        [Behaviour(name="PlaySoundBehaviour")]
                        rom Settings { [Bank(type=Sfx, route=sound)] sample: SfxDef; }
                        declare struct PlaySoundBehaviour with Behaviour(settings: Settings) {
                            ctor attach(owner: GameObject, settings: Settings) { this.settings = settings; }
                        }
                        """);
                Files.writeString(
                        arena,
                        """
                        {"gameObjects":[{"id":"player","name":"Player","behaviours":["PlaySoundBehaviour"],"behaviourProperties":{"PlaySoundBehaviour":{"sample":{
                        "bank":"%s","member":"%s"}}}}]}
                        """
                                .formatted(
                                        disposable.id(),
                                        sounds.layers(disposable.id()).getFirst().id()));
                var location = "scenes/Test.json / Player / PlaySoundBehaviour.sample";
                assertTrue(sounds.dependencies(disposableRef).contains(location));
                assertTrue(
                        assertThrows(
                                        IllegalStateException.class,
                                        () -> sounds.deleteBank(disposableRef))
                                .getMessage()
                                .contains(location));
                assertTrue(Files.exists(temp.resolve("assets/sfx/disposable/asset.json")));
                Files.delete(arena);
                Files.writeString(source, originalSource);
                selectBank(tabs, "sfx.disposable");
                await(() ->
                        fx(() ->
                                !tabs.lookup("#banks-delete").isDisabled()
                                        && ((Label) tabs.lookup("#banks-address"))
                                                .getText()
                                                .equals("sfx.disposable")));
                for (var answer : List.of(ButtonType.CANCEL, ButtonType.OK)) {
                    fx(() -> {
                        Platform.runLater(() ->
                                ((Button) openDialog("banks-delete-confirm").lookupButton(answer))
                                        .fire());
                        ((Button) tabs.lookup("#banks-delete")).fire();
                        return null;
                    });
                    if (answer == ButtonType.CANCEL)
                        assertTrue(Files.exists(temp.resolve("assets/sfx/disposable/asset.json")));
                }
                await(() ->
                        fx(() ->
                                findTreeItem(
                                                ((TreeView<?>) tabs.lookup("#banks-tree"))
                                                        .getRoot(),
                                                "sfx.disposable")
                                        == null));
                assertFalse(Files.exists(temp.resolve("assets/sfx/disposable/bank.json")));
                assertTrue(Files.isRegularFile(temp.resolve(sample.path())));
                assertEquals(List.of(original), sounds.choices(sample.sourceId()).uses());
                assertTrue(fx(() -> tabs.lookup("#banks-delete").isDisabled()));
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

    @Test
    void atlasUsesRealPixelRectanglesAndExpandsWithoutChangingUsage() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var bitmap = new BufferedImage(96, 256, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 256; y++)
            for (int x = 0; x < 96; x++) bitmap.setRGB(x, y, x < 32 ? 0xffff0000 : 0xff0000ff);
        var file = temp.resolve("mixed-sprites.png");
        ImageIO.write(bitmap, "png", file.toFile());
        var source = fixture.images.importPng(file, 16);
        var robotCrop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0, 32, 32);
        var rackCrop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 32, 0, 64, 256);
        source =
                fixture.images.confirm(
                        new ImageLibrary.Source(
                                source.id(),
                                source.path(),
                                96,
                                256,
                                16,
                                List.of(robotCrop, rackCrop),
                                new ImageLibrary.Recipe("png", 1, "free", 16, 16),
                                source.bitmap()));
        var bank =
                fixture.banks.create(
                        "real_sizes",
                        source.id(),
                        List.of(robotCrop.id(), rackCrop.id()),
                        AssetStudioGlyphSpecialization.SPRITES);
        var entries = fixture.banks.entries(bank.reference());
        String robot = entries.get(0).id(), rack = entries.get(1).id();
        var initial = fixture.banks.positionsPixels(bank.reference(), entries);
        assertEquals(new GlyphBanks.Point(0, 0), initial.get(robot));
        assertEquals(new GlyphBanks.Point(32, 0), initial.get(rack));
        var failures = new CopyOnWriteArrayList<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(fixture.banks);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> failures.add(new AssertionError(message))),
                                FontResources.load(
                                        message -> failures.add(new AssertionError(message))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        return pane;
                    });
            selectBank(tabs, "glyph.real_sizes");
            await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
            var atlas = fx(() -> (Canvas) tabs.lookup("#banks-atlas"));
            var tab = (BanksTab) tabs.getTabs().get(0);
            fx(() -> {
                assertEquals(528, atlas.getWidth());
                assertEquals(528, atlas.getHeight());
                var image = atlas.snapshot(null, null).getPixelReader();
                assertEquals(0xffff0000, image.getArgb(31, 31));
                assertEquals(0xff0000ff, image.getArgb(95, 255));
                assertNotEquals(0xff0000ff, image.getArgb(96, 255));
                assertEquals(
                        "17408 / 262144 pixels",
                        ((ProgressBar) tabs.lookup("#banks-capacity")).getAccessibleText());
                return null;
            });
            click(atlas, 1, 1);
            drag(atlas, 1, 1, 17, 1);
            assertEquals(initial, fx(() -> draftPixelPositions(tab)));
            drag(atlas, 1, 1, 521, 1);
            var moved = new GlyphBanks.Point(520, 0);
            assertEquals(moved, fx(() -> draftPixelPositions(tab).get(robot)));
            assertEquals(
                    616, fx(() -> ((javafx.scene.layout.Region) atlas.getParent()).getPrefWidth()));
            fx(() -> {
                ((Button) tabs.lookup("#banks-save-atlas")).fire();
                return null;
            });
            await(() ->
                    fixture.banks
                            .positionsPixels(bank.reference(), entries)
                            .get(robot)
                            .equals(moved));
            assertEquals(
                    initial.get(rack),
                    fixture.banks.positionsPixels(bank.reference(), entries).get(rack));
            fx(() -> {
                tab.invalidate();
                return null;
            });
            selectBank(tabs, "glyph.real_sizes");
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-atlas") instanceof Canvas
                                    && !tabs.lookup("#banks-tree").isDisabled()));
            assertEquals(moved, fx(() -> draftPixelPositions(tab).get(robot)));
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void expandedAtlasNavigatesAtMaximumZoom() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var bitmap = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++) bitmap.setRGB(x, y, x % 2 == 0 ? 0xffff0000 : 0xff0000ff);
        var file = temp.resolve("navigation.png");
        ImageIO.write(bitmap, "png", file.toFile());
        var source = fixture.images.importPng(file, 8);
        var crop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0);
        source = fixture.images.saveCrops(source.id(), List.of(crop));
        fixture.banks.create("navigation", source.id(), List.of(crop.id()));
        var failures = new CopyOnWriteArrayList<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(fixture.banks);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectBank(tabs, "glyph.navigation");
            await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
            fx(() -> {
                var atlas = (Canvas) tabs.lookup("#banks-atlas");
                var slider = (Slider) tabs.lookup("#banks-zoom-slider");
                assertNotNull(slider.getAccessibleText());
                slider.setValue(8);
                assertTrue(atlas.getWidth() <= 1280);
                assertTrue(atlas.getHeight() <= 900);
                slider.setValue(20);
                assertEquals(16, slider.getValue());
                assertTrue(atlas.getWidth() <= 1280);
                assertTrue(atlas.getHeight() <= 900);
                assertEquals("16.00×", ((Label) tabs.lookup("#banks-zoom-label")).getText());
                tabs.applyCss();
                tabs.layout();
                var bounds = atlas.localToScene(atlas.getBoundsInLocal());
                assertTrue(bounds.getWidth() <= 1280);
                assertTrue(bounds.getHeight() <= 900);
                var point = atlas.sceneToLocal(bounds.getMinX() + 80, bounds.getMinY() + 80);
                atlas.getOnMouseMoved()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_MOVED,
                                        point.getX(),
                                        point.getY(),
                                        MouseButton.NONE,
                                        false,
                                        false));
                assertEquals(
                        "X: 5  Y: 5", ((Label) tabs.lookup("#banks-hover-coordinates")).getText());
                return null;
            });
            fx(() -> {
                var atlas = (Canvas) tabs.lookup("#banks-atlas");
                var origin = atlas.localToScene(0, 0);
                var raw = atlas.snapshot(null, null).getPixelReader();
                assertEquals(0xffff0000, raw.getArgb(15, 4), "canvas edge");
                assertEquals(0xff0000ff, raw.getArgb(16, 4), "canvas next");
                var pixels = stage.getScene().snapshot(null).getPixelReader();
                assertEquals(
                        0xffff0000,
                        pixels.getArgb((int) origin.getX() + 4, (int) origin.getY() + 4),
                        "first");
                assertEquals(
                        0xff0000ff,
                        pixels.getArgb((int) origin.getX() + 20, (int) origin.getY() + 4),
                        "second");
                assertEquals(
                        0xffff0000,
                        pixels.getArgb((int) origin.getX() + 15, (int) origin.getY() + 4),
                        "last red");
                assertEquals(
                        0xff0000ff,
                        pixels.getArgb((int) origin.getX() + 16, (int) origin.getY() + 4),
                        "first blue");
                return null;
            });
            var atlas = fx(() -> (Canvas) tabs.lookup("#banks-atlas"));
            click(atlas, 8, 8);
            fx(() -> {
                assertTrue(((Label) tabs.lookup("#banks-selected-slot")).getText().contains("0"));
                var slider = (Slider) tabs.lookup("#banks-zoom-slider");
                slider.setValue(15.75);
                Event.fireEvent(
                        atlas,
                        new ScrollEvent(
                                ScrollEvent.SCROLL,
                                8,
                                8,
                                8,
                                8,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false,
                                0,
                                40,
                                0,
                                40,
                                ScrollEvent.HorizontalTextScrollUnits.NONE,
                                0,
                                ScrollEvent.VerticalTextScrollUnits.NONE,
                                0,
                                0,
                                null));
                assertEquals(16, slider.getValue());
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#banks-minimap-toggle").isDisabled()));
            fx(() -> {
                ((ToggleButton) tabs.lookup("#banks-minimap-toggle")).fire();
                var map = (Canvas) tabs.lookup("#banks-minimap-canvas");
                assertTrue(map.isVisible());
                map.getOnMousePressed()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_PRESSED,
                                        130,
                                        130,
                                        MouseButton.PRIMARY,
                                        true,
                                        false));
                return null;
            });
            await(() ->
                    fx(() -> {
                        var scroll = (ScrollPane) tabs.lookup("#banks-atlas-scroll");
                        return scroll.getHvalue() > 0 && scroll.getVvalue() > 0;
                    }));
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void bankWorkspaceStartsEmptyShowsProgressAndIgnoresStaleLoads() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var first = fixture.banks.createEmpty("assets.slow", 16);
        var second = fixture.banks.createEmpty("assets.fast", 16);
        var firstStarted = new CountDownLatch(1);
        var finishFirst = new CountDownLatch(1);
        var firstFinished = new CountDownLatch(1);
        var entryCalls = new AtomicInteger();
        var failures = new CopyOnWriteArrayList<Throwable>();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("entries")) {
                                        entryCalls.incrementAndGet();
                                        if (args[0].equals(first.reference())) {
                                            firstStarted.countDown();
                                            if (!finishFirst.await(20, TimeUnit.SECONDS))
                                                throw new IllegalStateException(
                                                        "load test timed out");
                                        }
                                    }
                                    try {
                                        var value = method.invoke(fixture.banks, args);
                                        if (method.getName().equals("entries")
                                                && args[0].equals(first.reference()))
                                            firstFinished.countDown();
                                        return value;
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new Tab("Outra"),
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(1);
                        return pane;
                    });
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                                    && tree.getRoot() != null
                                    && !tree.isDisabled()));
            fx(() -> {
                var tree = (TreeView<?>) tabs.lookup("#banks-tree");
                assertNull(tree.getSelectionModel().getSelectedItem());
                assertEquals(0, entryCalls.get());
                assertNull(tabs.lookup("#banks-workarea"));
                assertNull(tabs.lookup("#banks-address"));
                assertNull(tabs.lookup("#banks-workspace-loading"));
                return null;
            });
            selectBank(tabs, "glyph.slow");
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
            fx(() -> {
                assertTrue(
                        ((ProgressIndicator) tabs.lookup("#banks-workspace-loading"))
                                .isIndeterminate());
                assertNull(tabs.lookup("#banks-asset-sheet"));
                assertNull(tabs.lookup("#banks-workarea"));
                assertNull(tabs.lookup("#banks-address"));
                assertFalse(tabs.lookup("#banks-tree").isDisabled());
                return null;
            });
            selectBank(tabs, "glyph.fast");
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-address") instanceof Label label
                                    && label.getText().equals("glyph.fast")));
            assertEquals(2, entryCalls.get());
            finishFirst.countDown();
            assertTrue(firstFinished.await(10, TimeUnit.SECONDS));
            Thread.sleep(150);
            fx(() -> {
                assertEquals("glyph.fast", ((Label) tabs.lookup("#banks-address")).getText());
                assertNull(tabs.lookup("#banks-workspace-loading"));
                tabs.getSelectionModel().select(0);
                tabs.getSelectionModel().select(1);
                assertNull(tabs.lookup("#banks-workarea"));
                assertNull(
                        ((TreeView<?>) tabs.lookup("#banks-tree"))
                                .getSelectionModel()
                                .getSelectedItem());
                return null;
            });
            selectBank(tabs, "glyph.fast");
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-address") instanceof Label label
                                    && label.getText().equals("glyph.fast")));
            assertEquals(2, entryCalls.get());
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            finishFirst.countDown();
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void bankDetailsSaveShowsLoadingUntilReloadAndRestoresOnFailure() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        fixture.fixture.glyph("loading", false);
        var saving = new CountDownLatch(1);
        var finishSave = new CountDownLatch(1);
        var reloading = new CountDownLatch(1);
        var finishReload = new CountDownLatch(1);
        var saved = new AtomicBoolean();
        var failNext = new AtomicBoolean();
        var failures = new CopyOnWriteArrayList<Throwable>();
        var listCalls = new AtomicInteger();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("list")
                                            || method.getName().equals("hierarchy")
                                            || method.getName().equals("openHierarchy"))
                                        listCalls.incrementAndGet();
                                    if (method.getName().equals("saveProperties")) {
                                        if (failNext.getAndSet(false))
                                            throw new IllegalStateException("save failed");
                                        saving.countDown();
                                        if (!finishSave.await(20, TimeUnit.SECONDS))
                                            throw new IllegalStateException("save timed out");
                                    }
                                    if (method.getName().equals("details")
                                            && saved.compareAndSet(true, false)) {
                                        reloading.countDown();
                                        if (!finishReload.await(20, TimeUnit.SECONDS))
                                            throw new IllegalStateException("reload timed out");
                                    }
                                    try {
                                        var value = method.invoke(fixture.banks, args);
                                        if (method.getName().equals("saveProperties"))
                                            saved.set(true);
                                        return value;
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectFirstBank(tabs);
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-edit-details") instanceof Button button
                                    && !button.isDisabled()));
            int beforeSave = listCalls.get();
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("banks-details-dialog");
                    ((TextArea) dialog.lookup("#banks-details-description")).setText("Salvo");
                    confirmDialog(dialog);
                });
                ((Button) tabs.lookup("#banks-edit-details")).fire();
                return null;
            });
            assertTrue(saving.await(10, TimeUnit.SECONDS));
            fx(() -> {
                assertTrue(
                        ((ProgressIndicator) tabs.lookup("#banks-workspace-loading"))
                                .isIndeterminate());
                assertNull(tabs.lookup("#banks-asset-sheet"));
                return null;
            });
            finishSave.countDown();
            assertTrue(reloading.await(10, TimeUnit.SECONDS));
            fx(() -> {
                assertNotNull(tabs.lookup("#banks-workspace-loading"));
                assertNull(tabs.lookup("#banks-asset-sheet"));
                return null;
            });
            finishReload.countDown();
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-description") instanceof Label label
                                    && label.getText().equals("Salvo")));
            assertTrue(failures.isEmpty(), failures.toString());
            assertEquals(
                    beforeSave,
                    listCalls.get(),
                    "Saving a description should not rescan the bank hierarchy");
            failNext.set(true);
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("banks-details-dialog");
                    ((TextArea) dialog.lookup("#banks-details-description")).setText("Falha");
                    confirmDialog(dialog);
                });
                ((Button) tabs.lookup("#banks-edit-details")).fire();
                return null;
            });
            await(() ->
                    !failures.isEmpty()
                            && fx(() -> tabs.lookup("#banks-description") instanceof Label));
            fx(() -> {
                assertNull(tabs.lookup("#banks-workspace-loading"));
                assertEquals("Salvo", ((Label) tabs.lookup("#banks-description")).getText());
                return null;
            });
        } finally {
            finishSave.countDown();
            finishReload.countDown();
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void bankDetailsDisplayAndEditSettingsWithCancelRollback() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var reference = fixture.fixture.glyph("settings", false, null);
        var bank =
                fixture.banks.list().stream()
                        .filter(b -> b.reference().equals(reference))
                        .findFirst()
                        .orElseThrow();
        var before = GlyphBanks.Settings.from(bank);
        var manifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        var failures = new CopyOnWriteArrayList<Throwable>();
        var listCalls = new AtomicInteger();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("list")
                                            || method.getName().equals("hierarchy")
                                            || method.getName().equals("openHierarchy"))
                                        listCalls.incrementAndGet();
                                    try {
                                        return method.invoke(fixture.banks, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectFirstBank(tabs);
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-edit-details") instanceof Button button
                                    && !button.isDisabled()));
            int beforeSave = listCalls.get();
            fx(() -> {
                assertEquals(
                        "Nenhum", ((Label) tabs.lookup("#banks-details-subtype-value")).getText());
                assertEquals(
                        "Sem preload",
                        ((Label) tabs.lookup("#banks-details-preload-value")).getText());
                assertEquals(
                        before.included() ? "Incluído" : "Excluído",
                        ((Label) tabs.lookup("#banks-details-build-value")).getText());
                tabs.applyCss();
                tabs.layout();
                var detail = (VBox) tabs.lookup("#banks-details-properties");
                assertEquals(3, detail.getChildren().size());
                var scroll = (ScrollPane) tabs.lookup("#banks-description-scroll");
                assertEquals(ScrollPane.ScrollBarPolicy.NEVER, scroll.getHbarPolicy());
                assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, scroll.getVbarPolicy());
                assertTrue(
                        scroll.localToScene(scroll.getBoundsInLocal()).getMinX()
                                > detail.localToScene(detail.getBoundsInLocal()).getMaxX());
                for (var chip : detail.getChildren()) {
                    assertEquals(
                            detail.getChildren().getFirst().getBoundsInParent().getWidth(),
                            chip.getBoundsInParent().getWidth(),
                            0.01);
                }
                var statuses = (HBox) bankRow(tabs, "glyph.settings").getChildren().getLast();
                for (int i = 1; i < 3; i++)
                    assertEquals(
                            ((Label) statuses.getChildren().get(i)).getBackground(),
                            ((Label) detail.getChildren().get(i)).getBackground());
                assertNotEquals(
                        ((Label) detail.getChildren().get(0)).getBackground(),
                        ((Label) detail.getChildren().get(1)).getBackground());
                assertNotEquals(
                        ((Label) detail.getChildren().get(1)).getBackground(),
                        ((Label) detail.getChildren().get(2)).getBackground());
                var description = (Label) tabs.lookup("#banks-description");
                description.setText("Descrição longa\n".repeat(12));
                tabs.layout();
                assertTrue(description.getHeight() > scroll.getViewportBounds().getHeight());
                scroll.setVvalue(1);
                assertEquals(1, scroll.getVvalue());
                description.setText("");
                return null;
            });
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("banks-details-dialog");
                    ((ToggleButton) dialog.lookup("#banks-details-subtype-sprites")).fire();
                    ((ToggleButton) dialog.lookup("#banks-details-preload-on")).fire();
                    ((ToggleButton)
                                    dialog.lookup(
                                            before.included()
                                                    ? "#banks-details-build-excluded"
                                                    : "#banks-details-build-included"))
                            .fire();
                    ((TextArea) dialog.lookup("#banks-details-description")).setText("Cancelado");
                    ((Button) dialog.lookupButton(ButtonType.CANCEL)).fire();
                });
                ((Button) tabs.lookup("#banks-edit-details")).fire();
                return null;
            });
            assertArrayEquals(manifest, Files.readAllBytes(bank.root().resolve("asset.json")));
            assertEquals(
                    before,
                    GlyphBanks.Settings.from(
                            fixture.banks.list().stream()
                                    .filter(b -> b.reference().equals(reference))
                                    .findFirst()
                                    .orElseThrow()));
            assertEquals("", fixture.banks.details(reference).description());
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("banks-details-dialog");
                    ((ToggleButton) dialog.lookup("#banks-details-subtype-sprites")).fire();
                    ((ToggleButton) dialog.lookup("#banks-details-preload-on")).fire();
                    ((ToggleButton)
                                    dialog.lookup(
                                            before.included()
                                                    ? "#banks-details-build-excluded"
                                                    : "#banks-details-build-included"))
                            .fire();
                    ((TextArea) dialog.lookup("#banks-details-description"))
                            .setText("Ficha atualizada");
                    confirmDialog(dialog);
                });
                ((Button) tabs.lookup("#banks-edit-details")).fire();
                return null;
            });
            await(() ->
                    fx(() ->
                            !tabs.lookup("#banks-tree").isDisabled()
                                    && ((Label) tabs.lookup("#banks-details-subtype-value"))
                                            .getText()
                                            .equals("Sprites")
                                    && ((Label) tabs.lookup("#banks-description"))
                                            .getText()
                                            .equals("Ficha atualizada")));
            var after =
                    fixture.banks.list().stream()
                            .filter(b -> b.reference().equals(reference))
                            .findFirst()
                            .orElseThrow();
            assertEquals(AssetStudioGlyphSpecialization.SPRITES, after.specialization());
            assertTrue(after.preload());
            assertEquals(!before.included(), after.included());
            fx(() -> {
                assertEquals(
                        "Preload", ((Label) tabs.lookup("#banks-details-preload-value")).getText());
                assertEquals(
                        after.included() ? "Incluído" : "Excluído",
                        ((Label) tabs.lookup("#banks-details-build-value")).getText());
                tabs.applyCss();
                tabs.layout();
                var statuses = (HBox) bankRow(tabs, "glyph.settings").getChildren().getLast();
                assertEquals("Sprites", ((Label) statuses.getChildren().getFirst()).getText());
                assertEquals("Preload", ((Label) statuses.getChildren().get(1)).getText());
                assertEquals(
                        after.included() ? "Incluído" : "Excluído",
                        ((Label) statuses.getChildren().get(2)).getText());
                return null;
            });
            assertTrue(failures.isEmpty(), failures.toString());
            assertEquals(
                    beforeSave,
                    listCalls.get(),
                    "Saving settings should update the hierarchy without a full scan");
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void bankHierarchyShowsTypeNameAndStatusInOrderAndRefreshes() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var first = fixture.banks.createEmpty("assets.characters.link", 16);
        var second = fixture.banks.createEmpty("assets.fields.forest", 16);
        var kind = AssetStudioGlyphSpecialization.SPRITES;
        var sprite =
                new GlyphBanks.Bank(
                        first.reference(),
                        first.name(),
                        first.root(),
                        first.tileSize(),
                        first.used(),
                        first.capacity(),
                        true,
                        true,
                        kind,
                        true);
        var forest =
                new GlyphBanks.Bank(
                        second.reference(),
                        second.name(),
                        second.root(),
                        second.tileSize(),
                        second.used(),
                        second.capacity(),
                        false,
                        false,
                        AssetStudioGlyphSpecialization.NONE,
                        false);
        var items = new AtomicReference<>(List.of(sprite, forest));
        var failures = new CopyOnWriteArrayList<Throwable>();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("openHierarchy"))
                                        return BankIndex.of(items.get(), GlyphBanks.Bank::root);
                                    try {
                                        return method.invoke(fixture.banks, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-tree") instanceof TreeView<?> tree
                                    && tree.getRoot() != null
                                    && !tree.isDisabled()));
            fx(() -> {
                tabs.applyCss();
                tabs.layout();
                var row = bankRow(tabs, "glyph.characters.link");
                var top = (HBox) row.getChildren().getFirst();
                var statuses = (HBox) row.getChildren().getLast();
                assertEquals(
                        List.of("GLYPH", "glyph.characters.link"),
                        top.getChildren().stream().map(n -> ((Label) n).getText()).toList());
                assertEquals(Pos.CENTER_LEFT, top.getAlignment());
                assertEquals(
                        List.of("Sprites", "Preload", "Incluído"),
                        statuses.getChildren().stream().map(n -> ((Label) n).getText()).toList());
                assertEquals(Pos.CENTER_RIGHT, statuses.getAlignment());
                assertEquals(
                        "Banco de glifos",
                        ((Label) top.getChildren().getFirst()).getTooltip().getText());
                assertEquals(
                        "Pré-carregamento configurado",
                        ((Label) statuses.getChildren().get(1)).getTooltip().getText());
                assertEquals(
                        "Incluído no build",
                        ((Label) statuses.getChildren().get(2)).getTooltip().getText());
                var otherRow = bankRow(tabs, "glyph.fields.forest");
                var other = (HBox) otherRow.getChildren().getLast();
                assertFalse(other.getChildren().get(0).isManaged());
                assertEquals("Sem preload", ((Label) other.getChildren().get(1)).getText());
                assertEquals(
                        "Não pré-carregado",
                        ((Label) other.getChildren().get(1)).getTooltip().getText());
                assertEquals("Excluído", ((Label) other.getChildren().get(2)).getText());
                assertTrue(
                        ((Label) other.getChildren().get(2))
                                .getTooltip()
                                .getText()
                                .contains("Não registrado"));
                assertEquals(
                        ((Label) statuses.getChildren().get(1)).getWidth(),
                        ((Label) other.getChildren().get(1)).getWidth(),
                        .1);
                assertEquals(
                        ((Label) statuses.getChildren().get(2)).getWidth(),
                        ((Label) other.getChildren().get(2)).getWidth(),
                        .1);
                assertEquals(
                        ((Label) top.getChildren().getFirst()).getWidth(),
                        ((Label)
                                        ((HBox) otherRow.getChildren().getFirst())
                                                .getChildren()
                                                .getFirst())
                                .getWidth(),
                        .1);
                for (var n :
                        List.of(
                                statuses.getChildren().get(0),
                                statuses.getChildren().get(1),
                                statuses.getChildren().get(2),
                                other.getChildren().get(1),
                                other.getChildren().get(2))) {
                    var chip = (Label) n;
                    assertEquals(chip.getText(), ((Text) chip.lookup(".text")).getText());
                }
                var snap = tabs.snapshot(null, null);
                var out =
                        new BufferedImage(
                                (int) snap.getWidth(),
                                (int) snap.getHeight(),
                                BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < out.getHeight(); y++)
                    for (int x = 0; x < out.getWidth(); x++)
                        out.setRGB(x, y, snap.getPixelReader().getArgb(x, y));
                var target = Path.of("build/asset-authoring-qualification/bank-hierarchy.png");
                Files.createDirectories(target.getParent());
                ImageIO.write(out, "png", target.toFile());
                return null;
            });
            items.set(
                    List.of(
                            new GlyphBanks.Bank(
                                    first.reference(),
                                    first.name(),
                                    first.root(),
                                    first.tileSize(),
                                    first.used(),
                                    first.capacity(),
                                    false,
                                    false,
                                    AssetStudioGlyphSpecialization.UI,
                                    true),
                            forest));
            fx(() -> {
                ((BanksTab) tabs.getTabs().getFirst()).invalidate();
                return null;
            });
            await(() ->
                    fx(() -> {
                        tabs.applyCss();
                        tabs.layout();
                        var statuses =
                                (HBox)
                                        bankRow(tabs, "glyph.characters.link")
                                                .getChildren()
                                                .getLast();
                        return ((Label) statuses.getChildren().get(2)).getText().equals("Excluído")
                                && ((Label) statuses.getChildren().getFirst())
                                        .getText()
                                        .equals("UI");
                    }));
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    private static ColorPicker paletteSlot(DialogPane variant, int slot) {
        return (ColorPicker)
                ((FlowPane) variant.lookup("#palette-variant-colors")).getChildren().get(slot);
    }

    private static Stage openCustomColor(ColorPicker picker) {
        picker.show();
        return Window.getWindows().stream()
                .filter(Stage.class::isInstance)
                .map(Stage.class::cast)
                .filter(stage ->
                        stage.getScene().getRoot().getStyleClass().contains("custom-color-dialog"))
                .findFirst()
                .orElseThrow();
    }

    private static void setCustomColor(
            DialogPane variant, int slot, int red, int green, int blue, int opacity) {
        var stage = openCustomColor(paletteSlot(variant, slot));
        var root = stage.getScene().getRoot();
        assertTrue(root.getStyleClass().contains("studio-root"));
        ((ToggleButton) root.lookup(".center-pill")).fire(); // RGB tab in JavaFX Custom Color
        var channels =
                root.lookupAll("#settings-pane .slider").stream()
                        .map(Slider.class::cast)
                        .sorted(Comparator.comparingInt(GridPane::getRowIndex))
                        .toList();
        assertEquals(4, channels.size());
        channels.get(0).setValue(red);
        channels.get(1).setValue(green);
        channels.get(2).setValue(blue);
        channels.get(3).setValue(opacity);
        root.lookupAll("#buttons-hbox .button").stream()
                .map(Button.class::cast)
                .filter(Button::isDefaultButton)
                .findFirst()
                .orElseThrow()
                .fire();
        assertFalse(stage.isShowing());
    }

    @Test
    void paletteCardsShowBuildStatusAcrossPages() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> {}),
                                FontResources.load(s -> {}),
                                v -> {}));
        var stage = fx(Stage::new);
        try {
            var source = fixture.source();
            var bank =
                    fixture.banks.create(
                            "color_catalog", source.id(), List.of(source.crops().getFirst().id()));
            var original = fixture.banks.palettes(bank.reference()).getFirst();
            var materialFile = bank.root().resolve("glyph-material.json");
            var manifestFile = bank.root().resolve("asset.json");
            var material = (ObjectNode) fixture.fixture.json.readTree(materialFile.toFile());
            var manifest = (ObjectNode) fixture.fixture.json.readTree(manifestFile.toFile());
            var variants = material.withArray("palettes");
            var published = (ArrayNode) manifest.at("/output/pipeline/palettes");
            assertEquals(1, published.size());
            var slots = manifest.withArray("palette_slots");
            assertEquals(original.id(), slots.get(0).asText());
            int groupVersion = material.at("/schemas/0/version").asInt();
            for (int i = 1; i < 33; i++) {
                String id = new UUID(0, i).toString();
                variants.addObject()
                        .put("palette_id", id)
                        .put("name", "V" + i)
                        .put("schema_id", original.scheme())
                        .put("version", groupVersion)
                        .putArray("colors")
                        .add("#207040FF");
                if (i < 2) {
                    slots.add(id);
                    published
                            .addObject()
                            .put("palette_id", id)
                            .put("index", i)
                            .putObject("palette")
                            .putArray("rgba8888")
                            .add(0x207040ff);
                }
            }
            fixture.fixture.json.writeValue(materialFile.toFile(), material);
            fixture.fixture.json.writeValue(manifestFile.toFile(), manifest);
            var session =
                    (ProjectSession)
                            Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[] {ProjectSession.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "projectReference" -> fixture.fixture.project;
                                                case "soundBanks" -> Optional.empty();
                                                case "glyphBanks" -> Optional.of(fixture.banks);
                                                default ->
                                                        throw new UnsupportedOperationException(
                                                                method.getName());
                                            });
            var errors = new CopyOnWriteArrayList<Throwable>();
            var tabs =
                    fx(() -> {
                        var view =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, errors::add));
                        context.attach(view);
                        stage.setScene(new Scene(view, 1280, 900));
                        stage.show();
                        return view;
                    });
            selectFirstBank(tabs);
            await(() -> fx(() -> tabs.lookup("#palette-originals .pagination") != null));
            fx(() -> {
                String totals = ((Label) tabs.lookup("#palette-build-count")).getText();
                assertEquals(context.text("banks.paletteInventory", 33, 2, 64), totals);
                var pages = (Pagination) tabs.lookup("#palette-originals .pagination");
                assertTrue(pages.lookupAll(".build-participation").size() <= 32);
                var chip = (Label) pages.lookup(".build-participation:included");
                assertEquals("Incluído", chip.getText());
                var header = (HBox) chip.getParent();
                assertSame(chip, header.getChildren().get(1));
                assertTrue(header.getChildren().getFirst() instanceof Label);
                pages.setCurrentPageIndex(pages.getPageCount() - 1);
                return null;
            });
            await(() ->
                    fx(() ->
                            tabs.lookup("#palette-originals").lookupAll(".label").stream()
                                    .anyMatch(node -> "V32".equals(((Label) node).getText()))));
            fx(() -> {
                var name =
                        tabs.lookup("#palette-originals").lookupAll(".label").stream()
                                .map(Label.class::cast)
                                .filter(label -> "V32".equals(label.getText()))
                                .findFirst()
                                .orElseThrow();
                var header = (HBox) name.getParent();
                var chip = (Label) header.getChildren().get(1);
                assertEquals("Excluído", chip.getText());
                assertTrue(
                        chip.getPseudoClassStates()
                                .contains(PseudoClass.getPseudoClass("excluded")));
                return null;
            });
            assertTrue(errors.isEmpty(), errors.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void variantEditsAreImmediateQueuedAndRecoveredAfterFailure() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var bitmap = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) bitmap.setRGB(x, y, 0xff207040);
        bitmap.setRGB(15, 15, 0xff203050);
        var file = temp.resolve("queue.png");
        ImageIO.write(bitmap, "png", file.toFile());
        var source = fixture.images.importPng(file, 16);
        source =
                fixture.images.saveCrops(
                        source.id(),
                        List.of(new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0)));
        var bank =
                fixture.banks.create("queue", source.id(), List.of(source.crops().getFirst().id()));
        var original = fixture.banks.palettes(bank.reference()).getFirst();
        var entered = new AtomicReference<>(new CountDownLatch(1));
        var release = new AtomicReference<>(new CountDownLatch(1));
        var blockNext = new AtomicBoolean(true);
        var failNext = new AtomicBoolean();
        var writes = new AtomicInteger();
        var failures = new CopyOnWriteArrayList<Throwable>();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("savePalette")) {
                                        writes.incrementAndGet();
                                        if (blockNext.getAndSet(false)) {
                                            entered.get().countDown();
                                            if (!release.get().await(20, TimeUnit.SECONDS))
                                                throw new IllegalStateException("test timed out");
                                            if (failNext.getAndSet(false))
                                                throw new IllegalStateException(
                                                        "simulated variant failure");
                                        }
                                    }
                                    try {
                                        return method.invoke(fixture.banks, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectFirstBank(tabs);
            await(() ->
                    fx(() ->
                            tabs.lookup("#palette-add") != null
                                    && !tabs.lookup("#palette-add").isDisabled()));
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-create-dialog");
                    ((TextField) dialog.lookup(".text-field")).setText("Primeira");
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, original.id()).lookup("#palette-add")).fire();
                return null;
            });
            assertTrue(entered.get().await(10, TimeUnit.SECONDS));
            String variantId =
                    fx(() -> {
                        var groups = (VBox) tabs.lookup("#palette-originals");
                        var group = (VBox) groups.getChildren().getFirst();
                        assertEquals(2, group.getChildren().size());
                        return (String) group.getChildren().get(1).getUserData();
                    });
            assertTrue(
                    fixture.banks.palettes(bank.reference()).stream()
                            .noneMatch(p -> p.id().equals(variantId)));
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    ((TextField) dialog.lookup("#palette-variant-name")).setText("Editada");
                    setCustomColor(dialog, 0, 255, 0, 0, 100);
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                return null;
            });
            fx(() -> {
                assertEquals(
                        "Editada",
                        ((Label)
                                        ((HBox)
                                                        paletteCard(tabs, variantId)
                                                                .getChildren()
                                                                .getFirst())
                                                .getChildren()
                                                .getFirst())
                                .getText());
                var atlas = (Canvas) tabs.lookup("#banks-atlas");
                assertEquals(0xffff0000, atlas.snapshot(null, null).getPixelReader().getArgb(8, 8));
                return null;
            });
            assertEquals(1, writes.get());
            release.get().countDown();
            await(() -> fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            var saved =
                    fixture.banks.palettes(bank.reference()).stream()
                            .filter(p -> p.id().equals(variantId))
                            .findFirst()
                            .orElseThrow();
            assertEquals("Editada", saved.name());
            assertEquals(0xff0000ffL, saved.colors().getFirst());
            assertEquals(2, writes.get());
            entered.set(new CountDownLatch(1));
            release.set(new CountDownLatch(1));
            blockNext.set(true);
            failNext.set(true);
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    ((TextField) dialog.lookup("#palette-variant-name")).setText("Falha");
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                return null;
            });
            assertTrue(entered.get().await(10, TimeUnit.SECONDS));
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    ((TextField) dialog.lookup("#palette-variant-name")).setText("Pendente");
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                assertEquals(
                        "Pendente",
                        ((Label)
                                        ((HBox)
                                                        paletteCard(tabs, variantId)
                                                                .getChildren()
                                                                .getFirst())
                                                .getChildren()
                                                .getFirst())
                                .getText());
                return null;
            });
            release.get().countDown();
            await(() ->
                    !failures.isEmpty() && fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            assertEquals(3, writes.get());
            assertEquals(
                    "Editada",
                    fixture.banks.palettes(bank.reference()).stream()
                            .filter(p -> p.id().equals(variantId))
                            .findFirst()
                            .orElseThrow()
                            .name());
            assertEquals(
                    "Editada",
                    fx(() ->
                            ((Label)
                                            ((HBox)
                                                            paletteCard(tabs, variantId)
                                                                    .getChildren()
                                                                    .getFirst())
                                                    .getChildren()
                                                    .getFirst())
                                    .getText()));
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    setCustomColor(dialog, 0, 0, 255, 0, 100);
                    setCustomColor(dialog, 1, 0, 255, 0, 50);
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            var greens =
                    fixture.banks.palettes(bank.reference()).stream()
                            .filter(p -> p.id().equals(variantId))
                            .findFirst()
                            .orElseThrow();
            assertEquals(List.of(0x00ff00ffL, 0x00ff0080L), greens.colors());
            fx(() -> {
                var samples =
                        ((FlowPane) paletteCard(tabs, variantId).getChildren().get(1))
                                .getChildren();
                var opaque = samples.get(0).snapshot(null, null).getPixelReader();
                var half = samples.get(1).snapshot(null, null).getPixelReader();
                assertEquals(0xff00ff00, opaque.getArgb(4, 4));
                assertEquals(opaque.getArgb(4, 4), half.getArgb(4, 4));
                assertEquals(opaque.getArgb(3, 22), half.getArgb(3, 22));
                assertEquals(opaque.getArgb(3, 22), opaque.getArgb(16, 22));
                assertNotEquals(half.getArgb(3, 22), half.getArgb(16, 22));
                return null;
            });
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    assertEquals(
                            128, Math.round(paletteSlot(dialog, 1).getValue().getOpacity() * 255));
                    setCustomColor(dialog, 1, 0, 255, 0, 0);
                    setCustomColor(dialog, 0, 0, 0, 0, 0);
                    confirmDialog(dialog);
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            var transparent =
                    fixture.banks.palettes(bank.reference()).stream()
                            .filter(p -> p.id().equals(variantId))
                            .findFirst()
                            .orElseThrow();
            assertEquals(List.of(0L, 0x00ff0000L), transparent.colors());
            int savedWrites = writes.get();
            fx(() -> {
                Platform.runLater(() -> {
                    var dialog = openDialog("palette-variant-edit-dialog");
                    var slot = paletteSlot(dialog, 0);
                    var before = slot.getValue();
                    var nativeDialog = openCustomColor(slot);
                    ((ToggleButton) nativeDialog.getScene().lookup(".center-pill")).fire();
                    var red =
                            nativeDialog
                                    .getScene()
                                    .getRoot()
                                    .lookupAll("#settings-pane .slider")
                                    .stream()
                                    .map(Slider.class::cast)
                                    .filter(slider -> GridPane.getRowIndex(slider) == 1)
                                    .findFirst()
                                    .orElseThrow();
                    red.setValue(110);
                    nativeDialog.close();
                    assertEquals(before, slot.getValue());
                    setCustomColor(dialog, 0, 255, 0, 0, 100);
                    var cancel =
                            dialog.getButtonTypes().stream()
                                    .filter(b -> b.getButtonData().isCancelButton())
                                    .findFirst()
                                    .orElseThrow();
                    ((Button) dialog.lookupButton(cancel)).fire();
                });
                ((Button) paletteCard(tabs, variantId).lookup("#palette-edit")).fire();
                return null;
            });
            assertEquals(savedWrites, writes.get());
            fx(() -> {
                var swatch =
                        ((FlowPane) paletteCard(tabs, variantId).getChildren().get(1))
                                .getChildren()
                                .get(1);
                var pixels = swatch.snapshot(null, null).getPixelReader();
                var slash = pixels.getColor(9, 10);
                assertTrue(slash.getRed() > slash.getGreen() * 2);
                assertEquals(0xff000000, pixels.getArgb(4, 4));
                assertEquals(pixels.getArgb(3, 22), pixels.getArgb(16, 22));
                return null;
            });
        } finally {
            release.get().countDown();
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void failedBankLoadCanBeRetriedByClickingTheSameBank() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var bank = fixture.banks.createEmpty("assets.retry", 16);
        var attempts = new AtomicInteger();
        var failures = new CopyOnWriteArrayList<Throwable>();
        var tracked =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("entries")
                                            && attempts.getAndIncrement() == 0)
                                        throw new IllegalStateException("simulated bank failure");
                                    try {
                                        return method.invoke(fixture.banks, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(tracked);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectFirstBank(tabs);
            await(() -> !failures.isEmpty() && fx(() -> !tabs.lookup("#banks-tree").isDisabled()));
            assertTrue(failures.getFirst().getMessage().contains(bank.reference().value()));
            assertEquals(
                    "simulated bank failure",
                    failures.getFirst().getCause().getCause().getMessage());
            fx(() -> {
                var tree = (TreeView<?>) tabs.lookup("#banks-tree");
                tree.getOnMouseClicked()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_CLICKED,
                                        2,
                                        2,
                                        MouseButton.PRIMARY,
                                        false,
                                        false));
                return null;
            });
            await(() ->
                    attempts.get() >= 2
                            && fx(() ->
                                    tabs.lookup("#banks-address") instanceof Label label
                                            && label.getText().equals("glyph.retry")));
            assertEquals(1, failures.size());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void selectingPalettePreviewsOnlyItsTilesWithoutWritingFiles() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var failures = new CopyOnWriteArrayList<Throwable>();
        var bitmap = new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 32; x++)
                bitmap.setRGB(
                        x,
                        y,
                        x >= 16
                                ? 0xffa07030
                                : x < 5 ? 0x00123456 : x < 10 ? 0x80404080 : 0xff207040);
        var file = temp.resolve("preview.png");
        ImageIO.write(bitmap, "png", file.toFile());
        var source = fixture.images.importPng(file, 16);
        var crops =
                List.of(
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0),
                        new ImageLibrary.Crop(UUID.randomUUID().toString(), 1, 0));
        source = fixture.images.saveCrops(source.id(), crops);
        var bank =
                fixture.banks.create(
                        "preview", source.id(), crops.stream().map(ImageLibrary.Crop::id).toList());
        var entries = fixture.banks.entries(bank.reference());
        var base = fixture.banks.palettes(bank.reference()).getFirst();
        fixture.banks.saveGroup(
                bank.reference(),
                base.scheme(),
                base.artifacts(),
                List.of(entries.getFirst().id()),
                false);
        fixture.banks.saveGroup(
                bank.reference(), "other", List.of(), List.of(entries.get(1).id()), false);
        base =
                fixture.banks.palettes(bank.reference()).stream()
                        .filter(p ->
                                p.original() && p.artifacts().contains(entries.getFirst().id()))
                        .findFirst()
                        .orElseThrow();
        var mapped = new ArrayList<>(base.colors());
        for (int i = 0; i < base.colors().size(); i++) {
            long color = base.colors().get(i);
            if (color == 0x12345600L) mapped.set(i, 0x445566ffL);
            else if (color == 0x40408080L) mapped.set(i, 0xf04020ffL);
            else if (color == 0x207040ffL) mapped.set(i, 0xcc7733ffL);
        }
        assertTrue(base.colors().containsAll(List.of(0x12345600L, 0x40408080L, 0x207040ffL)));
        String variant = UUID.randomUUID().toString();
        fixture.banks.savePalette(bank.reference(), variant, "Teste", mapped, false, base.scheme());
        fixture.banks.setLocked(bank.reference(), true);
        fixture.banks.positions(bank.reference(), entries);
        var initialRevision = fixture.authoring.revision(fixture.fixture.root, null);
        var initialManifest = Files.readAllBytes(bank.root().resolve("asset.json"));
        var initialMaterial = Files.readAllBytes(bank.root().resolve("glyph-material.json"));
        var initialPng = Files.readAllBytes(bank.root().resolve(entries.getFirst().path()));
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "soundBanks" -> Optional.empty();
                                            case "glyphBanks" -> Optional.of(fixture.banks);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(Stage::new);
        try {
            var tabs =
                    fx(() -> {
                        var pane =
                                new TabPane(
                                        new BanksTab(
                                                context, session, fixture.workers, failures::add));
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(0);
                        return pane;
                    });
            selectFirstBank(tabs);
            await(() ->
                    fx(() ->
                            tabs.lookup("#palette-originals") instanceof VBox groups
                                    && groups.getChildren().size() == 2));
            var atlas = fx(() -> (Canvas) tabs.lookup("#banks-atlas"));
            int[] originals =
                    fx(() -> {
                        var pixels = atlas.snapshot(null, null).getPixelReader();
                        return new int[] {
                            pixels.getArgb(2, 8),
                            pixels.getArgb(7, 8),
                            pixels.getArgb(12, 8),
                            pixels.getArgb(24, 8)
                        };
                    });
            fx(() -> {
                var card = paletteCard(tabs, variant);
                card.getOnMouseClicked()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_CLICKED,
                                        2,
                                        2,
                                        MouseButton.PRIMARY,
                                        false,
                                        false));
                var pixels = atlas.snapshot(null, null).getPixelReader();
                assertEquals(0xff445566, pixels.getArgb(2, 8));
                assertEquals(0xfff04020, pixels.getArgb(7, 8));
                assertEquals(0xffcc7733, pixels.getArgb(12, 8));
                assertEquals(originals[3], pixels.getArgb(24, 8));
                var zoom = (Slider) tabs.lookup("#banks-zoom-slider");
                zoom.setValue(2.5);
                pixels = atlas.snapshot(null, null).getPixelReader();
                assertEquals(0xff445566, pixels.getArgb(5, 20));
                assertEquals(0xfff04020, pixels.getArgb(17, 20));
                assertEquals(0xffcc7733, pixels.getArgb(30, 20));
                assertEquals(originals[3], pixels.getArgb(60, 20));
                zoom.setValue(1);
                return null;
            });
            String originalId = base.id();
            fx(() -> {
                var card = paletteCard(tabs, originalId);
                card.getOnMouseClicked()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_CLICKED,
                                        2,
                                        2,
                                        MouseButton.PRIMARY,
                                        false,
                                        false));
                var pixels = atlas.snapshot(null, null).getPixelReader();
                assertArrayEquals(
                        originals,
                        new int[] {
                            pixels.getArgb(2, 8),
                            pixels.getArgb(7, 8),
                            pixels.getArgb(12, 8),
                            pixels.getArgb(24, 8)
                        });
                return null;
            });
            fx(() -> {
                var zoom = (Slider) tabs.lookup("#banks-zoom-slider");
                zoom.setValue(1.375);
                assertTrue(atlas.getWidth() <= 528 * 1.375);
                assertEquals("1.38×", ((Label) tabs.lookup("#banks-zoom-label")).getText());
                return null;
            });
            click(atlas, 24, 2);
            fx(() -> {
                assertTrue(((Label) tabs.lookup("#banks-selected-slot")).getText().contains("1"));
                var zoom = (Slider) tabs.lookup("#banks-zoom-slider");
                zoom.setValue(.5);
                assertEquals(1, zoom.getValue());
                assertEquals(528, atlas.getWidth(), .001);
                zoom.setValue(2);
                return null;
            });
            assertEquals(initialRevision, fixture.authoring.revision(fixture.fixture.root, null));
            assertArrayEquals(
                    initialManifest, Files.readAllBytes(bank.root().resolve("asset.json")));
            assertArrayEquals(
                    initialMaterial,
                    Files.readAllBytes(bank.root().resolve("glyph-material.json")));
            assertArrayEquals(
                    initialPng, Files.readAllBytes(bank.root().resolve(entries.getFirst().path())));
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }

    @Test
    void modalDraftCancelsWithoutWritesAndConfirmsGridWithStableRecipe() throws Exception {
        var lib = new FileImageLibrary(temp.resolve("game"), path -> () -> {});
        var image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xff207040);
        var path = temp.resolve("forest.png");
        ImageIO.write(image, "png", path.toFile());
        var preview =
                lib.preview(
                        path, null, new ImageLibrary.Recipe("png", 1, "free", 16, 16), List.of());
        var owner =
                fx(() -> {
                    var stage = new Stage();
                    stage.setScene(new Scene(new Pane(), 300, 200));
                    stage.show();
                    return stage;
                });
        try {
            var cancel =
                    fx(() -> {
                        var d = new ImageImportDialog(owner, preview);
                        d.show();
                        return d;
                    });
            fx(() -> {
                ((Button) cancel.getDialogPane().lookupButton(ButtonType.CANCEL)).fire();
                return null;
            });
            assertNull(cancel.getResult());
            assertTrue(lib.list().isEmpty());
            var dialog =
                    fx(() -> {
                        var d = new ImageImportDialog(owner, preview);
                        d.show();
                        var pane = d.getDialogPane();
                        ((ComboBox<Integer>) pane.lookup("#import-tile-size")).setValue(32);
                        ((ComboBox<Integer>) pane.lookup("#import-crop-height")).setValue(48);
                        ((ComboBox<?>) pane.lookup("#import-mode")).getSelectionModel().select(1);
                        ((Button) pane.lookup("#import-divide")).fire();
                        return d;
                    });
            fx(() -> {
                var snapshot = dialog.getDialogPane().snapshot(null, null);
                var out =
                        new BufferedImage(
                                (int) snapshot.getWidth(),
                                (int) snapshot.getHeight(),
                                BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < out.getHeight(); y++)
                    for (int x = 0; x < out.getWidth(); x++)
                        out.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                var target = Path.of("build/asset-authoring-qualification/import-wizard.png");
                Files.createDirectories(target.getParent());
                ImageIO.write(out, "png", target.toFile());
                ((Button)
                                dialog.getDialogPane()
                                        .lookupButton(
                                                dialog.getDialogPane().getButtonTypes().getFirst()))
                        .fire();
                return null;
            });
            var result = lib.confirm(dialog.getResult());
            assertEquals(2, result.crops().size());
            assertEquals("grid", result.recipe().mode());
            assertEquals(32, result.recipe().cellWidth());
            assertEquals(48, result.recipe().cellHeight());
            assertTrue(result.crops().stream().allMatch(c -> c.width() == 32 && c.height() == 48));
            assertEquals(result, lib.get(result.id()));
            var edit =
                    fx(() -> {
                        var d = new ImageImportDialog(owner, result);
                        d.show();
                        return d;
                    });
            fx(() -> {
                assertEquals(
                        1,
                        ((ComboBox<?>) edit.getDialogPane().lookup("#import-mode"))
                                .getSelectionModel()
                                .getSelectedIndex());
                ((Button) edit.getDialogPane().lookupButton(ButtonType.CANCEL)).fire();
                return null;
            });
            assertEquals(result, lib.list().getFirst());
        } finally {
            fx(() -> {
                owner.close();
                return null;
            });
        }
    }

    @Test
    void newTabsShowCompositionReorderAndPreviewWithoutPublishing() throws Exception {
        var fixture = new GlyphBankAuthoringFixture();
        fixture.temp = temp;
        fixture.open();
        var failures = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();
        var sourceImage = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 32; y++)
            for (int x = 0; x < 32; x++)
                sourceImage.setRGB(x, y, ((x + y) % 8 < 4) ? 0xff207040 : 0xffa07030);
        var sourcePath = temp.resolve("floresta.png");
        ImageIO.write(sourceImage, "png", sourcePath.toFile());
        var source = fixture.images.importPng(sourcePath, 16);
        var crops = new ArrayList<ImageLibrary.Crop>();
        for (int y = 0; y < 2; y++)
            for (int x = 0; x < 2; x++)
                crops.add(new ImageLibrary.Crop(UUID.randomUUID().toString(), x, y));
        source = fixture.images.saveCrops(source.id(), crops);
        var bank = fixture.banks.create("forest", source.id(), List.of(crops.getFirst().id()));
        fixture.banks.create("zz_second", source.id(), List.of(crops.getFirst().id()));
        var original = fixture.banks.palettes(bank.reference()).getFirst();
        var autumn = new ArrayList<>(original.colors());
        autumn.set(0, 0xCC7733FFL);
        String autumnId = UUID.randomUUID().toString();
        fixture.banks.savePalette(bank.reference(), autumnId, "Outono", autumn, false);
        var listCalls = new AtomicInteger();
        var rejectPositionSave = new AtomicBoolean();
        var choicesStarted = new CountDownLatch(1);
        var releaseChoices = new CountDownLatch(1);
        var requestedSelections = new CopyOnWriteArrayList<List<?>>();
        var groupWrites = new AtomicInteger();
        var rejectDeletion = new AtomicBoolean(true);
        var rejectStarted = new CountDownLatch(1);
        var finishReject = new CountDownLatch(1);
        var deletionStarted = new CountDownLatch(1);
        var finishDeletion = new CountDownLatch(1);
        var trackedBanks =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("saveAtlasPixels")
                                            && rejectPositionSave.getAndSet(false))
                                        throw new IllegalStateException(
                                                "simulated atlas save failure");
                                    if (method.getName().equals("list")
                                            || method.getName().equals("hierarchy")
                                            || method.getName().equals("openHierarchy"))
                                        listCalls.incrementAndGet();
                                    if (method.getName().equals("choices")) {
                                        requestedSelections.add(List.copyOf((List<?>) args[1]));
                                        if (requestedSelections.size() == 1) {
                                            choicesStarted.countDown();
                                            if (!releaseChoices.await(15, TimeUnit.SECONDS))
                                                throw new IllegalStateException(
                                                        "Selection timed out");
                                        }
                                    }
                                    if (method.getName().equals("saveGroup"))
                                        groupWrites.incrementAndGet();
                                    if (method.getName().equals("saveGroup")
                                            && Boolean.TRUE.equals(args[4])) {
                                        if (rejectDeletion.getAndSet(false)) {
                                            rejectStarted.countDown();
                                            if (!finishReject.await(15, TimeUnit.SECONDS))
                                                throw new IllegalStateException(
                                                        "rejection test timed out");
                                            throw new IllegalStateException(
                                                    "simulated deletion failure");
                                        }
                                        deletionStarted.countDown();
                                        if (!finishDeletion.await(15, TimeUnit.SECONDS))
                                            throw new IllegalStateException(
                                                    "deletion test timed out");
                                    }
                                    try {
                                        return method.invoke(fixture.banks, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectReference" -> fixture.fixture.project;
                                            case "images" -> Optional.of(fixture.images);
                                            case "imageDrafts", "waves", "soundBanks" ->
                                                    Optional.empty();
                                            case "glyphBanks" -> Optional.of(trackedBanks);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")),
                                Messages.load(s -> failures.add(new AssertionError(s))),
                                FontResources.load(s -> failures.add(new AssertionError(s))),
                                value -> {}));
        var stage = fx(() -> new Stage());
        try {
            var tabs =
                    fx(() -> {
                        var assets =
                                new AssetsTab(context, session, fixture.workers, failures::add);
                        var banks = new BanksTab(context, session, fixture.workers, failures::add);
                        assets.onBanksChanged(banks::invalidate);
                        banks.onAssetsChanged(assets::banksChanged);
                        var pane = new StudioTabs(new Tab("Gameplay"), assets, banks);
                        context.attach(pane);
                        stage.setScene(new Scene(pane, 1280, 900));
                        stage.show();
                        pane.getSelectionModel().select(assets);
                        return pane;
                    });
            await(() ->
                    fx(() ->
                            tabs.lookup("#assets-sources") instanceof ListView<?> list
                                    && !list.getItems().isEmpty()));
            fx(() -> {
                assertNull(tabs.lookup("#assets-grid"));
                var list = (ListView<?>) tabs.lookup("#assets-sources");
                list.getSelectionModel().selectFirst();
                assertNotNull(tabs.lookup("#assets-workspace-loading"));
                assertFalse(list.isDisabled());
                return null;
            });
            assertTrue(choicesStarted.await(10, TimeUnit.SECONDS));
            await(() -> fx(() -> tabs.lookup("#assets-grid") instanceof Canvas));
            var enabledWithStaleChoices = new AtomicBoolean();
            fx(() -> {
                var picker = (MenuButton) tabs.lookup("#assets-destinations");
                picker.disableProperty()
                        .addListener((o, old, disabled) -> {
                            if (!disabled && requestedSelections.size() < 3)
                                enabledWithStaleChoices.set(true);
                        });
                var canvas = (Canvas) tabs.lookup("#assets-grid");
                assertFalse(canvas.isDisabled());
                canvas.getOnMousePressed()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_PRESSED,
                                        90,
                                        90,
                                        MouseButton.PRIMARY,
                                        true,
                                        false));
                canvas.getOnMouseDragged()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_DRAGGED,
                                        8,
                                        8,
                                        MouseButton.PRIMARY,
                                        true,
                                        false));
                assertTrue(tabs.lookup(".assets-selection-area").isVisible());
                assertTrue(tabs.lookup("#assets-select-all").isDisabled());
                canvas.getOnMouseReleased()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_RELEASED,
                                        8,
                                        8,
                                        MouseButton.PRIMARY,
                                        false,
                                        false));
                assertFalse(tabs.lookup(".assets-selection-area").isVisible());
                return null;
            });
            releaseChoices.countDown();
            await(() ->
                    requestedSelections.size() == 2
                            && fx(() -> {
                                var picker = (MenuButton) tabs.lookup("#assets-destinations");
                                return picker.isDisabled() && picker.getItems().isEmpty();
                            }));
            assertTrue(requestedSelections.get(1).isEmpty());
            assertFalse(enabledWithStaleChoices.get());
            var assetsLayout = fx(() -> (HBox) tabs.lookup("#assets-layout"));
            double originalWidth = fx(stage::getWidth);
            double layoutWidth = fx(assetsLayout::getWidth);
            for (double width : List.of(originalWidth - 200, originalWidth)) {
                fx(() -> {
                    stage.setWidth(width);
                    return null;
                });
                await(() ->
                        fx(() ->
                                Math.abs(
                                                assetsLayout.getWidth()
                                                        - (layoutWidth + width - originalWidth))
                                        < 2));
                fx(() -> {
                    assetsLayout.layout();
                    double quarter = assetsLayout.getWidth() * .25;
                    assertEquals(
                            quarter,
                            ((Region) assetsLayout.lookup("#assets-sources")).getWidth(),
                            1);
                    assertEquals(
                            quarter, ((Region) assetsLayout.lookup("#assets-uses")).getWidth(), 1);
                    assertNull(assetsLayout.lookup(".split-pane-divider"));
                    return null;
                });
            }
            fx(() -> {
                var uses = (ListView<?>) tabs.lookup("#assets-uses");
                assertEquals(
                        List.of("assets.glyph.forest", "assets.glyph.zz_second"),
                        uses.getItems().stream()
                                .map(item ->
                                        ((GlyphBanks.Bank) item)
                                                .address(fixture.fixture.root.resolve("assets")))
                                .toList());
                assertAlternatingRows(uses);
                var preview = tabs.lookup("#assets-grid");
                assertTrue(
                        uses.localToScene(uses.getBoundsInLocal()).getMinX()
                                > preview.localToScene(preview.getBoundsInLocal()).getMaxX());
                ((Button) tabs.lookup("#assets-select-used")).fire();
                return null;
            });
            await(() ->
                    requestedSelections.size() == 3
                            && fx(() -> !tabs.lookup("#assets-destinations").isDisabled()));
            assertEquals(List.of(crops.getFirst().id()), requestedSelections.getLast());
            var cropCanvas = fx(() -> (Canvas) tabs.lookup("#assets-grid"));
            drag(cropCanvas, 8, 8, 90, 30);
            await(() ->
                    requestedSelections.size() == 4
                            && fx(() -> !tabs.lookup("#assets-destinations").isDisabled()));
            assertEquals(List.of(crops.get(1).id()), requestedSelections.getLast());

            fx(() -> {
                var all = (Button) tabs.lookup("#assets-select-all");
                var none = (Button) tabs.lookup("#assets-select-none");
                assertFalse(none.isDisabled());
                all.fire();
                assertTrue(all.isDisabled());
                none.fire();
                assertTrue(none.isDisabled());
                all.fire();
                return null;
            });
            await(() ->
                    fx(() ->
                            tabs.lookup("#assets-destinations") instanceof MenuButton picker
                                    && picker.getItems().size() == 2
                                    && !picker.isDisabled()));
            assertEquals(
                    crops.stream().map(ImageLibrary.Crop::id).toList(),
                    requestedSelections.getLast());
            // Confirming an import replaces the selected source. Its selection event must
            // not start a second load that clears the first load's preview.
            fx(() -> {
                ((Button) tabs.lookup("#assets-refresh")).fire();
                return null;
            });
            await(() ->
                    fx(() ->
                            tabs.lookup("#assets-grid") instanceof Canvas preview
                                    && preview.getWidth() > 0
                                    && !preview.isDisabled()
                                    && !tabs.lookup("#assets-destinations").isDisabled()));
            fx(() -> {
                ((MenuButton) tabs.lookup("#assets-destinations")).getItems().getFirst().fire();
                return null;
            });
            await(() ->
                    fixture.banks.entries(bank.reference()).size() == 4
                            && fx(() -> !tabs.lookup("#assets-destinations").isDisabled()));
            fx(() -> {
                tabs.getSelectionModel().select(2);
                return null;
            });
            selectBank(tabs, "glyph.forest");
            await(() -> fx(() -> tabs.lookup("#banks-atlas") instanceof Canvas));
            fx(() -> {
                assertEquals("Grupos", ((Label) tabs.lookup("#palette-heading")).getText());
                assertEquals("Paleta", ((Label) tabs.lookup("#bank-colors-title")).getText());
                assertEquals("2", ((Label) tabs.lookup("#bank-colors-count")).getText());
                var colorPane = (Region) tabs.lookup("#bank-colors-pane");
                assertEquals(168, colorPane.getMinHeight());
                assertEquals(168, colorPane.getMaxHeight());
                var grid = (Canvas) tabs.lookup("#bank-colors-grid");
                var samples = grid.snapshot(null, null).getPixelReader();
                assertEquals(0xff207040, samples.getArgb(5, 5));
                assertEquals(0xffa07030, samples.getArgb(28, 5));
                var groups = (VBox) tabs.lookup("#palette-originals");
                assertFalse(groups.getChildren().isEmpty());
                assertEquals(
                        2,
                        ((VBox) groups.getChildren().getFirst()).getChildren().size(),
                        "Variation is displayed under its group");
                assertNotNull(tabs.lookup("#palette-group-add"));
                var layout = (HBox) tabs.lookup("#banks-layout");
                var sidebar = (Region) tabs.lookup("#banks-sidebar");
                var region = (Region) tabs.lookup("#palette-region");
                assertEquals(layout.getWidth() * .25, sidebar.getWidth(), 1);
                assertEquals(layout.getWidth() * .25, region.getWidth(), 1);
                assertNull(tabs.lookup("#banks-split"));
                assertTrue(tabs.lookup("#bank-groups-scroll").getBoundsInParent().getHeight() > 0);
                ((ToggleButton) tabs.lookup("#banks-lock")).fire();
                return null;
            });
            await(() ->
                    fixture.banks.locked(bank.reference())
                            && fx(() -> !tabs.lookup("#banks-tree").isDisabled()));
            fx(() -> {
                assertTrue(tabs.lookup("#palette-add").isDisabled());
                ((ToggleButton) tabs.lookup("#banks-lock")).fire();
                return null;
            });
            await(() ->
                    !fixture.banks.locked(bank.reference())
                            && fx(() -> !tabs.lookup("#banks-tree").isDisabled()));
            double initialWindowWidth = fx(stage::getWidth),
                    initialLayoutWidth =
                            fx(() -> ((Region) tabs.lookup("#banks-layout")).getWidth());
            fx(() -> {
                stage.setWidth(initialWindowWidth + 240);
                return null;
            });
            await(() ->
                    fx(() ->
                            ((Region) tabs.lookup("#banks-layout")).getWidth()
                                    > initialLayoutWidth + 200));
            fx(() -> {
                double width = ((Region) tabs.lookup("#banks-layout")).getWidth();
                assertEquals(width * .25, ((Region) tabs.lookup("#banks-sidebar")).getWidth(), 1);
                assertEquals(width * .25, ((Region) tabs.lookup("#palette-region")).getWidth(), 1);
                stage.setWidth(initialWindowWidth);
                return null;
            });
            await(() ->
                    fx(() ->
                            Math.abs(
                                            ((Region) tabs.lookup("#banks-layout")).getWidth()
                                                    - initialLayoutWidth)
                                    < 2));
            fx(() -> {
                var variation = paletteCard(tabs, autumnId);
                assertNotNull(variation.lookup("#palette-edit"));
                assertNotNull(variation.lookup("#palette-variant-remove"));
                assertNull(variation.lookup("#palette-group-edit"));
                var card = paletteCard(tabs, "original:" + original.scheme());
                var row = (HBox) card.getChildren().getFirst();
                var controls = (HBox) row.getChildren().getLast();
                assertEquals(Pos.CENTER_RIGHT, controls.getAlignment());
                assertEquals(3, controls.getChildren().size());
                var panel = (VBox) tabs.lookup("#bank-palette-pane");
                assertTrue(
                        panel.getChildren().indexOf(tabs.lookup("#palette-originals"))
                                < panel.getChildren()
                                        .indexOf(tabs.lookup("#palette-group-add").getParent()));
                ((Button) card.lookup("#palette-group-edit")).fire();
                assertTrue(tabs.lookup("#palette-group-editor").isVisible());
                assertTrue(((Label) tabs.lookup("#palette-group-status")).getText().contains("4"));
                return null;
            });
            int writesBeforeCancel = groupWrites.get();
            var groupAtlas = fx(() -> (Canvas) tabs.lookup("#banks-atlas"));
            click(groupAtlas, 8, 8);
            fx(() -> {
                var bankTab = (BanksTab) tabs.getTabs().get(2);
                answerLeave(ButtonBar.ButtonData.CANCEL_CLOSE);
                tabs.getSelectionModel().selectFirst();
                assertSame(bankTab, tabs.getSelectionModel().getSelectedItem());
                Platform.runLater(() ->
                        ((Button)
                                        openDialog("banks-close-drafts-confirm")
                                                .lookupButton(ButtonType.CANCEL))
                                .fire());
                assertFalse(bankTab.confirmDiscardForClose());
                return null;
            });
            fx(() -> {
                assertTrue(((Label) tabs.lookup("#palette-group-status")).getText().contains("3"));
                assertTrue(tabs.lookup("#banks-save-atlas").isDisabled());
                ((Button) tabs.lookup("#palette-group-cancel")).fire();
                ((Button) tabs.lookup("#palette-group-add")).fire();
                assertTrue(((Button) tabs.lookup("#palette-group-ok")).isDisabled());
                return null;
            });
            click(groupAtlas, 8, 8);
            fx(() -> {
                assertFalse(((Button) tabs.lookup("#palette-group-ok")).isDisabled());
                return null;
            });
            click(groupAtlas, 8, 8);
            fx(() -> {
                assertTrue(((Button) tabs.lookup("#palette-group-ok")).isDisabled());
                ((Button) tabs.lookup("#palette-group-cancel")).fire();
                return null;
            });
            assertEquals(
                    writesBeforeCancel,
                    groupWrites.get(),
                    "Editing and cancelling must not write groups");
            var query = fx(() -> (TextField) tabs.lookup("#banks-search"));
            var hierarchy = fx(() -> (TreeView<?>) tabs.lookup("#banks-tree"));
            fx(() -> {
                query.setText("assets.glyph.zz_second");
                return null;
            });
            await(() ->
                    fx(() ->
                            hierarchy.getRoot().getChildren().size() == 1
                                    && findTreeItem(hierarchy.getRoot(), "glyph.zz_second")
                                            != null));
            fx(() -> {
                query.clear();
                return null;
            });
            await(() -> fx(() -> findTreeItem(hierarchy.getRoot(), "glyph.forest") != null));
            fx(() -> {
                assertEquals("glyph.forest", ((Label) tabs.lookup("#banks-address")).getText());
                var bankTab = (BanksTab) tabs.getTabs().get(2);
                var footer = new TabStatusFooter(tabs);
                footer.information(bankTab, bankTab.footerInformationProperty());
                assertEquals(
                        fixture.fixture.project.name() + " / assets.glyph.forest",
                        footer.getText());
                tabs.getSelectionModel().select(0);
                assertEquals("", footer.getText());
                tabs.getSelectionModel().select(bankTab);
                assertEquals(fixture.fixture.project.name(), footer.getText());
                assertNull(tabs.lookup("#banks-workarea"));
                var tree = (TreeView) tabs.lookup("#banks-tree");
                tree.getSelectionModel().select(findTreeItem(tree.getRoot(), "glyph.forest"));
                assertEquals(
                        fixture.fixture.project.name() + " / assets.glyph.forest",
                        footer.getText());
                footer.close();
                var toolbar = (HBox) tabs.lookup("#banks-toolbar");
                var left = (HBox) toolbar.getChildren().getFirst();
                var commit = (HBox) left.getChildren().getFirst();
                assertSame(tabs.lookup("#banks-save-atlas"), commit.getChildren().get(0));
                assertSame(tabs.lookup("#banks-cancel-atlas"), commit.getChildren().get(1));
                var right = (HBox) toolbar.getChildren().getLast();
                assertSame(tabs.lookup("#banks-minimap-toggle"), right.getChildren().getLast());
                assertTrue(right.getChildren().contains(tabs.lookup("#banks-zoom-slider")));
                assertTrue(right.getChildren().contains(tabs.lookup("#banks-hover-coordinates")));
                assertTrue(Math.abs(toolbar.getWidth() - right.getBoundsInParent().getMaxX()) < 16);
                var saveButton = (Button) tabs.lookup("#banks-save-atlas");
                var saveGlyph =
                        (SVGPath)
                                ((Group)
                                                ((StackPane) saveButton.getGraphic())
                                                        .getChildren()
                                                        .getFirst())
                                        .getChildren()
                                        .getFirst();
                var expected =
                        (SVGPath)
                                ((Group) CodeIcon.SAVE.graphic(context).getChildren().getFirst())
                                        .getChildren()
                                        .getFirst();
                assertFalse(saveGlyph.getContent().isBlank());
                assertEquals(expected.getContent(), saveGlyph.getContent());
                tabs.applyCss();
                tabs.layout();
                for (String id :
                        List.of(
                                "#banks-add",
                                "#banks-delete",
                                "#banks-dependencies",
                                "#banks-reload",
                                "#banks-edit-details",
                                "#banks-lock",
                                "#atlas-undo",
                                "#atlas-delete",
                                "#banks-minimap-toggle",
                                "#palette-add",
                                "#palette-group-edit",
                                "#palette-group-remove",
                                "#palette-edit",
                                "#palette-variant-remove")) {
                    var control = (ButtonBase) tabs.lookup(id);
                    assertNotNull(control, id);
                    assertTrue(control.getStyleClass().contains("code-icon-button"), id);
                    assertTrue(control.getGraphic() instanceof StackPane, id);
                    assertEquals(saveButton.getWidth(), control.getWidth(), 1, id);
                    assertEquals(saveButton.getHeight(), control.getHeight(), 1, id);
                    assertNotNull(control.getTooltip(), id);
                    assertFalse(control.getAccessibleText().isBlank(), id);
                }
                var addGroup = (Button) tabs.lookup("#palette-group-add");
                assertTrue(addGroup.getStyleClass().contains("code-icon-button"));
                assertTrue(addGroup.getWidth() > saveButton.getWidth());
                assertEquals("", ((ToggleButton) tabs.lookup("#banks-lock")).getText());
                assertEquals("Nenhum", ((Label) tabs.lookup("#banks-tile-size")).getText());
                assertEquals(
                        4.0 * 16 * 16 / 262144,
                        ((ProgressBar) tabs.lookup("#banks-capacity")).getProgress(),
                        .00001);
                try {
                    var snap = ((Region) tabs.lookup("#banks-layout")).snapshot(null, null);
                    var out =
                            new BufferedImage(
                                    (int) snap.getWidth(),
                                    (int) snap.getHeight(),
                                    BufferedImage.TYPE_INT_ARGB);
                    for (int y = 0; y < out.getHeight(); y++)
                        for (int x = 0; x < out.getWidth(); x++)
                            out.setRGB(x, y, snap.getPixelReader().getArgb(x, y));
                    var target = Path.of("build/asset-authoring-qualification/bank-workarea.png");
                    Files.createDirectories(target.getParent());
                    ImageIO.write(out, "png", target.toFile());
                } catch (Exception failure) {
                    throw new RuntimeException(failure);
                }
                Platform.runLater(() -> {
                    var pane =
                            (DialogPane)
                                    Window.getWindows().stream()
                                            .filter(Window::isShowing)
                                            .map(Window::getScene)
                                            .filter(Objects::nonNull)
                                            .map(s -> s.lookup("#banks-details-dialog"))
                                            .filter(Objects::nonNull)
                                            .findFirst()
                                            .orElseThrow();
                    assertTrue(pane.getStyleClass().contains("studio-root"));
                    assertEquals(2, pane.getStylesheets().size());
                    assertTrue(
                            pane.lookup("#banks-details-name")
                                    .getStyleClass()
                                    .contains("studio-field"));
                    try {
                        var snap = pane.snapshot(null, null);
                        var out =
                                new BufferedImage(
                                        (int) snap.getWidth(),
                                        (int) snap.getHeight(),
                                        BufferedImage.TYPE_INT_ARGB);
                        for (int y = 0; y < out.getHeight(); y++)
                            for (int x = 0; x < out.getWidth(); x++)
                                out.setRGB(x, y, snap.getPixelReader().getArgb(x, y));
                        var target =
                                Path.of(
                                        "build/asset-authoring-qualification/bank-details-dialog.png");
                        Files.createDirectories(target.getParent());
                        ImageIO.write(out, "png", target.toFile());
                    } catch (Exception failure) {
                        throw new RuntimeException(failure);
                    }
                    ((TextArea) pane.lookup("#banks-details-description"))
                            .setText("A forest atlas");
                    ((Button) pane.lookupButton(pane.getButtonTypes().getFirst())).fire();
                });
                ((Button) tabs.lookup("#banks-edit-details")).fire();
                return null;
            });
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-description") instanceof Label label
                                    && label.getText().equals("A forest atlas")));
            assertEquals(
                    new GlyphBanks.Details("forest", "A forest atlas"),
                    fixture.banks.details(bank.reference()));
            int callsBeforeSwitch = listCalls.get();
            fx(() -> {
                tabs.getSelectionModel().select(0);
                tabs.getSelectionModel().select(2);
                return null;
            });
            assertEquals(
                    callsBeforeSwitch,
                    listCalls.get(),
                    "Reopening a loaded tab must not rescan all banks");
            assertNull(fx(() -> tabs.lookup("#banks-workarea")));
            selectBank(tabs, "glyph.forest");
            var before = fixture.banks.entries(bank.reference());
            var atlas = fx(() -> (Canvas) tabs.lookup("#banks-atlas"));
            var initial = fixture.banks.positionsPixels(bank.reference(), before);
            drag(atlas, 8, 8, 24, 8);
            drag(atlas, 8, 8, 40, 8);
            var tab = (BanksTab) tabs.getTabs().get(2);
            var swapped = fx(() -> draftPixelPositions(tab));
            assertEquals(initial.get(before.get(2).id()), swapped.get(before.get(0).id()));
            assertEquals(initial.get(before.get(3).id()), swapped.get(before.get(1).id()));
            assertEquals(initial.get(before.get(0).id()), swapped.get(before.get(2).id()));
            assertEquals(initial.get(before.get(1).id()), swapped.get(before.get(3).id()));
            fx(() -> {
                Event.fireEvent(
                        atlas,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "z",
                                "z",
                                KeyCode.Z,
                                false,
                                true,
                                false,
                                false));
                return null;
            });
            drag(atlas, 8, 8, 24, 8);
            var overlap = fx(() -> draftPixelPositions(tab));
            assertEquals(initial.get(before.get(1).id()), overlap.get(before.get(0).id()));
            assertEquals(initial.get(before.get(2).id()), overlap.get(before.get(1).id()));
            assertEquals(initial.get(before.get(0).id()), overlap.get(before.get(2).id()));
            fx(() -> {
                Event.fireEvent(
                        atlas,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "z",
                                "z",
                                KeyCode.Z,
                                false,
                                true,
                                false,
                                false));
                return null;
            });
            drag(atlas, 56, 8, 8, 8);
            drag(atlas, 8, 8, 72, 40);
            await(() -> fx(() -> !tabs.lookup("#banks-save-atlas").isDisabled()));
            fx(() -> {
                assertFalse(tabs.lookup("#atlas-undo").isDisabled());
                ((Button) tabs.lookup("#atlas-undo")).fire();
                return null;
            });
            assertTrue(
                    fx(() -> tabs.lookup("#banks-save-atlas").isDisabled()),
                    "Undo must restore the whole group");
            fx(() -> {
                var slider = (Slider) tabs.lookup("#banks-zoom-slider");
                slider.setValue(1);
                tabs.applyCss();
                tabs.layout();
                assertTrue(tabs.lookup("#banks-minimap-toggle").isDisabled());
                slider.setValue(3);
                assertTrue(atlas.getWidth() <= 768);
                slider.setValue(2);
                return null;
            });
            var scroll = (ScrollPane) fx(() -> tabs.lookup("#banks-atlas-scroll"));
            fx(() -> {
                Event.fireEvent(
                        atlas,
                        new ScrollEvent(
                                ScrollEvent.SCROLL,
                                160,
                                160,
                                160,
                                160,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false,
                                0,
                                40,
                                0,
                                40,
                                ScrollEvent.HorizontalTextScrollUnits.NONE,
                                0,
                                ScrollEvent.VerticalTextScrollUnits.NONE,
                                0,
                                0,
                                null));
                return null;
            });
            await(() -> fx(() -> ((Slider) tabs.lookup("#banks-zoom-slider")).getValue() == 2.25));
            fx(() -> {
                assertNull(tabs.lookup("#banks-axis-x"));
                assertNull(tabs.lookup("#banks-axis-y"));
                var coordinates = (Label) tabs.lookup("#banks-hover-coordinates");
                atlas.getOnMouseMoved()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_MOVED,
                                        0,
                                        0,
                                        MouseButton.NONE,
                                        false,
                                        false));
                assertEquals("X: 0  Y: 0", coordinates.getText());
                atlas.getOnMouseMoved()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_MOVED,
                                        80,
                                        150,
                                        MouseButton.NONE,
                                        false,
                                        false));
                assertEquals("X: 35  Y: 66", coordinates.getText());
                atlas.getOnMouseExited()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_EXITED,
                                        580,
                                        580,
                                        MouseButton.NONE,
                                        false,
                                        false));
                assertEquals("X: —  Y: —", coordinates.getText());
                ((Slider) tabs.lookup("#banks-zoom-slider")).setValue(8);
                tabs.applyCss();
                tabs.layout();
                scroll.setHvalue(0);
                scroll.setVvalue(0);
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#banks-minimap-toggle").isDisabled()));
            fx(() -> {
                var toggle = (ToggleButton) tabs.lookup("#banks-minimap-toggle");
                toggle.fire();
                assertTrue(toggle.isSelected());
                assertTrue(tabs.lookup("#banks-minimap").isVisible());
                toggle.fire();
                assertFalse(toggle.isSelected());
                assertFalse(tabs.lookup("#banks-minimap").isVisible());
                toggle.fire();
                var map = (Canvas) tabs.lookup("#banks-minimap-canvas");
                map.getOnMousePressed()
                        .handle(
                                mouse(
                                        MouseEvent.MOUSE_PRESSED,
                                        120,
                                        120,
                                        MouseButton.PRIMARY,
                                        true,
                                        false));
                return null;
            });
            await(() -> fx(() -> scroll.getHvalue() > 0 && scroll.getVvalue() > 0));
            Thread.sleep(150);
            fx(() -> {
                var snapshot = stage.getScene().snapshot(null);
                var image =
                        new BufferedImage(
                                (int) snapshot.getWidth(),
                                (int) snapshot.getHeight(),
                                BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < image.getHeight(); y++)
                    for (int x = 0; x < image.getWidth(); x++)
                        image.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                var path = Path.of("build/asset-authoring-qualification/banks-minimap.png");
                Files.createDirectories(path.getParent());
                ImageIO.write(image, "png", path.toFile());
                return null;
            });
            fx(() -> {
                scroll.setHvalue(0);
                scroll.setVvalue(0);
                return null;
            });
            Thread.sleep(150);
            fx(() -> {
                Event.fireEvent(
                        scroll,
                        mouse(MouseEvent.MOUSE_PRESSED, 200, 200, MouseButton.MIDDLE, false, true));
                Event.fireEvent(
                        scroll,
                        mouse(MouseEvent.MOUSE_DRAGGED, 100, 100, MouseButton.MIDDLE, false, true));
                Event.fireEvent(
                        scroll,
                        mouse(
                                MouseEvent.MOUSE_RELEASED,
                                100,
                                100,
                                MouseButton.MIDDLE,
                                false,
                                false));
                return null;
            });
            await(() -> fx(() -> scroll.getHvalue() > 0 && scroll.getVvalue() > 0));
            fx(() -> {
                ((Slider) tabs.lookup("#banks-zoom-slider")).setValue(1);
                scroll.setHvalue(0);
                scroll.setVvalue(0);
                return null;
            });
            await(() ->
                    fx(() ->
                            tabs.lookup("#banks-minimap-toggle").isDisabled()
                                    && !tabs.lookup("#banks-minimap").isVisible()));
            fx(() -> {
                ((Slider) tabs.lookup("#banks-zoom-slider")).setValue(2);
                return null;
            });
            Thread.sleep(150);
            drag(atlas, 4, 4, 36, 4);
            await(() -> fx(() -> !tabs.lookup("#banks-save-atlas").isDisabled()));
            assertEquals(
                    initial,
                    fixture.banks.positionsPixels(bank.reference(), before),
                    "Dragging must not write the atlas");
            var unsaved = fx(() -> draftPixelPositions(tab));
            fx(() -> {
                answerLeave(ButtonBar.ButtonData.CANCEL_CLOSE);
                var header =
                        tabs.lookupAll(".tab").stream()
                                .filter(node ->
                                        node.lookup(".tab-label") instanceof Label label
                                                && "Gameplay".equals(label.getText()))
                                .findFirst()
                                .orElseThrow();
                Event.fireEvent(
                        header,
                        mouse(MouseEvent.MOUSE_PRESSED, 5, 5, MouseButton.PRIMARY, true, false));
                assertSame(tab, tabs.getSelectionModel().getSelectedItem());
                assertEquals(unsaved, draftPixelPositions(tab));
                var tree = (TreeView) tabs.lookup("#banks-tree");
                answerLeave(ButtonBar.ButtonData.CANCEL_CLOSE);
                tree.getSelectionModel().select(findTreeItem(tree.getRoot(), "glyph.zz_second"));
                assertSame(
                        findTreeItem(tree.getRoot(), "glyph.forest"),
                        tree.getSelectionModel().getSelectedItem());
                assertEquals("glyph.forest *", ((Label) tabs.lookup("#banks-address")).getText());
                assertEquals(unsaved, draftPixelPositions(tab));
                answerLeave(ButtonBar.ButtonData.NO);
                tabs.getSelectionModel().selectFirst();
                assertFalse(tab.isSelected());
                tabs.getSelectionModel().select(tab);
                return null;
            });
            selectBank(tabs, "glyph.forest");
            assertEquals(initial, fixture.banks.positionsPixels(bank.reference(), before));
            assertTrue(fx(() -> tabs.lookup("#banks-save-atlas").isDisabled()));
            fx(() -> {
                scroll.setHvalue(0);
                scroll.setVvalue(0);
                return null;
            });
            Thread.sleep(500);
            click(atlas, 4, 4);
            drag(atlas, 4, 4, 36, 4);
            await(() -> fx(() -> !tabs.lookup("#banks-save-atlas").isDisabled()));
            var retryDraft = fx(() -> draftPixelPositions(tab));
            rejectPositionSave.set(true);
            fx(() -> {
                answerLeave(ButtonBar.ButtonData.YES);
                tabs.getSelectionModel().selectFirst();
                return null;
            });
            await(() ->
                    !failures.isEmpty()
                            && fx(() -> !tabs.lookup("#banks-save-atlas").isDisabled()));
            assertTrue(fx(tab::isSelected));
            assertEquals(initial, fixture.banks.positionsPixels(bank.reference(), before));
            assertEquals(retryDraft, fx(() -> draftPixelPositions(tab)));
            failures.clear();
            fx(() -> {
                answerLeave(ButtonBar.ButtonData.YES);
                tabs.getSelectionModel().selectFirst();
                return null;
            });
            await(() -> fx(() -> tabs.getSelectionModel().getSelectedIndex() == 0));
            assertEquals(
                    new GlyphBanks.Point(16, 0),
                    fixture.banks
                            .positionsPixels(bank.reference(), before)
                            .get(before.getFirst().id()));
            fx(() -> {
                tabs.getSelectionModel().select(tab);
                return null;
            });
            selectBank(tabs, "glyph.forest");
            assertEquals(
                    before.stream().map(GlyphBanks.Entry::id).toList(),
                    fixture.banks.entries(bank.reference()).stream()
                            .map(GlyphBanks.Entry::id)
                            .toList());
            fx(() -> {
                Event.fireEvent(
                        atlas,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "z",
                                "z",
                                KeyCode.Z,
                                false,
                                true,
                                false,
                                false));
                return null;
            });
            assertFalse(
                    fx(() -> tabs.lookup("#banks-save-atlas").isDisabled()),
                    "Undo remains available after saving");
            fx(() -> {
                ((Button) tabs.lookup("#banks-cancel-atlas")).fire();
                return null;
            });
            var compositionBefore = fixture.banks.entries(bank.reference());
            var positionsBefore =
                    fixture.banks.positionsPixels(bank.reference(), compositionBefore);
            click(atlas, 4, 4);
            fx(() -> {
                ((Button) tabs.lookup("#atlas-copy")).fire();
                return null;
            });
            click(atlas, 32, 0);
            fx(() -> {
                ((Button) tabs.lookup("#atlas-paste")).fire();
                return null;
            });
            assertEquals(
                    compositionBefore,
                    fixture.banks.entries(bank.reference()),
                    "Paste must stay in the draft");
            fx(() -> {
                ((Button) tabs.lookup("#banks-save-atlas")).fire();
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#banks-tree").isDisabled()));
            var afterPaste = fixture.banks.entries(bank.reference());
            assertEquals(4, afterPaste.size());
            var overwritten =
                    positionsBefore.entrySet().stream()
                            .filter(e -> e.getValue().equals(new GlyphBanks.Point(16, 0)))
                            .findFirst()
                            .orElseThrow()
                            .getKey();
            assertTrue(afterPaste.stream().noneMatch(e -> e.id().equals(overwritten)));
            var savedPositions = fixture.banks.positionsPixels(bank.reference(), afterPaste);
            click(atlas, 4, 4);
            fx(() -> {
                ((Button) tabs.lookup("#atlas-cut")).fire();
                return null;
            });
            click(atlas, 72, 40);
            fx(() -> {
                ((Button) tabs.lookup("#atlas-paste")).fire();
                return null;
            });
            assertNotEquals(savedPositions, fx(() -> draftPixelPositions(tab)));
            assertEquals(
                    savedPositions, fixture.banks.positionsPixels(bank.reference(), afterPaste));
            fx(() -> {
                ((Button) tabs.lookup("#banks-cancel-atlas")).fire();
                return null;
            });
            assertEquals(savedPositions, fx(() -> draftPixelPositions(tab)));
            click(atlas, 12, 4);
            fx(() -> {
                ((Button) tabs.lookup("#atlas-delete")).fire();
                return null;
            });
            assertEquals(afterPaste, fixture.banks.entries(bank.reference()));
            fx(() -> {
                ((Button) tabs.lookup("#banks-cancel-atlas")).fire();
                return null;
            });
            fx(() -> {
                var snapshot = stage.getScene().snapshot(null);
                var image =
                        new BufferedImage(
                                (int) snapshot.getWidth(),
                                (int) snapshot.getHeight(),
                                BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < image.getHeight(); y++)
                    for (int x = 0; x < image.getWidth(); x++)
                        image.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                var output = Path.of("build/asset-authoring-qualification/banks-images.png");
                Files.createDirectories(output.getParent());
                ImageIO.write(image, "png", output.toFile());
                return null;
            });
            fx(() -> {
                ((Button) tabs.lookup("#palette-group-add")).fire();
                ((TextField) tabs.lookup("#palette-group-name")).setText("terrain");
                return null;
            });
            click(atlas, 12, 4);
            assertFalse(fx(() -> tabs.lookup("#palette-group-ok").isDisabled()));
            assertFalse(
                    fixture.banks.palettes(bank.reference()).stream()
                            .anyMatch(p -> p.scheme().equals("terrain")));
            fx(() -> {
                var snapshot = stage.getScene().snapshot(null);
                var image =
                        new BufferedImage(
                                (int) snapshot.getWidth(),
                                (int) snapshot.getHeight(),
                                BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < image.getHeight(); y++)
                    for (int x = 0; x < image.getWidth(); x++)
                        image.setRGB(x, y, snapshot.getPixelReader().getArgb(x, y));
                ImageIO.write(
                        image,
                        "png",
                        Path.of("build/asset-authoring-qualification/bank-group-selection.png")
                                .toFile());
                ((Button) tabs.lookup("#palette-group-ok")).fire();
                return null;
            });
            await(() ->
                    fixture.banks.palettes(bank.reference()).stream()
                                    .anyMatch(p -> p.original() && p.scheme().equals("terrain"))
                            && fx(() -> !tabs.lookup("#banks-tree").isDisabled()));
            assertNull(fx(() -> tabs.lookup("#palette-group-editor")));
            fx(() -> {
                Platform.runLater(() -> {
                    var pane =
                            (DialogPane)
                                    Window.getWindows().stream()
                                            .filter(Window::isShowing)
                                            .map(Window::getScene)
                                            .filter(Objects::nonNull)
                                            .map(s -> s.lookup("#palette-delete-confirm"))
                                            .filter(Objects::nonNull)
                                            .findFirst()
                                            .orElseThrow();
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                });
                ((Button) paletteCard(tabs, "original:terrain").lookup("#palette-group-remove"))
                        .fire();
                return null;
            });
            assertTrue(rejectStarted.await(10, TimeUnit.SECONDS));
            fx(() -> {
                ((Button) tabs.lookup("#palette-group-add")).fire();
                ((TextField) tabs.lookup("#palette-group-name")).setText("rollback_test");
                return null;
            });
            click(atlas, 12, 4);
            fx(() -> {
                ((Button) tabs.lookup("#palette-group-ok")).fire();
                return null;
            });
            finishReject.countDown();
            await(() ->
                    !failures.isEmpty() && fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            assertEquals(
                    2, fx(() -> ((VBox) tabs.lookup("#palette-originals")).getChildren().size()));
            assertFalse(
                    fixture.banks.palettes(bank.reference()).stream()
                            .anyMatch(p -> p.scheme().equals("rollback_test")));
            failures.clear();
            fx(() -> {
                Platform.runLater(() -> {
                    var pane =
                            (DialogPane)
                                    Window.getWindows().stream()
                                            .filter(Window::isShowing)
                                            .map(Window::getScene)
                                            .filter(Objects::nonNull)
                                            .map(s -> s.lookup("#palette-delete-confirm"))
                                            .filter(Objects::nonNull)
                                            .findFirst()
                                            .orElseThrow();
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                });
                ((Button) paletteCard(tabs, "original:terrain").lookup("#palette-group-remove"))
                        .fire();
                return null;
            });
            assertTrue(deletionStarted.await(10, TimeUnit.SECONDS));
            assertTrue(fx(() -> tabs.lookup("#palette-pending").isVisible()));
            assertEquals(
                    1, fx(() -> ((VBox) tabs.lookup("#palette-originals")).getChildren().size()));
            var closeResult = new AtomicReference<Boolean>();
            assertTrue(fx(() -> tab.deferCloseUntilGroupSync(closeResult::set)));
            fx(() -> {
                ((Button) tabs.lookup("#palette-group-add")).fire();
                ((TextField) tabs.lookup("#palette-group-name")).setText("queued");
                return null;
            });
            click(atlas, 12, 4);
            fx(() -> {
                ((Button) tabs.lookup("#palette-group-ok")).fire();
                return null;
            });
            assertTrue(
                    fx(() -> ((VBox) tabs.lookup("#palette-originals")).getChildren().size() == 2));
            assertFalse(
                    fixture.banks.palettes(bank.reference()).stream()
                            .anyMatch(p -> p.scheme().equals("queued")),
                    "Queued edits stay in memory while the prior write is pending");
            finishDeletion.countDown();
            await(() -> fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            assertEquals(Boolean.TRUE, closeResult.get());
            var finalPalettes = fixture.banks.palettes(bank.reference());
            assertFalse(finalPalettes.stream().anyMatch(p -> p.scheme().equals("terrain")));
            assertTrue(finalPalettes.stream().anyMatch(p -> p.scheme().equals("queued")));
            fx(() -> {
                Platform.runLater(() -> {
                    var pane =
                            (DialogPane)
                                    Window.getWindows().stream()
                                            .filter(Window::isShowing)
                                            .map(Window::getScene)
                                            .filter(Objects::nonNull)
                                            .map(s -> s.lookup("#palette-variant-delete-confirm"))
                                            .filter(Objects::nonNull)
                                            .findFirst()
                                            .orElseThrow();
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                });
                ((Button) paletteCard(tabs, autumnId).lookup("#palette-variant-remove")).fire();
                return null;
            });
            await(() -> fx(() -> !tabs.lookup("#palette-pending").isVisible()));
            assertFalse(
                    fixture.banks.palettes(bank.reference()).stream()
                            .anyMatch(p -> p.id().equals(autumnId)));
            assertTrue(failures.isEmpty(), failures.toString());
        } finally {
            finishReject.countDown();
            finishDeletion.countDown();
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fixture.close();
        }
    }
}
