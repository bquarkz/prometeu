package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;
import javafx.util.Duration;
import p.studio.api.session.ProjectLanguageService.EditorSymbol;
import p.studio.api.session.ProjectLanguageService.SymbolResult;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeSymbolPicker {
    @FunctionalInterface
    interface Search {
        CompletionStage<SymbolResult> query(String text, BooleanSupplier cancelled);
    }

    private record Row(EditorSymbol symbol, String parents, int depth) {}

    private final AppearanceContext appearance;
    private Window owner;
    private Supplier<AppearanceContext> dialogAppearance;
    private Session active;

    CodeSymbolPicker(AppearanceContext appearance) {
        this.appearance = appearance;
    }

    void configure(Window owner, Supplier<AppearanceContext> dialogAppearance) {
        this.owner = owner;
        this.dialogAppearance = dialogAppearance;
    }

    boolean available() {
        return owner != null && owner.isShowing();
    }

    void open(
            boolean project,
            Executor executor,
            Search search,
            BooleanSupplier current,
            Consumer<EditorSymbol> picked) {
        close();
        var session = new Session(project, executor, search, current, picked);
        active = session;
        session.show();
    }

    void invalidateChanged() {
        if (active != null && !active.current.getAsBoolean()) active.invalidate();
    }

    void invalidate() {
        if (active != null) active.invalidate();
    }

    void close() {
        if (active != null) active.dialog.close();
    }

    private final class Session {
        private final Dialog<Row> dialog = new Dialog<>();
        private final TextField query = new TextField();
        private final ListView<Row> results = new ListView<>();
        private final Label status = new Label();
        private final PauseTransition debounce = new PauseTransition(Duration.millis(140));
        private final boolean project;
        private final Executor executor;
        private final Search search;
        private final BooleanSupplier current;
        private final Consumer<EditorSymbol> picked;
        private List<Row> fileRows = List.of();
        private AtomicBoolean request;
        private boolean fileReady;
        private boolean stale;
        private boolean composing;

        Session(
                boolean project,
                Executor executor,
                Search search,
                BooleanSupplier current,
                Consumer<EditorSymbol> picked) {
            this.project = project;
            this.executor = executor;
            this.search = search;
            this.current = current;
            this.picked = picked;
        }

        void show() {
            dialog.initOwner(owner);
            dialog.initModality(Modality.NONE);
            dialog.setResizable(true);
            var title =
                    appearance.text(
                            project ? "code.commands.projectSymbols" : "code.commands.fileSymbols");
            dialog.setTitle(title);
            var pane = dialog.getDialogPane();
            pane.setId("code-symbol-picker");
            var child = dialogAppearance == null ? null : dialogAppearance.get();
            if (child != null) child.attach(pane);
            var open = new ButtonType(appearance.text("code.symbols.open"), ButtonData.OK_DONE);
            pane.getButtonTypes().setAll(open, ButtonType.CANCEL);
            var openButton = (Button) pane.lookupButton(open);
            openButton.setId("code-symbol-open");
            openButton
                    .disableProperty()
                    .bind(results.getSelectionModel().selectedItemProperty().isNull());
            ((Button) pane.lookupButton(ButtonType.CANCEL))
                    .setText(appearance.text("settings.cancel"));
            pane.lookupButton(ButtonType.CANCEL).setId("code-symbol-cancel");
            query.setId("code-symbol-query");
            query.getStyleClass().add("studio-field");
            query.setPromptText(appearance.text("code.symbols.query"));
            query.setAccessibleText(query.getPromptText());
            query.textProperty().addListener((observable, before, after) -> changed());
            query.addEventFilter(
                    InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    event -> {
                        composing = !event.getComposed().isEmpty();
                        if (composing) {
                            if (project) cancelRequest();
                            results.getItems().clear();
                        } else {
                            Platform.runLater(this::changed);
                        }
                    });
            query.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.DOWN
                        && !composing
                        && !results.getItems().isEmpty()) {
                    results.requestFocus();
                    event.consume();
                }
            });
            results.setId("code-symbol-results");
            results.setAccessibleText(title);
            results.setCellFactory(view -> new SymbolCell(openButton));
            results.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.ENTER && !composing && !openButton.isDisabled()) {
                    openButton.fire();
                    event.consume();
                }
            });
            status.setId("code-symbol-status");
            status.setWrapText(true);
            results.getStyleClass().add("code-picker-list");
            results.setPlaceholder(status);
            var body = new VBox(8, query, results);
            VBox.setVgrow(results, Priority.ALWAYS);
            body.setPrefSize(580, 360);
            pane.setContent(body);
            debounce.setOnFinished(event -> lookup());
            dialog.setResultConverter(choice ->
                    choice == open && !composing
                            ? results.getSelectionModel().getSelectedItem()
                            : null);
            dialog.setOnShown(event -> query.requestFocus());
            dialog.setOnHidden(event -> {
                cancelRequest();
                if (active == this) active = null;
                if (child != null) child.close();
                var row = dialog.getResult();
                if (row != null && !stale && current.getAsBoolean()) picked.accept(row.symbol());
            });
            dialog.show();
            if (project) feedback("query");
            else lookup();
        }

        private void changed() {
            if (active != this || stale || composing) return;
            if (project) {
                cancelRequest();
                results.getItems().clear();
                if (query.getText().isBlank()) {
                    feedback("query");
                } else {
                    feedback("pending");
                    debounce.playFromStart();
                }
            } else if (fileReady) {
                var filter = query.getText().strip().toLowerCase(Locale.ROOT);
                display(
                        fileRows.stream()
                                .filter(row -> filter.isEmpty() || contains(row, filter))
                                .toList());
            }
        }

        private boolean contains(Row row, String filter) {
            return row.symbol().name().toLowerCase(Locale.ROOT).contains(filter)
                    || row.parents().toLowerCase(Locale.ROOT).contains(filter);
        }

        private void lookup() {
            if (active != this || stale || !current.getAsBoolean()) {
                invalidate();
                return;
            }
            var token = new AtomicBoolean();
            request = token;
            var text = project ? query.getText().strip() : "";
            feedback("pending");
            try {
                CompletableFuture.supplyAsync(() -> search.query(text, token::get), executor)
                        .thenCompose(stage -> stage)
                        .whenComplete((result, failure) ->
                                Platform.runLater(() -> complete(token, result, failure)));
            } catch (RuntimeException unavailable) {
                complete(token, null, unavailable);
            }
        }

        private void complete(AtomicBoolean token, SymbolResult result, Throwable failure) {
            if (active != this || request != token || token.get()) return;
            request = null;
            if (!current.getAsBoolean()) {
                invalidate();
                return;
            }
            if (failure != null || result == null) {
                feedback("unavailable");
                return;
            }
            switch (result.status()) {
                case READY -> {
                    var rows = new ArrayList<Row>();
                    flatten(result.symbols(), "", 0, rows);
                    if (project) display(rows);
                    else {
                        fileRows = List.copyOf(rows);
                        fileReady = true;
                        changed();
                    }
                }
                case STALE -> invalidate();
                case UNSUPPORTED -> feedback("unsupported");
                case UNAVAILABLE -> feedback("unavailable");
            }
        }

        private void display(List<Row> rows) {
            results.getItems().setAll(rows);
            results.getSelectionModel().selectFirst();
            if (rows.isEmpty()) feedback("empty");
        }

        void invalidate() {
            stale = true;
            cancelRequest();
            results.getItems().clear();
            feedback("stale");
        }

        private void cancelRequest() {
            debounce.stop();
            if (request != null) {
                request.set(true);
                request = null;
            }
        }

        private void feedback(String key) {
            status.setText(appearance.text("code.symbols." + key));
        }

        private final class SymbolCell extends ListCell<Row> {
            private final Label name = new Label();
            private final Label details = new Label();
            private final VBox row = new VBox(2, name, details);

            SymbolCell(Button open) {
                details.getStyleClass().add("code-problems-location");
                setOnMouseClicked(event -> {
                    if (event.getButton() == MouseButton.PRIMARY
                            && event.getClickCount() == 2
                            && !isEmpty()) open.fire();
                });
            }

            @Override
            protected void updateItem(Row item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setAccessibleText(null);
                    return;
                }
                var symbol = item.symbol();
                name.setText("  ".repeat(Math.min(item.depth(), 8)) + symbol.name());
                var kind =
                        appearance.text(
                                "code.symbols.kind."
                                        + symbol.kind().name().toLowerCase(Locale.ROOT));
                var location = symbol.target().path() + ":" + (symbol.target().start().line() + 1);
                var information = new ArrayList<>(List.of(kind, location));
                if (!item.parents().isBlank()) information.add(item.parents());
                if (!symbol.detail().isBlank()) information.add(symbol.detail());
                details.setText(String.join(" · ", information));
                setAccessibleText(symbol.name() + " · " + details.getText());
                setGraphic(row);
            }
        }
    }

    private static void flatten(
            List<EditorSymbol> symbols, String parents, int depth, List<Row> rows) {
        for (var symbol : symbols) {
            String context = parents.isBlank() ? symbol.containerName() : parents;
            rows.add(new Row(symbol, context, depth));
            if (!symbol.children().isEmpty()) {
                var ancestor = context.isBlank() ? symbol.name() : context + " › " + symbol.name();
                flatten(symbol.children(), ancestor, depth + 1, rows);
            }
        }
    }
}
