package p.studio.ui.javafx;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.Files;
import java.util.*;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javafx.animation.AnimationTimer;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.embed.swing.SwingFXUtils;
import javafx.event.Event;
import javafx.event.EventHandler;
import javafx.event.EventType;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Point2D;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.DataFormat;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.InputMethodHighlight;
import javafx.scene.input.InputMethodTextRun;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BackgroundFill;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.robot.Robot;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Popup;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.StyleClassedTextArea;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import p.studio.api.execution.ExecutionDiagnostic;
import p.studio.api.execution.ExecutionDiagnostic.Excerpt;
import p.studio.api.execution.RuntimeDiagnostic;
import p.studio.api.execution.RuntimeDiagnostic.Span;
import p.studio.api.localization.ModuleResources;
import p.studio.api.localization.ModuleResources.Helper;
import p.studio.api.localization.ModuleResources.ResourceId;
import p.studio.api.project.ProjectSourceReader.InstalledSource;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.DefinitionTarget;
import p.studio.api.session.ProjectLanguageService.DocumentationSymbol;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.core.appearance.FileAppearanceLibrary;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.arenas.ArenaIconFixture;
import p.studio.ui.javafx.code.CodeTreeCellFixture;
import p.studio.ui.javafx.code.CodeTreeExpansionFixture;
import p.studio.ui.javafx.code.CodeWorkspace;
import p.studio.ui.javafx.code.CodeWorkspacePreview;
import p.studio.ui.javafx.code.HoverWithoutDefinitionFixture;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.demo.ComponentGallery;
import p.studio.ui.javafx.i18n.*;
import p.studio.ui.javafx.play.RuntimeDiagnosticsPane;
import p.studio.ui.javafx.shell.MinimalShell;
import p.studio.ui.javafx.window.SettingsDialogsDesktopFixture;

/** Opt-in real toolkit contract tests. No backend, game project, or personal preference writes. */
@Tag("integration")
class FoundationDesktopTest {
    private static FontResources fonts;
    private static Messages messages;
    private static Path captures;

    private record Window(
            Stage stage, AppearanceContext context, MinimalShell shell, ComponentGallery gallery) {}

