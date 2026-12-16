package p.studio.ui.javafx.preferences;

import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** Transfers saved values once, leaving newer choices intact. */
public final class PreferenceMigration {
    private static final String COMPLETE = "legacyMigrationComplete";

    private PreferenceMigration() { }

    public static synchronized Preferences node(Preferences root, String current, String legacy) {
        Preferences target = root.node(current);
        try {
            if (!target.getBoolean(COMPLETE, false)) {
                if (root.nodeExists(legacy)) {
                    Preferences source = root.node(legacy);
                    for (String key : source.keys()) {
                        if (!key.equals(COMPLETE) && target.get(key, null) == null) {
                            target.put(key, source.get(key, ""));
                        }
                    }
                }
                target.putBoolean(COMPLETE, true);
            }
        } catch (BackingStoreException e) {
            System.err.println("Could not migrate saved Studio preferences: " + e.getMessage());
        }
        return target;
    }
}
