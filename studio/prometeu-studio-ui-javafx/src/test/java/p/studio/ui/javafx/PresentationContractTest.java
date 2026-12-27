package p.studio.ui.javafx;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.prefs.Preferences;
import org.junit.jupiter.api.Test;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.*;
import p.studio.ui.javafx.preferences.*;

class PresentationContractTest {
    @Test
    void sceneSelectionColorSurvivesOtherChangesAndInvalidValuesFallBack() {
        var selected =
                PresentationSettings.defaults(Locale.ENGLISH)
                        .withSceneSelectionColor("#123456")
                        .withDebuggerTypeface(Typeface.ROBOTO)
                        .withTheme(Theme.LIGHT);
        assertEquals("#123456", selected.sceneSelectionColor());
        var encoded = UserSettingsStore.encode(selected);
        assertEquals(
                selected,
                UserSettingsStore.decode(encoded, Locale.ENGLISH, message -> fail(message)));
        encoded.setProperty("sceneSelectionColor", "bad");
        var problems = new ArrayList<String>();
        assertEquals(
                "#FFD700",
                UserSettingsStore.decode(encoded, Locale.ENGLISH, problems::add)
                        .sceneSelectionColor());
        assertEquals(1, problems.size());
    }

    @Test
    void preferencesRoundTripAndInvalidValuesRetainOtherChoices() {
        var chosen =
                new PresentationSettings(
                        Theme.LIGHT, StudioLanguage.PORTUGUESE, Typeface.ROBOTO, 1.5);
        assertEquals(
                chosen,
                UserSettingsStore.decode(
                        UserSettingsStore.encode(chosen), Locale.ENGLISH, s -> fail(s)));
        Properties values = UserSettingsStore.encode(chosen);
        values.setProperty("theme", "missing");
        values.setProperty("scale", "NaN");
        List<String> diagnostics = new ArrayList<>();
        var restored = UserSettingsStore.decode(values, Locale.ENGLISH, diagnostics::add);
        assertEquals(Theme.DARK, restored.theme());
        assertEquals(1., restored.scale());
        assertEquals(Typeface.ROBOTO, restored.typeface());
        assertEquals(StudioLanguage.PORTUGUESE, restored.language());
        assertEquals(2, diagnostics.size());
        assertThrows(
                IllegalArgumentException.class, () -> chosen.withScale(Double.POSITIVE_INFINITY));
    }

    @Test
    void editorTypefaceRoundTripsIndependentlyAndFallsBackForLegacyValues() {
        var old =
                new PresentationSettings(
                        Theme.LIGHT, StudioLanguage.PORTUGUESE, Typeface.ROBOTO, 1.25);
        assertEquals(EditorTypeface.PIXEL_OPERATOR, old.editorTypeface());
        for (var face : EditorTypeface.values()) {
            var selected = old.withEditorTypeface(face);
            assertEquals(
                    face,
                    selected.withTheme(Theme.DARK)
                            .withLanguage(StudioLanguage.ENGLISH)
                            .withTypeface(Typeface.DEPARTURE)
                            .withScale(1.5)
                            .editorTypeface());
            assertEquals(
                    selected,
                    UserSettingsStore.decode(
                            UserSettingsStore.encode(selected),
                            Locale.ENGLISH,
                            message -> fail(message)));
        }
        var encoded = UserSettingsStore.encode(old.withEditorTypeface(EditorTypeface.JETBRAINS));
        encoded.remove("editorTypeface");
        assertEquals(
                old, UserSettingsStore.decode(encoded, Locale.ENGLISH, message -> fail(message)));
        encoded.setProperty("editorTypeface", "bad");
        var problems = new ArrayList<String>();
        assertEquals(old, UserSettingsStore.decode(encoded, Locale.ENGLISH, problems::add));
        assertEquals(1, problems.size());
    }

    @Test
    void terminalAndDebuggerPreferencesRemainIndependentAcrossReloads() {
        var defaults = PresentationSettings.defaults(Locale.ENGLISH);
        assertEquals(Typeface.COZETTE, defaults.terminalTypeface());
        assertEquals(Typeface.COZETTE, defaults.debuggerTypeface());
        var terminal = defaults.withTerminalTypeface(Typeface.ROBOTO);
        var restored =
                UserSettingsStore.decode(
                        UserSettingsStore.encode(terminal),
                        Locale.ENGLISH,
                        message -> fail(message));
        assertEquals(Typeface.ROBOTO, restored.terminalTypeface());
        assertEquals(Typeface.COZETTE, restored.debuggerTypeface());
        var debugger = restored.withDebuggerTypeface(Typeface.DEPARTURE);
        restored =
                UserSettingsStore.decode(
                        UserSettingsStore.encode(debugger),
                        Locale.ENGLISH,
                        message -> fail(message));
        assertEquals(Typeface.ROBOTO, restored.terminalTypeface());
        assertEquals(Typeface.DEPARTURE, restored.debuggerTypeface());
        var legacy = new Properties();
        legacy.setProperty("editorTypeface", "JETBRAINS");
        assertEquals(
                EditorTypeface.JETBRAINS,
                UserSettingsStore.decode(legacy, Locale.ENGLISH, message -> fail(message))
                        .editorTypeface());
    }