    @BeforeAll
    static void startToolkit() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
        fonts = fx(() -> FontResources.load(s -> fail(s)));
        messages = Messages.load(s -> fail(s));
        captures = Path.of(System.getProperty("studio.ui.captureDir"));
        Files.createDirectories(captures);
    }

    @AfterAll
    static void stopToolkit() throws Exception {
        try {
            fx(() -> {
                List.copyOf(javafx.stage.Window.getWindows()).forEach(javafx.stage.Window::hide);
                return null;
            });
            // Let hidden-window disposal and pending layout pulses run before native toolkit
            // shutdown.
            settleFrames();
        } finally {
            Platform.exit();
        }
    }

    @Test
    void referencesWithoutLanguageEditorAreUnavailable() throws Exception {
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                fonts,
                                ignored -> {}));
        var fixture = fx(() -> new HoverWithoutDefinitionFixture(context, 0));
        try {
            assertTrue(fx(fixture::missingEditorHasNoReferences));
        } finally {
            fx(() -> {
                fixture.close();
                context.close();
                return null;
            });
        }
    }

    @Test
    void hoverDoesNotDependOnDefinitionSupportOrCompletion() throws Exception {
        for (int mode : new int[] {0, 1, 2}) {
            var context =
                    fx(() ->
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    messages,
                                    fonts,
                                    ignored -> {}));
            var fixture = fx(() -> new HoverWithoutDefinitionFixture(context, mode));
            try {
                settleFrames();
                fx(() -> {
                    fixture.hover();
                    return null;
                });
                assertTrue(
                        fixture.displayed.await(5, TimeUnit.SECONDS),
                        "hover should not depend on definition mode: " + mode);
            } finally {
                fx(() -> {
                    fixture.close();
                    context.close();
                    return null;
                });
            }
        }
    }

    @Test
    void markdownHoverUsesCompactPopupAndThemeText() throws Exception {
        record HoverWindow(Stage stage, AppearanceContext context, Popup tooltip, VBox graphic) {}
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH)
                                            .withTheme(Theme.DARK),
                                    messages,
                                    fonts,
                                    value -> {});
                    var root = new VBox(new Label("Editor"));
                    context.attach(root);
                    var stage = new Stage();
                    stage.setScene(new Scene(root, 600, 400));
                    stage.show();
                    var tooltip = new Popup();
                    var content = new VBox();
                    content.getStyleClass().add("code-language-tooltip");
                    context.attach(content);
                    var graphic =
                            MarkdownView.create(
                                    "```pbs\ndown(button: Button) -> bool\n```\n\nmethod from Pad\n\nQueries down for the selected button. Only that endpoint is executed.");
                    content.getChildren().add(graphic);
                    tooltip.getContent().add(content);
                    tooltip.show(root, stage.getX() + 100, stage.getY() + 100);
                    return new HoverWindow(stage, context, tooltip, graphic);
                });
        try {
            settleFrames();
            fx(() -> {
                var graphic = window.graphic();
                assertTrue(
                        window.tooltip().getHeight() < 350,
                        "popup height: "
                                + window.tooltip().getHeight()
                                + " graphic="
                                + graphic.getWidth()
                                + "x"
                                + graphic.getHeight()
                                + " pref="
                                + graphic.prefWidth(-1)
                                + "x"
                                + graphic.prefHeight(440)
                                + " root="
                                + window.tooltip().getScene().getRoot().getLayoutBounds());
                var text =
                        (Text)
                                ((TextFlow) window.graphic().getChildren().get(0))
                                        .getChildren()
                                        .get(0);
                assertTrue(
                        ((Color) text.getFill()).getBrightness() > .5,
                        "text fill: " + text.getFill());
                window.context().update(window.context().settings().withTheme(Theme.LIGHT));
                window.tooltip().getScene().getRoot().applyCss();
                assertTrue(
                        ((Color) text.getFill()).getBrightness() < .5,
                        "light theme text fill: " + text.getFill());
                return null;
            });
        } finally {
            fx(() -> {
                window.tooltip().hide();
                window.stage().close();
                window.context().close();
                return null;
            });
        }
    }

    @Test
    void staticRuntimeDiagnosticsFollowLanguageThemeScaleAndAvailability() throws Exception {
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                fonts,
                                value -> {}));
        var panel = fx(() -> new RuntimeDiagnosticsPane(context));
        var fault =
                new RuntimeDiagnostic(
                        "1".repeat(32),
                        "a".repeat(64),
                        "vm_trap",
                        "Division by zero · ação 😀",
                        42L,
                        10L,
                        35L,
                        new Span(7, 0, 5),
                        false,
                        Map.of());
        var excerpt =
                new Excerpt(
                        "build-123",
                        "@generated/animation/main.pbs",
                        "generated",
                        "b".repeat(64),
                        5,
                        12,
                        "fn frame() {\n    let value = 123 / zero;\n}",
                        false,
                        "available");
        var value = new ExecutionDiagnostic(fault, excerpt);
        var window =
                fx(() -> {
                    var stage = new Stage();
                    var root = new VBox(panel);
                    context.attach(root);
                    stage.setScene(new Scene(root, 800, 440));
                    stage.setOnHidden(e -> context.close());
                    stage.show();
                    panel.show(List.of(value));
                    return new Window(stage, context, null, null);
                });
        try {
            for (Theme theme : new Theme[] {Theme.DARK, Theme.LIGHT})
                for (StudioLanguage language : StudioLanguage.values()) {
                    fx(() -> {
                        context.update(
                                context.settings()
                                        .withTheme(theme)
                                        .withLanguage(language)
                                        .withScale(1.25));
                        window.stage.getScene().getRoot().applyCss();
                        window.stage.getScene().getRoot().layout();
                        assertTrue(
                                ((Label) panel.lookup("#runtime-diagnostic-location"))
                                        .getText()
                                        .contains("@generated/animation/main.pbs:5:12"));
                        assertTrue(
                                ((Label) panel.lookup("#runtime-diagnostic-source"))
                                        .getText()
                                        .contains("123 / zero"));
                        assertTrue(panel.lookupAll(".text-input").isEmpty());
                        assertEquals(
                                language == StudioLanguage.ENGLISH
                                        ? "Application trap"
                                        : "Trap da aplicação",
                                ((Label) panel.lookup("#runtime-diagnostic-category")).getText());
                        return null;
                    });
                    capture(window, "runtime-diagnostic-" + theme + "-" + language);
                }
            fx(() -> {
                panel.show(
                        List.of(
                                new ExecutionDiagnostic(
                                        RuntimeDiagnostic.failure(
                                                "2".repeat(32),
                                                "connection",
                                                "Connection interrupted"),
                                        new Excerpt("", "", "", "", 0, 0, "", false, "no-span"))));
                assertNull(panel.lookup("#runtime-diagnostic-source"));
                assertTrue(panel.isVisible());
                panel.show(List.of());
                assertFalse(panel.isVisible());
                assertFalse(panel.isManaged());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void shellGalleryStateThemesLocalesFontsAndLifecycle() throws Exception {
        Window window = fx(() -> open(true));
        try {
            fx(() -> {
                assertTrue(window.shell.workspace().getChildren().isEmpty());
                assertEquals("Departure Mono", fonts.family(Typeface.DEPARTURE));
                assertEquals("Roboto Mono", fonts.family(Typeface.ROBOTO));
                assertEquals(
                        "São João · 0123",
                        typeAndCopy(window.gallery.nameField(), "São João · 0123"));
                ((Button) window.stage.getScene().lookup("#apply")).fire();
                assertTrue(window.gallery.feedback().message().contains("São João"));
                window.context.update(
                        window.context.settings().withLanguage(StudioLanguage.PORTUGUESE));
                assertTrue(window.gallery.feedback().message().startsWith("Ação"));
                assertEquals("São João · 0123", window.gallery.nameField().getText());
                window.gallery.nameField().setText("");
                ((Button) window.stage.getScene().lookup("#apply")).fire();
                assertTrue(window.gallery.feedback().message().startsWith("Informe"));
                assertTrue(
                        window.gallery.nameField().getPseudoClassStates().stream()
                                .anyMatch(p -> p.getPseudoClassName().equals("error")));
                return null;
            });
            for (Theme theme : new Theme[] {Theme.DARK, Theme.LIGHT})
                for (StudioLanguage language : StudioLanguage.values())
                    for (Typeface face : Typeface.values()) {
                        fx(() -> {
                            window.context.update(
                                    new PresentationSettings(theme, language, face, 1));
                            window.stage.getScene().getRoot().applyCss();
                            window.stage.getScene().getRoot().layout();
                            return null;
                        });
                        capture(window, theme + "-" + language + "-" + face);
                    }
            fx(() -> {
                window.shell.themeSelector().show();
                var popup =
                        (Parent)
                                ((ComboBoxListViewSkin<?>) window.shell.themeSelector().getSkin())
                                        .getPopupContent();
                popup.applyCss();
                assertTrue(popup.getStyleClass().contains("studio-root"));
                assertTrue(
                        popup.getStylesheets().stream()
                                .anyMatch(value -> value.endsWith("light.css")));
                window.context.update(
                        window.context.settings().withLanguage(StudioLanguage.ENGLISH));
                popup.applyCss();
                popup.layout();
                assertTrue(
                        popup.lookupAll(".list-cell").stream()
                                .filter(node -> node instanceof ListCell<?>)
                                .map(node -> ((ListCell<?>) node).getText())
                                .anyMatch("Bananodore · dark"::equals),
                        "An already open popup must translate");
                window.shell.themeSelector().hide();
                window.shell.themeSelector().requestFocus();
                Event.fireEvent(
                        window.shell.themeSelector(),
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                false,
                                false,
                                false,
                                false));
                assertSame(
                        window.shell.languageSelector(),
                        window.stage.getScene().getFocusOwner(),
                        "Tab must move from theme to language selector");
                window.context.update(
                        window.context.settings().withTypeface(Typeface.ROBOTO).withScale(1.5));
                assertEquals("Roboto Mono", window.gallery.nameField().getFont().getFamily());
                return null;
            });
            long duration =
                    fx(() -> {
                        long begin = System.nanoTime();
                        for (int i = 0; i < 20; i++) {
                            window.context.update(
                                    new PresentationSettings(
                                            i % 2 == 0 ? Theme.DARK : Theme.LIGHT,
                                            i % 2 == 0
                                                    ? StudioLanguage.ENGLISH
                                                    : StudioLanguage.PORTUGUESE,
                                            i % 2 == 0 ? Typeface.DEPARTURE : Typeface.ROBOTO,
                                            1));
                            window.stage.getScene().getRoot().applyCss();
                            window.stage.getScene().getRoot().layout();
                        }
                        return System.nanoTime() - begin;
                    });
            double averageMillis = duration / 20_000_000.;
            System.out.println("20 appearance changes, average FX CSS/layout ms=" + averageMillis);
            assertTrue(averageMillis < 250, "Appearance update exceeds 250ms average budget");
            fx(() -> {
                window.stage.setWidth(680);
                window.stage.setHeight(480);
                return null;
            });
            capture(window, "minimum-680x480");
            fx(() -> {
                var scroll = (ScrollPane) window.stage.getScene().getRoot();
                assertTrue(
                        scroll.getContent().getLayoutBounds().getWidth()
                                <= scroll.getViewportBounds().getWidth() + 1,
                        "Minimum width must not cause horizontal overflow");
                return null;
            });
            fx(() -> {
                ((ScrollPane) window.stage.getScene().getRoot()).setVvalue(1);
                return null;
            });
            capture(window, "fonts-and-licenses");
            fx(() -> {
                ((Button) window.stage.getScene().lookup("#gallery-conversation-replay")).fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var conversation =
                        (StudioConversation)
                                window.stage.getScene().lookup("#gallery-conversation");
                assertTrue(
                        conversation.conversation().items().stream()
                                .anyMatch(Conversation.Item::streaming));
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                assertTrue(window.context.isClosed());
                return null;
            });
        }
        for (int i = 0; i < 3; i++) {
            Window reopened = fx(() -> open(false));
            if (i == 0) {
                capture(reopened, "shell-dark-default");
                fx(() -> {
                    reopened.stage.setWidth(680);
                    reopened.stage.setHeight(480);
                    return null;
                });
                capture(reopened, "shell-minimum-680x480");
                fx(() -> {
                    assertTrue(reopened.shell.workspace().getHeight() > 80);
                    return null;
                });
            }
            fx(() -> {
                assertTrue(reopened.shell.workspace().getChildren().isEmpty());
                reopened.stage.close();
                assertTrue(reopened.context.isClosed());
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                reopened.context.update(
                                        reopened.context.settings().withTheme(Theme.LIGHT)));
                return null;
            });
        }
    }

    @Test
    void codePreviewKeepsDocumentsAcrossTabsAndOpeningFailures() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            var tabs = fx(() -> (TabPane) window.stage.getScene().lookup("#code-document-tabs"));
            var player = fx(() -> (CodeArea) window.stage.getScene().lookup("#code-editor-player"));
            assertNotNull(player);
            var initialSlotWidth =
                    fx(() -> {
                        assertTrue(tabs.getTabs().size() > 10);
                        assertEquals(TabPane.TabDragPolicy.REORDER, tabs.getTabDragPolicy());
                        var selected = tabs.getSelectionModel().getSelectedItem();
                        assertEquals("main.pbs", selected.getText());
                        assertTrue(selected.getTooltip().getText().contains("src/player/main.pbs"));
                        var slot = (Region) selected.getGraphic();
                        var dot = documentDot(selected);
                        assertTrue(slot.isManaged());
                        assertFalse(dot.isVisible());
                        var width = slot.getWidth();
                        assertTrue(width > 0);
                        player.replaceText(0, 2, "// changed");
                        player.selectRange(1, 9);
                        assertEquals("main.pbs", selected.getText());
                        assertTrue(selected.getTooltip().getText().contains("Modified"));
                        assertTrue(slot.getAccessibleText().contains("Modified"));
                        window.stage.getScene().getRoot().applyCss();
                        window.stage.getScene().getRoot().layout();
                        assertTrue(dot.isVisible());
                        assertEquals(
                                Color.web("#ffa6a1"),
                                dot.getBackground().getFills().getFirst().getFill());
                        assertEquals(width, slot.getWidth(), 0.01);
                        player.scrollYToPixel(140);
                        return width;
                    });
            settleFrames();
            double scroll = fx(() -> player.estimatedScrollYProperty().getValue());
            assertTrue(scroll > 20);
            fx(() -> {
                selectFromNativeOverflow(tabs, "code-tab-map");
                assertEquals("main.pbs", tabs.getSelectionModel().getSelectedItem().getText());
                assertTrue(
                        tabs.getSelectionModel()
                                .getSelectedItem()
                                .getTooltip()
                                .getText()
                                .contains("src/maps/main.pbs"));
                fireDocumentMenu(tabs, "code-move-tab-left");
                assertEquals("code-tab-map", tabs.getTabs().getFirst().getId());
                selectDocument(tabs, "code-tab-console");
                var reference = (CodeArea) window.stage.getScene().lookup("#code-editor-console");
                assertFalse(reference.isEditable());
                var console = tabs.getSelectionModel().getSelectedItem();
                assertEquals("console.pbs", console.getText());
                assertTrue(console.getTooltip().getText().contains("Read only"));
                window.stage.getScene().getRoot().applyCss();
                window.stage.getScene().getRoot().layout();
                var dot = documentDot(console);
                assertTrue(dot.isVisible());
                assertEquals(
                        Color.web("#edce62"), dot.getBackground().getFills().getFirst().getFill());
                assertEquals(initialSlotWidth, ((Region) console.getGraphic()).getWidth(), 0.01);
                String text = reference.getText();
                reference.requestFocus();
                Event.fireEvent(
                        reference,
                        new KeyEvent(
                                KeyEvent.KEY_TYPED,
                                "!",
                                "!",
                                KeyCode.UNDEFINED,
                                false,
                                false,
                                false,
                                false));
                assertEquals(text, reference.getText());
                verifyReadOnlyMutationKeys(reference);
                selectDocument(tabs, "code-tab-player");
                assertSame(player, window.stage.getScene().lookup("#code-editor-player"));
                assertEquals(1, player.getAnchor());
                assertEquals(9, player.getCaretPosition());
                return null;
            });
            settleFrames();
            assertEquals(scroll, fx(() -> player.estimatedScrollYProperty().getValue()), 3);
            capture(window, "code-preview-many-documents");
            captureDocumentMenu(window);

            fx(() -> {
                var states = (ComboBox<?>) window.stage.getScene().lookup("#code-preview-state");
                states.getSelectionModel().select(1);
                states.getSelectionModel().select(2);
                assertSame(player, window.stage.getScene().lookup("#code-editor-player"));
                assertNull(window.stage.getScene().lookup("#code-documents-notice"));
                var access = (Label) window.stage.getScene().lookup("#code-document-access");
                assertEquals("The document contents are unavailable.", access.getText());
                assertEquals(9, player.getCaretPosition());
                player.undo();
                var restored = tabs.getSelectionModel().getSelectedItem();
                assertEquals("main.pbs", restored.getText());
                assertFalse(restored.getTooltip().getText().contains("Modified"));
                assertFalse(documentDot(restored).isVisible());
                assertEquals(initialSlotWidth, ((Region) restored.getGraphic()).getWidth(), 0.01);
                states.getSelectionModel().selectLast();
                var menu = showDocumentContext(tabs);
                var pending =
                        menu.getItems().stream()
                                .filter(item ->
                                        item.getId() != null
                                                && item.getId().equals("code-close-tab"))
                                .findFirst()
                                .orElseThrow();
                menu.hide();

                Event.fireEvent(
                        player,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                false,
                                true,
                                false,
                                false));
                assertEquals(
                        "code-tab-console", tabs.getSelectionModel().getSelectedItem().getId());
                assertEquals(
                        "code-editor-console", window.stage.getScene().getFocusOwner().getId());
                tabs.requestFocus();
                pending.fire();
                assertFalse(
                        tabs.getTabs().stream()
                                .anyMatch(tab -> tab.getId().equals("code-tab-player")));
                assertEquals(
                        "code-tab-console", tabs.getSelectionModel().getSelectedItem().getId());
                assertSame(
                        tabs,
                        window.stage.getScene().getFocusOwner(),
                        "Closing an inactive tab must keep focus");
                pending.fire();
                assertEquals(
                        "code-tab-console", tabs.getSelectionModel().getSelectedItem().getId());

                while (!tabs.getTabs().isEmpty()) {
                    fireDocumentMenu(tabs, "code-close-tab");
                }
                var scene = window.stage.getScene();
                assertSame(scene.lookup("#code-canvas"), scene.getFocusOwner());
                assertNotNull(scene.lookup("#code-documents-notice"));
                assertNull(scene.lookup("#code-document-location"));
                assertNull(scene.lookup("#code-document-access"));
                assertNull(scene.lookup("#code-document-overflow"));
                assertNotNull(
                        scene.lookup("#code-canvas")
                                .lookup(".code-document-toolbar")
                                .lookup("#code-command-bar"));
                assertEquals(1, scene.getRoot().lookupAll("#code-command-bar").size());
                var reveal = scene.lookup("#code-command-bar").lookup("#code-reveal-source");
                assertTrue(reveal.isVisible());
                assertTrue(reveal.isDisabled());
                assertEquals(1, scene.getRoot().lookupAll("#code-reveal-source").size());
                assertNull(scene.lookup("#code-left-rail-top").lookup("#code-reveal-source"));
                return null;
            });
            capture(window, "code-toolbar-empty-dark");
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void codePreviewStylesDocumentTabFocusAndOverflowMenu() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                fx(() -> {
                    var settings = window.context.settings().withTheme(theme);
                    if (theme == Theme.LIGHT) {
                        settings = settings.withLanguage(StudioLanguage.PORTUGUESE).withScale(1.5);
                    }
                    window.context.update(settings);
                    return null;
                });
                focusDocumentTabs(window);
                fx(() -> {
                    var scene = window.stage.getScene();
                    var tabs = (TabPane) scene.lookup("#code-document-tabs");
                    assertTrue(window.stage.isFocused());
                    assertTrue(tabs.isFocused());
                    assertSame(tabs, scene.getFocusOwner());
                    var selected = tabs.getSelectionModel().getSelectedItem();
                    if (theme == Theme.DARK) {
                        fireDocumentMenu(tabs, "code-pin-tab");
                        assertSame(selected, tabs.getSelectionModel().getSelectedItem());
                        tabs.requestFocus();
                    }
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    assertEquals("main.pbs", selected.getText());
                    assertEquals(selected.getTooltip().getText(), tabs.getAccessibleHelp());
                    assertTrue(selected.getGraphic().lookup(".code-document-pin").isVisible());
                    // JavaFX lookup matches selector structure without pseudo-class state.
                    var selectedHeader = (Region) tabs.lookup("#" + selected.getId());
                    assertNotNull(selectedHeader);
                    assertTrue(
                            selectedHeader
                                    .getPseudoClassStates()
                                    .contains(PseudoClass.getPseudoClass("selected")));
                    var focus = (Region) selectedHeader.lookup(".focus-indicator");
                    assertNotNull(focus);
                    assertTrue(
                            focus.getBorder() == null
                                    || focus.getBorder().getStrokes().stream()
                                            .allMatch(stroke ->
                                                    stroke.getWidths().getTop() == 0
                                                            && stroke.getWidths().getRight() == 0
                                                            && stroke.getWidths().getBottom() == 0
                                                            && stroke.getWidths().getLeft() == 0));
                    var selection = selectedHeader.getBorder().getStrokes().getFirst();
                    assertEquals(
                            Color.web(theme == Theme.DARK ? "#edce62" : "#d5b24b"),
                            selection.getTopStroke());
                    assertEquals(2, selection.getWidths().getTop());
                    assertTrue(selectedHeader.lookup(".tab-close-button").isVisible());
                    double width = selectedHeader.getWidth();
                    assertTrue(width > 0);
                    for (var tab : tabs.getTabs()) {
                        var header = (Region) tabs.lookup("#" + tab.getId());
                        assertEquals(width, header.getWidth(), 0.01, tab.getText());
                        assertEquals(
                                tab == selected, header.lookup(".tab-close-button").isVisible());
                        assertEquals(
                                tab == selected,
                                tab.getGraphic().lookup(".code-document-pin").isVisible());
                    }
                    assertNull(scene.lookup("#code-document-overflow"));
                    var nativeArrow = tabs.lookup(".tab-down-button");
                    assertNotNull(nativeArrow);
                    assertTrue(nativeArrow.isVisible());
                    assertEquals(1, tabs.lookupAll(".tab-down-button").size());
                    assertNull(scene.lookup("#code-document-location"));
                    var label = (Label) selectedHeader.lookup(".tab-label");
                    assertEquals(
                            16.5 * (theme == Theme.DARK ? 1 : 1.5) * .86,
                            label.getFont().getSize(),
                            0.1);
                    var menu = selected.getContextMenu();
                    var point = tabs.localToScreen(0, 0);
                    Event.fireEvent(
                            tabs,
                            new ContextMenuEvent(
                                    ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                                    0,
                                    0,
                                    point.getX(),
                                    point.getY(),
                                    true,
                                    null));
                    assertTrue(menu.isShowing());
                    assertEquals(
                            selected.getTooltip().getText(), menu.getItems().getFirst().getText());
                    var close =
                            menu.getItems().stream()
                                    .filter(item -> "code-close-tab".equals(item.getId()))
                                    .findFirst()
                                    .orElseThrow();
                    assertEquals(
                            theme == Theme.DARK ? "Close document" : "Fechar documento",
                            close.getText());
                    var closeAll =
                            menu.getItems().stream()
                                    .filter(item -> "code-close-tabs-all".equals(item.getId()))
                                    .findFirst()
                                    .orElseThrow();
                    assertEquals(
                            theme == Theme.DARK ? "Close all tabs" : "Fechar todas",
                            closeAll.getText());
                    var unpin =
                            menu.getItems().stream()
                                    .filter(item -> "code-unpin-tab".equals(item.getId()))
                                    .findFirst()
                                    .orElseThrow();
                    assertEquals(
                            theme == Theme.DARK ? "Unpin tab" : "Desafixar aba", unpin.getText());
                    menu.hide();
                    return null;
                });
                var suffix = theme == Theme.DARK ? "dark" : "light-150-pt";
                capture(window, "authoring-tab-focus-" + suffix);
                captureDocumentMenu(window, "authoring-tab-menu-" + suffix);
                captureNativeOverflow(window, "code-document-native-overflow-" + suffix);
                assertNavigatorFocusHasNoOuterOutline(window, suffix);
            }
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static void assertNavigatorFocusHasNoOuterOutline(Window window, String suffix)
            throws Exception {
        fx(() -> {
            var scene = window.stage.getScene();
            var filter = (TextField) scene.lookup("#code-sources-filter");
            filter.requestFocus();
            scene.getRoot().applyCss();
            assertTrue(filter.isFocused());
            assertNotNull(filter.getBorder());
            assertFalse(filter.getBorder().isEmpty());

            var sources = (TreeView<?>) scene.lookup("#code-sources-tree");
            assertFlatControlWhenFocused(sources);
            assertTrue(sources.getExpandedItemCount() > 0);
            sources.getSelectionModel().clearAndSelect(0);
            assertSame(sources.getTreeItem(0), sources.getSelectionModel().getSelectedItem());

            var dependencies = (ListView<?>) scene.lookup("#code-dependencies-list");
            assertFlatControlWhenFocused(dependencies);
            dependencies.getSelectionModel().clearAndSelect(0);
            Event.fireEvent(
                    dependencies,
                    new KeyEvent(
                            KeyEvent.KEY_PRESSED,
                            "",
                            "",
                            KeyCode.DOWN,
                            false,
                            false,
                            false,
                            false));
            assertEquals(1, dependencies.getSelectionModel().getSelectedIndex());
            sources.requestFocus();
            return null;
        });
        capture(window, "code-navigator-focus-" + suffix);
    }

    private static void assertFlatControlWhenFocused(Region control) {
        var scene = control.getScene();
        scene.getRoot().applyCss();
        assertFalse(control.isFocused());
        var unfocused = assertSingleNavigationFill(control);
        control.requestFocus();
        scene.getRoot().applyCss();
        assertTrue(control.isFocused());
        var focused = assertSingleNavigationFill(control);
        assertEquals(unfocused.getFill(), focused.getFill());
        assertEquals(unfocused.getRadii(), focused.getRadii());
    }

    private static BackgroundFill assertSingleNavigationFill(Region control) {
        assertTrue(control.getBorder() == null || control.getBorder().isEmpty());
        var background = control.getBackground();
        assertNotNull(background);
        assertTrue(background.getImages().isEmpty());
        assertEquals(1, background.getFills().size());
        var fill = background.getFills().getFirst();
        assertEquals(Insets.EMPTY, fill.getInsets());
        return fill;
    }

    @Test
    void codeEditorScrollsUnderPointerWithoutMovingFocus() throws Exception {
        var window = fx(FoundationDesktopTest::openCodePreview);
        settleFrames();
        var scene = window.stage.getScene();
        var area = fx(() -> (CodeArea) scene.lookup("#code-editor-player"));
        var viewport = fx(() -> (VirtualizedScrollPane<?>) area.getParent());
        var filter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
        var robot = fx(Robot::new);
        var pointer = fx(robot::getMousePosition);
        var content = ("source text " + "x".repeat(240) + "\n").repeat(150);
        try {
            focusDocumentTabs(window);
            fx(() -> {
                area.replaceText(content);
                area.setEditable(false);
                area.selectRange(2, 6);
                filter.requestFocus();
                return null;
            });
            settleFrames();
            var received = new ArrayList<ScrollEvent>();
            fx(() -> {
                assertTrue(filter.isFocused());
                var bars =
                        viewport.getChildrenUnmodifiable().stream()
                                .filter(ScrollBar.class::isInstance)
                                .map(ScrollBar.class::cast)
                                .filter(Node::isVisible)
                                .toList();
                assertEquals(2, bars.size());
                var horizontal =
                        bars.stream()
                                .filter(bar -> bar.getOrientation() == Orientation.HORIZONTAL)
                                .findFirst()
                                .orElseThrow();
                var vertical =
                        bars.stream()
                                .filter(bar -> bar.getOrientation() == Orientation.VERTICAL)
                                .findFirst()
                                .orElseThrow();
                scene.addEventFilter(ScrollEvent.SCROLL, received::add);
                var corner =
                        viewport.localToScreen(
                                vertical.getBoundsInParent().getCenterX(),
                                horizontal.getBoundsInParent().getCenterY());
                assertNotNull(corner);
                robot.mouseMove(corner);
                return null;
            });
            settleFrames();
            double cornerStart = fx(area::getEstimatedScrollY);
            fx(() -> {
                robot.mouseWheel(-3);
                return null;
            });
            settleFrames();
            fx(() -> {
                assertFalse(received.isEmpty(), "Native wheel event over the scroll-bar corner");
                assertTrue(received.stream().allMatch(event -> event.getTarget() == viewport));
                double wheelDelta = received.stream().mapToDouble(ScrollEvent::getDeltaY).sum();
                assertTrue(wheelDelta < 0);
                assertEquals(cornerStart - wheelDelta, area.getEstimatedScrollY(), .5);
                System.out.printf(
                        "Native corner wheel: target=%s, deltaY=%.1f, offset %.1f -> %.1f, focus=%s%n",
                        viewport.getClass().getSimpleName(),
                        wheelDelta,
                        cornerStart,
                        area.getEstimatedScrollY(),
                        scene.getFocusOwner().getId());

                var flow = area.lookup(".virtual-flow");
                assertNotNull(flow);
                double previousY = area.getEstimatedScrollY();
                double previousX = area.getEstimatedScrollX();
                double fontSize = codeTextSize(area);
                scrollEditor(flow, -32, -40, false, false);
                scene.getRoot().layout();
                assertEquals(previousY + 40, area.getEstimatedScrollY(), .5);
                assertEquals(previousX + 32, area.getEstimatedScrollX(), .5);
                previousY = area.getEstimatedScrollY();
                previousX = area.getEstimatedScrollX();
                fireEditorScroll(viewport, ScrollEvent.SCROLL_STARTED, 0, -20, false, false, false);
                fireEditorScroll(
                        viewport, ScrollEvent.SCROLL_FINISHED, 0, -20, false, false, false);
                fireEditorScroll(viewport, ScrollEvent.SCROLL, 0, -20, true, true, true);
                scrollEditor(filter, 0, -40, false, false);
                scene.getRoot().layout();
                assertEquals(previousY, area.getEstimatedScrollY(), .5);
                assertEquals(previousX, area.getEstimatedScrollX(), .5);
                fireEditorScroll(viewport, ScrollEvent.SCROLL, -18, -22, false, true, true);
                scene.getRoot().layout();
                assertEquals(previousY + 22, area.getEstimatedScrollY(), .5);
                assertEquals(previousX + 18, area.getEstimatedScrollX(), .5);
                assertEquals(fontSize, codeTextSize(area), .05);
                assertEquals(content, area.getText());
                assertEquals(2, area.getAnchor());
                assertEquals(6, area.getCaretPosition());
                assertFalse(area.isEditable());
                assertSame(filter, scene.getFocusOwner());
                assertTrue(filter.isFocused());
                return null;
            });
        } finally {
            fx(() -> {
                robot.mouseMove(pointer);
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void codeEditorZoomUsesCtrlWheelAndPreservesTabAndTextState() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var tabs = (TabPane) scene.lookup("#code-document-tabs");
                var player = (CodeArea) scene.lookup("#code-editor-player");
                var tab = tabs.getSelectionModel().getSelectedItem();
                var label = (Label) tabs.lookup("#" + tab.getId()).lookup(".tab-label");
                var labelSize = label.getFont().getSize();
                var base = codeTextSize(player);
                var gutterBase = ((Label) player.lookup(".lineno")).getFont().getSize();
                player.insertText(0, "// change");
                player.selectRange(2, 7);
                var text = player.getText();
                var undo = player.isUndoAvailable();
                scrollEditor(player, 0, 40, false, false);
                scrollEditor(player, 0, 40, false, true);
                scrollEditor(player, 40, 0, true, false);
                assertEquals(base, codeTextSize(player), .05);
                scrollEditor(player.lookup(".lineno"), 0, 40, true, false);
                assertEquals(base * 1.1, codeTextSize(player), .1);
                assertEquals(
                        gutterBase * 1.1,
                        ((Label) player.lookup(".lineno")).getFont().getSize(),
                        .1);
                assertEquals(labelSize, label.getFont().getSize(), .01);
                assertEquals(text, player.getText());
                assertEquals(2, player.getAnchor());
                assertEquals(7, player.getCaretPosition());
                assertEquals(undo, player.isUndoAvailable());
                assertSame(tab, tabs.getSelectionModel().getSelectedItem());

                selectDocument(tabs, "code-tab-console");
                var reference = (CodeArea) scene.lookup("#code-editor-console");
                assertEquals(base * 1.1, codeTextSize(reference), .1);
                var referenceText = reference.getText();
                scrollEditor(reference, 0, -40, true, false);
                assertEquals(base, codeTextSize(reference), .1);
                assertFalse(reference.isEditable());
                assertEquals(referenceText, reference.getText());
                for (int step = 0; step < 20; step++) {
                    scrollEditor(reference, 0, 120, true, false);
                }
                assertEquals(base * 3, codeTextSize(reference), .15);
                for (int step = 0; step < 20; step++) {
                    scrollEditor(reference, 0, -120, true, false);
                }
                assertEquals(base * .5, codeTextSize(reference), .15);
                selectDocument(tabs, "code-tab-player");
                assertEquals(base * .5, codeTextSize(player), .15);
                assertEquals(text, player.getText());
                assertEquals(7, player.getCaretPosition());
                assertTrue(player.isUndoAvailable());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void codeEditorTypefaceUsesBundledFamiliesWithoutChangingInterfaceOrDocument()
            throws Exception {
        var window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            var scene = window.stage.getScene();
            var player = fx(() -> (CodeArea) scene.lookup("#code-editor-player"));
            var access = fx(() -> (Label) scene.lookup("#code-document-access"));
            var originalUiFamily = fx(() -> access.getFont().getFamily());
            var original =
                    fx(() -> {
                        player.insertText(0, "// keep this change\n");
                        player.selectRange(2, 8);
                        scrollEditor(player, 0, 40, true, false);
                        return player.getText();
                    });
            var size = fx(() -> codeTextSize(player));
            for (var face : EditorTypeface.values()) {
                fx(() -> {
                    window.context.update(window.context.settings().withEditorTypeface(face));
                    assertEquals(face.family(), codeTextFont(player).getFamily());
                    assertEquals(
                            face.family(),
                            ((Label) player.lookup(".lineno")).getFont().getFamily());
                    assertEquals(originalUiFamily, access.getFont().getFamily());
                    assertEquals(size, codeTextSize(player), .05);
                    assertEquals(original, player.getText());
                    assertTrue(player.isUndoAvailable());
                    assertEquals(2, player.getAnchor());
                    assertEquals(8, player.getCaretPosition());
                    return null;
                });
                capture(window, "code-editor-typeface-" + face.name().toLowerCase(Locale.ROOT));
            }
            fx(() -> {
                var tabs = (TabPane) scene.lookup("#code-document-tabs");
                selectDocument(tabs, "code-tab-console");
                var reference = (CodeArea) scene.lookup("#code-editor-console");
                assertEquals(
                        EditorTypeface.JETBRAINS.family(), codeTextFont(reference).getFamily());
                assertEquals(
                        EditorTypeface.JETBRAINS.family(),
                        ((Label) reference.lookup(".lineno")).getFont().getFamily());
                assertFalse(reference.isEditable());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static void scrollEditor(
            Node target, double deltaX, double deltaY, boolean control, boolean meta) {
        fireEditorScroll(target, ScrollEvent.SCROLL, deltaX, deltaY, control, meta, false, false);
    }

    private static void fireEditorScroll(
            Node target,
            EventType<ScrollEvent> type,
            double deltaX,
            double deltaY,
            boolean control,
            boolean direct,
            boolean inertia) {
        fireEditorScroll(target, type, deltaX, deltaY, control, false, direct, inertia);
    }

    private static void fireEditorScroll(
            Node target,
            EventType<ScrollEvent> type,
            double deltaX,
            double deltaY,
            boolean control,
            boolean meta,
            boolean direct,
            boolean inertia) {
        Event.fireEvent(
                target,
                new ScrollEvent(
                        type,
                        0,
                        0,
                        0,
                        0,
                        false,
                        control,
                        false,
                        meta,
                        direct,
                        inertia,
                        deltaX,
                        deltaY,
                        deltaX,
                        deltaY,
                        ScrollEvent.HorizontalTextScrollUnits.NONE,
                        0,
                        ScrollEvent.VerticalTextScrollUnits.NONE,
                        0,
                        0,
                        null));
    }

    private static double codeTextSize(Node editor) {
        return codeTextFont(editor).getSize();
    }

    private static Font codeTextFont(Node editor) {
        var scene = editor.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        return editor.lookupAll(".paragraph-text .text").stream()
                .filter(Text.class::isInstance)
                .map(Text.class::cast)
                .findFirst()
                .orElseThrow()
                .getFont();
    }

    private static void focusDocumentTabs(Window window) throws Exception {
        fx(() -> {
            window.stage.toFront();
            window.stage.requestFocus();
            return null;
        });
        settleFrames();
        if (!fx(window.stage::isFocused)) {
            fx(() -> {
                // A click on the passive editor status bar can activate the native window.
                var status = window.stage.getScene().lookup(".code-document-status");
                var bounds = status.getBoundsInLocal();
                var point = status.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                assertNotNull(point);
                var robot = new Robot();
                var previous = robot.getMousePosition();
                try {
                    robot.mouseMove(point);
                    robot.mouseClick(MouseButton.PRIMARY);
                } finally {
                    robot.mouseMove(previous);
                }
                return null;
            });
        }
        fx(() -> {
            window.stage.getScene().lookup("#code-document-tabs").requestFocus();
            return null;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            settleFrames();
            if (fx(
                    () ->
                            window.stage.isFocused()
                                    && window.stage
                                            .getScene()
                                            .lookup("#code-document-tabs")
                                            .isFocused())) {
                return;
            }
        } while (System.nanoTime() < deadline);
        fail("The preview stage and document tab strip did not acquire native focus");
    }

    private static Region documentDot(Tab tab) {
        return (Region) tab.getGraphic().lookup(".code-document-dot");
    }

    @Test
    void codeTreeExpansionPublishesOnlyUnfilteredUserChanges() throws Exception {
        fx(() -> {
            try (var appearance =
                    new AppearanceContext(
                            PresentationSettings.defaults(Locale.ENGLISH),
                            messages,
                            fonts,
                            value -> {})) {
                CodeTreeExpansionFixture.verify(appearance);
            }
            return null;
        });
    }

    @Test
    void codeTreeRowsRenderOrderedStatusesAndClearRecycledState() throws Exception {
        fx(() -> {
            try (var appearance =
                    new AppearanceContext(
                            PresentationSettings.defaults(Locale.ENGLISH),
                            messages,
                            fonts,
                            value -> {})) {
                CodeTreeCellFixture.verify(appearance);
            }
            return null;
        });
    }

    @Test
    void codePreviewShowsModifiedSharedSourceUntilRevertOrClose() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            fx(() -> {
                final var scene = window.stage.getScene();
                final var tree = (TreeView<?>) scene.lookup("#code-sources-tree");
                final var filter = (TextField) scene.lookup("#code-sources-filter");
                final var editor = (CodeArea) scene.lookup("#code-editor-player");
                var tabs = (TabPane) scene.lookup("#code-document-tabs");
                for (final var path :
                        List.of("src/player/main.pbs", "test/targets/shared/player/main.pbs")) {
                    filter.setText(path);
                    filter.requestFocus();
                    final var root = tree.getRoot();
                    editor.appendText("// modified");
                    assertEquals(1, modifiedRows(tree));
                    assertSame(root, tree.getRoot());
                    assertEquals(path, filter.getText());
                    assertSame(filter, scene.getFocusOwner());
                    editor.undo();
                    assertEquals(0, modifiedRows(tree));
                }
                editor.appendText("// closing edited document");
                assertEquals(1, modifiedRows(tree));
                fireDocumentMenu(tabs, "code-close-tab");
                assertEquals(0, modifiedRows(tree));
                assertEquals("test/targets/shared/player/main.pbs", filter.getText());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static long modifiedRows(TreeView<?> tree) {
        tree.getScene().getRoot().applyCss();
        tree.getScene().getRoot().layout();
        return tree.lookupAll(".tree-cell").stream()
                .filter(TreeCell.class::isInstance)
                .map(node -> (TreeCell<?>) node)
                .filter(row -> row.getGraphic() != null)
                .map(row -> row.getGraphic().lookup(".code-tree-modified"))
                .filter(Objects::nonNull)
                .filter(Node::isVisible)
                .count();
    }

    @Test
    void codePreviewFiltersAndRevealsSharedSources() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var tree = (TreeView<?>) scene.lookup("#code-sources-tree");
                var filter = (TextField) scene.lookup("#code-sources-filter");
                var documents = (TabPane) scene.lookup("#code-document-tabs");
                int initialCount = documents.getTabs().size();
                assertEquals(4, tree.getRoot().getChildren().size());
                selectSource(tree, 0, 0, 0);
                assertEquals(
                        "code-tab-player", documents.getSelectionModel().getSelectedItem().getId());
                selectSource(tree, 1, 0);
                assertEquals(
                        "code-tab-player", documents.getSelectionModel().getSelectedItem().getId());
                assertEquals(initialCount, documents.getTabs().size());
                filter.setText("src/maps");
                assertEquals(1, tree.getRoot().getChildren().size());
                filter.clear();
                assertTrue(
                        tree.getRoot()
                                .getChildren()
                                .getFirst()
                                .getChildren()
                                .getFirst()
                                .isExpanded());
                assertSame(
                        tree.getRoot().getChildren().get(1).getChildren().getFirst(),
                        tree.getSelectionModel().getSelectedItem());
                filter.setText("src/maps");
                var reveal =
                        (Button) scene.lookup("#code-command-bar").lookup("#code-reveal-source");
                assertFalse(reveal.isDisabled());
                assertNotNull(reveal.getGraphic());
                assertFalse(reveal.getTooltip().getText().isBlank());
                reveal.fire();
                assertEquals("", filter.getText());
                assertSame(
                        tree.getRoot().getChildren().get(1).getChildren().getFirst(),
                        tree.getSelectionModel().getSelectedItem());
                assertSame(tree, scene.getFocusOwner());
                return null;
            });
            capture(window, "code-preview-sources-dark");
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static <T> void selectSource(TreeView<T> tree, int... path) {
        TreeItem<T> item = tree.getRoot();
        for (int index : path) {
            item.setExpanded(true);
            item = item.getChildren().get(index);
        }
        tree.getSelectionModel().select(item);
        Event.fireEvent(
                tree,
                new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    @Test
    void codePreviewInspectsDependenciesWithoutLosingTheActiveDocument() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            var player = fx(() -> (CodeArea) window.stage.getScene().lookup("#code-editor-player"));
            fx(() -> {
                player.selectRange(5, 15);
                var scene = window.stage.getScene();
                var toggle = (ToggleButton) scene.lookup("#code-show-dependencies");
                assertTrue(toggle.isSelected());
                toggle.fire();
                assertFalse(toggle.isSelected());
                assertNotNull(scene.lookup("#code-sources-tree"));
                toggle.fire();
                assertTrue(toggle.isSelected());
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var entries = (ListView<?>) scene.lookup("#code-dependencies-list");
                assertNotNull(entries);
                assertEquals(3, entries.getItems().size());
                entries.getSelectionModel().select(1);
                var diagnostic = (Label) scene.lookup("#code-dependencies-detail");
                assertTrue(diagnostic.getText().contains("Firefly → Lantern FX → Palette"));
                assertTrue(diagnostic.getText().contains("71b4a9"));
                assertEquals(15, player.getCaretPosition());
                ((Button) scene.lookup("#code-dependencies-openOwner")).fire();
                assertTrue(
                        ((Label) scene.lookup("#code-preview-owner"))
                                .getText()
                                .contains("Projects/Libraries/Palette"));
                ((Button) scene.lookup("#code-dependencies-openSource")).fire();
                assertFalse(((CodeArea) scene.lookup("#code-editor-palette")).isEditable());
                selectDocument((TabPane) scene.lookup("#code-document-tabs"), "code-tab-player");
                assertSame(player, scene.lookup("#code-editor-player"));
                assertEquals(5, player.getAnchor());
                assertEquals(15, player.getCaretPosition());

                ((Button) scene.lookup("#code-preview-rebuild")).fire();
                entries.getSelectionModel().select(2);
                assertTrue(scene.lookup("#code-dependencies-openSource").isDisabled());
                assertTrue(scene.lookup("#code-dependencies-openOwner").isDisabled());
                var operation = (Label) scene.lookup("#code-dependencies-operation");
                assertTrue(operation.getText().contains("Lantern FX"));
                assertTrue(operation.getText().contains("progress"));
                ((Button) scene.lookup("#code-dependencies-cancel")).fire();
                assertTrue(operation.getText().contains("canceled"));
                entries.getSelectionModel().select(1);
                return null;
            });
            Thread.sleep(3200);
            fx(() -> {
                var operation =
                        (Label) window.stage.getScene().lookup("#code-dependencies-operation");
                assertTrue(
                        operation.getText().contains("canceled"),
                        "A canceled preview operation must stay canceled");
                ((Button) window.stage.getScene().lookup("#code-preview-rebuild")).fire();
                return null;
            });
            Thread.sleep(3200);
            fx(() -> {
                var scene = window.stage.getScene();
                var operation = (Label) scene.lookup("#code-dependencies-operation");
                assertEquals("Rebuild Lantern FX · Operation failed", operation.getText());
                assertSame(player, scene.lookup("#code-editor-player"));
                assertEquals(15, player.getCaretPosition());
                return null;
            });
            capture(window, "code-preview-dependencies-dark");
            fx(() -> {
                window.context.update(
                        window.context
                                .settings()
                                .withLanguage(StudioLanguage.PORTUGUESE)
                                .withTheme(Theme.LIGHT)
                                .withScale(1.5));
                window.stage.setWidth(680);
                window.stage.setHeight(480);
                return null;
            });
            settleFrames();
            assertTrue(
                    fx(() ->
                            ((Label) window.stage.getScene().lookup("#code-preview-owner"))
                                    .getText()
                                    .contains("Destino de demonstração")));
            capture(window, "code-preview-dependencies-light-pt-compact");
            fx(() -> {
                ((ScrollPane) window.stage.getScene().lookup("#code-dependencies-scroll"))
                        .setVvalue(1);
                return null;
            });
            capture(window, "code-preview-dependencies-light-pt-compact-details");
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void codePreviewKeepsInputAndFocusAcrossAppearanceChanges() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            var editor = fx(() -> (CodeArea) window.stage.getScene().lookup("#code-editor-player"));
            var initial =
                    fx(() -> {
                        var scene = window.stage.getScene();
                        editor.requestFocus();
                        fireF6(editor);
                        assertSame(scene.lookup("#code-sources-tree"), scene.getFocusOwner());
                        fireF6(scene.getFocusOwner());
                        assertSame(editor, scene.getFocusOwner());
                        String before = editor.getText();
                        assertTrue(Platform.isSupported(ConditionalFeature.INPUT_METHOD));
                        assertNotNull(editor.getInputMethodRequests());
                        Event.fireEvent(editor, inputMethod("あ", ""));
                        assertTrue(editor.getText().startsWith("あ"));
                        Event.fireEvent(editor, inputMethod("", ""));
                        assertEquals(
                                before,
                                editor.getText(),
                                "Canceling composition must remove only the candidate");
                        Event.fireEvent(editor, inputMethod("にほん", ""));
                        Event.fireEvent(editor, inputMethod("", "日本語"));
                        assertEquals("日本語" + before, editor.getText());
                        assertSame(editor, scene.getFocusOwner());
                        editor.selectRange(0, 3);
                        return before;
                    });
            capture(window, "code-preview-editor-dark");

            fx(() -> {
                window.context.update(
                        window.context
                                .settings()
                                .withTheme(Theme.LIGHT)
                                .withLanguage(StudioLanguage.PORTUGUESE)
                                .withScale(1.5));
                window.stage.setWidth(680);
                window.stage.setHeight(480);
                return null;
            });
            settleFrames();
            capture(window, "code-preview-editor-light-pt-compact");
            fx(() -> {
                var scene = window.stage.getScene();
                assertSame(editor, scene.lookup("#code-editor-player"));
                assertEquals(0, editor.getAnchor());
                assertEquals(3, editor.getCaretPosition());
                assertEquals("日本語" + initial, editor.getText());
                var files = (ToggleButton) scene.lookup("#code-show-sources");
                assertEquals("Arquivos", files.getAccessibleText());
                assertEquals("Arquivos", files.getTooltip().getText());
                assertTrue(files.getText().isEmpty());
                assertEquals(
                        "PBS · Alterado",
                        ((Label) scene.lookup("#code-document-access")).getText());
                assertTrue(
                        editor.getHeight() >= 60,
                        "The editor must retain a usable viewport at 150% in a compact stage. Height was "
                                + editor.getHeight());
                var commandBar = (FlowPane) scene.lookup("#code-command-bar");
                var header = scene.lookup("#code-canvas").lookup(".code-document-toolbar");
                assertSame(commandBar, header.lookup("#code-command-bar"));
                assertEquals(1, scene.getRoot().lookupAll("#code-command-bar").size());
                assertNull(scene.lookup("#code-document-location"));
                assertNull(header.lookup("#code-document-overflow"));
                var bounds = commandBar.localToScene(commandBar.getLayoutBounds());
                assertTrue(
                        commandBar.getChildren().stream()
                                .map(group -> group.localToScene(group.getLayoutBounds()))
                                .allMatch(group -> group.getMaxX() <= bounds.getMaxX() + 1));
                var toolbar = scene.lookup("#code-workspace");
                for (String id :
                        List.of(
                                "#code-show-sources",
                                "#code-show-dependencies",
                                "#code-show-right-top",
                                "#code-show-right-bottom",
                                "#code-show-analysis",
                                "#code-reveal-source")) {
                    var action = scene.lookup(id);
                    assertTrue(
                            action.localToScene(action.getLayoutBounds()).getMaxX()
                                    <= toolbar.localToScene(toolbar.getLayoutBounds()).getMaxX()
                                            + 1,
                            id);
                }
                return null;
            });
            fx(() -> {
                var scene = window.stage.getScene();
                var tabs = (TabPane) scene.lookup("#code-document-tabs");
                selectDocument(tabs, "code-tab-console");
                var reference = (CodeArea) scene.lookup("#code-editor-console");
                String original = reference.getText();
                Event.fireEvent(reference, inputMethod("あ", ""));
                Event.fireEvent(reference, inputMethod("", "日本語"));
                assertEquals(original, reference.getText());
                assertTrue(reference.getAccessibleText().contains("Somente leitura"));
                selectDocument(tabs, "code-tab-player");
                assertTrue(editor.isUndoAvailable());
                while (editor.isUndoAvailable()) {
                    editor.undo();
                }
                assertEquals(initial, editor.getText());
                assertEquals("PBS", ((Label) scene.lookup("#code-document-access")).getText());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void installedFontRendersInInterfaceAndEditor() throws Exception {
        var root = Files.createTempDirectory("studio-font-desktop");
        var library = new FileAppearanceLibrary(root.resolve("library"));
        var archive = root.resolve("font.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (var entry :
                    Map.of(
                                    "appearance.properties",
                                    "kind=font\nid=cozy\nname=Cozy\nversion=1\n"
                                            .getBytes(StandardCharsets.UTF_8),
                                    "LICENSE.txt",
                                    "license".getBytes(StandardCharsets.UTF_8),
                                    "font.ttf",
                                    getClass()
                                            .getResourceAsStream(
                                                    "/p/studio/ui/javafx/fonts/CozetteVector.ttf")
                                            .readAllBytes())
                            .entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        library.importArchive(archive);
        var installedFonts = fx(() -> FontResources.load(library, message -> fail(message)));
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                installedFonts,
                                value -> {}));
        var stage =
                fx(() -> {
                    var preview = new CodeWorkspacePreview(context);
                    context.attach(preview);
                    var result = new Stage();
                    result.setScene(new Scene(preview, 1000, 700));
                    result.show();
                    ((ComboBox<?>) preview.lookup("#code-preview-state"))
                            .getSelectionModel()
                            .selectLast();
                    context.update(
                            context.settings()
                                    .withTypeface(Typeface.valueOf("installed:cozy"))
                                    .withEditorTypeface(EditorTypeface.valueOf("installed:cozy")));
                    preview.applyCss();
                    preview.layout();
                    return result;
                });
        try {
            settleFrames();
            fx(() -> {
                var scene = stage.getScene();
                var editor = (CodeArea) scene.lookup("#code-editor-player");
                assertEquals("CozetteVector", codeTextFont(editor).getFamily());
                assertEquals(
                        "CozetteVector", ((Label) scene.lookup(".lineno")).getFont().getFamily());
                assertEquals(
                        "CozetteVector",
                        ((Label) scene.lookup("#code-document-access")).getFont().getFamily());
                return null;
            });
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            fx(() ->
                    FontResources.load(
                            new FileAppearanceLibrary(root.resolve("empty")),
                            message -> fail(message)));
        }
    }

    @Test
    void installedThemeAndIconsApplyTogetherToOpenControls() throws Exception {
        var root = Files.createTempDirectory("studio-appearance-desktop");
        var library = new FileAppearanceLibrary(root.resolve("library"));
        var themeZip = root.resolve("theme.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(themeZip))) {
            for (var entry :
                    Map.of(
                                    "appearance.properties",
                                    "kind=theme\nid=bright\nname=Bright\nversion=1\ntone=light\n",
                                    "LICENSE.txt",
                                    "license",
                                    "theme.css",
                                    ".studio-root { -studio-icon-file: #234567; }")
                            .entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        var iconsZip = root.resolve("icons.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(iconsZip))) {
            for (var entry :
                    Map.of(
                                    "appearance.properties",
                                    "kind=icons\nid=retro\nname=Retro\nversion=1\n",
                                    "LICENSE.txt",
                                    "license",
                                    "open.svg",
                                    "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"M1 1h2v2z\"/></svg>",
                                    "arena-search.svg",
                                    "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 24 24\"><path d=\"M3 3h4v4z\"/></svg>")
                            .entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        library.importArchive(themeZip);
        library.importArchive(iconsZip);
        Theme.loadInstalled(library, message -> fail(message));
        IconSet.loadInstalled(library, message -> fail(message));
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var button = (Button) scene.lookup("#code-command-open");
                var glyph = (SVGPath) button.getGraphic().lookup(".studio-icon-glyph");
                String original = glyph.getContent();
                window.context.update(
                        window.context
                                .settings()
                                .withTheme(Theme.valueOf("installed:bright"))
                                .withIconSet(IconSet.valueOf("installed:retro")));
                scene.getRoot().applyCss();
                assertEquals("M1 1h2v2z", glyph.getContent());
                assertEquals(Color.web("#234567"), glyph.getFill());
                var arenaIcon = ArenaIconFixture.search(window.context);
                var arenaRoot = new StackPane(arenaIcon);
                window.context.attach(arenaRoot);
                new Scene(arenaRoot);
                arenaRoot.applyCss();
                arenaRoot.layout();
                assertEquals("M3 3h4v4z", ((SVGPath) arenaIcon.getShape()).getContent());
                window.context.update(window.context.settings().withIconSet(IconSet.PIXELARTICONS));
                arenaRoot.applyCss();
                assertNotEquals("M3 3h4v4z", ((SVGPath) arenaIcon.getShape()).getContent());
                assertEquals(original, glyph.getContent());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
            Theme.loadInstalled(
                    new FileAppearanceLibrary(root.resolve("empty")), message -> fail(message));
            IconSet.loadInstalled(
                    new FileAppearanceLibrary(root.resolve("empty")), message -> fail(message));
        }
    }

    @Test
    void commandIconColorsFollowTheTheme() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var open = (Button) scene.lookup("#code-command-open");
                var create = (Button) scene.lookup("#code-command-new");
                window.context.update(window.context.settings().withTheme(Theme.DARK));
                scene.getRoot().applyCss();
                var openIcon = (SVGPath) open.getGraphic().lookup(".studio-icon-glyph");
                var createIcon = (SVGPath) create.getGraphic().lookup(".studio-icon-glyph");
                assertEquals(Color.web("#ffd483"), openIcon.getFill());
                assertEquals(Color.web("#81e3cc"), createIcon.getFill());
                window.context.update(window.context.settings().withTheme(Theme.LIGHT));
                scene.getRoot().applyCss();
                assertEquals(Color.web("#754314"), openIcon.getFill());
                assertEquals(Color.web("#1e6458"), createIcon.getFill());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void studioAndProjectSettingsNavigateAndApplyAcrossSections() throws Exception {
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                fonts,
                                value -> {}));
        try {
            var result = fx(() -> SettingsDialogsDesktopFixture.verify(context));
            result.get(15, TimeUnit.SECONDS);
        } finally {
            fx(() -> {
                context.close();
                return null;
            });
        }
    }

    @Test
    void shiftTabUnindentsSelectedLinesAndPreservesSelection() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var editor = (CodeArea) window.stage.getScene().lookup("#code-editor-player");
                String original = "    a\n  b\n\tc\n    d";
                editor.replaceText(original);
                int end = original.indexOf("    d");
                editor.selectRange(end, 0);
                Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                true,
                                false,
                                false,
                                false));
                assertEquals("a\nb\nc\n    d", editor.getText());
                assertEquals(6, editor.getAnchor());
                assertEquals(0, editor.getCaretPosition());
                editor.undo();
                assertEquals(original, editor.getText());
                editor.selectRange(5, 5);
                Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                true,
                                false,
                                false,
                                false));
                assertEquals("a\n  b\n\tc\n    d", editor.getText());
                assertEquals(1, editor.getCaretPosition());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void codeTabInsertsFourSpacesAndStructureMenuFollowsAppearance() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var editor = (CodeArea) scene.lookup("#code-editor-player");
                assertTrue(editor.isEditable());
                editor.selectRange(0, 0);
                String before = editor.getText();
                Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                false,
                                false,
                                false,
                                false));
                assertEquals("    " + before, editor.getText());
                editor.selectRange(0, 4);
                Event.fireEvent(
                        editor,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.TAB,
                                false,
                                false,
                                false,
                                false));
                assertEquals("    " + before, editor.getText());
                var menu = (MenuButton) scene.lookup("#code-structure-menu");
                var item =
                        menu.getItems().stream()
                                .filter(entry -> entry.getId() != null)
                                .findFirst()
                                .orElseThrow();
                window.context.update(
                        window.context.settings().withTypeface(Typeface.ROBOTO).withScale(1.5));
                assertTrue(item.getStyle().contains("Roboto Mono"));
                assertTrue(item.getStyle().contains("24.75px"));
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void documentationLearnLoadsModulePagesAndSearchesBody() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var resource =
                new ResourceId("@core:colors", "helper.colors", ModuleResources.Format.MARKDOWN);
        var symbolsReady =
                new java.util.concurrent.CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var service =
                new ProjectLanguageService() {
                    @Override
                    public java.util.concurrent.CompletionStage<Result> query(Request request) {
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                new UnsupportedOperationException());
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<java.util.List<Helper>>
                            authoringHelpers() {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                java.util.List.of(
                                        new Helper(
                                                resource,
                                                "# Colors\n\nA distinctive body phrase.")));
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<DocumentationSymbols>
                            documentationSymbols(
                                    java.util.Locale locale, BooleanSupplier cancelled) {
                        return symbolsReady;
                    }
                };
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                workspace.openDocumentation("doc:symbol/core/Color.rgb");
                var position = new Position(0, 0);
                var target =
                        new DefinitionTarget(
                                "color",
                                "color.pbs",
                                new InstalledSource("core-color"),
                                "Color",
                                position,
                                new Position(0, 5));
                symbolsReady.complete(
                        new p.studio.api.session.ProjectLanguageService.DocumentationSymbols(
                                ProjectLanguageService.SymbolStatus.READY,
                                java.util.List.of(
                                        new DocumentationSymbol(
                                                "rgb",
                                                "Color.rgb",
                                                "(r, g, b)",
                                                "core",
                                                "# Reference\n\n[Details](#details)\n\n# Details\n\nColor documentation.",
                                                target,
                                                true))));
                return null;
            });
            settleFrames();
            fx(() -> {
                var browser = (BorderPane) window.stage.getScene().lookup("#code-right-top");
                assertInstanceOf(javafx.scene.control.ScrollPane.class, browser.getCenter());
                var learn = (Button) browser.lookup("#code-documentation-learn-title");
                assertNotNull(learn.getGraphic());
                assertEquals("Learn", learn.getAccessibleText());
                assertEquals("Learn", learn.getTooltip().getText());
                learn.fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var list = (ListView<?>) scene.lookup("#code-documentation-learn");
                assertTrue(
                        list.getItems().stream()
                                .anyMatch(item -> item.toString().contains("Color.rgb")));
                assertFalse(
                        list.getItems().stream()
                                .anyMatch(item -> item.toString().contains("@core:colors")));
                var tabs = (TabPane) scene.lookup("#code-documentation-tabs");
                tabs.getSelectionModel()
                        .select(
                                tabs.getTabs().stream()
                                        .filter(tab ->
                                                tab.getId().equals("code-documentation-trails-tab"))
                                        .findFirst()
                                        .orElseThrow());
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var trails = (ListView<?>) scene.lookup("#code-documentation-trails");
                assertEquals(1, trails.getItems().size());
                assertTrue(trails.getItems().getFirst().toString().contains("@core:colors"));
                assertFalse(
                        trails.getItems().stream()
                                .anyMatch(item -> item.toString().contains("Color.rgb")));
                trails.getSelectionModel().selectFirst();
                Event.fireEvent(
                        trails,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                ((Button) scene.lookup("#code-documentation-back")).fire();
                var tabs = (TabPane) scene.lookup("#code-documentation-tabs");
                assertEquals(
                        "code-documentation-trails-tab",
                        tabs.getSelectionModel().getSelectedItem().getId());
                window.context.update(
                        window.context.settings().withLanguage(StudioLanguage.PORTUGUESE));
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var tabs = (TabPane) scene.lookup("#code-documentation-tabs");
                assertEquals(
                        "code-documentation-trails-tab",
                        tabs.getSelectionModel().getSelectedItem().getId());
                assertNotNull(scene.lookup("#code-documentation-trails"));
                window.context.update(
                        window.context.settings().withLanguage(StudioLanguage.ENGLISH));
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                for (String id : List.of("back", "forward", "recent", "favorites")) {
                    var button = (Button) scene.lookup("#code-documentation-" + id);
                    assertNotNull(button.getGraphic(), id);
                    assertNotNull(button.getGraphic().lookup(".studio-icon-glyph"), id);
                    assertFalse(button.getAccessibleText().isBlank(), id);
                }
                var field = (TextField) scene.lookup("#code-documentation-search");
                field.setText("Color.rgb");
                var results = (ListView<?>) scene.lookup("#code-documentation-search-results");
                assertEquals(1, results.getItems().size());
                assertTrue(results.getItems().getFirst().toString().contains("Color.rgb"));
                field.setText("distinctive body phrase");
                var browser = (BorderPane) scene.lookup("#code-right-top");
                results = (ListView<?>) scene.lookup("#code-documentation-search-results");
                assertEquals(1, results.getItems().size());
                results.getSelectionModel().selectFirst();
                Event.fireEvent(
                        results,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertInstanceOf(ScrollPane.class, browser.getCenter());
                ((Button) scene.lookup("#code-documentation-favorite-toggle")).fire();
                ((Button) scene.lookup("#code-documentation-back")).fire();
                assertEquals("distinctive body phrase", field.getText());
                results = (ListView<?>) scene.lookup("#code-documentation-search-results");
                assertEquals(0, results.getSelectionModel().getSelectedIndex());
                ((Button) scene.lookup("#code-documentation-forward")).fire();
                assertInstanceOf(ScrollPane.class, browser.getCenter());

                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                workspace.openDocumentation("doc:symbol/core/Color.rgb");
                browser.applyCss();
                browser.layout();
                assertTrue(
                        browser.lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .anyMatch(text -> text.getText().contains("Color documentation")));
                var link = (Hyperlink) browser.lookup(".hyperlink");
                assertNotNull(link);
                link.fire();
                ((Button) scene.lookup("#code-documentation-favorite-toggle")).fire();
                ((Button) scene.lookup("#code-documentation-favorites")).fire();
                var favoriteList = (ListView<?>) scene.lookup("#code-documentation-favorites-list");
                int section = -1;
                for (int i = 0; i < favoriteList.getItems().size(); i++) {
                    if (favoriteList
                            .getItems()
                            .get(i)
                            .toString()
                            .equals("doc:symbol/core/Color.rgb#details")) section = i;
                }
                assertTrue(section >= 0);
                favoriteList.getSelectionModel().select(section);
                Event.fireEvent(
                        favoriteList,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertInstanceOf(ScrollPane.class, browser.getCenter());
                ((Button) scene.lookup("#code-documentation-recent")).fire();
                var recent = (ListView<?>) scene.lookup("#code-documentation-recent-list");
                var entries = recent.getItems().stream().map(Object::toString).toList();
                assertEquals(
                        1,
                        entries.stream()
                                .filter(entry -> entry.startsWith("doc:symbol/core/Color.rgb"))
                                .count());
                assertFalse(entries.contains("doc:learn"));
                assertFalse(entries.contains("doc:search"));
                int sectionHistory = entries.indexOf("doc:symbol/core/Color.rgb#details");
                assertTrue(sectionHistory >= 0, entries.toString());
                recent.getSelectionModel().select(sectionHistory);
                Event.fireEvent(
                        recent,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertInstanceOf(ScrollPane.class, browser.getCenter());
                assertFalse(((Button) scene.lookup("#code-documentation-back")).isDisabled());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void documentationGroupsKeepSelectionWhileCatalogLoadsAndReturnFromAnArticle()
            throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var symbolsReady =
                new CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var helpersReady = new CompletableFuture<List<Helper>>();
        var service =
                new ProjectLanguageService() {
                    @Override
                    public CompletionStage<Result> query(Request request) {
                        return CompletableFuture.failedFuture(new UnsupportedOperationException());
                    }

                    @Override
                    public CompletionStage<List<Helper>> authoringHelpers() {
                        return helpersReady;
                    }

                    @Override
                    public CompletionStage<DocumentationSymbols> documentationSymbols(
                            Locale locale, BooleanSupplier cancelled) {
                        return symbolsReady;
                    }
                };
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                if (scene.lookup("#code-right-top") == null) fireCodeToggle(scene, "right-top");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                ((Button) scene.lookup("#code-documentation-learn-title")).fire();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var loading =
                        (ProgressIndicator) scene.lookup("#code-documentation-reference-loading");
                assertNotNull(loading);
                assertTrue(loading.isVisible() && loading.isIndeterminate());
                var position = new Position(0, 0);
                var target =
                        new DefinitionTarget(
                                "sdk-window",
                                "window.pbs",
                                new InstalledSource("sdk-window"),
                                "Window",
                                position,
                                new Position(0, 6));
                var overload =
                        new DefinitionTarget(
                                "sdk-window",
                                "window.pbs",
                                new InstalledSource("sdk-window"),
                                "Window",
                                new Position(1, 0),
                                new Position(1, 6));
                symbolsReady.complete(
                        new p.studio.api.session.ProjectLanguageService.DocumentationSymbols(
                                ProjectLanguageService.SymbolStatus.READY,
                                List.of(
                                        new DocumentationSymbol(
                                                "Window",
                                                "Window",
                                                "(width)",
                                                "sdk",
                                                "# Width overload",
                                                target,
                                                true),
                                        new DocumentationSymbol(
                                                "Window",
                                                "Window",
                                                "(width, height)",
                                                "sdk",
                                                "# Width and height overload",
                                                overload,
                                                true),
                                        new DocumentationSymbol(
                                                "Window",
                                                "Window",
                                                "(internal)",
                                                "sdk",
                                                "Private implementation.",
                                                target,
                                                false),
                                        new DocumentationSymbol(
                                                "Window",
                                                "Window",
                                                "(legacy)",
                                                "sdk",
                                                "",
                                                target,
                                                true),
                                        new DocumentationSymbol(
                                                "Color",
                                                "Color",
                                                "",
                                                "core",
                                                "# Core colors\n\nCore documentation.",
                                                target,
                                                true),
                                        new DocumentationSymbol(
                                                "Shape",
                                                "Shape",
                                                "",
                                                "mylib",
                                                "# Shapes\n\nLibrary documentation.",
                                                target,
                                                true))));
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var referenceLoading = scene.lookup("#code-documentation-reference-loading");
                assertTrue(referenceLoading == null || !referenceLoading.isVisible());
                var tabs = (TabPane) scene.lookup("#code-documentation-tabs");
                tabs.getSelectionModel().select(1);
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var trailsLoading =
                        (ProgressIndicator) scene.lookup("#code-documentation-trails-loading");
                assertNotNull(trailsLoading);
                assertTrue(trailsLoading.isVisible() && trailsLoading.isIndeterminate());
                tabs.getSelectionModel().select(0);
                ((ToggleButton) scene.lookup("#code-documentation-group-mylib")).fire();
                var groups = (VBox) scene.lookup("#code-documentation-groups");
                assertEquals(
                        "code-documentation-group-mylib", groups.getChildren().getFirst().getId());
                assertSame(scene.lookup("#code-documentation-learn"), groups.getChildren().get(1));
                assertTrue(
                        ((ListView<?>) scene.lookup("#code-documentation-learn"))
                                .getItems().stream()
                                        .anyMatch(item -> item.toString().contains("Shape")));
                var format = ModuleResources.Format.MARKDOWN;
                helpersReady.complete(
                        List.of(
                                new Helper(
                                        new ResourceId("@core:color", "helper.color", format),
                                        "# Core colors\n\nCore documentation."),
                                new Helper(
                                        new ResourceId("@mylib:shapes", "helper.shapes", format),
                                        "# Shapes\n\nLibrary documentation.")));
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var tabPane = (TabPane) scene.lookup("#code-documentation-tabs");
                tabPane.getSelectionModel().select(1);
                var trailsLoading = scene.lookup("#code-documentation-trails-loading");
                assertTrue(trailsLoading == null || !trailsLoading.isVisible());
                assertAlternatingLearnRows(
                        (ListView<?>) scene.lookup("#code-documentation-trails"));
                tabPane.getSelectionModel().select(0);
                var groups = (VBox) scene.lookup("#code-documentation-groups");
                assertEquals(
                        "code-documentation-group-mylib",
                        groups.getChildren().getFirst().getId(),
                        "A late catalog result must not change the selected library");
                var sdk = (ToggleButton) scene.lookup("#code-documentation-group-sdk");
                var core = (ToggleButton) scene.lookup("#code-documentation-group-core");
                assertNotNull(sdk);
                assertNotNull(core);
                var viewport =
                        scene.lookup("#code-right-top")
                                .localToScene(scene.lookup("#code-right-top").getBoundsInLocal());
                for (var divider : List.of(sdk, core)) {
                    var bounds = divider.localToScene(divider.getBoundsInLocal());
                    assertTrue(
                            bounds.getWidth() > 0
                                    && bounds.getHeight() > 0
                                    && viewport.contains(bounds),
                            divider.getText()
                                    + " must be visible inside the Learn panel, divider="
                                    + bounds
                                    + " panel="
                                    + viewport);
                }
                sdk.fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var groups = (VBox) scene.lookup("#code-documentation-groups");
                assertEquals(
                        "code-documentation-group-sdk", groups.getChildren().getFirst().getId());
                var sdkList = (ListView<?>) scene.lookup("#code-documentation-learn");
                assertEquals(2, sdkList.getItems().size());
                assertAlternatingLearnRows(sdkList);
                sdkList.getSelectionModel().select(1);
                Event.fireEvent(
                        sdkList,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                scene.getRoot().applyCss();
                assertTrue(
                        scene.getRoot().lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .anyMatch(text ->
                                        text.getText().contains("Width and height overload")));
                ((Button) scene.lookup("#code-documentation-back")).fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                ((ToggleButton) scene.lookup("#code-documentation-group-core")).fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var groups = (VBox) scene.lookup("#code-documentation-groups");
                assertEquals(
                        "code-documentation-group-core", groups.getChildren().getFirst().getId());
                assertTrue(
                        ((ListView<?>) scene.lookup("#code-documentation-learn"))
                                .getItems().stream()
                                        .anyMatch(item -> item.toString().contains("Color")));
                assertFalse(
                        ((ListView<?>) scene.lookup("#code-documentation-learn"))
                                .getItems().stream()
                                        .anyMatch(item -> item.toString().contains("Core colors")));
                ((ToggleButton) scene.lookup("#code-documentation-group-mylib")).fire();
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var list = (ListView<?>) scene.lookup("#code-documentation-learn");
                list.getSelectionModel().selectFirst();
                Event.fireEvent(
                        list,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertInstanceOf(
                        ScrollPane.class,
                        ((BorderPane) scene.lookup("#code-right-top")).getCenter());
                ((Button) scene.lookup("#code-documentation-back")).fire();
                var groups = (VBox) scene.lookup("#code-documentation-groups");
                assertEquals(
                        "code-documentation-group-mylib", groups.getChildren().getFirst().getId());
                return null;
            });
            settleFrames();
            fx(() -> {
                dragCodeDivider((SplitPane) window.stage.getScene().lookup("#code-split"), 1, .70);
                return null;
            });
            settleFrames();
            capture(window, "learn-groups");
            fx(() -> {
                var scene = window.stage.getScene();
                var field = (TextField) scene.lookup("#code-documentation-search");
                field.setText("Window");
                var results = (ListView<?>) scene.lookup("#code-documentation-search-results");
                assertEquals(2, results.getItems().size());
                assertTrue(
                        results.getItems().stream()
                                .noneMatch(item ->
                                        item.toString().contains("(internal)")
                                                || item.toString().contains("(legacy)")));
                field.setText("Private implementation");
                assertTrue(results.getItems().isEmpty());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                window.context.close();
                return null;
            });
        }
    }

    private static void assertAlternatingLearnRows(ListView<?> list) {
        list.getScene().getRoot().applyCss();
        list.getScene().getRoot().layout();
        var rows =
                list.lookupAll(".list-cell").stream()
                        .filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast)
                        .filter(row -> !row.isEmpty())
                        .sorted(Comparator.comparingInt(ListCell::getIndex))
                        .toList();
        assertTrue(rows.size() >= 2);
        assertNotEquals(
                rows.get(0).getBackground().getFills().getFirst().getFill(),
                rows.get(1).getBackground().getFills().getFirst().getFill());
    }

    @Test
    void documentationArticleUsesReadableThemeColorsForMarkdown() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var resource =
                new ResourceId("@core:sample", "helper.article", ModuleResources.Format.MARKDOWN);
        var service =
                new ProjectLanguageService() {
                    @Override
                    public CompletionStage<Result> query(Request request) {
                        return CompletableFuture.failedFuture(new UnsupportedOperationException());
                    }

                    @Override
                    public CompletionStage<List<Helper>> authoringHelpers() {
                        return CompletableFuture.completedFuture(
                                List.of(
                                        new Helper(
                                                resource,
                                                "# Article title\n\nBody text with `inline code` and [link](#section)."
                                                        + "\n\n## Section\n\n```pbs\nlet value = 1;\n```")));
                    }
                };
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                if (scene.lookup("#code-right-top") == null) fireCodeToggle(scene, "right-top");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                return null;
            });
            settleFrames();
            fx(() -> {
                var workspace = (CodeWorkspace) window.stage.getScene().lookup("#code-workspace");
                workspace.openDocumentation(
                        "doc:page/helper%3A%2540core%253Asample%3Ahelper.article%3AMARKDOWN");
                return null;
            });
            settleFrames();
            fx(() -> {
                dragCodeDivider((SplitPane) window.stage.getScene().lookup("#code-split"), 1, .70);
                return null;
            });
            settleFrames();
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                fx(() -> {
                    window.context.update(window.context.settings().withTheme(theme));
                    return null;
                });
                settleFrames();
                fx(() -> {
                    var scene = window.stage.getScene();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    var article = scene.lookup(".code-documentation-article");
                    assertNotNull(article);
                    var texts =
                            article.lookupAll(".markdown-text").stream()
                                    .filter(Text.class::isInstance)
                                    .map(Text.class::cast)
                                    .toList();
                    assertTrue(
                            texts.stream()
                                    .anyMatch(text -> text.getText().contains("Article title")));
                    assertTrue(
                            texts.stream().anyMatch(text -> text.getText().contains("Body text")));
                    assertTrue(
                            texts.stream()
                                    .anyMatch(text -> text.getText().contains("inline code")));
                    assertTrue(
                            texts.stream()
                                    .anyMatch(text -> text.getText().contains("let value = 1")));
                    var expected = Color.web(theme == Theme.DARK ? "#f5efdf" : "#302a3b");
                    for (var text : texts) {
                        if (text.getText().contains("Article title")
                                || text.getText().contains("Body text")
                                || text.getText().contains("Section")) {
                            assertEquals(expected, text.getFill(), text.getText());
                        }
                        var fill = (Color) text.getFill();
                        assertTrue(
                                theme == Theme.DARK
                                        ? fill.getBrightness() > .5
                                        : fill.getBrightness() < .6,
                                text.getText() + " has unreadable color " + fill);
                    }
                    var link = (Hyperlink) article.lookup(".conversation-link");
                    assertNotNull(link);
                    var linkFill = (Color) link.getTextFill();
                    assertTrue(
                            theme == Theme.DARK
                                    ? linkFill.getBrightness() > .5
                                    : linkFill.getBrightness() < .6,
                            "Link has unreadable color " + linkFill);
                    return null;
                });
                if (theme == Theme.DARK) capture(window, "learn-article-dark");
            }
        } finally {
            fx(() -> {
                window.stage.close();
                window.context.close();
                return null;
            });
        }
    }

    @Test
    void documentationSymbolFailureIsShownOnlyDuringSymbolSearch() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var symbols =
                new java.util.concurrent.CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var service =
                new ProjectLanguageService() {
                    @Override
                    public java.util.concurrent.CompletionStage<Result> query(Request request) {
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                new UnsupportedOperationException());
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<DocumentationSymbols>
                            documentationSymbols(
                                    java.util.Locale locale, BooleanSupplier cancelled) {
                        return symbols;
                    }
                };
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                if (scene.lookup("#code-right-top") == null) fireCodeToggle(scene, "right-top");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                symbols.completeExceptionally(new IllegalStateException("unavailable"));
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var browser = (BorderPane) scene.lookup("#code-right-top");
                assertNotNull(browser);
                var header = (VBox) browser.getTop();
                var status =
                        (Label)
                                header.getChildren().stream()
                                        .filter(node ->
                                                "code-documentation-status".equals(node.getId()))
                                        .findFirst()
                                        .orElseThrow();
                assertFalse(status.isVisible());
                ((Button) scene.lookup("#code-documentation-recent")).fire();
                assertFalse(status.isVisible());
                ((TextField) scene.lookup("#code-documentation-search")).setText("Color");
                assertTrue(status.isVisible());
                assertEquals("Symbol documentation is unavailable.", status.getText());
                ((Button) scene.lookup("#code-documentation-learn-title")).fire();
                assertFalse(status.isVisible());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                window.context.close();
                return null;
            });
        }
    }

    @Test
    void documentationRecentSelectionUsesThemeColorsWithAndWithoutFocus() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var resource =
                new ResourceId("core.colors", "helper.colors", ModuleResources.Format.MARKDOWN);
        var service =
                new ProjectLanguageService() {
                    @Override
                    public java.util.concurrent.CompletionStage<Result> query(Request request) {
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                new UnsupportedOperationException());
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<java.util.List<Helper>>
                            authoringHelpers() {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                List.of(
                                        new Helper(
                                                resource,
                                                "# Colors\n\n# Details\n\nColor documentation.")));
                    }
                };
        try {
            fx(() -> {
                var workspace = (CodeWorkspace) window.stage.getScene().lookup("#code-workspace");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                return null;
            });
            settleFrames();
            fx(() -> {
                var workspace = (CodeWorkspace) window.stage.getScene().lookup("#code-workspace");
                workspace.openDocumentation(
                        "doc:page/helper%3Acore.colors%3Ahelper.colors%3AMARKDOWN");
                workspace.openDocumentation(
                        "doc:page/helper%3Acore.colors%3Ahelper.colors%3AMARKDOWN#details");
                return null;
            });
            settleFrames();
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                fx(() -> {
                    window.context.update(window.context.settings().withTheme(theme));
                    return null;
                });
                settleFrames();
                fx(() -> {
                    var scene = window.stage.getScene();
                    ((Button) scene.lookup("#code-documentation-recent")).fire();
                    var recent = (ListView<?>) scene.lookup("#code-documentation-recent-list");
                    assertEquals(1, recent.getItems().size());
                    recent.getSelectionModel().selectFirst();
                    recent.requestFocus();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    assertRecentSelectionColors(recent, theme);
                    return null;
                });
                settleFrames();
                capture(window, theme == Theme.DARK ? "learn-recents-dark" : "learn-recents-light");
                fx(() -> {
                    var scene = window.stage.getScene();
                    var recent = (ListView<?>) scene.lookup("#code-documentation-recent-list");
                    scene.lookup("#code-documentation-learn-title").requestFocus();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    assertRecentSelectionColors(recent, theme);
                    return null;
                });
            }
        } finally {
            fx(() -> {
                window.stage.close();
                window.context.close();
                return null;
            });
        }
    }

    private static void assertRecentSelectionColors(ListView<?> recent, Theme theme) {
        var selected =
                recent.lookupAll(".list-cell").stream()
                        .filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast)
                        .filter(ListCell::isSelected)
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                Color.web(theme == Theme.DARK ? "#edce62" : "#d5b24b"),
                selected.getBackground().getFills().getFirst().getFill());
        assertEquals(
                Color.web(theme == Theme.DARK ? "#2c2315" : "#261e11"), selected.getTextFill());
    }

    @Test
    void laterDocumentationNavigationWinsOverPendingSymbol() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var first =
                new java.util.concurrent.CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var next = new AtomicReference<>(first);
        var resource =
                new ResourceId("core.colors", "helper.colors", ModuleResources.Format.MARKDOWN);
        var service =
                new ProjectLanguageService() {
                    @Override
                    public java.util.concurrent.CompletionStage<Result> query(Request request) {
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                new UnsupportedOperationException());
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<java.util.List<Helper>>
                            authoringHelpers() {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                java.util.List.of(
                                        new Helper(resource, "# Colors\n\nPage survives.")));
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<DocumentationSymbols>
                            documentationSymbols(
                                    java.util.Locale locale, BooleanSupplier cancelled) {
                        return next.get();
                    }
                };
        var position = new Position(0, 0);
        var target =
                new DefinitionTarget(
                        "color",
                        "color.pbs",
                        new InstalledSource("core-color"),
                        "Color",
                        position,
                        new Position(0, 5));
        var ready =
                new p.studio.api.session.ProjectLanguageService.DocumentationSymbols(
                        ProjectLanguageService.SymbolStatus.READY,
                        java.util.List.of(
                                new DocumentationSymbol(
                                        "rgb",
                                        "Color.rgb",
                                        "",
                                        "core",
                                        "# Reference\n\nSymbol.",
                                        target)));
        try {
            fx(() -> {
                var scene = window.stage.getScene();
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                workspace.openDocumentation("doc:symbol/core/Color.rgb");
                return null;
            });
            settleFrames();
            fx(() -> {
                ((Button) window.stage.getScene().lookup("#code-documentation-learn-title")).fire();
                first.complete(ready);
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                assertNotNull(scene.lookup("#code-documentation-learn"));
                var second =
                        new java.util.concurrent.CompletableFuture<
                                p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
                next.set(second);
                var workspace = (CodeWorkspace) scene.lookup("#code-workspace");
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                workspace.openDocumentation("doc:symbol/core/Color.rgb");
                workspace.openDocumentation(
                        "doc:page/helper%3Acore.colors%3Ahelper.colors%3AMARKDOWN");
                second.complete(ready);
                return null;
            });
            settleFrames();
            fx(() -> {
                var browser = (BorderPane) window.stage.getScene().lookup("#code-right-top");
                browser.applyCss();
                browser.layout();
                assertTrue(
                        browser.lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .anyMatch(text -> text.getText().contains("Page survives")));
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    @Test
    void staleDocumentationCatalogCannotReplaceNewProjectResults() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        var old =
                new java.util.concurrent.CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var current =
                new java.util.concurrent.CompletableFuture<
                        p.studio.api.session.ProjectLanguageService.DocumentationSymbols>();
        var position = new Position(0, 0);
        var target =
                new DefinitionTarget(
                        "color",
                        "color.pbs",
                        new InstalledSource("core-color"),
                        "Color",
                        position,
                        new Position(0, 5));
        Function<String, p.studio.api.session.ProjectLanguageService.DocumentationSymbols> catalog =
                text ->
                        new p.studio.api.session.ProjectLanguageService.DocumentationSymbols(
                                ProjectLanguageService.SymbolStatus.READY,
                                java.util.List.of(
                                        new DocumentationSymbol(
                                                "rgb",
                                                "Color.rgb",
                                                "",
                                                "core",
                                                "# Reference\n\n" + text,
                                                target)));
        Function<
                        java.util.concurrent.CompletableFuture<
                                p.studio.api.session.ProjectLanguageService.DocumentationSymbols>,
                        ProjectLanguageService>
                service =
                        future ->
                                new ProjectLanguageService() {
                                    @Override
                                    public java.util.concurrent.CompletionStage<Result> query(
                                            Request request) {
                                        return java.util.concurrent.CompletableFuture.failedFuture(
                                                new UnsupportedOperationException());
                                    }

                                    @Override
                                    public java.util.concurrent.CompletionStage<
                                                    DocumentationSymbols>
                                            documentationSymbols(
                                                    java.util.Locale locale,
                                                    BooleanSupplier cancelled) {
                                        return future;
                                    }
                                };
        try {
            fx(() -> {
                var workspace = (CodeWorkspace) window.stage.getScene().lookup("#code-workspace");
                workspace.configureLanguagePresentation(Runnable::run, () -> service.apply(old));
                workspace.configureLanguagePresentation(
                        Runnable::run, () -> service.apply(current));
                workspace.openDocumentation("doc:symbol/core/Color.rgb");
                current.complete(catalog.apply("Current result"));
                return null;
            });
            settleFrames();
            fx(() -> {
                old.complete(catalog.apply("Stale result"));
                return null;
            });
            settleFrames();
            fx(() -> {
                var browser = (BorderPane) window.stage.getScene().lookup("#code-right-top");
                browser.applyCss();
                browser.layout();
                var text =
                        browser.lookupAll(".markdown-text").stream()
                                .filter(Text.class::isInstance)
                                .map(Text.class::cast)
                                .map(Text::getText)
                                .collect(Collectors.joining());
                assertTrue(text.contains("Current result"));
                assertFalse(text.contains("Stale result"));
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                window.context.close();
                return null;
            });
        }
    }

    @Test
    void documentationFavoriteSurvivesWorkspaceRecreation() throws Exception {
        String identity = "test-project-" + UUID.randomUUID();
        var resource =
                new ResourceId("core.colors", "helper.colors", ModuleResources.Format.MARKDOWN);
        var service =
                new ProjectLanguageService() {
                    @Override
                    public java.util.concurrent.CompletionStage<Result> query(Request request) {
                        return java.util.concurrent.CompletableFuture.failedFuture(
                                new UnsupportedOperationException());
                    }

                    @Override
                    public java.util.concurrent.CompletionStage<java.util.List<Helper>>
                            authoringHelpers() {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                java.util.List.of(
                                        new Helper(
                                                resource, "# Colors\n\n# Details\n\nPersisted.")));
                    }
                };
        String destination = "doc:page/helper%3Acore.colors%3Ahelper.colors%3AMARKDOWN#details";
        Window first = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var workspace = (CodeWorkspace) first.stage.getScene().lookup("#code-workspace");
                workspace.configureDocumentationProject(identity);
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                return null;
            });
            settleFrames();
            fx(() -> {
                var workspace = (CodeWorkspace) first.stage.getScene().lookup("#code-workspace");
                workspace.openDocumentation(destination);
                return null;
            });
            settleFrames();
            fx(() -> {
                ((Button) first.stage.getScene().lookup("#code-documentation-favorite-toggle"))
                        .fire();
                return null;
            });
        } finally {
            fx(() -> {
                first.stage.close();
                first.context.close();
                return null;
            });
        }
        Window reopened = fx(FoundationDesktopTest::openCodePreview);
        try {
            fx(() -> {
                var workspace = (CodeWorkspace) reopened.stage.getScene().lookup("#code-workspace");
                workspace.configureDocumentationProject(identity);
                workspace.configureLanguagePresentation(Runnable::run, () -> service);
                fireCodeToggle(reopened.stage.getScene(), "right-top");
                return null;
            });
            settleFrames();
            fx(() -> {
                var scene = reopened.stage.getScene();
                ((Button) scene.lookup("#code-documentation-favorites")).fire();
                var browser = (BorderPane) scene.lookup("#code-right-top");
                var list = (ListView<?>) scene.lookup("#code-documentation-favorites-list");
                assertTrue(list.getItems().contains(destination));
                list.getSelectionModel().select(list.getItems().indexOf(destination));
                Event.fireEvent(
                        list,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertInstanceOf(javafx.scene.control.ScrollPane.class, browser.getCenter());
                ((Button) scene.lookup("#code-documentation-favorites")).fire();
                var favorites = (ListView<?>) scene.lookup("#code-documentation-favorites-list");
                favorites.getSelectionModel().select(favorites.getItems().indexOf(destination));
                ((Button) scene.lookup("#code-documentation-favorite-remove")).fire();
                assertFalse(favorites.getItems().contains(destination));
                return null;
            });
        } finally {
            fx(() -> {
                reopened.stage.close();
                reopened.context.close();
                return null;
            });
        }
    }

    @Test
    void codePreviewDocksKeepTheEditorMountedAndRestoreDividerPositions() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            var scene = window.stage.getScene();
            var editor = fx(() -> (CodeArea) scene.lookup("#code-editor-player"));
            var columns = fx(() -> (SplitPane) scene.lookup("#code-split"));
            var leftRail = fx(() -> scene.lookup("#code-left-rail"));
            var rightRail = fx(() -> scene.lookup("#code-right-rail"));
            var left = fx(() -> (SplitPane) scene.lookup("#code-sidebar"));
            fx(() -> {
                assertEquals(Orientation.HORIZONTAL, columns.getOrientation());
                assertEquals(Orientation.VERTICAL, left.getOrientation());
                assertEquals(
                        List.of("code-sources-panel", "code-dependencies-panel"),
                        left.getItems().stream().map(Node::getId).toList());
                assertNull(scene.lookup("#code-right-sidebar"));
                var tree = scene.lookup("#code-sources-tree");
                fireCodeToggle(scene, "solution");
                assertSame(tree, scene.lookup("#code-sources-tree"));
                assertTrue(((ToggleButton) scene.lookup("#code-show-solution")).isSelected());
                assertTrue(((ToggleButton) scene.lookup("#code-show-dependencies")).isSelected());
                fireCodeToggle(scene, "right-top");
                fireCodeToggle(scene, "right-bottom");
                assertNull(scene.lookup("#code-lower-dock"));
                var analysisButton = (ToggleButton) scene.lookup("#code-show-analysis");
                assertEquals("Analysis", analysisButton.getAccessibleText());
                assertEquals("Stack and memory", analysisButton.getTooltip().getText());
                fireCodeToggle(scene, "analysis");
                fireCodeToggle(scene, "logs");
                editor.selectRange(1, 8);
                editor.requestFocus();
                return null;
            });
            settleFrames();
            var right = fx(() -> (SplitPane) scene.lookup("#code-right-sidebar"));
            var lower = fx(() -> (SplitPane) scene.lookup("#code-lower-dock"));
            var analysis = fx(() -> (SplitPane) scene.lookup("#code-analysis-panel"));
            var height = fx(() -> (SplitPane) scene.lookup("#code-editor-dock"));
            fx(() -> {
                assertEquals(
                        List.of("code-sidebar", "code-editor-column", "code-right-sidebar"),
                        columns.getItems().stream().map(Node::getId).toList());
                assertEquals(
                        List.of("code-right-top", "code-right-bottom"),
                        right.getItems().stream().map(Node::getId).toList());
                assertEquals(Orientation.VERTICAL, right.getOrientation());
                assertEquals(Orientation.HORIZONTAL, lower.getOrientation());
                assertEquals(Orientation.VERTICAL, height.getOrientation());
                var documentation = (BorderPane) scene.lookup("#code-right-top");
                assertNotNull(documentation.getCenter());
                assertNotNull(scene.lookup("#code-documentation-toolbar"));
                assertNotNull(scene.lookup("#code-documentation-learn"));
                assertEquals(
                        List.of("code-analysis-panel", "code-logs-panel"),
                        lower.getItems().stream().map(Node::getId).toList());
                assertEquals(Orientation.HORIZONTAL, analysis.getOrientation());
                assertEquals(
                        List.of("code-stack-panel", "code-memory-panel"),
                        analysis.getItems().stream().map(Node::getId).toList());
                assertNull(scene.lookup("#code-show-stack"));
                assertNull(scene.lookup("#code-show-memory"));
                for (String side : List.of("left", "right")) {
                    var top = scene.lookup("#code-" + side + "-rail-top");
                    var bottom = scene.lookup("#code-" + side + "-rail-bottom");
                    assertTrue(
                            top.localToScene(top.getLayoutBounds()).getMaxY()
                                    < bottom.localToScene(bottom.getLayoutBounds()).getMinY());
                }
                assertEquals(.15, columns.getDividerPositions()[0], .02);
                assertEquals(.85, columns.getDividerPositions()[1], .02);
                dragCodeDivider(columns, 0, .30);
                dragCodeDivider(columns, 1, .76);
                dragCodeDivider(left, 0, .61);
                dragCodeDivider(right, 0, .58);
                dragCodeDivider(lower, 0, .56);
                dragCodeDivider(analysis, 0, .42);
                dragCodeDivider(height, 0, .66);
                return null;
            });
            settleFrames();
            var saved =
                    fx(() ->
                            new double[] {
                                columns.getDividerPositions()[0],
                                left.getDividerPositions()[0],
                                right.getDividerPositions()[0],
                                lower.getDividerPositions()[0],
                                height.getDividerPositions()[0],
                                columns.getDividerPositions()[1],
                                analysis.getDividerPositions()[0]
                            });
            assertTrue(
                    saved[0] > .25
                            && saved[1] > .56
                            && saved[2] > .53
                            && saved[3] > .53
                            && saved[4] < .69);
            assertEquals(.42, saved[6], .03);
            capture(window, "code-preview-docking-all-panes-dark");

            fx(() -> {
                fireCodeToggle(scene, "solution");
                assertEquals(
                        List.of("code-dependencies-panel"),
                        left.getItems().stream().map(Node::getId).toList());
                fireCodeToggle(scene, "dependencies");
                assertFalse(columns.getItems().contains(left));
                assertSame(leftRail, scene.lookup("#code-left-rail"));
                fireCodeToggle(scene, "right-top");
                assertEquals(
                        List.of("code-right-bottom"),
                        right.getItems().stream().map(Node::getId).toList());
                assertSame(editor, scene.getFocusOwner());
                fireCodeToggle(scene, "analysis");
                assertEquals(
                        List.of("code-logs-panel"),
                        lower.getItems().stream().map(Node::getId).toList());
                assertNull(scene.lookup("#code-stack-panel"));
                assertNull(scene.lookup("#code-memory-panel"));
                fireCodeToggle(scene, "logs");
                assertEquals(
                        List.of("code-canvas"),
                        height.getItems().stream().map(Node::getId).toList());
                fireCodeToggle(scene, "analysis");
                assertEquals(List.of(analysis), lower.getItems());
                assertNotNull(scene.lookup("#code-stack-panel"));
                assertNotNull(scene.lookup("#code-memory-panel"));
                assertNull(scene.lookup("#code-logs-panel"));

                fireCodeToggle(scene, "sources");
                fireCodeToggle(scene, "dependencies");
                fireCodeToggle(scene, "right-top");
                fireCodeToggle(scene, "logs");
                return null;
            });
            settleFrames();
            fx(() -> {
                assertSame(rightRail, scene.lookup("#code-right-rail"));
                assertSame(editor, scene.lookup("#code-editor-player"));
                assertSame(editor, scene.getFocusOwner());
                assertEquals(1, editor.getAnchor());
                assertEquals(8, editor.getCaretPosition());
                assertNotNull(scene.lookup("#code-memory-panel"));
                assertNotNull(scene.lookup("#code-stack-panel"));
                assertNotNull(scene.lookup("#code-logs-panel"));
                assertEquals(saved[0], columns.getDividerPositions()[0], .08);
                assertEquals(saved[1], left.getDividerPositions()[0], .08);
                assertEquals(saved[2], right.getDividerPositions()[0], .08);
                assertEquals(saved[3], lower.getDividerPositions()[0], .08);
                assertEquals(saved[4], height.getDividerPositions()[0], .08);
                assertEquals(saved[5], columns.getDividerPositions()[1], .08);
                assertSame(analysis, scene.lookup("#code-analysis-panel"));
                assertEquals(saved[6], analysis.getDividerPositions()[0], .04);
                return null;
            });
            fx(() -> {
                window.context.update(
                        window.context
                                .settings()
                                .withLanguage(StudioLanguage.PORTUGUESE)
                                .withTheme(Theme.LIGHT)
                                .withScale(1.25));
                return null;
            });
            capture(window, "code-preview-docking-all-panes-light-pt");
            fx(() -> {
                window.context.update(window.context.settings().withScale(1.5));
                window.stage.setWidth(680);
                window.stage.setHeight(480);
                fireCodeToggle(scene, "sources");
                fireCodeToggle(scene, "dependencies");
                fireCodeToggle(scene, "right-top");
                fireCodeToggle(scene, "right-bottom");
                return null;
            });
            capture(window, "code-preview-docking-compact-editor-and-lower");
            fx(() -> {
                assertEquals(
                        List.of("code-editor-column"),
                        columns.getItems().stream().map(Node::getId).toList());
                var analysisButton = (ToggleButton) scene.lookup("#code-show-analysis");
                assertEquals("Análise", analysisButton.getAccessibleText());
                assertEquals("Pilha e memória", analysisButton.getTooltip().getText());
                for (String id :
                        List.of("#code-stack-panel", "#code-memory-panel", "#code-logs-panel")) {
                    var panel = (BorderPane) scene.lookup(id);
                    assertNotNull(panel, id);
                    if (id.equals("#code-logs-panel")) {
                        assertNull(panel.getCenter());
                        assertEquals("Área reservada", panel.getAccessibleHelp());
                    } else {
                        assertNotNull(
                                panel.getCenter(), "Debugger inspection must remain available");
                    }
                    assertTrue(
                            panel.getHeight() + 1 >= panel.getTop().getLayoutBounds().getHeight(),
                            "The full title of " + id + " must remain visible");
                }
                assertSame(editor, scene.lookup("#code-editor-player"));
                assertEquals(1, editor.getAnchor());
                assertEquals(8, editor.getCaretPosition());
                assertTrue(
                        editor.getHeight() >= 60,
                        "Lower panels must leave a usable compact editor viewport. Height was "
                                + editor.getHeight());
                return null;
            });
            fx(() -> {
                fireCodeToggle(scene, "problems");
                var issues = (SplitPane) scene.lookup("#code-problems-dock");
                var panel = scene.lookup("#code-problems-panel");
                assertEquals(List.of(lower, panel), issues.getItems());
                assertEquals(
                        List.of("code-analysis-panel", "code-logs-panel"),
                        lower.getItems().stream().map(Node::getId).toList());
                assertEquals("Problemas", scene.lookup("#code-show-problems").getAccessibleText());
                fireCodeToggle(scene, "analysis");
                fireCodeToggle(scene, "logs");
                assertEquals(List.of(panel), issues.getItems());
                assertNull(scene.lookup("#code-analysis-panel"));
                assertNull(scene.lookup("#code-logs-panel"));
                fireCodeToggle(scene, "logs");
                assertSame(lower, issues.getItems().getFirst());
                assertSame(panel, issues.getItems().getLast());
                fireCodeToggle(scene, "problems");
                assertEquals(List.of(lower), issues.getItems());
                assertSame(editor, scene.lookup("#code-editor-player"));
                assertEquals(1, editor.getAnchor());
                assertEquals(8, editor.getCaretPosition());
                return null;
            });
            captureDisabledCommandHint(window);
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static void dragCodeDivider(SplitPane split, int index, double fraction) {
        split.getScene().getRoot().layout();
        boolean horizontal = split.getOrientation() == Orientation.HORIZONTAL;
        var divider =
                split.lookupAll(".split-pane-divider").stream()
                        .filter(node -> node.getParent() == split)
                        .sorted(
                                Comparator.comparingDouble(node ->
                                        horizontal
                                                ? node.getBoundsInParent().getCenterX()
                                                : node.getBoundsInParent().getCenterY()))
                        .skip(index)
                        .findFirst()
                        .orElseThrow();
        var start =
                divider.localToScene(
                        divider.getBoundsInLocal().getCenterX(),
                        divider.getBoundsInLocal().getCenterY());
        var end =
                split.localToScene(
                        horizontal ? split.getWidth() * fraction : split.getWidth() / 2,
                        horizontal ? split.getHeight() / 2 : split.getHeight() * fraction);
        Event.fireEvent(divider, codeDividerEvent(MouseEvent.MOUSE_PRESSED, start, true));
        Event.fireEvent(divider, codeDividerEvent(MouseEvent.MOUSE_DRAGGED, end, true));
        Event.fireEvent(divider, codeDividerEvent(MouseEvent.MOUSE_RELEASED, end, false));
    }

    private static MouseEvent codeDividerEvent(
            EventType<MouseEvent> type, Point2D position, boolean pressed) {
        return new MouseEvent(
                type,
                position.getX(),
                position.getY(),
                position.getX(),
                position.getY(),
                MouseButton.PRIMARY,
                1,
                false,
                false,
                false,
                false,
                pressed,
                false,
                false,
                true,
                false,
                false,
                null);
    }

    private static void captureDisabledCommandHint(Window window) throws Exception {
        record Hover(
                Robot robot,
                Point2D originalPointer,
                Point2D commandPointer,
                Node target,
                Tooltip tooltip) {}
        var hover =
                fx(() -> {
                    var scene = window.stage.getScene();
                    var command = (Button) scene.lookup("#code-command-open");
                    assertTrue(command.isDisabled());
                    var target = command.getParent();
                    var bounds = target.getBoundsInLocal();
                    var commandPointer =
                            target.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                    assertNotNull(commandPointer);
                    var status = scene.lookup(".code-document-status");
                    var statusBounds = status.getBoundsInLocal();
                    var neutralPointer =
                            status.localToScreen(
                                    statusBounds.getCenterX(), statusBounds.getCenterY());
                    assertNotNull(neutralPointer);
                    var robot = new Robot();
                    var originalPointer = robot.getMousePosition();
                    window.stage.toFront();
                    window.stage.requestFocus();
                    command.getTooltip().setShowDelay(Duration.millis(80));
                    robot.mouseMove(neutralPointer);
                    if (!window.stage.isFocused()) {
                        robot.mouseClick(MouseButton.PRIMARY);
                    }
                    return new Hover(
                            robot, originalPointer, commandPointer, target, command.getTooltip());
                });
        try {
            settleFrames();
            fx(() -> {
                hover.robot().mouseMove(hover.commandPointer());
                return null;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline && !fx(hover.tooltip()::isShowing)) {
                settleFrames();
            }
            boolean showing = fx(hover.tooltip()::isShowing);
            if (!showing) {
                fail(
                        fx(() ->
                                "Hovering a disabled command's wrapper must show its explanation"
                                        + " [window focused="
                                        + window.stage.isFocused()
                                        + ", window showing="
                                        + window.stage.isShowing()
                                        + ", wrapper hovered="
                                        + hover.target().isHover()
                                        + ", wrapper disabled="
                                        + hover.target().isDisabled()
                                        + ", wrapper visible="
                                        + hover.target().isVisible()
                                        + ", tooltip activated="
                                        + hover.tooltip().isActivated()
                                        + ", pointer="
                                        + hover.robot().getMousePosition()
                                        + ", expected="
                                        + hover.commandPointer()
                                        + "]"));
            }
            assertEquals(
                    "Buscar um arquivo do projeto pelo nome (atalho+P)",
                    fx(() -> hover.tooltip().getText()));
            var image = fx(() -> hover.tooltip().getScene().snapshot(null));
            ImageIO.write(
                    SwingFXUtils.fromFXImage(image, null),
                    "png",
                    captures.resolve("code-preview-docking-disabled-command-hint.png").toFile());
        } finally {
            fx(() -> {
                hover.tooltip().hide();
                hover.robot().mouseMove(hover.originalPointer());
                return null;
            });
        }
    }

    private static void fireCodeToggle(Scene scene, String name) {
        var toggle = (ToggleButton) scene.lookup("#code-show-" + name);
        assertNotNull(toggle, name);
        assertFalse(toggle.isDisabled(), name);
        assertTrue(toggle.getText().isEmpty(), name);
        assertNotNull(toggle.getGraphic(), name);
        assertFalse(toggle.getAccessibleText().isBlank(), name);
        assertNotNull(toggle.getTooltip(), name);
        toggle.fire();
    }

    @Test
    void codePreviewKeepsFocusDuringInputMethodComposition() throws Exception {
        Window window = fx(FoundationDesktopTest::openCodePreview);
        try {
            settleFrames();
            fx(() -> {
                var scene = window.stage.getScene();
                var editor = (CodeArea) scene.lookup("#code-editor-player");
                editor.requestFocus();
                var text = editor.getText();
                Event.fireEvent(editor, inputMethod("あ", ""));
                fireF6(editor);
                assertSame(
                        editor,
                        scene.getFocusOwner(),
                        "F6 must not move pane focus during preedit");
                for (var key : List.of(KeyCode.TAB, KeyCode.PAGE_UP, KeyCode.PAGE_DOWN)) {
                    Event.fireEvent(
                            editor,
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED, "", "", key, false, true, false, false));
                    assertSame(
                            editor,
                            scene.getFocusOwner(),
                            key + " must keep the active document during preedit");
                }
                Event.fireEvent(editor, inputMethod("", ""));
                assertEquals(text, editor.getText());
                fireF6(editor);
                assertSame(
                        scene.lookup("#code-sources-tree"),
                        scene.getFocusOwner(),
                        "F6 must move pane focus again after composition ends");
                var filter = (TextField) scene.lookup("#code-sources-filter");
                filter.requestFocus();
                assertSame(filter, scene.getFocusOwner());
                Event.fireEvent(filter, inputMethod("あ", ""));
                fireF6(filter);
                assertSame(
                        filter,
                        scene.getFocusOwner(),
                        "F6 must keep the focus of a composing filter");
                var escaped = new AtomicInteger();
                EventHandler<KeyEvent> observeSwitch =
                        event -> {
                            if (event.isControlDown()
                                    && (event.getCode() == KeyCode.PAGE_UP
                                            || event.getCode() == KeyCode.PAGE_DOWN)) {
                                escaped.incrementAndGet();
                            }
                        };
                scene.addEventHandler(KeyEvent.KEY_PRESSED, observeSwitch);
                for (var key : List.of(KeyCode.PAGE_UP, KeyCode.PAGE_DOWN)) {
                    Event.fireEvent(
                            filter,
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED, "", "", key, false, true, false, false));
                }
                assertEquals(
                        0,
                        escaped.get(),
                        "The filter must stop global tab shortcuts during preedit");
                Event.fireEvent(filter, inputMethod("", ""));
                Event.fireEvent(
                        filter,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.PAGE_UP,
                                false,
                                true,
                                false,
                                false));
                assertEquals(
                        1,
                        escaped.get(),
                        "Outside preedit the regular tab shortcut remains available");
                scene.removeEventHandler(KeyEvent.KEY_PRESSED, observeSwitch);
                fireF6(filter);
                assertSame(editor, scene.getFocusOwner());
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static void fireF6(Node node) {
        Event.fireEvent(
                node,
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.F6, false, false, false, false));
    }

    private static InputMethodEvent inputMethod(String composed, String committed) {
        var runs =
                composed.isEmpty()
                        ? List.<InputMethodTextRun>of()
                        : List.of(
                                new InputMethodTextRun(
                                        composed, InputMethodHighlight.UNSELECTED_RAW));
        return new InputMethodEvent(
                InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, runs, committed, composed.length());
    }

    private static Window openCodePreview() {
        var context =
                new AppearanceContext(
                        PresentationSettings.defaults(Locale.ENGLISH),
                        messages,
                        fonts,
                        value -> {});
        var preview = new CodeWorkspacePreview(context);
        context.attach(preview);
        var stage = new Stage();
        stage.setScene(new Scene(preview, 1060, 660));
        stage.setOnHidden(event -> context.close());
        stage.show();
        ((ComboBox<?>) preview.lookup("#code-preview-state")).getSelectionModel().selectLast();
        return new Window(stage, context, null, null);
    }

    private static void captureDocumentMenu(Window window) throws Exception {
        captureDocumentMenu(window, "code-preview-open-tabs");
    }

    private static void captureDocumentMenu(Window window, String name) throws Exception {
        var menu =
                fx(() -> {
                    var tabs = (TabPane) window.stage.getScene().lookup("#code-document-tabs");
                    var shown = showDocumentContext(tabs);
                    assertTrue(
                            shown.getItems().stream()
                                    .filter(item -> !(item instanceof SeparatorMenuItem))
                                    .allMatch(item ->
                                            item.getGraphic() != null
                                                    && item.getGraphic().lookup(".code-glyph")
                                                            != null));
                    assertTrue(
                            shown.getItems().getFirst().getText().contains("src/player/main.pbs"));
                    return shown;
                });
        capturePopup(menu, name);
    }

    private static void captureNativeOverflow(Window window, String name) throws Exception {
        var popup =
                fx(() ->
                        showNativeOverflow(
                                (TabPane) window.stage.getScene().lookup("#code-document-tabs")));
        capturePopup(popup, name);
    }

    private static void capturePopup(ContextMenu popup, String name) throws Exception {
        try {
            settleFrames();
            var image = fx(() -> popup.getScene().snapshot(null));
            ImageIO.write(
                    SwingFXUtils.fromFXImage(image, null),
                    "png",
                    captures.resolve(name + ".png").toFile());
        } finally {
            fx(() -> {
                popup.hide();
                return null;
            });
        }
    }

    private static ContextMenu showNativeOverflow(TabPane tabs) {
        var arrow = tabs.lookup(".tab-down-button");
        assertNotNull(arrow);
        assertTrue(arrow.isVisible());
        Event.fireEvent(
                arrow,
                new MouseEvent(
                        MouseEvent.MOUSE_CLICKED,
                        1,
                        1,
                        1,
                        1,
                        MouseButton.PRIMARY,
                        1,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        true,
                        null));
        return javafx.stage.Window.getWindows().stream()
                .filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast)
                .filter(menu -> menu.isShowing() && menu.getOwnerNode() == arrow)
                .findFirst()
                .orElseThrow();
    }

    private static void selectFromNativeOverflow(TabPane tabs, String id) {
        var popup = showNativeOverflow(tabs);
        try {
            assertEquals(
                    tabs.getTabs().stream().map(Tab::getText).toList(),
                    popup.getItems().stream().map(MenuItem::getText).toList());
            var target =
                    tabs.getTabs().stream()
                            .filter(tab -> id.equals(tab.getId()))
                            .findFirst()
                            .orElseThrow();
            popup.getItems().get(tabs.getTabs().indexOf(target)).fire();
            assertSame(target, tabs.getSelectionModel().getSelectedItem());
        } finally {
            popup.hide();
        }
    }

    private static void selectDocument(TabPane tabs, String id) {
        tabs.getSelectionModel()
                .select(
                        tabs.getTabs().stream()
                                .filter(tab -> id.equals(tab.getId()))
                                .findFirst()
                                .orElseThrow());
        tabs.getScene().getRoot().applyCss();
        tabs.getScene().getRoot().layout();
    }

    private static ContextMenu showDocumentContext(TabPane tabs) {
        tabs.getScene().getRoot().applyCss();
        tabs.getScene().getRoot().layout();
        var tab = tabs.getSelectionModel().getSelectedItem();
        var header = tabs.lookup("#" + tab.getId());
        var point = header.localToScreen(2, 2);
        Event.fireEvent(
                header,
                new ContextMenuEvent(
                        ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                        2,
                        2,
                        point.getX(),
                        point.getY(),
                        false,
                        null));
        assertTrue(tab.getContextMenu().isShowing());
        return tab.getContextMenu();
    }

    private static void verifyReadOnlyMutationKeys(CodeArea reference) {
        var clipboard = Clipboard.getSystemClipboard();
        var originalClipboard = new HashMap<DataFormat, Object>();
        for (var format : clipboard.getContentTypes()) {
            var content = clipboard.getContent(format);
            if (content != null) {
                originalClipboard.put(format, content);
            }
        }
        try {
            var sample = new ClipboardContent();
            sample.putString("Preview replacement text");
            assertTrue(clipboard.setContent(sample));
            String originalText = reference.getText();
            reference.selectRange(0, 3);
            boolean command = System.getProperty("os.name").startsWith("Mac");
            for (var key : List.of(KeyCode.X, KeyCode.V)) {
                Event.fireEvent(
                        reference,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                key,
                                false,
                                !command,
                                false,
                                command));
            }
            Event.fireEvent(
                    reference,
                    new KeyEvent(
                            KeyEvent.KEY_PRESSED,
                            "",
                            "",
                            KeyCode.DELETE,
                            false,
                            false,
                            false,
                            false));
            assertEquals(originalText, reference.getText());
            assertEquals("Preview replacement text", clipboard.getString());
        } finally {
            clipboard.setContent(originalClipboard);
        }
    }

    private static void fireDocumentMenu(TabPane tabs, String id) {
        var menu = showDocumentContext(tabs);
        var item =
                menu.getItems().stream()
                        .filter(candidate -> id.equals(candidate.getId()))
                        .findFirst()
                        .orElseThrow();
        assertFalse(item.isDisable());
        menu.hide();
        item.fire();
    }

    @Test
    void conversationComponentMarkdownCopyStreamingScrollAndAppearance() throws Exception {
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                fonts,
                                value -> {}));
        var model = new Conversation();
        model.begin("Please inspect the project");
        model.delivered();
        String answer =
                "# Inspection\n\nA **formatted** response with a list:\n\n- source\n- configuration\n\n```java\nSystem.out.println(123); // a long line that should scroll inside its code block rather than widen the whole conversation\n```";
        model.text(answer);
        model.tool("test", "Run checks", "execute", "pending", "./gradlew test", null, null);
        model.tool("test", null, null, "failed", null, "One check failed", null);
        model.text("I will explain the failure.");
        var component = fx(() -> new StudioConversation(context));
        var window =
                fx(() -> {
                    var stage = new Stage();
                    context.attach(component);
                    stage.setScene(new Scene(component, 900, 760));
                    stage.setOnHidden(e -> context.close());
                    stage.show();
                    component.show(model);
                    return new Window(stage, context, null, null);
                });
        try {
            settleFrames();
            fx(() -> {
                component.list().scrollTo(0);
                component.applyCss();
                component.layout();
                var bubble = component.lookup("#conversation-item-2");
                assertNotNull(bubble);
                var copy = (Button) bubble.lookup(".conversation-copy");
                copy.fire();
                assertEquals(answer, Clipboard.getSystemClipboard().getString());
                assertEquals("Copied", copy.getText());
                var areas =
                        bubble.lookupAll(".conversation-text").stream()
                                .filter(n -> n instanceof StyleClassedTextArea)
                                .map(n -> (StyleClassedTextArea) n)
                                .toList();
                assertFalse(areas.isEmpty());
                var area = areas.getFirst();
                assertFalse(area.isEditable());
                area.selectRange(0, 10);
                area.copy();
                assertEquals(
                        area.getText().substring(0, 10),
                        Clipboard.getSystemClipboard().getString());
                assertTrue(areas.stream().anyMatch(a -> !a.isWrapText()));
                return null;
            });
            for (Theme theme : new Theme[] {Theme.DARK, Theme.LIGHT})
                for (StudioLanguage language : StudioLanguage.values()) {
                    fx(() -> {
                        context.update(context.settings().withTheme(theme).withLanguage(language));
                        component.followEnd();
                        return null;
                    });
                    capture(window, "conversation-" + theme + "-" + language);
                }
            fx(() -> {
                component.followEnd();
                component.applyCss();
                component.layout();
                var active = component.lookup("#conversation-item-4");
                assertNotNull(active);
                assertTrue(
                        active.lookupAll(".conversation-text").stream()
                                .filter(n -> n instanceof StyleClassedTextArea)
                                .noneMatch(Node::isFocusTraversable));
                var tool = component.lookup("#conversation-item-3");
                assertNotNull(tool);
                assertTrue(((ToggleButton) tool.lookup(".toggle-button")).isSelected());
                ((ToggleButton) tool.lookup(".toggle-button")).fire();
                model.tool("test", null, null, "failed", null, "Updated diagnostic", null);
                model.text(" More detail.\n" + "Streaming line\n".repeat(80));
                component.show(model);
                return null;
            });
            settleFrames();
            fx(() -> {
                component.list().scrollTo(0);
                component.applyCss();
                component.layout();
                Event.fireEvent(
                        component.list(),
                        new ScrollEvent(
                                ScrollEvent.SCROLL,
                                0,
                                0,
                                0,
                                0,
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
                model.text("still arriving");
                component.show(model);
                return null;
            });
            settleFrames();
            fx(() -> {
                assertFalse(component.following());
                assertTrue(component.getBottom().isVisible());
                var other = new Conversation();
                other.begin("Another chat");
                other.delivered();
                other.text("Other response");
                other.finish("done", "");
                component.show(other);
                assertTrue(component.following());
                component.show(model);
                assertFalse(component.following());
                return null;
            });
            settleFrames();
            fx(() -> {
                var flow = (VirtualFlow<?>) component.list().lookup(".virtual-flow");
                assertEquals(
                        0,
                        flow.getFirstVisibleCell().getIndex(),
                        "Changing chats must restore the reading anchor");
                component.followEnd();
                assertTrue(component.following());
                model.finish("done", "");
                component.show(model);
                return null;
            });
            settleFrames();
            fx(() -> {
                context.update(context.settings().withScale(1.5));
                window.stage.setWidth(560);
                window.stage.setHeight(650);
                component.followEnd();
                return null;
            });
            capture(window, "conversation-narrow-large-text");
            fx(() -> {
                assertTrue(component.list().getWidth() <= component.getWidth() + 1);
                var horizontal =
                        component.list().lookupAll(".scroll-bar").stream()
                                .filter(n ->
                                        n instanceof ScrollBar bar
                                                && bar.getOrientation() == Orientation.HORIZONTAL)
                                .map(n -> (ScrollBar) n)
                                .findFirst()
                                .orElseThrow();
                assertFalse(
                        horizontal.isVisible(), "The conversation must not scroll horizontally");
                var flow = (VirtualFlow<?>) component.list().lookup(".virtual-flow");
                var last = flow.getLastVisibleCell();
                assertEquals(
                        component.list().getItems().size() - 1,
                        last.getIndex(),
                        "Follow mode must reveal the last item");
                assertTrue(
                        last.getBoundsInParent().getMaxY() <= flow.getHeight() + 2,
                        "Follow mode must reach the bottom of the last item");
                assertTrue(
                        component.list().getItems().stream()
                                .noneMatch(Conversation.Item::streaming));
                for (var node : component.lookupAll(".conversation-text"))
                    if (node instanceof StyleClassedTextArea area
                            && area.getText().contains("still arriving")) {
                        var bounds =
                                area.getParagraphBoundsOnScreen(area.getParagraphs().size() - 1)
                                        .orElseThrow();
                        assertTrue(
                                bounds.getMaxY()
                                        <= area.localToScreen(area.getBoundsInLocal()).getMaxY()
                                                + 2,
                                "Last line must not be clipped inside the bubble");
                    }
                component.show(new Conversation());
                assertTrue(component.list().getItems().isEmpty());
                component.show(model);
                return null;
            });
        } finally {
            fx(() -> {
                window.stage.close();
                return null;
            });
        }
    }

    private static Window open(boolean gallery) {
        var context =
                new AppearanceContext(
                        PresentationSettings.defaults(Locale.ENGLISH),
                        messages,
                        fonts,
                        value -> {});
        var shell = new MinimalShell(context);
        ComponentGallery specimens = gallery ? new ComponentGallery(context) : null;
        Stage stage = new Stage();
        Parent root = shell;
        if (gallery) {
            shell.setMinHeight(340);
            shell.workspace().setMinHeight(160);
            VBox content = new VBox(shell, specimens);
            content.setMinWidth(0);
            context.attach(content);
            ScrollPane scroll = new ScrollPane(content);
            scroll.setFitToWidth(true);
            context.attach(scroll);
            root = scroll;
        }
        stage.setScene(new Scene(root, 1200, 800));
        stage.setMinWidth(680);
        stage.setMinHeight(480);
        stage.setTitle("Prometeu Studio — desktop qualification");
        stage.setOnHidden(event -> context.close());
        stage.show();
        root.applyCss();
        root.layout();
        return new Window(stage, context, shell, specimens);
    }

    private static String typeAndCopy(TextField field, String text) {
        field.requestFocus();
        field.setText(text);
        field.selectAll();
        field.copy();
        field.clear();
        field.paste();
        return field.getText();
    }

    private static void capture(Window window, String name) throws Exception {
        settleFrames();
        record Capture(WritableImage image, String metadata) {}
        Capture captured =
                fx(() -> {
                    window.stage.getScene().getRoot().applyCss();
                    window.stage.getScene().getRoot().layout();
                    WritableImage image = window.stage.getScene().snapshot(null);
                    String metadata =
                            "os="
                                    + System.getProperty("os.name")
                                    + " "
                                    + System.getProperty("os.version")
                                    + "\njava="
                                    + System.getProperty("java.version")
                                    + "\noutputScale="
                                    + window.stage.getOutputScaleX()
                                    + "x"
                                    + window.stage.getOutputScaleY()
                                    + "\nsettings="
                                    + window.context.settings()
                                    + "\nscene="
                                    + window.stage.getScene().getWidth()
                                    + "x"
                                    + window.stage.getScene().getHeight()
                                    + "\nimage="
                                    + image.getWidth()
                                    + "x"
                                    + image.getHeight()
                                    + "\n";
                    assertEquals(window.stage.getScene().getWidth(), image.getWidth(), 1);
                    return new Capture(image, metadata);
                });
        ImageIO.write(
                SwingFXUtils.fromFXImage(captured.image(), null),
                "png",
                captures.resolve(name + ".png").toFile());
        Files.writeString(captures.resolve(name + ".txt"), captured.metadata());
    }

    private static void settleFrames() throws Exception {
        CountDownLatch settled = new CountDownLatch(1);
        fx(() -> {
            new AnimationTimer() {
                int count;

                @Override
                public void handle(long now) {
                    if (++count == 10) {
                        stop();
                        settled.countDown();
                    }
                }
            }.start();
            return null;
        });
        assertTrue(settled.await(5, TimeUnit.SECONDS), "JavaFX pulses did not settle");
    }

    private static <T> T fx(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        Platform.runLater(future);
        return future.get(30, TimeUnit.SECONDS);
    }
}
