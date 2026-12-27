package p.studio.ui.javafx.window;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.CompletionException;
import java.util.function.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.control.ColorPicker;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.*;
import p.studio.api.ai.*;
import p.studio.api.appearance.AppearanceLibrary;
import p.studio.api.preferences.AgentSettingsStore;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.shell.MinimalShell;

/**
 * Separate scopes, draft form state and asynchronous Apply. No filesystem orchestration in the UI.
 */
final class SettingsDialogs {
    record ProjectSettings(ProjectLocalStudioSetup setup, boolean disposable) {}

    private SettingsDialogs() {}

    static Stage preferences(
            Stage owner,
            WindowResources resources,
            AppearanceContext parent,
            String currentRuntime,
            boolean runtimeLocked,
            RuntimeSettingsStore store,
            Executor executor,
            Consumer<String> applied,
            Consumer<Boolean> working,
            AcpSettings currentAgent,
            AgentSettingsStore agentSettings,
            AgentConnection connection,
            Consumer<AcpSettings> agentApplied) {
        var context = resources.draft(parent);
        var dialog = new Form(owner, context, "preferences.title", executor, working);
        var theme =
                new StudioSelect<Theme>(
                        context,
                        "theme.label",
                        v -> v.isInstalled() ? v.labelKey() : context.text(v.labelKey()),
                        Theme.values());
        theme.setId("theme-select");
        theme.connect(
                () -> context.settings().theme(),
                v -> context.update(context.settings().withTheme(v)));
        var language =
                new StudioSelect<StudioLanguage>(
                        context, "language.label", StudioLanguage::label, StudioLanguage.values());
        language.setId("language-select");
        language.connect(
                () -> context.settings().language(),
                v -> context.update(context.settings().withLanguage(v)));
        var font =
                new StudioSelect<Typeface>(
                        context, "font.label", Typeface::family, Typeface.values());
        font.setId("typeface-select");
        font.connect(
                () -> context.settings().typeface(),
                v -> context.update(context.settings().withTypeface(v)));
        var scale =
                new StudioSelect<Double>(
                        context,
                        "scale.preferences.label",
                        value -> textSize(context, value),
                        1.0,
                        1.25,
                        1.5);
        var savedScale = context.settings().scale();
        if (!scale.getItems().contains(savedScale)) {
            scale.getItems().add(savedScale);
        }
        scale.setId("scale-select");
        scale.connect(
                () -> context.settings().scale(),
                value -> context.update(context.settings().withScale(value)));
        var editorFont =
                new StudioSelect<>(
                        context,
                        "editor.font.label",
                        EditorTypeface::family,
                        EditorTypeface.values());
        editorFont.setId("editor-typeface-select");
        editorFont.connect(
                () -> context.settings().editorTypeface(),
                value -> context.update(context.settings().withEditorTypeface(value)));
        var terminalFont =
                new StudioSelect<>(
                        context, "terminal.font.label", Typeface::family, Typeface.values());
        terminalFont.setId("terminal-typeface-select");
        terminalFont.connect(
                () -> context.settings().terminalTypeface(),
                value -> context.update(context.settings().withTerminalTypeface(value)));
        var debuggerFont =
                new StudioSelect<>(
                        context, "debugger.font.label", Typeface::family, Typeface.values());
        debuggerFont.setId("debugger-typeface-select");
        debuggerFont.connect(
                () -> context.settings().debuggerTypeface(),
                value -> context.update(context.settings().withDebuggerTypeface(value)));
        var importFont =
                importAppearance(
                        context,
                        dialog,
                        executor,
                        resources.appearanceLibrary(),
                        AppearanceLibrary.Kind.FONT,
                        "font");
        var importTheme =
                importAppearance(
                        context,
                        dialog,
                        executor,
                        resources.appearanceLibrary(),
                        AppearanceLibrary.Kind.THEME,
                        "theme");
        var icons =
                new StudioSelect<>(
                        context, "appearance.icons.label", IconSet::label, IconSet.values());
        icons.setId("icon-set-select");
        icons.connect(
                () -> context.settings().iconSet(),
                value -> context.update(context.settings().withIconSet(value)));
        var selectionColor = new ColorPicker();
        selectionColor.setId("scene-selection-color");
        context.observe(
                () -> selectionColor.setValue(Color.web(context.settings().sceneSelectionColor())));
        selectionColor.setOnAction(event -> {
            var color = selectionColor.getValue();
            if (color != null) {
                var value =
                        String.format(
                                "#%02X%02X%02X",
                                (int) Math.round(color.getRed() * 255),
                                (int) Math.round(color.getGreen() * 255),
                                (int) Math.round(color.getBlue() * 255));
                if (!value.equalsIgnoreCase(context.settings().sceneSelectionColor()))
                    context.update(context.settings().withSceneSelectionColor(value));
            }
        });
        var importIcons =
                importAppearance(
                        context,
                        dialog,
                        executor,
                        resources.appearanceLibrary(),
                        AppearanceLibrary.Kind.ICONS,
                        "icons");
        var editorSample =
                new TextArea("fn sample(value: int) -> bool {\n    return value != 0;\n}");
        editorSample.setId("editor-typeface-preview");
        editorSample.setEditable(false);
        editorSample.setPrefRowCount(3);
        context.observe(() -> {
            editorSample.setAccessibleText(context.text("editor.font.preview"));
            editorSample.setStyle("-fx-font-family: '" + context.editorFamily() + "';");
        });
        var runtime = new StudioTextField();
        runtime.setId("global-runtime-path");
        runtime.setText(currentRuntime);
        var runtimeRow = directory(context, dialog.stage, runtime);
        runtimeRow.setDisable(runtimeLocked);
        var appearancePage = dialog.section(context, "appearance", "preferences.appearance");
        appearancePage
                .getChildren()
                .addAll(
                        new StudioText(context, "preferences.appearance").title(),
                        MinimalShell.labeled(context, "theme.label", theme),
                        importTheme,
                        MinimalShell.labeled(context, "appearance.icons.label", icons),
                        MinimalShell.labeled(context, "sceneView.selectionColor", selectionColor),
                        importIcons,
                        MinimalShell.labeled(context, "language.label", language),
                        MinimalShell.labeled(context, "font.label", font),
                        importFont,
                        MinimalShell.labeled(context, "scale.preferences.label", scale));
        var editorPage = dialog.section(context, "editor", "preferences.editor");
        editorPage
                .getChildren()
                .addAll(
                        new StudioText(context, "preferences.editor").title(),
                        MinimalShell.labeled(context, "editor.font.label", editorFont),
                        editorSample,
                        MinimalShell.labeled(context, "terminal.font.label", terminalFont),
                        MinimalShell.labeled(context, "debugger.font.label", debuggerFont));
        var runtimePage = dialog.section(context, "runtime", "preferences.category.runtime");
        runtimePage
                .getChildren()
                .addAll(
                        new StudioText(context, "preferences.category.runtime").title(),
                        MinimalShell.labeled(context, "preferences.runtime", runtimeRow));
        var agentPage = dialog.section(context, "agent", "ai.settings.title");
        var agentForm =
                new AgentForm(
                        context,
                        dialog,
                        agentPage,
                        currentAgent,
                        agentSettings,
                        connection,
                        executor,
                        agentApplied);
        dialog.apply.setOnAction(e -> {
            String path = normalize(runtime.getText());
            var settings = context.settings();
            AcpSettings launch;
            try {
                launch = agentForm.value();
            } catch (RuntimeException failure) {
                dialog.feedback.setText(failure.getMessage());
                return;
            }
            dialog.submit(
                    () -> {
                        if (!runtimeLocked) store.save(path);
                        agentSettings.save(launch);
                    },
                    () -> {
                        parent.update(settings);
                        if (!runtimeLocked) applied.accept(path);
                        agentApplied.accept(launch);
                    });
        });
        dialog.stage.show();
        return dialog.stage;
    }

