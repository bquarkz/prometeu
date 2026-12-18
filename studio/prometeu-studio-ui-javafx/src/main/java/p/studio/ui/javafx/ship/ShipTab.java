package p.studio.ui.javafx.ship;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.session.ProjectSession;
import p.studio.api.shipper.Shipper;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Preparation and publication of a collection cartridge. */
public final class ShipTab extends Tab {
    private final TextField developer = new TextField();
    private final TextArea description = new TextArea();
    private final Label cover = new Label();
    private final Button createCover;
    private final Label status = new Label();
    private final Button publish;
    private final ProjectSession project;
    private final Shipper shipper;
    private final AppearanceContext context;
    private final Executor executor;
    private final Supplier<ProjectLocalStudioSetup> currentSetup;
    private final Function<ProjectLocalStudioSetup, ProjectLocalStudioSetup> resolveSetup;

    public ShipTab(
            AppearanceContext context,
            ProjectSession project,
            Shipper shipper,
            Executor executor,
            Supplier<ProjectLocalStudioSetup> currentSetup,
            Function<ProjectLocalStudioSetup, ProjectLocalStudioSetup> resolveSetup) {
        this.context = context;
        this.project = project;
        this.shipper = shipper;
        this.executor = executor;
        this.currentSetup = currentSetup;
        this.resolveSetup = resolveSetup;
        setId("ship-tab");
        setClosable(false);
        context.observe(() -> setText(context.text("ship.title")));
        description.setPrefRowCount(5);
        createCover = new Button(context.text("ship.createCover"));
        createCover.setOnAction(event -> createCover());
        var save = new Button(context.text("ship.save"));
        save.setOnAction(event -> saveDraft());
        publish = new Button(context.text("ship.publish"));
        publish.setOnAction(event -> publish());
        status.setWrapText(true);
        var content =
                new VBox(
                        8,
                        new Label(context.text("ship.developer")),
                        developer,
                        new Label(context.text("ship.description")),
                        description,
                        new Label(context.text("ship.cover")),
                        new HBox(8, cover, createCover),
                        new HBox(8, save, publish),
                        status);
        content.setPadding(new Insets(16));
        setContent(content);
        loadDraft();
    }

    private void loadDraft() {
        try {
            var draft = shipper.loadDraft(project.projectReference());
            developer.setText(draft.developer());
            description.setText(draft.description());
            refreshCover();
        } catch (IOException error) {
            status.setText(error.getMessage());
        }
    }

    private void saveDraft() {
        try {
            shipper.saveDraft(
                    project.projectReference(),
                    new Shipper.Draft(developer.getText(), description.getText()));
            status.setText(context.text("ship.saved"));
        } catch (IOException error) {
            status.setText(error.getMessage());
        }
    }

    private void refreshCover() throws IOException {
        var state = shipper.coverStatus(project.projectReference());
        cover.setText(
                state.custom()
                        ? state.projectPath().toString()
                        : context.text("ship.coverDefault"));
        createCover.setDisable(state.custom());
    }

    private void createCover() {
        try {
            shipper.createCover(project.projectReference());
            refreshCover();
            status.setText(context.text("ship.coverCreated"));
        } catch (IOException error) {
            status.setText(error.getMessage());
        }
    }

    private void publish() {
        if (developer.getText().isBlank() || description.getText().isBlank()) {
            status.setText(context.text("ship.fieldsRequired"));
            return;
        }
        var details = new Shipper.CollectionDetails(developer.getText(), description.getText());
        var originalSetup = currentSetup.get();
        publish.setDisable(true);
        status.setText(context.text("ship.building"));
        try {
            ShipPublication.start(
                            shipper,
                            project.projectReference(),
                            originalSetup,
                            resolveSetup,
                            executor,
                            details,
                            context.text("ship.buildFailed"))
                    .whenComplete((path, failure) ->
                            Platform.runLater(() -> {
                                Throwable cause =
                                        failure != null && failure.getCause() != null
                                                ? failure.getCause()
                                                : failure;
                                finish(
                                        cause == null
                                                ? path.toString()
                                                : cause instanceof Shipper.InvalidCoverException
                                                        ? context.text("ship.coverInvalid")
                                                        : cause.getMessage());
                            }));
        } catch (RuntimeException error) {
            finish(error.getMessage());
        }
    }

    private void finish(String message) {
        status.setText(message == null ? context.text("ship.buildFailed") : message);
        publish.setDisable(false);
    }
}
