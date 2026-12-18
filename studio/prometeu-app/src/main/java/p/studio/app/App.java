package p.studio.app;

import javafx.application.Application;
import javafx.stage.Stage;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.studio.ui.javafx.window.StudioWindowCoordinator;

public class App extends Application {
    private ConfigurableApplicationContext applicationContext;
    private StudioWindowCoordinator studioWindowCoordinator;

    @Override
    public void init() throws Exception {
        super.init();
        applicationContext =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run();
        applicationContext.getBean(StudioUiFactory.class).prepareInteractive();
    }

    @Override
    public void start(Stage stage) {
        studioWindowCoordinator =
                applicationContext.getBean(StudioUiFactory.class).createInteractive(stage);
        studioWindowCoordinator.showLauncher();
    }

    @Override
    public void stop() throws Exception {
        Exception failure = null;
        try {
            if (studioWindowCoordinator != null) {
                studioWindowCoordinator.close();
            }
        } catch (RuntimeException exception) {
            failure = exception;
        }
        try {
            if (applicationContext != null) {
                applicationContext.close();
            }
        } catch (RuntimeException exception) {
            failure = append(failure, exception);
        }
        try {
            super.stop();
        } catch (Exception exception) {
            failure = append(failure, exception);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static Exception append(Exception prior, Exception failure) {
        if (prior == null) {
            return failure;
        }
        prior.addSuppressed(failure);
        return prior;
    }
}
