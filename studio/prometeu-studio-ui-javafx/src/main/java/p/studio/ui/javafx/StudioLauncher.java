package p.studio.ui.javafx;

import javafx.application.Application;

/** Plain launcher avoids the JDK's special JavaFX Application classpath launch path. */
public final class StudioLauncher {
    private StudioLauncher() {}

    public static void main(String[] args) {
        Application.launch(StudioApplication.class, args);
    }
}
