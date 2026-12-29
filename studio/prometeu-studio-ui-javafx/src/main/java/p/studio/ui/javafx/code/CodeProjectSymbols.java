package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightScope;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.ProjectSymbol;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeProjectSymbols implements AutoCloseable {
    enum Scope {
        PROJECT,
        DEPENDENCIES,
        SDK,
        ALL
    }

    record Entry(ProjectSymbol symbol, ProjectHighlightSource source, DefinitionTarget target) {}

    record Result(ProjectHighlightView view, List<Entry> entries, String status) {}

    private final CodeNavigation navigation;
    private final ReadOnlyBooleanWrapper available = new ReadOnlyBooleanWrapper();
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private Executor executor;
    private ProjectHighlightContext context;
    private AutoCloseable observation;
    private Picker picker;
    private long generation;
    private boolean visible;

    CodeProjectSymbols(CodeNavigation navigation) {
        this.navigation = navigation;
    }

    ReadOnlyBooleanProperty availableProperty() {
        return available.getReadOnlyProperty();
    }

    void catalog(LanguageCatalog next) {
        catalog = next;
        closePicker();
    }

    void configure(Executor next) {
        executor = next;
        closePicker();
        updateAvailability();
    }

    void visible(boolean next) {
        if (visible == next) return;
        visible = next;
        if (!visible) closePicker();
        updateAvailability();
    }

    void context(ProjectHighlightContext next) {
        if (context == next) return;
        closePicker();
        closeObservation();
        context = next;
        if (next != null) {
            observation =
                    next.observe(() ->
                            Platform.runLater(() -> {
                                if (context == next && picker != null) picker.sourcesChanged(next);
                            }));
        }
        updateAvailability();
    }

    private void updateAvailability() {
        available.set(visible && context != null && executor != null);
    }

    void open(Window owner, Supplier<AppearanceContext> dialogs) {
        if (!available.get() || owner == null || dialogs == null || picker != null) return;
        navigation.cancel();
        generation++;
        var next = new Picker(owner, dialogs.get());
        picker = next;
        next.dialog.show();
        next.query.requestFocus();
        next.refresh();
    }

    void openBehaviour(String module, String type, Consumer<String> notice) {
        closePicker();
        var bridge = context;
        var worker = executor;
        if (bridge == null || worker == null || !visible) {
            notice.accept("code.navigation.unsupported");
            return;
        }
        long intent = ++generation;
        var providers = catalog;
        notice.accept(null);
        try {
            CompletableFuture.supplyAsync(
                            () -> search(bridge, providers, Scope.ALL, type, () -> false), worker)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (context != bridge || !visible || generation != intent) return;
                                if (failure != null || result == null) {
                                    notice.accept("code.navigation.failed");
                                    return;
                                }
                                if (result.view() == null || !bridge.isCurrent(result.view())) {
                                    notice.accept("code.navigation.stale");
                                    return;
                                }
                                var entry = behaviourDeclaration(result.entries(), module, type);
                                if (entry == null) {
                                    notice.accept("code.navigation.unsupported");
                                    return;
                                }
                                navigation.visitProjectSymbol(
                                        entry.target(),
                                        entry.source(),
                                        bridge,
                                        result.view(),
                                        () -> context == bridge && visible && generation == intent);
                            }));
        } catch (RejectedExecutionException failure) {
            notice.accept("code.navigation.failed");
        }
    }

    static Entry behaviourDeclaration(List<Entry> entries, String module, String type) {
        var matches =
                entries.stream()
                        .filter(entry -> entry.symbol().name().equals(type))
                        .filter(entry -> entry.symbol().kind().equalsIgnoreCase("STRUCT"))
                        .filter(entry -> entry.symbol().containerName().isEmpty())
                        .filter(entry ->
                                entry.source().role()
                                        == p.studio.api.session.ProjectHighlightSourceRole.SOURCE)
                        .filter(entry ->
                                module.equals(
                                        "@"
                                                + entry.source().moduleProject()
                                                + ":"
                                                + String.join("/", entry.source().modulePath())))
                        .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private final class Picker {
        final Dialog<Entry> dialog = new Dialog<>();
        final TextField query = new TextField();
        final ComboBox<Scope> scope = new ComboBox<>();
        final ListView<Entry> choices = new ListView<>();
        final Label status = new Label();
        final PauseTransition debounce = new PauseTransition(Duration.millis(150));
        final CodeSourceObservation sourceObservation =
                new CodeSourceObservation(Platform::runLater);
        AtomicBoolean cancelled = new AtomicBoolean(true);
        Result result;
        boolean searching;
        boolean observedChange;

        Picker(Window owner, AppearanceContext appearance) {
            dialog.initOwner(owner);
            dialog.setTitle(appearance.text("code.structure.projectSymbols"));
            var pane = dialog.getDialogPane();
            appearance.attach(pane);
            pane.setId("code-project-symbols-dialog");
            query.setId("code-project-symbols-query");
            query.setPromptText(appearance.text("code.symbols.query"));
            query.setAccessibleText(appearance.text("code.symbols.query"));
            scope.setId("code-project-symbols-scope");
            scope.setAccessibleText(appearance.text("code.projectSymbols.scope"));
            scope.getItems().setAll(Scope.values());
            scope.setCellFactory(_ -> scopeCell(appearance));
            scope.setButtonCell(scopeCell(appearance));
            scope.setValue(Scope.PROJECT);
            choices.setId("code-project-symbols-results");
            choices.setAccessibleText(dialog.getTitle());
            choices.getStyleClass().addAll("code-navigation", "code-project-symbols-list");
            choices.setPrefSize(650, 330);
            choices.setCellFactory(_ ->
                    new ListCell<>() {
                        @Override
                        protected void updateItem(Entry entry, boolean empty) {
                            super.updateItem(entry, empty);
                            setGraphic(empty || entry == null ? null : symbolGraphic(entry));
                        }
                    });
            pane.setContent(new VBox(8, new HBox(8, query, scope), status, choices));
            var visit = new ButtonType(appearance.text("code.symbols.open"), ButtonData.OK_DONE);
            pane.getButtonTypes().setAll(visit, ButtonType.CANCEL);
            var button = (Button) pane.lookupButton(visit);
            button.disableProperty()
                    .bind(choices.getSelectionModel().selectedItemProperty().isNull());
            dialog.setResultConverter(
                    type -> type == visit ? choices.getSelectionModel().getSelectedItem() : null);
            query.textProperty().addListener((_, _, _) -> refresh());
            scope.valueProperty().addListener((_, _, _) -> refresh());
            query.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.DOWN && !choices.getItems().isEmpty()) {
                    choices.requestFocus();
                    event.consume();
                }
            });
            query.setOnAction(_ -> {
                if (!button.isDisabled()) button.fire();
            });
            choices.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !button.isDisabled()) button.fire();
            });
            debounce.setOnFinished(_ -> start(appearance));
            dialog.setOnHidden(_ -> {
                sourceObservation.close();
                debounce.stop();
                cancelled.set(true);
                button.disableProperty().unbind();
                appearance.close();
                if (picker != this) return;
                picker = null;
                var entry = dialog.getResult();
                var bridge = context;
                var captured = result;
                if (entry == null
                        || bridge == null
                        || captured == null
                        || !captured.entries().contains(entry)) return;
                long intent = generation;
                navigation.visitProjectSymbol(
                        entry.target(),
                        entry.source(),
                        bridge,
                        captured.view(),
                        () -> context == bridge && visible && generation == intent);
            });
            appearance.observe(this::refresh);
        }

        void sourcesChanged(ProjectHighlightContext bridge) {
            if (searching) observedChange = true;
            else if (result == null || result.view() == null || !bridge.isCurrent(result.view()))
                refresh();
        }

        void refresh() {
            if (picker != this) return;
            sourceObservation.close();
            cancelled.set(true);
            result = null;
            searching = false;
            observedChange = false;
            choices.getItems().clear();
            status.setText("");
            debounce.playFromStart();
        }

        void start(AppearanceContext appearance) {
            var bridge = context;
            if (bridge == null || picker != this) return;
            var token = new AtomicBoolean();
            cancelled = token;
            searching = true;
            var filter = scope.getValue();
            String text = query.getText();
            var providers = catalog;
            status.setText(appearance.text("code.symbols.pending"));
            status.setVisible(true);
            status.setManaged(true);
            try {
                CompletableFuture.supplyAsync(
                                () -> search(bridge, providers, filter, text, token::get), executor)
                        .whenComplete((outcome, failure) ->
                                Platform.runLater(() -> {
                                    if (token.get() || picker != this || bridge != context) return;
                                    searching = false;
                                    boolean stale =
                                            outcome != null
                                                    && (outcome.view() == null
                                                            || !bridge.isCurrent(outcome.view()));
                                    if ((stale || outcome == null) && observedChange) {
                                        refresh();
                                        return;
                                    }
                                    if (failure != null) showStatus(appearance, "failed");
                                    else if (outcome == null) showStatus(appearance, "unavailable");
                                    else if (stale) showStatus(appearance, "stale");
                                    else {
                                        result = outcome;
                                        sourceObservation.watch(
                                                invalidated ->
                                                        bridge.observeDependencySources(
                                                                outcome.view(), invalidated),
                                                this::refresh);
                                        choices.getItems().setAll(outcome.entries());
                                        choices.getSelectionModel().selectFirst();
                                        showStatus(appearance, outcome.status());
                                    }
                                }));
            } catch (RejectedExecutionException stopped) {
                searching = false;
                showStatus(appearance, "unavailable");
            }
        }

        void showStatus(AppearanceContext appearance, String key) {
            status.setText(key.isEmpty() ? "" : appearance.text("code.projectSymbols." + key));
            status.setManaged(!key.isEmpty());
            status.setVisible(!key.isEmpty());
        }
    }

    private static ListCell<Scope> scopeCell(AppearanceContext appearance) {
        return new ListCell<>() {
            @Override
            protected void updateItem(Scope scope, boolean empty) {
                super.updateItem(scope, empty);
                setText(
                        empty || scope == null
                                ? null
                                : appearance.text(
                                        "code.projectSymbols."
                                                + scope.name().toLowerCase(Locale.ROOT)));
            }
        };
    }

    private static HBox symbolGraphic(Entry entry) {
        var symbol = entry.symbol();
        String kind = symbol.kind().toLowerCase(Locale.ROOT);
        var label = symbol.presentation().kindLabel();
        var category = new Label(label.isEmpty() ? kind : label);
        category.getStyleClass().addAll("code-document-symbol-chip", "code-document-symbol-kind");
        String declarationText = symbol.presentation().declaration();
        if (declarationText.isEmpty())
            declarationText =
                    symbol.detail().isBlank()
                            ? symbol.name()
                            : symbol.name() + " · " + symbol.detail();
        var declaration = new Label(declarationText);
        declaration.getStyleClass().add("code-document-symbol-declaration");
        var source =
                new Label(
                        (symbol.containerName().isBlank() ? "" : symbol.containerName() + " · ")
                                + CodeSourceLabel.location(entry.source()));
        source.getStyleClass().add("code-project-symbol-source");
        var row = new HBox(6, category);
        if (!symbol.presentation().modifier().isEmpty()) {
            var badge = new Label(symbol.presentation().modifier());
            badge.getStyleClass().addAll("code-document-symbol-chip", "code-document-symbol-mut");
            row.getChildren().add(badge);
        }
        row.getChildren().add(new VBox(2, declaration, source));
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    static Result search(
            ProjectHighlightContext context,
            LanguageCatalog catalog,
            Scope scope,
            String query,
            BooleanSupplier cancelled) {
        var selectedScope = scope == Scope.ALL ? null : ProjectHighlightScope.valueOf(scope.name());
        Set<ProjectHighlightScope> requestedScopes =
                selectedScope == null
                        ? EnumSet.allOf(ProjectHighlightScope.class)
                        : Set.of(selectedScope);
        var view = context.captureProject(requestedScopes, cancelled).orElse(null);
        if (view == null || cancelled.getAsBoolean()) return null;
        var entries = new ArrayList<Entry>();
        var positions = new CodeNavigationTargets();
        var byLanguage = new TreeMap<String, List<ProjectHighlightSource>>();
        var byPath = new HashMap<java.nio.file.Path, List<ProjectHighlightSource>>();
        for (var source : view.sources()) {
            if (cancelled.getAsBoolean()) return null;
            byPath.computeIfAbsent(source.path(), ignored -> new ArrayList<>()).add(source);
            if (selectedScope == null || selectedScope == view.sourceScope(source))
                byLanguage
                        .computeIfAbsent(source.languageId(), ignored -> new ArrayList<>())
                        .add(source);
        }
        boolean complete = requestedScopes.stream().allMatch(view::scopeComplete);
        boolean partial = !complete;
        boolean failed = false;
        boolean unavailable = false;
        int providers = 0;
        int answered = 0;
        for (var group : byLanguage.entrySet()) {
            if (cancelled.getAsBoolean()) return null;
            var provider = catalog.find(group.getKey()).flatMap(LanguageProvider::projectSymbols);
            if (provider.isEmpty()) continue;
            providers++;
            var result =
                    provider.orElseThrow()
                            .resolve(
                                    group.getValue().stream()
                                            .map(CodeHighlightContext::source)
                                            .toList(),
                                    query,
                                    complete,
                                    cancelled);
            var state = result.status();
            if (state == DeclarationStatus.FAILED) failed = true;
            if (state == DeclarationStatus.UNAVAILABLE) unavailable = true;
            if (state == DeclarationStatus.FOUND
                    || state == DeclarationStatus.NO_RESULT
                    || state == DeclarationStatus.PARTIAL) answered++;
            if (state != DeclarationStatus.FOUND && state != DeclarationStatus.NO_RESULT)
                partial = true;
            if (state != DeclarationStatus.FOUND && state != DeclarationStatus.PARTIAL) continue;
            for (var symbol : result.symbols()) {
                if (cancelled.getAsBoolean()) return null;
                var target = symbol.target();
                var matching = byPath.getOrDefault(target.sourceKey(), List.of());
                if (matching.size() != 1
                        || !group.getKey().equals(matching.getFirst().languageId())
                        || (selectedScope != null
                                && selectedScope != view.sourceScope(matching.getFirst()))) {
                    partial = true;
                    continue;
                }
                var source = matching.getFirst();
                var definition =
                        positions.target(
                                source, target.startUtf16(), target.endUtf16(), symbol.name());
                if (definition == null) partial = true;
                else entries.add(new Entry(symbol, source, definition));
            }
        }
        if (cancelled.getAsBoolean() || !context.isCurrentOnDisk(view, cancelled))
            return cancelled.getAsBoolean() ? null : new Result(null, List.of(), "stale");
        if (providers != 0 && providers < byLanguage.size()) partial = true;
        String status =
                answered == 0 && failed
                        ? "failed"
                        : answered == 0 && unavailable
                                ? "unavailable"
                                : partial
                                        ? "partial"
                                        : entries.isEmpty()
                                                        && providers == 0
                                                        && !byLanguage.isEmpty()
                                                ? "unsupported"
                                                : entries.isEmpty() ? "empty" : "";
        return new Result(view, List.copyOf(entries), status);
    }

    private void closePicker() {
        generation++;
        if (picker == null) return;
        var current = picker;
        picker = null;
        current.dialog.close();
    }

    private void closeObservation() {
        if (observation == null) return;
        try {
            observation.close();
        } catch (Exception ignored) {
            // The context identity also rejects old observations.
        }
        observation = null;
    }

    @Override
    public void close() {
        visible(false);
        context(null);
    }
}
