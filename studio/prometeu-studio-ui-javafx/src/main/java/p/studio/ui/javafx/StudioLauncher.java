package p.studio.ui.javafx;

/** Plain launcher avoids the JDK's special JavaFX Application classpath launch path. */
public final class StudioLauncher {
    private StudioLauncher() { }
    public static void main(String[] args) { javafx.application.Application.launch(StudioApplication.class,args); }
}