    private static Button importAppearance(
            AppearanceContext context,
            Form dialog,
            Executor executor,
            AppearanceLibrary library,
            AppearanceLibrary.Kind kind,
            String type) {
        String key = "appearance." + type;
        var button = button(context, key + ".import", "appearance-" + type + "-import", () -> {});
        button.setOnAction(event -> {
            var picker = new FileChooser();
            picker.setTitle(context.text(key + ".import"));
            picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("ZIP", "*.zip"));
            var selected = picker.showOpenDialog(dialog.stage);
            if (selected == null) return;
            button.setDisable(true);
            CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return library.importArchive(selected.toPath(), kind);
                                } catch (IOException failure) {
                                    throw new CompletionException(failure);
                                }
                            },
                            executor)
                    .whenComplete((imported, failure) ->
                            Platform.runLater(() -> {
                                button.setDisable(false);
                                if (!dialog.stage.isShowing()) return;
                                dialog.feedback.setText(
                                        failure == null
                                                ? context.text(key + ".imported", imported.name())
                                                : context.text(
                                                        key + ".importFailed",
                                                        ProjectOpening.unwrap(failure)
                                                                .getMessage()));
                            }));
        });
        return button;
    }

    private static String textSize(AppearanceContext context, double value) {
        if (value == 1.0) {
            return context.text("scale.preferences.small");
        }
        if (value == 1.25) {
            return context.text("scale.preferences.medium");
        }
        if (value == 1.5) {
            return context.text("scale.preferences.large");
        }
        return context.text("scale.preferences.custom", value);
    }

    static Stage project(
            Stage owner,
            WindowResources resources,
            AppearanceContext parent,
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            boolean discard,
            String globalRuntime,
            RuntimeSettingsStore store,
            BiConsumer<ProjectReference, ProjectLocalStudioSetup> saver,
            Executor executor,
            Consumer<ProjectSettings> applied,
            Consumer<Boolean> working,
            boolean savingSection) {
        var context = resources.child(parent);
        var dialog = new Form(owner, context, "project.settings.title", executor, working);
        var inherit = new CheckBox();
        inherit.setWrapText(true);
        inherit.setMaxWidth(Double.MAX_VALUE);
        context.bindText(inherit, "project.runtime.inherit");
        inherit.setId("runtime-inherit");
        inherit.setSelected(setup.prometeuRuntimePath() == null);
        var runtime = new StudioTextField();
        runtime.setId("runtime-path");
        runtime.setText(setup.prometeuRuntimePath());
        var runtimeRow = directory(context, dialog.stage, runtime);
        runtimeRow.disableProperty().bind(inherit.selectedProperty());
        var effective = new Label();
        effective.setWrapText(true);
        effective.setId("effective-runtime");
        Runnable update =
                () ->
                        effective.setText(
                                context.text(
                                        inherit.isSelected()
                                                ? "project.runtime.global"
                                                : "project.runtime.override",
                                        inherit.isSelected()
                                                ? (globalRuntime == null
                                                        ? context.text("settings.unset")
                                                        : globalRuntime)
                                                : runtime.getText()));
        inherit.selectedProperty().addListener((o, a, b) -> update.run());
        runtime.textProperty().addListener((o, a, b) -> update.run());
        context.observe(update);
        var save = new StudioTextField();
        save.setId("memcard-path");
        save.setText(setup.memcardPath());
        var disposable = new CheckBox();
        disposable.setWrapText(true);
        disposable.setMaxWidth(Double.MAX_VALUE);
        context.bindText(disposable, "play.disposable");
        disposable.setId("disposable-save");
        disposable.setSelected(discard);
        var saveRow =
                new HBox(
                        12,
                        save,
                        button(
                                context,
                                "play.browse",
                                "memcard-browse",
                                () -> {
                                    var picker = new FileChooser();
                                    var file = picker.showOpenDialog(dialog.stage);
                                    if (file != null) {
                                        save.setText(file.getAbsolutePath());
                                        disposable.setSelected(false);
                                    }
                                }));
        HBox.setHgrow(save, Priority.ALWAYS);
        saveRow.disableProperty().bind(disposable.selectedProperty());
        var executionPage = dialog.section(context, "execution", "project.execution");
        executionPage
                .getChildren()
                .addAll(
                        new StudioText(context, "project.execution").title(),
                        inherit,
                        MinimalShell.labeled(context, "play.runtime", runtimeRow),
                        effective);
        if (project.memcardSlots() != null) {
            var savingPage = dialog.section(context, "saving", "project.saving");
            savingPage
                    .getChildren()
                    .addAll(
                            new StudioText(context, "project.saving").title(),
                            MinimalShell.labeled(context, "play.memcard", saveRow),
                            disposable,
                            new StudioText(context, "project.disposable.temporary"));
        }
        dialog.apply.setOnAction(e -> {
            var value =
                    new ProjectLocalStudioSetup(
                            inherit.isSelected() ? null : normalize(runtime.getText()),
                            setup.editorIndentation(),
                            setup.agentIntegration(),
                            normalize(save.getText()));
            boolean temporary = project.memcardSlots() != null && disposable.isSelected();
            if (!inherit.isSelected() && value.prometeuRuntimePath() == null) {
                dialog.feedback.setText(context.text("play.runtime.required"));
                return;
            }
            dialog.submit(
                    () -> {
                        if (value.prometeuRuntimePath() != null)
                            store.validate(value.prometeuRuntimePath());
                        saver.accept(project, value);
                    },
                    () -> applied.accept(new ProjectSettings(value, temporary)));
        });
        dialog.stage.show();
        if (savingSection && project.memcardSlots() != null)
            Platform.runLater(() -> {
                dialog.selectSection("saving");
                save.requestFocus();
            });
        return dialog.stage;
    }

    private static final class AgentForm {
        private final TextField executable;
        private final TextArea arguments;

        AgentForm(
                AppearanceContext context,
                Form dialog,
                VBox page,
                AcpSettings initial,
                AgentSettingsStore settings,
                AgentConnection connection,
                Executor executor,
                Consumer<AcpSettings> applied) {
            var agent = new StudioText(context, "ai.agent.codex");
            agent.setId("ai-agent");
            var authentication = new StudioText(context, "ai.auth.chatgpt");
            authentication.setId("ai-authentication");
            executable = new StudioTextField();
            executable.setId("ai-executable");
            executable.setText(initial.executable());
            arguments = new TextArea(String.join("\n", initial.arguments()));
            arguments.setId("ai-arguments");
            arguments.setPrefRowCount(3);
            arguments.setWrapText(true);
            var status = new Label();
            status.setId("ai-settings-status");
            status.setWrapText(true);
            var connect = button(context, "ai.connect", "ai-connect", () -> {});
            var login = button(context, "ai.auth.login", "ai-login", () -> {});
            Runnable refresh =
                    () -> {
                        var state = connection.status();
                        status.setText(
                                !connection.available()
                                        ? context.text("ai.openProject")
                                        : context.text("ai.connection." + state.state().name())
                                                + (state.detail().isBlank()
                                                        ? ""
                                                        : " · " + state.detail()));
                        boolean editable =
                                state.state() == AgentConnection.State.DISCONNECTED
                                        || state.state() == AgentConnection.State.FAILED;
                        connect.setDisable(!connection.available() || !editable);
                        login.setDisable(
                                !connection.available()
                                        || state.state() != AgentConnection.State.CONNECTED);
                    };
            var observation =
                    connection.observe(value ->
                            Platform.runLater(() -> {
                                if (dialog.stage.isShowing()) refresh.run();
                            }));
            context.onClose(() -> {
                try {
                    observation.close();
                } catch (Exception ignored) {
                }
            });
            context.observe(refresh);
            connect.setOnAction(e -> {
                AcpSettings launch;
                try {
                    launch = value();
                } catch (RuntimeException failure) {
                    dialog.feedback.setText(failure.getMessage());
                    return;
                }
                connect.setDisable(true);
                dialog.apply.setDisable(true);
                CompletableFuture.runAsync(() -> settings.save(launch), executor)
                        .whenComplete((v, f) ->
                                Platform.runLater(() -> {
                                    dialog.apply.setDisable(false);
                                    if (f != null) {
                                        dialog.feedback.setText(
                                                ProjectOpening.unwrap(f).getMessage());
                                        refresh.run();
                                        return;
                                    }
                                    applied.accept(launch);
                                    connection
                                            .connect(launch)
                                            .whenComplete((ignored, failure) ->
                                                    Platform.runLater(() -> {
                                                        if (dialog.stage.isShowing()) {
                                                            if (failure != null)
                                                                dialog.feedback.setText(
                                                                        ProjectOpening.unwrap(
                                                                                        failure)
                                                                                .getMessage());
                                                            refresh.run();
                                                        }
                                                    }));
                                }));
            });
            login.setOnAction(e ->
                    connection
                            .login()
                            .whenComplete((v, f) ->
                                    Platform.runLater(() -> {
                                        if (dialog.stage.isShowing()) {
                                            if (f != null)
                                                dialog.feedback.setText(
                                                        ProjectOpening.unwrap(f).getMessage());
                                            refresh.run();
                                        }
                                    })));
            page.getChildren()
                    .addAll(
                            new StudioText(context, "ai.settings.title").title(),
                            MinimalShell.labeled(context, "ai.settings.agent", agent),
                            MinimalShell.labeled(
                                    context, "ai.settings.authentication", authentication),
                            MinimalShell.labeled(context, "ai.executable", executable),
                            MinimalShell.labeled(context, "ai.arguments", arguments),
                            new StudioText(context, "ai.launch.help"),
                            new StudioText(context, "ai.global.help"),
                            new HBox(12, connect, login),
                            status);
        }

        AcpSettings value() {
            return new AcpSettings(
                    executable.getText(),
                    arguments.getText().isEmpty()
                            ? List.of()
                            : arguments.getText().lines().toList());
        }
    }

    private static String normalize(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static HBox directory(AppearanceContext context, Stage owner, TextField path) {
        var row =
                new HBox(
                        12,
                        path,
                        button(
                                context,
                                "play.browse",
                                path.getId() + "-browse",
                                () -> {
                                    var picker = new DirectoryChooser();
                                    var file = picker.showDialog(owner);
                                    if (file != null) path.setText(file.getAbsolutePath());
                                }));
        HBox.setHgrow(path, Priority.ALWAYS);
        return row;
    }

    private static Button button(
            AppearanceContext context, String key, String id, Runnable action) {
        var button = new StudioButton(context, key, false);
        button.setId(id);
        button.setOnAction(e -> action.run());
        return button;
    }

    private static final class Form {
        final Stage stage = new Stage();
        final VBox fields = new VBox(12);
        final Label feedback = new Label();
        final Button apply;
        final ScrollPane page = new ScrollPane(fields);
        final BorderPane root = new BorderPane();
        private final VBox navigation = new VBox(4);
        private final ToggleGroup sections = new ToggleGroup();
        private final Map<String, ToggleButton> sectionButtons = new LinkedHashMap<>();
        private final Executor executor;
        private final Consumer<Boolean> working;
        private boolean busy;

        Form(
                Stage owner,
                AppearanceContext context,
                String title,
                Executor executor,
                Consumer<Boolean> working) {
            this.executor = executor;
            this.working = working;
            stage.initOwner(owner);
            stage.initModality(Modality.WINDOW_MODAL);
            context.observe(() -> stage.setTitle(context.text(title)));
            fields.setPadding(new Insets(20));
            page.setFitToWidth(true);
            page.setMinWidth(0);
            feedback.setWrapText(true);
            feedback.setId("settings-feedback");
            apply = button(context, "settings.apply", "settings-apply", () -> {});
            apply.setDefaultButton(true);
            var cancel = button(context, "settings.cancel", "settings-cancel", stage::close);
            cancel.setCancelButton(true);
            var actions = new HBox(12, cancel, apply);
            actions.setAlignment(Pos.CENTER_RIGHT);
            var bottom = new VBox(12, feedback, actions);
            bottom.setPadding(new Insets(16, 20, 20, 20));
            root.setCenter(page);
            root.setBottom(bottom);
            context.attach(root);
            root.setId("settings-dialog");
            var screen =
                    Screen.getScreensForRectangle(
                                    owner.getX(),
                                    owner.getY(),
                                    Math.max(1, owner.getWidth()),
                                    Math.max(1, owner.getHeight()))
                            .stream()
                            .findFirst()
                            .orElse(Screen.getPrimary())
                            .getVisualBounds();
            stage.setScene(
                    new Scene(
                            root,
                            Math.min(680, screen.getWidth() * .9),
                            Math.min(660, screen.getHeight() * .85)));
            stage.setOnCloseRequest(e -> {
                if (busy) e.consume();
            });
            stage.setOnHidden(e -> context.close());
        }

        VBox section(AppearanceContext context, String id, String labelKey) {
            if (sectionButtons.isEmpty()) {
                navigation.setId("settings-navigation");
                navigation.getStyleClass().add("settings-navigation");
                navigation.setPrefWidth(168);
                navigation.setMinWidth(130);
                navigation.disableProperty().bind(fields.disableProperty());
                root.setLeft(navigation);
            }
            var content = new VBox(12);
            content.setId("settings-page-" + id);
            var choice = new ToggleButton();
            choice.setId("settings-category-" + id);
            choice.getStyleClass().add("settings-category");
            choice.setMaxWidth(Double.MAX_VALUE);
            choice.setWrapText(true);
            choice.setAlignment(Pos.CENTER_LEFT);
            choice.setToggleGroup(sections);
            context.bindText(choice, labelKey);
            content.visibleProperty().bind(choice.selectedProperty());
            content.managedProperty().bind(choice.selectedProperty());
            choice.setOnAction(event -> {
                if (!choice.isSelected()) choice.setSelected(true);
                page.setVvalue(0);
            });
            sectionButtons.put(id, choice);
            navigation.getChildren().add(choice);
            fields.getChildren().add(content);
            if (sections.getSelectedToggle() == null) choice.setSelected(true);
            return content;
        }

        void selectSection(String id) {
            var choice = sectionButtons.get(id);
            if (choice != null) {
                choice.setSelected(true);
                page.setVvalue(0);
            }
        }

        void submit(Runnable io, Runnable applied) {
            if (busy) return;
            busy = true;
            working.accept(true);
            apply.setDisable(true);
            fields.setDisable(true);
            feedback.setText("");
            try {
                CompletableFuture.runAsync(io, executor)
                        .whenComplete((v, f) ->
                                Platform.runLater(() -> {
                                    busy = false;
                                    apply.setDisable(false);
                                    fields.setDisable(false);
                                    if (f == null) {
                                        applied.run();
                                        stage.close();
                                    } else feedback.setText(ProjectOpening.unwrap(f).getMessage());
                                    working.accept(false);
                                }));
            } catch (RuntimeException failure) {
                busy = false;
                apply.setDisable(false);
                fields.setDisable(false);
                feedback.setText(failure.getMessage());
                working.accept(false);
            }
        }
    }
}
