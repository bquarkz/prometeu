package p.studio.ui.javafx.code;

import javafx.animation.PauseTransition;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.components.StudioSelect;
import p.studio.ui.javafx.components.StudioText;

/** Controlled presentation states for the independent component gallery. */
public final class CodeWorkspacePreview extends VBox {
    private enum Scenario {
        EMPTY("empty", CodeWorkspace.State.EMPTY),
        LOADING("loading", CodeWorkspace.State.LOADING),
        ERROR("error", CodeWorkspace.State.ERROR),
        UNAVAILABLE("unavailable", CodeWorkspace.State.UNAVAILABLE),
        DOCUMENTS("documents", CodeWorkspace.State.EMPTY);

        final String key;
        final CodeWorkspace.State state;

        Scenario(String key, CodeWorkspace.State state) {
            this.key = key;
            this.state = state;
        }
    }

    public CodeWorkspacePreview(AppearanceContext appearance) {
        setId("code-preview");
        getStyleClass().add("code-preview");
        setMinWidth(0);

        var ownerFeedback = new Label();
        ownerFeedback.setId("code-preview-owner");
        ownerFeedback.setWrapText(true);
        var owner = new SimpleObjectProperty<CodeDependencies.Entry>();
        var ownerText =
                Bindings.createStringBinding(
                        () -> {
                            var entry = owner.get();
                            return entry == null
                                    ? ""
                                    : appearance.text(
                                            "code.preview.owner", entry.name(), entry.origin());
                        },
                        owner,
                        appearance.settingsProperty());
        ownerFeedback.textProperty().bind(ownerText);
        ownerFeedback.managedProperty().bind(ownerFeedback.textProperty().isNotEmpty());
        appearance.onClose(() -> {
            ownerFeedback.textProperty().unbind();
            ownerFeedback.managedProperty().unbind();
            ownerText.dispose();
        });
        var workspace = new CodeWorkspace(appearance, owner::set);
        workspace.setPrefHeight(480);
        var documents = CodePreviewData.documents();
        var operation = new PauseTransition(Duration.seconds(3));
        operation.setOnFinished(event ->
                workspace.showDependencyOperation(
                        CodeDependencies.Operation.FAILED, "Lantern FX", null));
        appearance.onClose(() -> {
            operation.stop();
            operation.setOnFinished(null);
        });
        var rebuild = new Button();
        rebuild.setId("code-preview-rebuild");
        rebuild.getStyleClass().add("code-action");
        appearance.bindText(rebuild, "code.preview.rebuild");
        rebuild.setOnAction(event -> {
            workspace.showDependencyOperation(
                    CodeDependencies.Operation.RUNNING,
                    "Lantern FX",
                    () -> {
                        operation.stop();
                        workspace.showDependencyOperation(
                                CodeDependencies.Operation.CANCELLED, "Lantern FX", null);
                    });
            operation.playFromStart();
        });

        var states =
                new StudioSelect<>(
                        appearance,
                        "code.preview.state",
                        state -> appearance.text("code.preview." + state.key),
                        Scenario.values());
        states.setId("code-preview-state");
        states.setValue(Scenario.EMPTY);
        workspace.addPreviewDependencyAction(rebuild);
        Runnable showNavigation =
                () ->
                        workspace.showNavigation(
                                CodePreviewData.sources(appearance, documents),
                                CodePreviewData.dependencies(appearance, documents));
        ChangeListener<Scenario> scenarioChanged =
                (observable, before, state) -> {
                    if (state == null) {
                        return;
                    }
                    operation.stop();
                    workspace.showDependencyOperation(CodeDependencies.Operation.IDLE, null, null);
                    owner.set(null);
                    workspace.showNotices(state.state);
                    if (state == Scenario.DOCUMENTS) {
                        showNavigation.run();
                        documents.forEach(workspace::openDocument);
                        workspace.openDocument(documents.getFirst());
                    }
                };
        states.valueProperty().addListener(scenarioChanged);
        appearance.onClose(() -> {
            states.valueProperty().removeListener(scenarioChanged);
            rebuild.setOnAction(null);
        });
        ChangeListener<PresentationSettings> languageChanged =
                (observable, before, after) -> {
                    if (before.language() != after.language()
                            && states.getValue() == Scenario.DOCUMENTS) {
                        showNavigation.run();
                    }
                };
        appearance.settingsProperty().addListener(languageChanged);
        appearance.onClose(() -> appearance.settingsProperty().removeListener(languageChanged));
        workspace.showNotices(states.getValue().state);
        var controls =
                new FlowPane(new StudioText(appearance, "code.preview.title").title(), states);
        controls.setAlignment(Pos.CENTER_LEFT);
        controls.getStyleClass().add("code-preview-controls");
        VBox.setVgrow(workspace, Priority.ALWAYS);
        getChildren().addAll(controls, ownerFeedback, workspace);
    }
}
