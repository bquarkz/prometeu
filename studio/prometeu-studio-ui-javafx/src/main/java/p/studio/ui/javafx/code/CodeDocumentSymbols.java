package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import javafx.util.Duration;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.language.api.DocumentSymbol;
import p.studio.language.api.DocumentSymbolsLanguage;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.StructureDocument;
import p.studio.language.api.StructureResult;
import p.studio.language.api.StructureStatus;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeDocumentSymbols implements AutoCloseable {
    record Input(
            Object editor,
            ProjectDocuments.Document revision,
            ProjectSourceReader.Request source,
            long generation,
            boolean manualAuthority,
            String language,
            StructureDocument document) {}

    private record Response(HighlightSnapshot snapshot, StructureResult<DocumentSymbol> result) {}

    private final AppearanceContext appearance;
    private final CodeDocuments documents;
    private final View panel;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private Executor executor;
    private CodeHighlightContext context;
    private long contextVersion;
    private View picker;
    private Dialog<Void> dialog;
    private boolean closed;
    private boolean panelVisible;

    CodeDocumentSymbols(AppearanceContext appearance, CodeDocuments documents) {
        this.appearance = appearance;
        this.documents = documents;
        panel = new View("code-document-symbols-panel", appearance);
        documents.onStructureChanged(this::refresh);
    }

    VBox panel() {
        return panel.body;
    }

    void showPanel(boolean visible) {
        panelVisible = visible;
        refresh();
    }

    void configure(Executor executor) {
        this.executor = executor;
        reset();
    }

    void catalog(LanguageCatalog catalog) {
        this.catalog = catalog;
        reset();
    }

    void context(ProjectHighlightContext next) {
        closeContext();
        long version = ++contextVersion;
        if (next != null) {
            context =
                    new CodeHighlightContext(
                            next,
                            () ->
                                    Platform.runLater(() -> {
                                        if (!closed && version == contextVersion) reset();
                                    }));
        }
        reset();
    }

    private void closeContext() {
        if (context == null) return;
        try {
            context.close();
        } catch (Exception ignored) {
            // The bridge invalidates all captures before removing the observation.
        }
        context = null;
    }

    private void reset() {
        panel.clear();
        if (picker != null) {
            var input = documents.structureInput();
            if (input == null || input.editor() != picker.input.editor()) dialog.close();
            else {
                picker.clear();
                picker.refresh(input);
            }
        }
        refresh();
    }

    void refresh() {
        if (closed) return;
        var input = documents.structureInput();
        if (panelVisible) panel.refresh(input);
        else if (panel.input != null) panel.clear();
        if (picker != null) {
            if (input == null || input.editor() != picker.input.editor()) dialog.close();
            else picker.refresh(input);
        }
    }

    void open(Window owner, Supplier<AppearanceContext> dialogs) {
        if (closed || dialog != null || owner == null || dialogs == null) return;
        var input = documents.structureInput();
        if (input == null) return;
        var child = dialogs.get();
        var view = new View("code-document-symbols-picker", child);
        var popup = new Dialog<Void>();
        dialog = popup;
        picker = view;
        popup.initOwner(owner);
        popup.setTitle(child.text("code.structure.fileSymbols"));
        popup.setResizable(true);
        var pane = popup.getDialogPane();
        pane.setId("code-document-symbols-dialog");
        child.attach(pane);
        view.body.setPrefSize(530, 330);
        pane.setContent(view.body);
        var visit = new ButtonType(child.text("code.symbols.open"), ButtonData.OK_DONE);
        pane.getButtonTypes().setAll(visit, ButtonType.CANCEL);
        var button = (Button) pane.lookupButton(visit);
        button.disableProperty()
                .bind(view.tree.getSelectionModel().selectedItemProperty().isNull());
        button.addEventFilter(
                javafx.event.ActionEvent.ACTION,
                event -> {
                    event.consume();
                    view.visitSelection();
                });
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setText(child.text("settings.cancel"));
        popup.setOnShown(event -> view.query.requestFocus());
        popup.setOnHidden(event -> {
            picker = null;
            dialog = null;
            view.clear();
            button.disableProperty().unbind();
            child.close();
        });
        view.refresh(input);
        popup.show();
    }

    @Override
    public void close() {
        closed = true;
        documents.onStructureChanged(() -> {});
        closeContext();
        panel.clear();
        if (dialog != null) dialog.close();
    }

    private final class View {
        final VBox body;
        final TextField query = new TextField();
        final TreeView<DocumentSymbol> tree = new TreeView<>();
        final Label status = new Label();
        final PauseTransition delay = new PauseTransition(Duration.millis(120));
        final AppearanceContext style;
        List<DocumentSymbol> symbols = List.of();
        String statusKey = "unavailable";
        Input input;
        AtomicBoolean request;
        HighlightSnapshot renderedSnapshot;

        View(String id, AppearanceContext style) {
            this.style = style;
            body = new VBox(6, query, status, tree);
            body.setId(id);
            body.setMinHeight(0);
            VBox.setVgrow(tree, Priority.ALWAYS);
            query.setId(id + "-query");
            query.getStyleClass().add("studio-field");
            status.setId(id + "-status");
            status.setWrapText(true);
            tree.setId(id + "-tree");
            tree.getStyleClass().addAll("code-navigation", "code-document-symbols-tree");
            tree.setShowRoot(false);
            tree.setCellFactory(ignored ->
                    new TreeCell<>() {
                        @Override
                        protected void updateItem(DocumentSymbol symbol, boolean empty) {
                            super.updateItem(symbol, empty);
                            setText(null);
                            if (empty || symbol == null) {
                                setGraphic(null);
                                setAccessibleText(null);
                                setTooltip(null);
                                return;
                            }
                            setGraphic(symbolGraphic(symbol));
                            String kind = symbol.kind().toLowerCase(Locale.ROOT);
                            String accessible =
                                    style.rawText("code.symbols.kind." + kind).orElse(symbol.kind())
                                            + (symbol.mutable()
                                                    ? ", " + style.text("code.symbols.mutable")
                                                    : "")
                                            + ", "
                                            + declaration(symbol);
                            setAccessibleText(accessible);
                            setTooltip(new Tooltip(accessible));
                        }
                    });
            style.observe(() -> {
                query.setPromptText(style.text("code.symbols.query"));
                query.setAccessibleText(query.getPromptText());
                tree.setAccessibleText(style.text("code.structure.fileSymbols"));
                tree.refresh();
                renderStatus();
            });
            query.textProperty().addListener((o, before, after) -> render());
            query.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.DOWN && tree.getExpandedItemCount() > 0) {
                    if (tree.getSelectionModel().isEmpty()) tree.getSelectionModel().selectFirst();
                    tree.requestFocus();
                    event.consume();
                }
            });
            tree.setOnKeyPressed(event -> {
                if (event.getCode() == KeyCode.ENTER) {
                    visitSelection();
                    event.consume();
                }
            });
            tree.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == (picker == this ? 2 : 1)
                        && event.getPickResult().getIntersectedNode() != null) {
                    var node = event.getPickResult().getIntersectedNode();
                    while (node != null && !(node instanceof TreeCell<?>)) {
                        if (node.getStyleClass().contains("tree-disclosure-node")) return;
                        node = node.getParent();
                    }
                    if (node instanceof TreeCell<?> cell && !cell.isEmpty()) {
                        tree.getSelectionModel().select(cell.getIndex());
                        visitSelection();
                    }
                }
            });
        }

        void refresh(Input next) {
            if (java.util.Objects.equals(next, input)) return;
            clear();
            input = next;
            if (next == null || executor == null) return;
            var provider =
                    next.language() == null
                            ? null
                            : catalog.find(next.language())
                                    .flatMap(LanguageProvider::documentSymbols)
                                    .orElse(null);
            if (provider == null) {
                statusKey = "unsupported";
                renderStatus();
                return;
            }
            statusKey = "pending";
            renderStatus();
            var token = new AtomicBoolean();
            request = token;
            delay.setOnFinished(ignored -> analyze(next, provider, token));
            delay.playFromStart();
        }

        void analyze(Input target, DocumentSymbolsLanguage provider, AtomicBoolean token) {
            var bridge = context;
            long generation = bridge == null ? 0 : bridge.generation();
            try {
                CompletableFuture.supplyAsync(
                                () -> {
                                    if (token.get()) return null;
                                    var extraction = target.document();
                                    HighlightSnapshot captured = null;
                                    // Drafts have their own editor binding and no backing source to
                                    // capture.
                                    boolean consultSource =
                                            target.revision() != null && target.revision().bound()
                                                    || target.source()
                                                            instanceof
                                                            ProjectSourceReader.InstalledSource;
                                    if (bridge != null && consultSource) {
                                        var snapshot =
                                                target.revision() == null
                                                        ? bridge.captureInstalled(
                                                                target.source(), token::get)
                                                        : bridge.capture(
                                                                target.revision(), token::get);
                                        if (snapshot.isEmpty() || token.get()) return null;
                                        captured = snapshot.orElseThrow();
                                        var source = captured.document();
                                        var text =
                                                target.revision() == null
                                                        ? source.text()
                                                                .replace("\r\n", "\n")
                                                                .replace('\r', '\n')
                                                        : source.text();
                                        if (!extraction.text().equals(text)) return null;
                                        extraction =
                                                new StructureDocument(
                                                        source.path(),
                                                        text,
                                                        source.origin(),
                                                        source.role()
                                                                == HighlightSourceRole
                                                                        .MODULE_SURFACE);
                                    }
                                    var result = provider.analyze(extraction, token::get);
                                    if (captured != null
                                            && !bridge.isCurrentOnDisk(captured, token::get))
                                        return null;
                                    return new Response(captured, result);
                                },
                                executor)
                        .whenComplete((response, failure) ->
                                Platform.runLater(() ->
                                        publish(
                                                target,
                                                token,
                                                bridge,
                                                generation,
                                                response,
                                                failure)));
            } catch (RejectedExecutionException failure) {
                publish(target, token, bridge, generation, null, failure);
            }
        }

        void publish(
                Input target,
                AtomicBoolean token,
                CodeHighlightContext bridge,
                long generation,
                Response response,
                Throwable failure) {
            if (closed
                    || request != token
                    || token.get()
                    || bridge != context
                    || bridge != null && !bridge.isGenerationCurrent(generation)
                    || !target.equals(documents.structureInput())) return;
            request = null;
            delay.setOnFinished(null);
            var result = response == null ? null : response.result();
            var snapshot = response == null ? null : response.snapshot();
            if (snapshot != null && !bridge.isCurrent(snapshot)) {
                result = null;
                snapshot = null;
            }
            renderedSnapshot = snapshot;
            var outcome =
                    failure != null || response != null && result == null
                            ? StructureStatus.FAILED
                            : result == null ? StructureStatus.UNAVAILABLE : result.status();
            statusKey =
                    switch (outcome) {
                        case COMPLETE -> null;
                        case PARTIAL -> "partial";
                        case UNAVAILABLE -> "unavailable";
                        case FAILED -> "failed";
                    };
            symbols =
                    outcome == StructureStatus.COMPLETE || outcome == StructureStatus.PARTIAL
                            ? validTree(result.items(), target.document().text())
                            : List.of();
            render();
        }

        void clear() {
            delay.stop();
            delay.setOnFinished(null);
            if (request != null) request.set(true);
            request = null;
            renderedSnapshot = null;
            input = null;
            symbols = List.of();
            statusKey = "unavailable";
            render();
        }

        void render() {
            var root = new TreeItem<DocumentSymbol>();
            root.setExpanded(true);
            var filter = query.getText().strip().toLowerCase(Locale.ROOT);
            if (input != null && !symbols.isEmpty()) {
                for (var symbol : filteredTree(symbols, filter)) {
                    root.getChildren().add(item(symbol));
                }
            }
            tree.setRoot(root);
            if (!filter.isEmpty()) {
                for (int index = 0; index < tree.getExpandedItemCount(); index++) {
                    var item = tree.getTreeItem(index);
                    if (item != null
                            && item.getValue() != null
                            && matches(item.getValue(), filter)) {
                        tree.getSelectionModel().select(item);
                        break;
                    }
                }
            }
            renderStatus();
        }

        void renderStatus() {
            var key = statusKey;
            if (key == null && tree.getExpandedItemCount() == 0) key = "empty";
            status.setText(key == null ? "" : style.text("code.symbols." + key));
            status.setVisible(key != null);
            status.setManaged(key != null);
        }

        TreeItem<DocumentSymbol> item(DocumentSymbol symbol) {
            var node = new TreeItem<>(symbol);
            for (var child : symbol.children()) node.getChildren().add(item(child));
            node.setExpanded(true);
            return node;
        }

        HBox symbolGraphic(DocumentSymbol symbol) {
            String kind = symbol.kind().toLowerCase(Locale.ROOT);
            var category =
                    new Label(
                            switch (kind) {
                                case "function" -> "func";
                                case "constructor" -> "ctor";
                                case "builtin_type" -> "type";
                                default -> kind;
                            });
            category.getStyleClass()
                    .addAll("code-document-symbol-chip", "code-document-symbol-kind");
            var row = new HBox(6, category);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setMinWidth(Region.USE_PREF_SIZE);
            if ("field".equals(kind) && symbol.mutable()) {
                var mutable = new Label("mut");
                mutable.getStyleClass()
                        .addAll("code-document-symbol-chip", "code-document-symbol-mut");
                row.getChildren().add(mutable);
            }
            var declaration = new Label(declaration(symbol));
            declaration.getStyleClass().add("code-document-symbol-declaration");
            row.getChildren().add(declaration);
            return row;
        }

        void visitSelection() {
            var selected = tree.getSelectionModel().getSelectedItem();
            if (input == null || selected == null || selected.getValue() == null) return;
            if (renderedSnapshot != null
                    && (context == null || !context.isCurrent(renderedSnapshot))) {
                clear();
                refresh(documents.structureInput());
                return;
            }
            var symbol = selected.getValue();
            if (documents.visitStructureSymbol(
                    input, symbol.selectionStartUtf16(), symbol.selectionEndUtf16())) {
                if (picker == this && dialog != null) dialog.close();
                Platform.runLater(documents::focusEditor);
            } else refresh(documents.structureInput());
        }
    }

    static boolean matches(DocumentSymbol symbol, String filter) {
        return symbol.name().toLowerCase(Locale.ROOT).contains(filter)
                || symbol.detail().toLowerCase(Locale.ROOT).contains(filter);
    }

    static List<DocumentSymbol> filteredTree(List<DocumentSymbol> symbols, String filter) {
        if (filter.isEmpty()) return symbols;
        var result = new ArrayList<DocumentSymbol>();
        for (var symbol : symbols) {
            if (matches(symbol, filter)) result.add(symbol);
            else {
                var children = filteredTree(symbol.children(), filter);
                if (!children.isEmpty()) result.add(symbol.withChildren(children));
            }
        }
        return List.copyOf(result);
    }

    static List<DocumentSymbol> validTree(List<DocumentSymbol> candidates, String text) {
        var result = new ArrayList<DocumentSymbol>();
        for (var symbol : candidates) {
            if (!CodeEditorTarget.characterBoundary(text, symbol.startUtf16())
                    || !CodeEditorTarget.characterBoundary(text, symbol.endUtf16())
                    || !CodeEditorTarget.characterBoundary(text, symbol.selectionStartUtf16())
                    || !CodeEditorTarget.characterBoundary(text, symbol.selectionEndUtf16())
                    || symbol.selectionStartUtf16() < symbol.startUtf16()
                    || symbol.selectionEndUtf16() < symbol.selectionStartUtf16()
                    || symbol.selectionEndUtf16() > symbol.endUtf16()) continue;
            result.add(symbol.withChildren(validTree(symbol.children(), text)));
        }
        return List.copyOf(result);
    }

    static String declaration(DocumentSymbol symbol) {
        if (symbol.detail().isBlank()) return symbol.name();
        return switch (symbol.kind().toUpperCase(Locale.ROOT)) {
            case "FIELD", "CONST", "GLOBAL", "PARAMETER", "LOCAL" ->
                    symbol.name() + ": " + symbol.detail();
            default -> symbol.name() + " " + symbol.detail();
        };
    }
}
