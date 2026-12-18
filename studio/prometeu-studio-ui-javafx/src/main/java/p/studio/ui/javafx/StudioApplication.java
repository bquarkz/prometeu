package p.studio.ui.javafx;

import java.util.Locale;
import java.util.prefs.Preferences;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.demo.ComponentGallery;
import p.studio.ui.javafx.i18n.Messages;
import p.studio.ui.javafx.preferences.*;
import p.studio.ui.javafx.shell.MinimalShell;

public final class StudioApplication extends Application {
    private PresentationSettings initial;
    private FontResources fonts;
    private Messages messages;
    private SettingsPersistence persistence;
    private AppearanceContext context;

    @Override
    public void init() {
        var store =
                new UserSettingsStore(
                        PreferenceMigration.node(
                                Preferences.userRoot(),
                                "p/studio/ui/javafx",
                                "p/studio/ui/javafx2"),
                        Locale.getDefault(),
                        System.err::println);
        Theme.loadInstalled(p.studio.api.appearance.AppearanceLibrary.empty(), System.err::println);
        IconSet.loadInstalled(
                p.studio.api.appearance.AppearanceLibrary.empty(), System.err::println);
        fonts = FontResources.load(System.err::println);
        messages = Messages.load(System.err::println);
        initial = store.load();
        persistence = new SettingsPersistence(store);
    }

    @Override
    public void start(Stage stage) {
        context = new AppearanceContext(initial, messages, fonts, persistence::changed);
        MinimalShell shell = new MinimalShell(context);
        if (getParameters().getRaw().contains("--gallery")) {
            shell.workspace().setMinHeight(160);
            shell.setMinHeight(340);
            VBox content = new VBox(shell, new ComponentGallery(context));
            context.attach(content);
            content.setMinWidth(0);
            ScrollPane scroll = new ScrollPane(content);
            scroll.setFitToWidth(true);
            context.attach(scroll);
            stage.setScene(new Scene(scroll, 1200, 800));
        } else stage.setScene(new Scene(shell, 1200, 800));
        stage.setTitle("Prometeu Studio");
        stage.setMinWidth(680);
        stage.setMinHeight(480);
        stage.setOnHidden(event -> {
            context.close();
            persistence.close();
        });
        stage.show();
    }

    @Override
    public void stop() {
        if (context != null) context.close();
        if (persistence != null) persistence.close();
    }
}
