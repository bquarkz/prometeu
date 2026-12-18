package p.studio.ui.javafx.window;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.*;
import p.studio.api.project.*;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.shell.MinimalShell;

/** Five persistent input pages. Domain creation runs on the operation executor. */
final class NewProjectWizard2 {
    private final Stage stage = new Stage();
    private final AppearanceContext context;
    private final Executor executor;
    private final Function<ProjectCreationRequest, ProjectReference> create;
    private final BiConsumer<ProjectReference, Boolean> completed;
    private final StudioTextField name = new StudioTextField(),
            location = new StudioTextField(),
            runtime = new StudioTextField(),
            identityPhrase = new StudioTextField();
    private final StudioSelect<ProjectLanguageTemplate> language;
    private final StudioSelect<ProjectLanguageTemplate.StdlibOption> stdlib;
    private final StudioSelect<String> source;
    private final StudioSelect<Integer> indentation;
    private final Label heading = new Label(),
            description = new Label(),
            summary = new Label(),
            feedback = new Label();
    private final VBox body = new VBox(14);
    private final List<Node> pages;
    private final Button back, next, finish, cancel;
    private final CompletableFuture<Void> dismissed = new CompletableFuture<>();
    private int step;
    private boolean busy, closeRequested;
    private String feedbackKey;
    private Object[] feedbackArguments = new Object[0];

