package p.studio.ui.javafx.window;

import java.util.Locale;
import java.util.prefs.Preferences;
import p.studio.api.appearance.AppearanceLibrary;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.Messages;
import p.studio.ui.javafx.preferences.*;

/** Loaded before opening the window; preferences and font I/O stay off the FX thread. */
public final class WindowResources implements AutoCloseable {
    private final PresentationSettings initial;
    private final FontResources fonts;
    private final Messages messages;
    private final SettingsPersistence persistence;
    private final AppearanceLibrary appearanceLibrary;

    public WindowResources() {
        this(AppearanceLibrary.empty());
    }

    public WindowResources(AppearanceLibrary appearanceLibrary) {
        this.appearanceLibrary = appearanceLibrary;
        var store =
                new UserSettingsStore(
                        PreferenceMigration.node(
                                Preferences.userRoot(),
                                "p/studio/ui/javafx",
                                "p/studio/ui/javafx2"),
                        Locale.getDefault(),
                        System.err::println);
        Theme.loadInstalled(appearanceLibrary, System.err::println);
        IconSet.loadInstalled(appearanceLibrary, System.err::println);
        fonts = FontResources.load(appearanceLibrary, System.err::println);
        messages = Messages.load(System.err::println);
        initial = store.load();
        persistence = new SettingsPersistence(store);
    }

    /** Isolated presentation storage for embedded consumers and desktop qualification. */
    public WindowResources(PresentationSettings initial, SettingsStore store) {
        this.appearanceLibrary = AppearanceLibrary.empty();
        this.initial = initial;
        this.persistence = new SettingsPersistence(store);
        fonts = FontResources.load(System.err::println);
        messages = Messages.load(System.err::println);
    }

    public AppearanceLibrary appearanceLibrary() {
        return appearanceLibrary;
    }

    public AppearanceContext context() {
        return new AppearanceContext(initial, messages, fonts, persistence::changed);
    }

    public AppearanceContext draft(AppearanceContext parent) {
        return new AppearanceContext(parent.settings(), messages, fonts, value -> {});
    }

    public AppearanceContext child(AppearanceContext parent) {
        return parent.child();
    }

    @Override
    public void close() {
        persistence.close();
    }
}
