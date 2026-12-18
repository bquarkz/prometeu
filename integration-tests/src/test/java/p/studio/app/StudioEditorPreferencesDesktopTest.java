package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectReference;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.ui.javafx.appearance.EditorTypeface;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.StudioWindowCoordinator;
import p.studio.ui.javafx.window.WindowResources;

@Tag("integration")
class StudioEditorPreferencesDesktopTest extends StudioDesktopWindowSupport {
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
    void codePreferencesOfferTextSizesAndRetainLegacySelectionUntilApply() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var initial = PresentationSettings.defaults(Locale.ENGLISH).withScale(.75);
        var saved = new AtomicReference<>(initial);
        var resources =
                new WindowResources(
                        initial,
                        new SettingsStore() {
                            @Override
                            public PresentationSettings load() {
                                return saved.get();
                            }

                            @Override
                            public void save(PresentationSettings value) {
                                assertFalse(Platform.isFxApplicationThread());
                                saved.set(value);
                            }
                        });
        var executor = Executors.newSingleThreadExecutor();
        var stage = fx(Stage::new);
        var sessions =
                new ProjectSessionFactory() {
                    @Override
                    public ProjectSession open(ProjectReference project) {
                        throw new AssertionError(project);
                    }

                    @Override
                    public ProjectSession openForPlay(ProjectReference project) {
                        throw new AssertionError(project);
                    }
                };
        var window =
                fx(() ->
                        new StudioWindowCoordinator(
                                stage,
                                catalog,
                                known,
                                sessions,
                                null,
                                setups::save,
                                executor,
                                resources));
        try (var h = new Harness(window, stage, executor)) {
            fx(() -> {
                window.showLauncher();
                window.openPreferences();
                return null;
            });
            var first = settings();
            fx(() -> {
                var size = textSizeControl(first);
                assertEquals(List.of(1.0, 1.25, 1.5, .75), List.copyOf(size.getItems()));
                assertEquals(.75, size.getValue());
                assertEquals(
                        List.of("Small", "Medium", "Large", "Custom (75%)"),
                        size.getItems().stream().map(size.getConverter()::toString).toList());
                size.getSelectionModel().select(1.5);
                var font = editorTypefaceControl(first);
                assertEquals(List.of(EditorTypeface.values()), List.copyOf(font.getItems()));
                assertEquals(initial.editorTypeface(), font.getValue());
                font.getSelectionModel().select(EditorTypeface.ROBOTO);
                first.getScene().getRoot().applyCss();
                var sample = (TextArea) first.getScene().lookup("#editor-typeface-preview");
                assertEquals(EditorTypeface.ROBOTO.family(), sample.getFont().getFamily());
                assertFalse(sample.isEditable());
                return null;
            });
            fire(first, "settings-cancel");
            assertEquals(initial, saved.get());

            fx(() -> {
                window.openPreferences();
                return null;
            });
            var next = settings();
            fx(() -> {
                var size = textSizeControl(next);
                assertEquals(.75, size.getValue());
                size.getSelectionModel().select(1.25);
                assertEquals("Medium", size.getConverter().toString(size.getValue()));
                var font = editorTypefaceControl(next);
                assertEquals(initial.editorTypeface(), font.getValue());
                font.getSelectionModel().select(EditorTypeface.JETBRAINS);
                next.getScene().getRoot().applyCss();
                var sample = (TextArea) next.getScene().lookup("#editor-typeface-preview");
                assertEquals(EditorTypeface.JETBRAINS.family(), sample.getFont().getFamily());
                var page =
                        (ScrollPane)
                                ((javafx.scene.layout.BorderPane) next.getScene().getRoot())
                                        .getCenter();
                page.setVvalue(.45);
                return null;
            });
            capture(next, "code-editor-typeface-preferences");
            fire(next, "settings-apply");
            await(() -> fx(() -> !next.isShowing()) && saved.get().scale() == 1.25);
            assertEquals(EditorTypeface.JETBRAINS, saved.get().editorTypeface());
            assertEquals(initial.typeface(), saved.get().typeface());
            fx(() -> {
                window.openPreferences();
                return null;
            });
            var applied = settings();
            fx(() -> {
                var size = textSizeControl(applied);
                assertEquals(1.25, size.getValue());
                assertEquals(EditorTypeface.JETBRAINS, editorTypefaceControl(applied).getValue());
                assertEquals(List.of(1.0, 1.25, 1.5), List.copyOf(size.getItems()));
                return null;
            });
            fire(applied, "settings-cancel");
        }
    }
}