    NewProjectWizard2(
            Window owner,
            AppearanceContext context,
            Path projectsRoot,
            List<ProjectLanguageTemplate> templates,
            String defaultLanguage,
            Executor executor,
            Function<ProjectCreationRequest, ProjectReference> create,
            BiConsumer<ProjectReference, Boolean> completed) {
        this.context = context;
        this.executor = executor;
        this.create = create;
        this.completed = completed;
        stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);
        identityPhrase.setId("wizard-identity-phrase");
        name.setId("wizard-name");
        location.setId("wizard-location");
        runtime.setId("wizard-runtime");
        location.setText(projectsRoot.toString());
        language =
                new StudioSelect<>(context, "wizard.language", ProjectLanguageTemplate::languageId);
        language.setId("wizard-language");
        language.getItems().setAll(templates);
        stdlib =
                new StudioSelect<>(
                        context,
                        "wizard.stdlib",
                        option ->
                                context.text(
                                        "wizard.stdlibOption",
                                        option.version(),
                                        context.text(
                                                "wizard.stability." + option.stability().name())));
        stdlib.setId("wizard-stdlib");
        source = new StudioSelect<>(context, "wizard.source", Function.identity());
        source.setId("wizard-source");
        indentation = new StudioSelect<>(context, "wizard.indentation", String::valueOf, 2, 4, 8);
        indentation.setValue(4);
        indentation.setId("wizard-indentation");
        language.setOnAction(e -> applyLanguage());
        language.setValue(
                templates.stream()
                        .filter(t -> t.languageId().equals(defaultLanguage))
                        .findFirst()
                        .orElse(templates.isEmpty() ? null : templates.getFirst()));
        applyLanguage();
        summary.setWrapText(true);
        summary.setId("wizard-summary");
        pages =
                List.of(
                        new VBox(
                                14,
                                MinimalShell.labeled(context, "wizard.name", name),
                                MinimalShell.labeled(
                                        context, "wizard.identityPhrase", identityPhrase)),
                        new VBox(
                                14,
                                MinimalShell.labeled(context, "wizard.language", language),
                                MinimalShell.labeled(context, "wizard.stdlib", stdlib),
                                MinimalShell.labeled(context, "wizard.source", source)),
                        new VBox(
                                14,
                                MinimalShell.labeled(context, "wizard.indentation", indentation),
                                browseRow(runtime, "wizard.runtime")),
                        browseRow(location, "wizard.location"),
                        summary);
        back =
                button(
                        "wizard.back",
                        "wizard-back",
                        () -> {
                            if (step > 0) {
                                step--;
                                render();
                            }
                        });
        next =
                button(
                        "wizard.next",
                        "wizard-next",
                        () -> {
                            if (valid(step)) {
                                step++;
                                render();
                            }
                        });
        finish = button("wizard.create", "wizard-create", this::finish);
        cancel = button("wizard.cancel", "wizard-cancel", this::requestClose);
        next.setDefaultButton(true);
        cancel.setCancelButton(true);
        heading.getStyleClass().add("studio-title");
        heading.setWrapText(true);
        description.setWrapText(true);
        feedback.setWrapText(true);
        feedback.setId("wizard-feedback");
        feedback.getStyleClass().add("project-error");
        FlowPane actions = new FlowPane(12, 10, back, next, finish, cancel);
        VBox content = new VBox(18, heading, description, body, feedback, actions);
        content.setPadding(new Insets(24));
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        context.attach(scroll);
        stage.setScene(new Scene(scroll, 760, 600));
        stage.setMinWidth(580);
        stage.setMinHeight(400);
        stage.setOnCloseRequest(e -> {
            e.consume();
            requestClose();
        });
        stage.setOnHidden(e -> {
            context.close();
            dismissed.complete(null);
        });
        context.observe(this::strings);
        render();
    }

    void show() {
        stage.show();
        stage.centerOnScreen();
        stage.toFront();
        name.requestFocus();
    }

    CompletionStage<Void> dismissed() {
        return dismissed;
    }

    CompletionStage<Void> requestClose() {
        closeRequested = true;
        if (!busy) stage.hide();
        return dismissed;
    }

    private Button button(String key, String id, Runnable action) {
        Button result = new StudioButton(context, key, false);
        result.setId(id);
        result.setOnAction(e -> action.run());
        return result;
    }

    private Node browseRow(StudioTextField field, String label) {
        Button browse =
                button(
                        "play.browse",
                        field.getId() + "-browse",
                        () -> {
                            DirectoryChooser chooser = new DirectoryChooser();
                            chooser.setTitle(context.text(label));
                            var selected = chooser.showDialog(stage);
                            if (selected != null) field.setText(selected.getAbsolutePath());
                        });
        HBox row = new HBox(12, field, browse);
        HBox.setHgrow(field, Priority.ALWAYS);
        return MinimalShell.labeled(context, label, row);
    }

    private void applyLanguage() {
        var template = language.getValue();
        stdlib.getItems().setAll(template == null ? List.of() : template.stdlibOptions());
        source.getItems().setAll(template == null ? List.of() : template.sourceRoots());
        stdlib.setValue(template == null ? null : template.defaultStdlib());
        source.setValue(template == null ? null : template.defaultSourceRoot());
    }

    private void render() {
        body.getChildren().setAll(pages.get(step));
        feedbackKey = null;
        feedback.setText("");
        back.setDisable(step == 0 || busy);
        next.setVisible(step < 4);
        next.setManaged(step < 4);
        finish.setVisible(step == 4);
        finish.setManaged(step == 4);
        finish.setDefaultButton(step == 4);
        next.setDefaultButton(step < 4);
        strings();
    }

    private void strings() {
        stage.setTitle(context.text("projects.new"));
        heading.setText(context.text("wizard.step." + step));
        description.setText(context.text("wizard.description." + step));
        if (feedbackKey != null) feedback.setText(context.text(feedbackKey, feedbackArguments));
        if (step == 4)
            summary.setText(
                    context.text(
                            "wizard.summary",
                            name.getText().trim(),
                            language.getValue().languageId(),
                            stdlib.getValue().version(),
                            source.getValue(),
                            indentation.getValue(),
                            runtime.getText().isBlank() ? "—" : runtime.getText().trim(),
                            location.getText().trim()));
    }

    private boolean valid(int page) {
        String key = null;
        if (page == 0 && name.getText().isBlank()) key = "wizard.name.required";
        if (page == 1
                && (language.getValue() == null
                        || stdlib.getValue() == null
                        || source.getValue() == null)) key = "wizard.language.required";
        if (page == 2 && (indentation.getValue() == null || indentation.getValue() <= 0))
            key = "wizard.indentation.required";
        if (page == 3) {
            if (location.getText().isBlank()) key = "wizard.location.required";
            else
                try {
                    Path.of(location.getText().trim());
                } catch (RuntimeException error) {
                    key = "wizard.location.required";
                }
        }
        if (key != null) {
            showFeedback(key);
            return false;
        }
        return true;
    }

    private void showFeedback(String key, Object... arguments) {
        feedbackKey = key;
        feedbackArguments = arguments.clone();
        feedback.setText(context.text(key, arguments));
    }

    private void finish() {
        for (int page = 0; page < 4; page++) if (!valid(page)) return;
        var request =
                new ProjectCreationRequest(
                        name.getText().trim(),
                        Path.of(location.getText().trim()),
                        language.getValue().languageId(),
                        stdlib.getValue().version(),
                        ProjectTarget.Game,
                        source.getValue(),
                        indentation.getValue(),
                        runtime.getText().isBlank() ? null : runtime.getText().trim(),
                        identityPhrase.getText());
        busy = true;
        body.setDisable(true);
        back.setDisable(true);
        finish.setDisable(true);
        cancel.setDisable(true);
        showFeedback("wizard.creating");
        try {
            CompletableFuture.supplyAsync(() -> create.apply(request), executor)
                    .whenComplete((project, failure) ->
                            Platform.runLater(() -> {
                                busy = false;
                                if (failure == null) {
                                    stage.hide();
                                    completed.accept(project, !closeRequested);
                                } else {
                                    body.setDisable(false);
                                    finish.setDisable(false);
                                    back.setDisable(false);
                                    cancel.setDisable(false);
                                    showFeedback(
                                            "wizard.failed",
                                            location.getText().trim(),
                                            ProjectOpening.unwrap(failure).getMessage());
                                    if (closeRequested) stage.hide();
                                }
                            }));
        } catch (RuntimeException failure) {
            busy = false;
            body.setDisable(false);
            finish.setDisable(false);
            back.setDisable(false);
            cancel.setDisable(false);
            showFeedback("wizard.failed", location.getText().trim(), failure.getMessage());
        }
    }
}
