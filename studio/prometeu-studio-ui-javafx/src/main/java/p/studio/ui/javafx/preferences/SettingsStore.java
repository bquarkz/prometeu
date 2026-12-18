package p.studio.ui.javafx.preferences;

import p.studio.ui.javafx.appearance.PresentationSettings;

/** Called off the FX thread. Stores presentation preferences only, never project state. */
public interface SettingsStore {
    PresentationSettings load();

    void save(PresentationSettings settings);
}