    @Test
    void firstLaunchHasDeterministicDefaults() {
        assertEquals(
                StudioLanguage.PORTUGUESE,
                PresentationSettings.defaults(Locale.forLanguageTag("pt-BR")).language());
        assertEquals(
                StudioLanguage.ENGLISH, PresentationSettings.defaults(Locale.JAPAN).language());
        assertEquals(Typeface.DEPARTURE, PresentationSettings.defaults(Locale.ENGLISH).typeface());
    }

    @Test
    void realPreferenceAdapterRestoresANewInstanceWithoutTouchingUserChoices() throws Exception {
        var node = Preferences.userRoot().node("p/studio/ui/javafx-tests/" + UUID.randomUUID());
        try {
            var chosen =
                    new PresentationSettings(
                            Theme.LIGHT, StudioLanguage.PORTUGUESE, Typeface.ROBOTO, 1.25);
            new UserSettingsStore(node, Locale.ENGLISH, s -> fail(s)).save(chosen);
            assertEquals(chosen, new UserSettingsStore(node, Locale.JAPAN, s -> fail(s)).load());
            node.put("scale", "corrupt");
            assertEquals(1., new UserSettingsStore(node, Locale.ENGLISH, s -> {}).load().scale());
        } finally {
            node.removeNode();
            Preferences.userRoot().flush();
        }
    }

    @Test
    void legacyPreferencesMigrateOnceWithoutOverwritingCurrentChoices() throws Exception {
        var root = Preferences.userRoot().node("prometeu-migration-test/" + UUID.randomUUID());
        try {
            var legacy = root.node("old");
            legacy.put("theme", "LIGHT");
            legacy.put("language", "PORTUGUESE");
            var current = root.node("new");
            current.put("theme", "DARK");
            assertSame(current, PreferenceMigration.node(root, "new", "old"));
            assertEquals("DARK", current.get("theme", null));
            assertEquals("PORTUGUESE", current.get("language", null));
            current.remove("language");
            PreferenceMigration.node(root, "new", "old");
            assertNull(current.get("language", null));
            root.node("old/code/project").put("favorites", "doc:page/example");
            var favorites = PreferenceMigration.node(root, "new/code/project", "old/code/project");
            assertEquals("doc:page/example", favorites.get("favorites", null));
            favorites.put("favorites", "newer");
            assertEquals(
                    "newer",
                    PreferenceMigration.node(root, "new/code/project", "old/code/project")
                            .get("favorites", null));
        } finally {
            root.removeNode();
        }
    }

    @Test
    void bundlesHaveParityAndDynamicMessagesUseTheirLocale() {
        var messages = Messages.load(s -> fail(s));
        assertFalse(messages.keys(StudioLanguage.ENGLISH).isEmpty());
        assertEquals(
                messages.keys(StudioLanguage.ENGLISH), messages.keys(StudioLanguage.PORTUGUESE));
        assertEquals(
                "Ação demonstrada para: São João",
                messages.text(StudioLanguage.PORTUGUESE, "feedback.applied", "São João"));
        assertTrue(messages.text(StudioLanguage.PORTUGUESE, "scale.value", 1.25).contains("125"));
        assertEquals("Apply", messages.text(StudioLanguage.ENGLISH, "action.apply"));
    }

    @Test
    void absentTranslationFallsBackButReportsTheMissingKey() {
        List<String> diagnostics = new ArrayList<>();
        var messages =
                new Messages(
                        Map.of(
                                StudioLanguage.ENGLISH,
                                Map.of("present", "Value {0}"),
                                StudioLanguage.PORTUGUESE,
                                Map.of()),
                        diagnostics::add);
        assertEquals("Value 7", messages.text(StudioLanguage.PORTUGUESE, "present", 7));
        assertEquals("[absent]", messages.text(StudioLanguage.PORTUGUESE, "absent"));
        assertEquals(2, diagnostics.size());
    }

    @Test
    void persistenceCoalescesAndFlushesTheLatestChoiceOffTheCallerThread() throws Exception {
        CountDownLatch saved = new CountDownLatch(1);
        List<PresentationSettings> writes = new CopyOnWriteArrayList<>();
        Thread caller = Thread.currentThread();
        var settings = PresentationSettings.defaults(Locale.ENGLISH);
        SettingsStore store =
                new SettingsStore() {
                    public PresentationSettings load() {
                        return settings;
                    }

                    public void save(PresentationSettings value) {
                        assertNotSame(caller, Thread.currentThread());
                        writes.add(value);
                        saved.countDown();
                    }
                };
        var persistence = new SettingsPersistence(store);
        persistence.changed(settings);
        persistence.changed(settings.withTheme(Theme.LIGHT));
        persistence.close();
        persistence.close();
        assertTrue(saved.await(5, TimeUnit.SECONDS));
        assertEquals(settings.withTheme(Theme.LIGHT), writes.getLast());
    }
}
