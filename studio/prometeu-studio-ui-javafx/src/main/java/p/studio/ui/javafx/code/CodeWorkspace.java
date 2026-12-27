package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.beans.InvalidationListener;
import javafx.beans.Observable;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.value.ChangeListener;
import javafx.event.EventHandler;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import p.studio.api.execution.ExecutionSnapshot.DebugSources;
import p.studio.api.execution.ExecutionSources.Source;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectLocalStudioState.CodeLayout;
import p.studio.api.project.ProjectLocalStudioState.CodeTreeState;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ViewPresentation;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.shell.TabStatusFooter;

/** Presentation scoped to the current project window. */
public final class CodeWorkspace extends BorderPane {
    private static final KeyCombination NEW =
            new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN);
    private static final KeyCombination SAVE_ALL =
            new KeyCodeCombination(
                    KeyCode.S, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN);
    private static final KeyCombination CONTROL_SAVE_ALL =
            new KeyCodeCombination(
                    KeyCode.S, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN);

    private static final KeyCombination QUICK_OPEN =
            new KeyCodeCombination(KeyCode.P, KeyCombination.SHORTCUT_DOWN);
    private static final KeyCombination GO_TO_LINE =
            new KeyCodeCombination(KeyCode.G, KeyCombination.SHORTCUT_DOWN);

    private static final KeyCombination EXPAND_SELECTION =
            new KeyCodeCombination(KeyCode.UP, KeyCombination.ALT_DOWN, KeyCombination.SHIFT_DOWN);
    private static final KeyCombination SHRINK_SELECTION =
            new KeyCodeCombination(
                    KeyCode.DOWN, KeyCombination.ALT_DOWN, KeyCombination.SHIFT_DOWN);

    private static final KeyCombination DOCUMENT_LINKS =
            new KeyCodeCombination(
                    KeyCode.L, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN);

    private static final KeyCombination FILE_SYMBOLS =
            new KeyCodeCombination(
                    KeyCode.O, KeyCombination.SHORTCUT_DOWN, KeyCombination.SHIFT_DOWN);

    private static final KeyCombination PROJECT_SYMBOLS =
            new KeyCodeCombination(KeyCode.T, KeyCombination.SHORTCUT_DOWN);

    enum State {
        EMPTY("empty"),
        LOADING("loading"),
        ERROR("error"),
        UNAVAILABLE("unavailable"),
        SOLUTION_UNAVAILABLE("solutionUnavailable"),
        REVEAL_UNAVAILABLE("revealUnavailable");

        final String key;

        State(String key) {
            this.key = key;
        }
    }

    private final AppearanceContext appearance;
    private final CodeSplit columns = new CodeSplit("code-split", Orientation.HORIZONTAL);
    private final BorderPane editorColumn = new BorderPane();
    private final CodeDocuments canvas;
    private final CodeDocumentSymbols documentSymbols;
    private final CodeProjectSymbols projectSymbols;

    public void setLanguageCatalog(p.studio.language.api.LanguageCatalog catalog) {
        canvas.setLanguageCatalog(catalog);
        documentSymbols.catalog(catalog);
        projectSymbols.catalog(catalog);
    }

    private final DebugInspectionView debugInspection;
    private boolean debugSourcesNeedRebinding;
    private final CodeDocumentDiagnostics documentDiagnostics = new CodeDocumentDiagnostics();
    private Button newDocument;
    private Button quickOpenDocument;
    private List<String> admittedPaths = List.of();
    private javafx.stage.Window pickerOwner;
    private Supplier<AppearanceContext> pickerAppearance;
    private javafx.scene.control.Dialog<String> quickOpenDialog;
    private Button saveDocument;
    private Button saveAllDocuments;
    private Button renameSymbol;
    private final MenuButton structure = new MenuButton();
    private final CodeSources sourceTree;
    private final CodeSources solutionTree;
    private final CodeDependencies inspector;
    private CodeBundledSources bundledSources;
    private boolean dependencyFooter;
    private final Notice sourceNotice;
    private final ReadOnlyObjectWrapper<TabStatusFooter.Content> footerContent =
            new ReadOnlyObjectWrapper<>();
    private final Notice dependencyNotice;
    private final Notice documentNotice;
    private final BorderPane sourcesPanel;
    private final BorderPane dependenciesPanel;
    private final Label sourcesHeading = new Label();
    private final Button reveal = new Button();
    private final ToggleGroup sourceViews = new ToggleGroup();
    private final ToggleButton files;
    private final ToggleButton solution;
    private final ToggleButton dependencies;
    private final ToggleButton rightTop;
    private final ToggleButton rightBottom;
    private final ToggleButton analysis;
    private final ToggleButton logs;
    private final ToggleButton problems;
    private final ToggleButton references;
    private final CodeDockPair leftDock;
    private final CodeDockPair rightDock;
    private final CodeDocumentationBrowser documentation;
    private final CodeDockPair debugDeck;
    private final CodeDockPair problemsDeck;
    private final CodeDockPair referencesDeck;
    private final CodeDockPair editorDeck;
    private boolean navigationAvailable;
    private PendingReveal pendingReveal;
    private BooleanSupplier codeSelected = () -> true;
    private Runnable selectCode = () -> {};

    private enum Navigator {
        FILES,
        SOLUTION,
        DEPENDENCIES
    }

    private record PendingReveal(
            CodeDocuments.Document document, CodeDocumentRef reference, Navigator navigator) {}

    private Consumer<ProjectSourceReader.Request> requestSource;
    private NavigationOpen executionSourceOpening;
    private DebugSources compiledSources;
    private Dialog<Source> compiledSourcePicker;
    private Button backDocument;
    private Button forwardDocument;
    private Button filesRefresh;
    private Button solutionRefresh;
    private boolean filesReady;
    private State filesState = State.UNAVAILABLE;
    private State solutionState = State.SOLUTION_UNAVAILABLE;
    private boolean solutionReady;
    private CodeLayout layout;
    private final Consumer<CodeLayout> layoutChanged;
    private CodeTreeState treeState;
    private final Consumer<CodeTreeState> treeStateChanged;

    private enum Divider {
        LEFT_WIDTH,
        RIGHT_WIDTH,
        LEFT_DOCK,
        RIGHT_DOCK,
        EDITOR,
        LOWER,
        STACK_MEMORY,
        PROBLEMS
    }

    public CodeWorkspace(AppearanceContext appearance) {
        this(appearance, CodeLayout.DEFAULT, ignored -> {});
    }

    public CodeWorkspace(
            AppearanceContext appearance, CodeLayout layout, Consumer<CodeLayout> layoutChanged) {
        this(appearance, layout, layoutChanged, null);
    }

    public CodeWorkspace(
            AppearanceContext appearance,
            CodeLayout layout,
            Consumer<CodeLayout> layoutChanged,
            Node logConsole) {
        this(appearance, layout, layoutChanged, CodeTreeState.DEFAULT, ignored -> {}, logConsole);
    }

    public CodeWorkspace(
            AppearanceContext appearance,
            CodeLayout layout,
            Consumer<CodeLayout> layoutChanged,
            CodeTreeState treeState,
            Consumer<CodeTreeState> treeStateChanged,
            Node logConsole) {
        this(appearance, null, layout, layoutChanged, treeState, treeStateChanged, logConsole);
        reserveProjectHeight();
    }

    CodeWorkspace(AppearanceContext appearance, Consumer<CodeDependencies.Entry> openOwner) {
        this(
                appearance,
                openOwner,
                CodeLayout.DEFAULT,
                ignored -> {},
                CodeTreeState.DEFAULT,
                ignored -> {},
                null);
    }

    private CodeWorkspace(
            AppearanceContext appearance,
            Consumer<CodeDependencies.Entry> openOwner,
            CodeLayout layout,
            Consumer<CodeLayout> layoutChanged,
            CodeTreeState treeState,
            Consumer<CodeTreeState> treeStateChanged,
            Node logConsole) {
        this.appearance = appearance;
        this.layout = layout;
        this.layoutChanged = layoutChanged;
        this.treeState = treeState;
        this.treeStateChanged = treeStateChanged;
        setId("code-workspace");
        getStyleClass().add("code-workspace");
        setMinSize(0, 0);

        sourceNotice = new Notice("sources");
        dependencyNotice = new Notice("dependencies");
        documentNotice = new Notice("documents");
        canvas =
                new CodeDocuments(
                        appearance,
                        documentNotice,
                        commandBar(),
                        key -> {
                            if (key == null) documentNotice.show(State.EMPTY);
                            else documentNotice.show(State.ERROR, key);
                        });
        documentSymbols = new CodeDocumentSymbols(appearance, canvas);
        appearance.onClose(documentSymbols::close);
        projectSymbols = new CodeProjectSymbols(canvas.navigation());
        appearance.onClose(projectSymbols::close);
        backDocument.disableProperty().bind(canvas.navigation().canBackProperty().not());
        backDocument.setOnAction(event -> canvas.navigation().back());
        forwardDocument.disableProperty().bind(canvas.navigation().canForwardProperty().not());
        forwardDocument.setOnAction(event -> canvas.navigation().forward());
        newDocument.disableProperty().bind(canvas.canNewProperty().not());
        newDocument.setOnAction(event -> canvas.newDraft());
        quickOpenDocument.setOnAction(event -> quickOpen());
        saveDocument.disableProperty().bind(canvas.canSaveProperty().not());
        saveDocument.setOnAction(event -> canvas.saveActive());
        saveAllDocuments.disableProperty().bind(canvas.canSaveAllProperty().not());
        saveAllDocuments.setOnAction(event -> canvas.saveAll());
        renameSymbol.disableProperty().bind(canvas.canRenameProperty().not());
        renameSymbol.setOnAction(event -> canvas.renameActive());
        configureStructureMenu();
        appearance.onClose(() -> {
            backDocument.disableProperty().unbind();
            backDocument.setOnAction(null);
            forwardDocument.disableProperty().unbind();
            forwardDocument.setOnAction(null);
            newDocument.disableProperty().unbind();
            newDocument.setOnAction(null);
            quickOpenDocument.setOnAction(null);
            if (quickOpenDialog != null) quickOpenDialog.close();
            saveDocument.disableProperty().unbind();
            saveDocument.setOnAction(null);
            saveAllDocuments.disableProperty().unbind();
            saveAllDocuments.setOnAction(null);
            renameSymbol.disableProperty().unbind();
            renameSymbol.setOnAction(null);
        });
        sourceTree =
                new CodeSources(
                        appearance,
                        this::openFromNavigation,
                        canvas::isModified,
                        documentDiagnostics,
                        "files",
                        treeState.files(),
                        ids -> updateTreeState(this.treeState.withFiles(ids)));
        solutionTree =
                new CodeSources(
                        appearance,
                        this::openFromNavigation,
                        canvas::isModified,
                        documentDiagnostics,
                        "solution",
                        treeState.solution(),
                        ids -> updateTreeState(this.treeState.withSolution(ids)));
        canvas.onDiagnostics(
                (source, presentation) -> {
                    if (!appearance.isClosed()
                            && documentDiagnostics.complete(source, presentation)) {
                        refreshDiagnosticRows();
                    }
                },
                source -> {
                    if (!appearance.isClosed() && documentDiagnostics.retire(source)) {
                        refreshDiagnosticRows();
                    }
                });
        appearance.onClose(documentDiagnostics::clear);
        canvas.onModificationChanged(() -> {
            sourceTree.refreshRows();
            solutionTree.refreshRows();
            refreshFooter();
        });
        inspector = new CodeDependencies(appearance, this::openFromNavigation, openOwner);

        files = iconToggle("code-show-sources", "code.dock.files", CodeIcon.FILES);
        solution = iconToggle("code-show-solution", "code.dock.solution", CodeIcon.SOLUTION);
        dependencies =
                iconToggle("code-show-dependencies", "code.dependencies", CodeIcon.DEPENDENCIES);
        rightTop = iconToggle("code-show-right-top", "code.dock.right.top", CodeIcon.LEARN);
        rightBottom =
                iconToggle(
                        "code-show-right-bottom", "code.dock.right.bottom", CodeIcon.RIGHT_BOTTOM);
        files.setToggleGroup(sourceViews);
        solution.setToggleGroup(sourceViews);
        files.setSelected(true);
        dependencies.setSelected(true);

        reveal.setOnAction(event -> revealActiveDocument());
        sourceTree.onFilterChanged(this::cancelPendingReveal);
        solutionTree.onFilterChanged(this::cancelPendingReveal);
        canvas.activeDocumentProperty()
                .addListener((observable, before, after) -> {
                    cancelPendingReveal();
                    refreshReveal();
                    refreshFooter();
                });
        disabledProperty()
                .addListener((observable, before, after) -> {
                    if (after) {
                        cancelPendingReveal();
                    }
                    syncLanguageVisibility();
                });
        appearance.onClose(this::cancelPendingReveal);
        sourcesPanel = panel("code-sources-panel", sourcesHeading);
        dependenciesPanel = panel("code-dependencies-panel", heading("code.dependencies"));
        leftDock =
                new CodeDockPair(
                        "code-sidebar",
                        Orientation.VERTICAL,
                        sourcesPanel,
                        dependenciesPanel,
                        () -> this.layout.leftDivider(),
                        ratio -> rememberDivider(Divider.LEFT_DOCK, ratio));
        documentation = new CodeDocumentationBrowser(appearance);
        documentation.onDefinition(canvas.navigation()::visitSymbol);
        canvas.configureHoverDocumentation(
                text -> {
                    documentation.openHover(text);
                    rightTop.setSelected(true);
                },
                documentation::invalidateHover);
        canvas.configureDocumentation(
                (text, request) -> {
                    if (!rightTop.isSelected()) {
                        documentation.previewIdentity(request);
                        return false;
                    }
                    documentation.preview(text, request);
                    return true;
                },
                documentation::updatePreviewIdentity,
                documentation::dismissPreview,
                documentation::cancelPreview,
                request -> {
                    if (documentation.openTargets(request)) rightTop.setSelected(true);
                },
                link -> {
                    documentation.openLink(link);
                    rightTop.setSelected(true);
                },
                documentation::invalidateSymbols,
                documentation::cancelPendingContext);
        var symbolsPanel = panel("code-right-bottom", heading("code.dock.right.bottom.title"));
        symbolsPanel.setCenter(documentSymbols.panel());
        rightDock =
                new CodeDockPair(
                        "code-right-sidebar",
                        Orientation.VERTICAL,
                        documentation,
                        symbolsPanel,
                        () -> this.layout.rightDivider(),
                        ratio -> rememberDivider(Divider.RIGHT_DOCK, ratio));

        analysis = debugToggle("analysis", "code.dock.debug.analysis.help", CodeIcon.ANALYSIS);
        logs = debugToggle("logs", null, CodeIcon.LOGS);
        problems = debugToggle("problems", null, CodeIcon.PROBLEMS);
        bindProblemCount(canvas.problems());
        references = debugToggle("references", null, CodeIcon.SEARCH);
        canvas.navigation().onReferencesShown(() -> references.setSelected(true));
        var analysisSplit = new CodeSplit("code-analysis-panel", Orientation.HORIZONTAL);
        debugInspection = new DebugInspectionView(appearance, this::showExecutionLocation);
        analysisSplit.setMinHeight(Region.USE_COMPUTED_SIZE);
        analysisSplit.getItems().addAll(debugInspection.stack(), debugInspection.memory());
        analysisSplit.trackDividers(
                () -> new double[] {this.layout.stackMemoryDivider()},
                index ->
                        rememberDivider(
                                Divider.STACK_MEMORY, analysisSplit.getDividerPositions()[index]));
        appearance.observe(() ->
                analysisSplit.setAccessibleText(appearance.text("code.dock.debug.analysis.help")));
        debugDeck =
                new CodeDockPair(
                        "code-lower-dock",
                        Orientation.HORIZONTAL,
                        analysisSplit,
                        logsPanel(logConsole),
                        () -> this.layout.lowerDivider(),
                        ratio -> rememberDivider(Divider.LOWER, ratio));
        debugDeck.setMinHeight(Region.USE_COMPUTED_SIZE);
        problemsDeck =
                new CodeDockPair(
                        "code-problems-dock",
                        Orientation.HORIZONTAL,
                        debugDeck,
                        canvas.problems(),
                        () -> this.layout.problemsDivider(),
                        ratio -> rememberDivider(Divider.PROBLEMS, ratio));
        problemsDeck.setMinHeight(Region.USE_COMPUTED_SIZE);
        referencesDeck =
                new CodeDockPair(
                        "code-references-dock",
                        Orientation.HORIZONTAL,
                        problemsDeck,
                        canvas.navigation().referencesPanel(),
                        () -> this.layout.problemsDivider(),
                        ratio -> rememberDivider(Divider.PROBLEMS, ratio));
        editorDeck =
                new CodeDockPair(
                        "code-editor-dock",
                        Orientation.VERTICAL,
                        canvas,
                        referencesDeck,
                        () -> this.layout.editorDivider(),
                        ratio -> rememberDivider(Divider.EDITOR, ratio));
        editorColumn.setId("code-editor-column");
        editorColumn.setMinSize(0, 0);
        editorColumn.setCenter(editorDeck);
        var debugControls = new HBox(analysis, logs, problems, references);
        debugControls.setId("code-lower-controls");
        debugControls.getStyleClass().add("code-lower-controls");
        debugControls.setAlignment(Pos.CENTER);
        editorColumn.setBottom(debugControls);

        columns.getItems().add(editorColumn);
        columns.trackDividers(this::preferredColumnPositions, this::rememberColumnDivider);
        var body = new BorderPane(columns);
        body.setMinSize(0, 0);
        body.setLeft(rail("left", List.of(files, solution), dependencies));
        body.setRight(rail("right", List.of(rightTop), rightBottom));
        setCenter(body);

        sourceViews
                .selectedToggleProperty()
                .addListener((observable, before, after) -> {
                    cancelPendingReveal();
                    dependencyFooter = false;
                    refreshSourceTitle();
                    refreshSourceView();
                    refreshSideViews((ToggleButton) (after != null ? after : before));
                });
        dependencies
                .selectedProperty()
                .addListener((observable, before, after) -> {
                    cancelPendingReveal();
                    if (!after) {
                        useDependencyFooter(false);
                    }
                    refreshSideViews(dependencies);
                });
        rightTop.selectedProperty()
                .addListener((observable, before, after) -> {
                    canvas.cancelDocumentationRequests();
                    refreshSideViews(rightTop);
                });
        rightBottom
                .selectedProperty()
                .addListener((observable, before, after) -> refreshSideViews(rightBottom));
        analysis.selectedProperty()
                .addListener((observable, before, after) -> refreshDebugViews(analysis));
        logs.selectedProperty().addListener((observable, before, after) -> refreshDebugViews(logs));
        problems.selectedProperty()
                .addListener((observable, before, after) -> refreshDebugViews(problems));

        references
                .selectedProperty()
                .addListener((observable, before, after) -> refreshDebugViews(references));

        addEventFilter(KeyEvent.KEY_PRESSED, this::focusAcrossPanes);
        final InvalidationListener contextChanged = ignored -> refreshFooter();
        sourceTree.selectedItemProperty().addListener(contextChanged);
        solutionTree.selectedItemProperty().addListener(contextChanged);
        appearance.onClose(() -> {
            sourceTree.selectedItemProperty().removeListener(contextChanged);
            solutionTree.selectedItemProperty().removeListener(contextChanged);
            footerContent.set(null);
        });
        appearance.observe(() -> {
            setAccessibleHelp(appearance.text("code.keyboard.panes"));
            refreshSourceTitle();
            refreshFooter();
        });
        bindColumnWidths();
        refreshSideViews(files);
        refreshDebugViews(analysis);
        showNotices(State.UNAVAILABLE);
    }

    public boolean logsSelected() {
        return logs.isSelected();
    }

    public ReadOnlyBooleanProperty filesSelectedProperty() {
        return files.selectedProperty();
    }

    public void configureFiles(Runnable refresh) {
        filesRefresh = new Button();
        describeIcon(
                filesRefresh,
                "code-files-refresh",
                "code.files.refresh",
                "code.files.refresh.hint",
                CodeIcon.REFRESH,
                false);
        filesRefresh.setOnAction(event -> refresh.run());
        ((HBox) sourcesPanel.getTop()).getChildren().add(filesRefresh);
        appearance.onClose(() -> filesRefresh.setOnAction(null));
        refreshSourceView();
    }

    public void showFilesLoading() {
        filesState = State.LOADING;
        refreshSourceView();
    }

    public void cancelFilesLoading() {
        filesState = filesReady ? State.EMPTY : State.UNAVAILABLE;
        refreshSourceView();
        continueReveal();
    }

    public void showFiles(List<ProjectFiles.Entry> entries) {
        sourceTree.showFiles(entries);
        var paths = new ArrayList<String>();
        collectOpenablePaths(entries, paths);
        admittedPaths = paths.stream().sorted().toList();
        quickOpenDocument.setDisable(pickerOwner == null);
        filesReady = true;
        filesState = State.EMPTY;
        refreshSourceView();
        continueReveal();
    }

    private static void collectOpenablePaths(List<ProjectFiles.Entry> entries, List<String> paths) {
        for (var entry : entries) {
            if (entry.unreadable()) continue;
            if (entry.kind() == ProjectFiles.Kind.FILE) paths.add(entry.relativePath());
            else if (entry.kind() == ProjectFiles.Kind.DIRECTORY)
                collectOpenablePaths(entry.children(), paths);
        }
    }

    private void quickOpen() {
        if (quickOpenDialog != null
                || pickerOwner == null
                || !filesReady
                || !codeSelected.getAsBoolean()
                || isDisabled()
                || canvas.isComposing()) return;
        var dialog = new javafx.scene.control.Dialog<String>();
        quickOpenDialog = dialog;
        dialog.initOwner(pickerOwner);
        dialog.setTitle(appearance.text("code.commands.quickOpen"));
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        pane.setId("code-quick-open-dialog");
        var child = pickerAppearance.get();
        child.attach(pane);
        var field = new javafx.scene.control.TextField();
        field.setId("code-quick-open-query");
        field.setPromptText(appearance.text("code.quickOpen.query"));
        field.setAccessibleText(field.getPromptText());
        var matches = new javafx.scene.control.ListView<String>();
        matches.setId("code-quick-open-results");
        matches.getStyleClass().add("code-picker-list");
        matches.setAccessibleText(appearance.text("code.commands.quickOpen"));
        matches.setPlaceholder(new Label(appearance.text("code.quickOpen.empty")));
        var open =
                new javafx.scene.control.ButtonType(
                        appearance.text("code.structure.open"),
                        javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().setAll(open, javafx.scene.control.ButtonType.CANCEL);
        var openButton = pane.lookupButton(open);
        openButton.setId("code-quick-open-source");
        openButton
                .disableProperty()
                .bind(matches.getSelectionModel().selectedItemProperty().isNull());
        ((Button) pane.lookupButton(javafx.scene.control.ButtonType.CANCEL))
                .setText(appearance.text("settings.cancel"));
        var body = new VBox(8, field, matches);
        body.setPrefSize(530, 330);
        VBox.setVgrow(matches, Priority.ALWAYS);
        pane.setContent(body);
        Runnable filter =
                () -> {
                    String query = field.getText().strip().toLowerCase(Locale.ROOT);
                    matches.getItems()
                            .setAll(
                                    admittedPaths.stream()
                                            .filter(path ->
                                                    path.toLowerCase(Locale.ROOT).contains(query))
                                            .limit(200)
                                            .toList());
                    matches.getSelectionModel().selectFirst();
                };
        field.textProperty().addListener((o, before, after) -> filter.run());
        field.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.DOWN && !matches.getItems().isEmpty()) {
                matches.requestFocus();
                event.consume();
            }
        });
        matches.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER && !openButton.isDisabled()) {
                ((Button) openButton).fire();
                event.consume();
            }
        });
        matches.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY
                    && event.getClickCount() == 2
                    && !openButton.isDisabled()) {
                ((Button) openButton).fire();
            }
        });
        dialog.setResultConverter(
                button -> button == open ? matches.getSelectionModel().getSelectedItem() : null);
        dialog.setOnShown(event -> field.requestFocus());
        dialog.setOnHidden(event -> {
            quickOpenDialog = null;
            child.close();
            String result = dialog.getResult();
            if (result != null
                    && !appearance.isClosed()
                    && codeSelected.getAsBoolean()
                    && admittedPaths.contains(result)) {
                requestSource.accept(new ProjectSourceReader.FileEntry(result));
            }
        });
        filter.run();
        dialog.show();
    }

    public void showFilesFailed() {
        filesReady = false;
        admittedPaths = List.of();
        quickOpenDocument.setDisable(true);
        filesState = State.ERROR;
        refreshSourceView();
        continueReveal();
    }

    public void showFilesUnavailable() {
        filesReady = false;
        filesState = State.UNAVAILABLE;
        refreshSourceView();
        continueReveal();
    }

    public ReadOnlyBooleanProperty solutionSelectedProperty() {
        return solution.selectedProperty();
    }

    public void configureSolution(Runnable refresh) {
        solutionRefresh = new Button();
        describeIcon(
                solutionRefresh,
                "code-solution-refresh",
                "code.solution.refresh",
                "code.solution.refresh.hint",
                CodeIcon.REFRESH,
                false);
        solutionRefresh.setOnAction(event -> refresh.run());
        ((HBox) sourcesPanel.getTop()).getChildren().add(solutionRefresh);
        appearance.onClose(() -> solutionRefresh.setOnAction(null));
        solution.setSelected(true);
        refreshSourceView();
    }

    public void showSolutionLoading() {
        solutionState = State.LOADING;
        solutionTree.setSolutionRefreshing(solutionReady);
        refreshSourceView();
    }

    public void cancelSolutionLoading() {
        solutionState = solutionReady ? State.EMPTY : State.SOLUTION_UNAVAILABLE;
        solutionTree.setSolutionRefreshing(false);
        refreshSourceView();
        continueReveal();
    }

    public void showSolution(ProjectSolution.Snapshot snapshot) {
        solutionTree.showSolution(snapshot);
        solutionReady = true;
        solutionState = State.EMPTY;
        refreshSourceView();
        continueReveal();
    }

    public void showSolutionFailed() {
        solutionReady = false;
        solutionTree.setSolutionRefreshing(false);
        solutionState = State.ERROR;
        refreshSourceView();
        continueReveal();
    }

    private ToggleButton preferredSourceView() {
        return solutionRefresh == null ? files : solution;
    }

    private Button activeRefresh() {
        if (solution.isSelected()) {
            return solutionRefresh;
        }
        return files.isSelected() ? filesRefresh : null;
    }

    private void refreshSourceView() {
        if (filesRefresh == null && solutionRefresh == null) {
            return;
        }
        if (filesRefresh != null) {
            filesRefresh.setVisible(files.isSelected());
            filesRefresh.setManaged(files.isSelected());
            filesRefresh.setDisable(filesState == State.LOADING);
        }
        if (solutionRefresh != null) {
            solutionRefresh.setVisible(solution.isSelected());
            solutionRefresh.setManaged(solution.isSelected());
        }
        if (files.isSelected() && filesReady) {
            sourcesPanel.setCenter(sourceTree);
        } else if (solution.isSelected() && solutionReady) {
            sourcesPanel.setCenter(solutionTree);
        } else {
            sourceNotice.show(solution.isSelected() ? solutionState : filesState);
            sourcesPanel.setCenter(sourceNotice);
        }
        refreshFooter();
    }

    public ReadOnlyBooleanProperty dependenciesSelectedProperty() {
        return dependencies.selectedProperty();
    }

    private void updateTreeState(CodeTreeState updated) {
        if (!treeState.equals(updated)) {
            treeState = updated;
            treeStateChanged.accept(updated);
        }
    }

    private void refreshDiagnosticRows() {
        sourceTree.refreshDiagnostics();
        solutionTree.refreshDiagnostics();
        if (bundledSources != null) {
            bundledSources.refreshDiagnostics();
        }
    }

    public void configureBundledSources(ProjectBundledSources.Selection selection) {
        bundledSources =
                new CodeBundledSources(
                        appearance,
                        selection,
                        treeState.dependencies(),
                        documentDiagnostics,
                        ids -> updateTreeState(treeState.withDependencies(ids)));
        bundledSources.configureOpening(requestSource);
        bundledSources.onFilterChanged(this::cancelPendingReveal);
        bundledSources.showUnavailable();
        dependenciesPanel.setCenter(bundledSources);
        ((HBox) dependenciesPanel.getTop())
                .getChildren()
                .addAll(
                        bundledControl(
                                CodeIcon.ADD,
                                "code-dependencies-add",
                                "code.bundled.add",
                                "code.bundled.addUnavailable"),
                        bundledControl(
                                CodeIcon.REMOVE,
                                "code-dependencies-remove",
                                "code.bundled.remove",
                                "code.bundled.removeUnavailable"));
        observeBundledFocus();
    }

    private Node bundledControl(CodeIcon icon, String id, String label, String hint) {
        final var button = new Button();
        final var tooltip = describeIcon(button, id, label, hint, icon, false);
        button.setDisable(true);
        final var target = new StackPane(button);
        target.setPickOnBounds(true);
        Tooltip.install(target, tooltip);
        appearance.onClose(() -> Tooltip.uninstall(target, tooltip));
        return target;
    }

    public void showBundledSourcesLoading() {
        bundledSources.showLoading();
        refreshFooter();
    }

    public void showBundledSources(ProjectBundledSources.Snapshot snapshot) {
        bundledSources.show(snapshot);
        refreshFooter();
        continueReveal();
    }

    public void showBundledSourcesUnavailable() {
        bundledSources.showUnavailable();
        refreshFooter();
        continueReveal();
    }

    private void observeSourceDocumentFocus() {
        final ChangeListener<Node> focused =
                (observable, before, after) -> {
                    if (inside(before, canvas) || inside(after, canvas)) {
                        refreshFooter();
                    }
                };
        final ChangeListener<Scene> sceneChanged =
                (observable, before, after) -> {
                    if (before != null) {
                        before.focusOwnerProperty().removeListener(focused);
                    }
                    if (after != null) {
                        after.focusOwnerProperty().addListener(focused);
                    }
                    refreshFooter();
                };
        sceneProperty().addListener(sceneChanged);
        sceneChanged.changed(sceneProperty(), null, getScene());
        appearance.onClose(() -> {
            sceneProperty().removeListener(sceneChanged);
            sceneChanged.changed(sceneProperty(), getScene(), null);
            requestSource = null;
        });
    }

    private void observeBundledFocus() {
        final ChangeListener<Node> focused =
                (observable, before, after) -> {
                    if (inside(after, bundledSources)) {
                        useDependencyFooter(true);
                    } else if (inside(after, sourcesPanel)) {
                        useDependencyFooter(false);
                    }
                };
        final ChangeListener<Scene> sceneChanged =
                (observable, before, after) -> {
                    if (before != null) {
                        before.focusOwnerProperty().removeListener(focused);
                    }
                    if (after != null) {
                        after.focusOwnerProperty().addListener(focused);
                    }
                };
        sceneProperty().addListener(sceneChanged);
        sceneChanged.changed(sceneProperty(), null, getScene());
        final InvalidationListener contextChanged =
                ignored -> {
                    if (dependencyFooter) {
                        refreshFooter();
                    }
                };
        bundledSources.selectedItemProperty().addListener(contextChanged);
        final EventHandler<MouseEvent> dependencyClicked = event -> useDependencyFooter(true);
        final EventHandler<MouseEvent> sourcesClicked = event -> useDependencyFooter(false);
        bundledSources.addEventFilter(MouseEvent.MOUSE_PRESSED, dependencyClicked);
        sourcesPanel.addEventFilter(MouseEvent.MOUSE_PRESSED, sourcesClicked);
        appearance.onClose(() -> {
            bundledSources.selectedItemProperty().removeListener(contextChanged);
            bundledSources.removeEventFilter(MouseEvent.MOUSE_PRESSED, dependencyClicked);
            sourcesPanel.removeEventFilter(MouseEvent.MOUSE_PRESSED, sourcesClicked);
            sceneProperty().removeListener(sceneChanged);
            sceneChanged.changed(sceneProperty(), getScene(), null);
        });
    }

    private void useDependencyFooter(boolean active) {
        if (dependencyFooter != active) {
            dependencyFooter = active;
            refreshFooter();
        }
    }

    private static boolean inside(Node descendant, Node container) {
        for (Node node = descendant; node != null; node = node.getParent()) {
            if (node == container) {
                return true;
            }
        }
        return false;
    }

    public ReadOnlyObjectProperty<TabStatusFooter.Content> footerContentProperty() {
        return footerContent.getReadOnlyProperty();
    }

    private void refreshFooter() {
        if (appearance.isClosed()) {
            return;
        }
        if (inside(focusOwner(), canvas)) {
            var summary = canvas.activeSourceDescription();
            if (summary != null) {
                footerContent.set(new TabStatusFooter.Content(summary, summary, null));
                return;
            }
        }
        if (dependencyFooter
                && dependencies.isSelected()
                && bundledSources != null
                && dependenciesPanel.getCenter() == bundledSources) {
            publishFooter(bundledSources.selectionInfo(), "");
            return;
        }
        final boolean showingSolution = solution.isSelected();
        final boolean showingFiles = files.isSelected();
        if (!showingSolution && !showingFiles) {
            final var title = appearance.text("code.title");
            footerContent.set(new TabStatusFooter.Content(title, title, null));
            return;
        }

        final var tree = showingSolution ? solutionTree : sourceTree;
        final var state = showingSolution ? solutionState : filesState;
        final boolean hasTree = sourcesPanel.getCenter() == tree;
        final var selection = hasTree ? tree.selectionInfo() : null;
        if (selection != null) {
            final var message =
                    state == State.LOADING ? appearance.text("code.solution.refreshing") : "";
            publishFooter(selection, message);
            return;
        }

        final var context = new ArrayList<String>();
        context.add(appearance.text(showingSolution ? "code.dock.solution" : "code.dock.files"));
        if (showingSolution && hasTree && !tree.projectName().isEmpty()) {
            context.add(tree.projectName());
        }
        if (hasTree) {
            if (state == State.LOADING) {
                context.add(appearance.text("code.solution.refreshing"));
            } else if (showingSolution && tree.solutionState() == ProjectSolution.State.PARTIAL) {
                context.add(appearance.text("code.solution.partial.detail"));
            } else if (showingSolution
                    && tree.solutionState() == ProjectSolution.State.UNAVAILABLE) {
                context.add(appearance.text("code.solution.unavailable"));
            }
        } else if (state == State.SOLUTION_UNAVAILABLE) {
            context.set(0, appearance.text("code.sources.solutionUnavailable.title"));
        } else {
            context.add(appearance.text("code.sources." + state.key + ".title"));
        }
        final var icon = showingSolution ? CodeIcon.SOLUTION : CodeIcon.FILES;
        footerContent.set(
                new TabStatusFooter.Content(
                        String.join(" · ", context),
                        String.join("\n", context),
                        footerIcons(List.of(icon))));
    }

    private void publishFooter(CodeSources.SelectionInfo selection, String message) {
        final var detail =
                message.isEmpty() ? selection.detail() : selection.detail() + "\n" + message;
        footerContent.set(
                new TabStatusFooter.Content(
                        selection.text(), detail, footerIcons(selection.icons())));
    }

    private Node footerIcons(List<CodeIcon> icons) {
        final var scale = appearance.settings().scale();
        final var size = Math.ceil(12 * scale);
        final var graphic = new HBox(2 * scale);
        graphic.setAlignment(Pos.CENTER_LEFT);
        graphic.setMouseTransparent(true);
        for (final var icon : icons) {
            final var glyph = icon.glyph(appearance);
            glyph.setScaleX(.78 * scale);
            glyph.setScaleY(.78 * scale);
            final var slot = new StackPane(glyph);
            slot.setMinSize(size, size);
            slot.setPrefSize(size, size);
            slot.setMaxSize(size, size);
            graphic.getChildren().add(slot);
        }
        return graphic;
    }

    private BorderPane logsPanel(Node console) {
        if (console == null) {
            return reservedPanel("code-logs-panel", "code.dock.debug.logs");
        }
        var frame = panel("code-logs-panel", heading("code.dock.debug.logs"));
        var scroll = new ScrollPane(console);
        scroll.setId("code-logs-scroll");
        scroll.setMinSize(0, 0);
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        frame.setCenter(scroll);
        frame.setMinHeight(Region.USE_COMPUTED_SIZE);
        return frame;
    }

    private FlowPane commandBar() {
        var bar =
                new FlowPane(
                        commandGroup(CodeIcon.NEW, CodeIcon.OPEN, CodeIcon.SAVE, CodeIcon.SAVE_ALL),
                        commandGroup(CodeIcon.BACK, CodeIcon.FORWARD),
                        commandGroup(CodeIcon.COPY, CodeIcon.PASTE, CodeIcon.CLIPBOARD),
                        commandGroup(CodeIcon.RENAME_SYMBOL),
                        structure,
                        reveal);
        describeIcon(
                reveal,
                "code-reveal-source",
                "code.sources.reveal",
                "code.sources.reveal.hint",
                CodeIcon.REVEAL,
                false);
        reveal.setDisable(true);
        bar.setId("code-command-bar");
        bar.getStyleClass().add("code-toolbar");
        bar.setMinWidth(0);
        bar.setAlignment(Pos.CENTER_LEFT);
        appearance.observe(() -> bar.setAccessibleText(appearance.text("code.commands.label")));
        return bar;
    }

    private void openFileSymbols() {
        documentSymbols.open(pickerOwner, pickerAppearance);
    }

    private void openProjectSymbols() {
        projectSymbols.open(pickerOwner, pickerAppearance);
    }

    private void configureStructureMenu() {
        structure.setId("code-structure-menu");
        structure.getStyleClass().add("studio-command-menu");
        describeIcon(
                structure,
                "code-structure-menu",
                "code.structure.menu",
                null,
                CodeIcon.SOLUTION,
                false);
        structure
                .disableProperty()
                .bind(canvas.canStructureProperty().or(projectSymbols.availableProperty()).not());
        var goToLine = structureItem("goToLine", canvas::goToLine);
        var fileSymbols = structureItem("fileSymbols", this::openFileSymbols);
        var links = structureItem("documentLinks", canvas::showDocumentLinks, DOCUMENT_LINKS);
        var hierarchy = structureItem("callHierarchy", canvas::showCallHierarchy);
        var project = structureItem("projectSymbols", this::openProjectSymbols, PROJECT_SYMBOLS);
        project.disableProperty().bind(projectSymbols.availableProperty().not());
        var expandSelection =
                structureItem("expandSelection", canvas::expandSelection, EXPAND_SELECTION);
        var shrinkSelection =
                structureItem("shrinkSelection", canvas::shrinkSelection, SHRINK_SELECTION);
        shrinkSelection.disableProperty().bind(canvas.canShrinkSelectionProperty().not());
        var fileItems = List.of(goToLine, fileSymbols, links, hierarchy, expandSelection);
        fileItems.forEach(item -> item.disableProperty().bind(canvas.canStructureProperty().not()));
        var foldCurrent = structureItem("foldCurrent", () -> canvas.foldCurrent(true));
        var unfoldCurrent = structureItem("unfoldCurrent", () -> canvas.foldCurrent(false));
        var foldAll = structureItem("foldAll", () -> canvas.foldAll(true));
        var unfoldAll = structureItem("unfoldAll", () -> canvas.foldAll(false));
        for (var item : List.of(foldCurrent, foldAll))
            item.disableProperty().bind(canvas.canFoldProperty().not());
        for (var item : List.of(unfoldCurrent, unfoldAll))
            item.disableProperty().bind(canvas.canUnfoldProperty().not());
        structure
                .getItems()
                .setAll(
                        goToLine,
                        fileSymbols,
                        project,
                        links,
                        hierarchy,
                        new javafx.scene.control.SeparatorMenuItem(),
                        foldCurrent,
                        unfoldCurrent,
                        foldAll,
                        unfoldAll,
                        new javafx.scene.control.SeparatorMenuItem(),
                        expandSelection,
                        shrinkSelection);
        appearance.onClose(() -> {
            structure.disableProperty().unbind();
            shrinkSelection.disableProperty().unbind();
            project.disableProperty().unbind();
            fileItems.forEach(item -> item.disableProperty().unbind());
            List.of(foldCurrent, unfoldCurrent, foldAll, unfoldAll)
                    .forEach(item -> item.disableProperty().unbind());
            structure.getItems().clear();
        });
    }

    private MenuItem structureItem(String key, Runnable action) {
        return structureItem(key, action, null);
    }

    private MenuItem structureItem(String key, Runnable action, KeyCombination shortcut) {
        var item = new MenuItem();
        item.setId("code-structure-" + key);
        appearance.observe(() -> {
            String label = appearance.text("code.structure." + key);
            // The editor handles shortcut dispatch within its workspace.
            item.setText(shortcut == null ? label : label + "  " + shortcut.getDisplayText());
            item.setStyle(appearance.interfaceFontStyle());
        });
        item.setOnAction(event -> action.run());
        return item;
    }

    private HBox commandGroup(CodeIcon... icons) {
        var group = new HBox();
        group.setAlignment(Pos.CENTER_LEFT);
        group.getStyleClass().add("code-toolbar-group");
        for (var icon : icons) {
            String name =
                    switch (icon) {
                        case SAVE_ALL -> "saveAll";
                        case RENAME_SYMBOL -> "renameSymbol";
                        default -> icon.name().toLowerCase(java.util.Locale.ROOT);
                    };
            var button = new Button();
            String help =
                    switch (icon) {
                        case BACK -> "code.commands.back.hint";
                        case FORWARD -> "code.commands.forward.hint";
                        case NEW -> "code.commands.new.hint";
                        case SAVE -> "code.commands.save.hint";
                        case SAVE_ALL -> "code.commands.saveAll.hint";
                        case OPEN -> "code.commands.quickOpen.hint";
                        case RENAME_SYMBOL -> "code.commands.renameSymbol.hint";
                        default -> null;
                    };
            var tooltip =
                    describeIcon(
                            button,
                            "code-command-" + name,
                            icon == CodeIcon.OPEN
                                    ? "code.commands.quickOpen"
                                    : "code.commands." + name,
                            help,
                            icon,
                            help == null);
            button.setDisable(true);
            if (icon == CodeIcon.BACK) {
                backDocument = button;
            } else if (icon == CodeIcon.FORWARD) {
                forwardDocument = button;
            } else if (icon == CodeIcon.NEW) {
                newDocument = button;
            } else if (icon == CodeIcon.OPEN) {
                quickOpenDocument = button;
            } else if (icon == CodeIcon.SAVE) {
                saveDocument = button;
            } else if (icon == CodeIcon.SAVE_ALL) {
                saveAllDocuments = button;
            } else if (icon == CodeIcon.RENAME_SYMBOL) {
                renameSymbol = button;
            }
            var target = new StackPane(button);
            target.setPickOnBounds(true);
            Tooltip.install(target, tooltip);
            appearance.onClose(() -> Tooltip.uninstall(target, tooltip));
            group.getChildren().add(target);
        }
        return group;
    }

    private ToggleButton iconToggle(String id, String label, CodeIcon icon) {
        var button = new ToggleButton();
        describeIcon(button, id, label, null, icon, false);
        return button;
    }

    private Tooltip describeIcon(
            ButtonBase button,
            String id,
            String key,
            String helpKey,
            CodeIcon icon,
            boolean unavailable) {
        button.setId(id);
        p.studio.ui.javafx.components.StudioIconButton.visual(button, icon, appearance);
        var tooltip = new Tooltip();
        button.setTooltip(tooltip);
        appearance.observe(() -> {
            String label = appearance.text(key);
            String description = helpKey == null ? label : appearance.text(helpKey);
            if (unavailable) {
                description =
                        appearance.text(
                                "code.commands.disabled",
                                label,
                                appearance.text("code.commands.unavailable"));
            }
            tooltip.setText(description);
            button.setAccessibleText(label);
            button.setAccessibleHelp(description);
        });
        appearance.onClose(tooltip::hide);
        return tooltip;
    }

    private void bindProblemCount(CodeProblems panel) {
        var count = new Label();
        count.getStyleClass().add("code-problems-count");
        var graphic = new HBox(3, problems.getGraphic(), count);
        graphic.setAlignment(Pos.CENTER);
        problems.setGraphic(graphic);
        Runnable update =
                () -> {
                    int value = panel.countProperty().get();
                    count.setVisible(value >= 0);
                    count.setManaged(value >= 0);
                    count.setText(value < 0 ? "" : Integer.toString(value));
                    var title = appearance.text("code.dock.debug.problems");
                    var help = value < 0 ? title : appearance.text("code.problems.count", value);
                    problems.getTooltip().setText(help);
                    problems.setAccessibleText(help);
                    problems.setAccessibleHelp(help);
                };
        InvalidationListener changed = ignored -> update.run();
        panel.countProperty().addListener(changed);
        appearance.onClose(() -> panel.countProperty().removeListener(changed));
        appearance.observe(update);
    }

    private ToggleButton debugToggle(String name, String helpKey, CodeIcon icon) {
        var button = new ToggleButton();
        describeIcon(button, "code-show-" + name, "code.dock.debug." + name, helpKey, icon, false);
        button.getStyleClass().add("code-debug-toggle");
        return button;
    }

    private static VBox rail(String side, List<? extends Node> upper, ToggleButton lower) {
        var top = new VBox();
        top.getChildren().addAll(upper);
        top.setId("code-" + side + "-rail-top");
        top.getStyleClass().add("code-rail-group");
        var bottom = new VBox(lower);
        bottom.setId("code-" + side + "-rail-bottom");
        bottom.getStyleClass().add("code-rail-group");
        var space = new Region();
        VBox.setVgrow(space, Priority.ALWAYS);
        var rail = new VBox(top, space, bottom);
        rail.setId("code-" + side + "-rail");
        rail.getStyleClass().add("code-rail");
        return rail;
    }

    private Label heading(String title) {
        var label = new Label();
        appearance.bindText(label, title);
        return label;
    }

    private static BorderPane panel(String id, Label title) {
        var frame = new BorderPane();
        frame.setId(id);
        frame.setMinSize(0, 0);
        frame.getStyleClass().add("code-dock-panel");
        title.setMinWidth(0);
        title.getStyleClass().add("code-pane-title");
        HBox.setHgrow(title, Priority.ALWAYS);
        var header = new HBox(title);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("code-pane-heading");
        frame.setTop(header);
        return frame;
    }

    private BorderPane reservedPanel(String id, String title) {
        var frame = panel(id, heading(title));
        frame.setMinHeight(Region.USE_PREF_SIZE);
        var tooltip = new Tooltip();
        Tooltip.install(frame, tooltip);
        appearance.observe(() -> {
            String description = appearance.text("code.dock.reserved");
            frame.setAccessibleHelp(description);
            tooltip.setText(description);
        });
        appearance.onClose(() -> {
            tooltip.hide();
            Tooltip.uninstall(frame, tooltip);
        });
        return frame;
    }

    private void refreshSourceTitle() {
        sourcesHeading.setText(
                appearance.text(solution.isSelected() ? "code.dock.solution" : "code.dock.files"));
    }

    private void refreshSideViews(ToggleButton trigger) {
        Node priorFocus = focusOwner();
        leftDock.show(sourceViews.getSelectedToggle() != null, dependencies.isSelected());
        rightDock.show(rightTop.isSelected(), rightBottom.isSelected());
        documentSymbols.showPanel(rightBottom.isSelected());
        refreshColumns();
        recoverDetachedFocus(priorFocus, trigger);
    }

    private void refreshColumns() {
        var items = columns.getItems();
        boolean showLeft = !leftDock.getItems().isEmpty();
        boolean showRight = !rightDock.getItems().isEmpty();
        boolean hadLeft = items.contains(leftDock);
        boolean hadRight = items.contains(rightDock);
        if (showLeft == hadLeft && showRight == hadRight) {
            return;
        }
        if (showLeft && !hadLeft) {
            items.addFirst(leftDock);
        } else if (!showLeft && hadLeft) {
            items.remove(leftDock);
        }
        if (showRight && !hadRight) {
            items.addLast(rightDock);
        } else if (!showRight && hadRight) {
            items.remove(rightDock);
        }
        columns.restorePositions();
    }

    private double[] preferredColumnPositions() {
        var items = columns.getItems();
        boolean showLeft = items.contains(leftDock);
        boolean showRight = items.contains(rightDock);
        if (showLeft && showRight) {
            return new double[] {layout.leftWidth(), 1 - layout.rightWidth()};
        }
        if (showLeft) {
            return new double[] {layout.leftWidth()};
        }
        return showRight ? new double[] {1 - layout.rightWidth()} : new double[0];
    }

    private void rememberColumnDivider(int index) {
        double position = columns.getDividerPositions()[index];
        if (index == 0 && columns.getItems().contains(leftDock)) {
            rememberDivider(
                    Divider.LEFT_WIDTH, Math.min(position, Math.nextDown(1 - layout.rightWidth())));
        } else {
            rememberDivider(
                    Divider.RIGHT_WIDTH,
                    Math.min(1 - position, Math.nextDown(1 - layout.leftWidth())));
        }
    }

    private void rememberDivider(Divider divider, double position) {
        var updated =
                new CodeLayout(
                        divider == Divider.LEFT_WIDTH ? position : layout.leftWidth(),
                        divider == Divider.RIGHT_WIDTH ? position : layout.rightWidth(),
                        divider == Divider.LEFT_DOCK ? position : layout.leftDivider(),
                        divider == Divider.RIGHT_DOCK ? position : layout.rightDivider(),
                        divider == Divider.EDITOR ? position : layout.editorDivider(),
                        divider == Divider.LOWER ? position : layout.lowerDivider(),
                        divider == Divider.STACK_MEMORY ? position : layout.stackMemoryDivider(),
                        divider == Divider.PROBLEMS ? position : layout.problemsDivider());
        if (!updated.equals(layout)) {
            layout = updated;
            layoutChanged.accept(updated);
        }
    }

    private void refreshDebugViews(ToggleButton trigger) {
        Node priorFocus = focusOwner();
        debugDeck.show(analysis.isSelected(), logs.isSelected());
        boolean showDebug = analysis.isSelected() || logs.isSelected();
        problemsDeck.show(showDebug, problems.isSelected());
        boolean showExisting = showDebug || problems.isSelected();
        referencesDeck.show(showExisting, references.isSelected());
        editorDeck.show(true, showExisting || references.isSelected());
        recoverDetachedFocus(priorFocus, trigger);
    }

    private Node focusOwner() {
        return getScene() == null ? null : getScene().getFocusOwner();
    }

    private void recoverDetachedFocus(Node prior, ToggleButton trigger) {
        if (prior != null && prior.getScene() == null && trigger != null) {
            trigger.requestFocus();
        }
    }

    private void bindColumnWidths() {
        var left =
                Bindings.createDoubleBinding(
                        () ->
                                appearance.settings().scale() >= 1.5
                                        ? Math.min(
                                                columns.getWidth() * .27,
                                                18 * files.getFont().getSize())
                                        : Math.min(
                                                columns.getWidth() * .10,
                                                12 * files.getFont().getSize()),
                        columns.widthProperty(),
                        files.fontProperty(),
                        appearance.settingsProperty());
        var right =
                Bindings.createDoubleBinding(
                        () -> Math.min(columns.getWidth() * .10, 12 * rightTop.getFont().getSize()),
                        columns.widthProperty(),
                        rightTop.fontProperty());
        var center =
                Bindings.createDoubleBinding(
                        () ->
                                Math.min(
                                        columns.getWidth()
                                                * (columns.getItems().size() == 3 ? .40 : .48),
                                        18 * files.getFont().getSize()),
                        columns.widthProperty(),
                        columns.getItems(),
                        files.fontProperty());
        ChangeListener<p.studio.ui.javafx.appearance.PresentationSettings> restoreScale =
                (value, before, after) -> {
                    if (before.scale() != after.scale()) columns.restorePositions();
                };
        appearance.settingsProperty().addListener(restoreScale);
        leftDock.minWidthProperty().bind(left);
        rightDock.minWidthProperty().bind(right);
        editorColumn.minWidthProperty().bind(center);
        appearance.onClose(() -> {
            appearance.settingsProperty().removeListener(restoreScale);
            leftDock.minWidthProperty().unbind();
            rightDock.minWidthProperty().unbind();
            editorColumn.minWidthProperty().unbind();
            left.dispose();
            right.dispose();
            center.dispose();
        });
    }

    private void reserveProjectHeight() {
        reserveNoticeHeight(sourcesPanel, sourceNotice, .43);
        reserveNoticeHeight(dependenciesPanel, dependencyNotice, .43);
        reserveNoticeHeight(canvas, documentNotice, .49);
        var controls = (Region) editorColumn.getBottom();
        var minimum =
                Bindings.createDoubleBinding(
                        () -> {
                            double sideHeight =
                                    Math.max(dockHeight(leftDock), dockHeight(rightDock));
                            double editorHeight =
                                    dockHeight(editorDeck)
                                            + controls.prefHeight(editorColumn.getWidth());
                            return Math.ceil(Math.max(sideHeight, editorHeight));
                        },
                        widthProperty(),
                        controls.heightProperty(),
                        editorColumn.widthProperty(),
                        leftDock.getItems(),
                        rightDock.getItems(),
                        editorDeck.getItems(),
                        debugDeck.getItems(),
                        problemsDeck.getItems(),
                        referencesDeck.getItems(),
                        sourcesPanel.minHeightProperty(),
                        dependenciesPanel.minHeightProperty(),
                        canvas.minHeightProperty(),
                        appearance.settingsProperty());
        minHeightProperty().bind(minimum);
        appearance.onClose(() -> {
            minHeightProperty().unbind();
            minimum.dispose();
        });
    }

    private double dockHeight(CodeSplit dock) {
        double height =
                dock.getOrientation() == Orientation.VERTICAL
                        ? dock.getItems().stream().mapToDouble(this::viewHeight).sum()
                        : dock.getItems().stream().mapToDouble(this::viewHeight).max().orElse(0);
        return height
                + (dock.getOrientation() == Orientation.VERTICAL && dock.getItems().size() == 2
                        ? 8
                        : 0);
    }

    private double viewHeight(Node node) {
        if (node instanceof CodeSplit split) {
            return dockHeight(split);
        }
        var view = (BorderPane) node;
        return view.minHeight(view.getWidth());
    }

    private void reserveNoticeHeight(BorderPane view, Notice notice, double fallbackShare) {
        var sizing =
                new ArrayList<Observable>(
                        List.of(
                                widthProperty(),
                                view.widthProperty(),
                                view.centerProperty(),
                                notice.widthProperty(),
                                notice.paddingProperty(),
                                notice.spacingProperty(),
                                notice.title.fontProperty(),
                                notice.title.textProperty(),
                                notice.title.managedProperty(),
                                notice.detail.fontProperty(),
                                notice.detail.textProperty(),
                                notice.progress.managedProperty(),
                                appearance.settingsProperty()));
        if (view.getTop() instanceof Region heading) {
            sizing.add(heading.heightProperty());
        }
        if (view == canvas) {
            sizing.add(canvas.tabsMinHeightProperty());
        }
        var height =
                Bindings.createDoubleBinding(
                        () -> {
                            double width =
                                    view.getWidth() > 0
                                            ? view.getWidth()
                                            : Math.max(getWidth(), 640) * fallbackShare;
                            if (view.getCenter() != notice) {
                                return view == canvas ? canvas.openMinimumHeight(width) : 0.;
                            }
                            double headingHeight =
                                    view.getTop() == null ? 0 : view.getTop().prefHeight(width);
                            return notice.contentHeight(width) + headingHeight;
                        },
                        sizing.toArray(Observable[]::new));
        view.minHeightProperty().bind(height);
        appearance.onClose(() -> {
            view.minHeightProperty().unbind();
            height.dispose();
        });
    }

    private void refreshReveal() {
        var document = canvas.activeDocumentProperty().get();
        reveal.setDisable(document == null || document.path() == null);
    }

    private void revealActiveDocument() {
        var document = canvas.activeDocumentProperty().get();
        if (document == null || document.path() == null) {
            return;
        }
        cancelPendingReveal();
        canvas.keepActiveDocument();
        var reference = canvas.activeReference();
        if (document.sourceOrigin() == ProjectSourceReader.Origin.SDK
                || document.sourceOrigin() == ProjectSourceReader.Origin.CORE) {
            startReveal(new PendingReveal(document, reference, Navigator.DEPENDENCIES));
        } else {
            var navigator =
                    !navigationAvailable
                                    && (solution.isSelected()
                                            || sourceViews.getSelectedToggle() == null
                                                    && preferredSourceView() == solution)
                            ? Navigator.SOLUTION
                            : Navigator.FILES;
            startReveal(new PendingReveal(document, reference, navigator));
        }
    }

    private void startReveal(PendingReveal request) {
        switch (request.navigator()) {
            case FILES -> files.setSelected(true);
            case SOLUTION -> solution.setSelected(true);
            case DEPENDENCIES -> dependencies.setSelected(true);
        }
        pendingReveal = request;
        continueReveal();
    }

    private void continueReveal() {
        var request = pendingReveal;
        if (request == null) {
            return;
        }
        pendingReveal = null;
        boolean navigatorSelected =
                switch (request.navigator()) {
                    case FILES -> files.isSelected();
                    case SOLUTION -> solution.isSelected();
                    case DEPENDENCIES -> dependencies.isSelected();
                };
        if (isDisabled()
                || appearance.isClosed()
                || !codeSelected.getAsBoolean()
                || !navigatorSelected
                || canvas.activeDocumentProperty().get() != request.document()) {
            return;
        }
        var document = request.document();
        var reference = request.reference();
        boolean found =
                switch (request.navigator()) {
                    case FILES ->
                            (filesReady || navigationAvailable)
                                    && sourceTree.reveal(document, reference);
                    case SOLUTION -> solutionReady && solutionTree.reveal(document, reference);
                    case DEPENDENCIES ->
                            bundledSources != null
                                    && reference != null
                                    && reference.kind() == CodeDocumentRef.Kind.INSTALLED
                                    && bundledSources.reveal(reference.value());
                };
        if (found) {
            useDependencyFooter(request.navigator() == Navigator.DEPENDENCIES);
            clearRevealNotice();
        } else if (revealLoading(request.navigator())) {
            pendingReveal = request;
        } else if (request.navigator() == Navigator.SOLUTION) {
            startReveal(new PendingReveal(document, reference, Navigator.FILES));
        } else {
            documentNotice.show(State.REVEAL_UNAVAILABLE);
            showDocumentNotice(true);
        }
    }

    private boolean revealLoading(Navigator navigator) {
        return switch (navigator) {
            case FILES -> filesState == State.LOADING;
            case SOLUTION -> solutionState == State.LOADING;
            case DEPENDENCIES -> bundledSources != null && bundledSources.isLoading();
        };
    }

    public void cancelPendingReveal() {
        pendingReveal = null;
        clearRevealNotice();
    }

    private void clearRevealNotice() {
        if (!appearance.isClosed() && documentNotice.state == State.REVEAL_UNAVAILABLE) {
            clearDocumentOpening();
        }
    }

    private void focusAcrossPanes(KeyEvent event) {
        final boolean sourceComposing =
                sourcesPanel.getCenter() instanceof CodeSources currentTree
                        && currentTree.isFilterComposing(event.getTarget());
        final boolean dependencyComposing =
                bundledSources != null && bundledSources.isFilterComposing(event.getTarget());
        if (sourceComposing || dependencyComposing) {
            if (isTabSwitch(event)) {
                event.consume();
            }
            return;
        }
        boolean expand = EXPAND_SELECTION.match(event);
        if ((expand || SHRINK_SELECTION.match(event))
                && canvas.structuralSelectionShortcut(event, expand)) {
            event.consume();
            return;
        }
        if (PROJECT_SYMBOLS.match(event) && projectSymbols.availableProperty().get()) {
            openProjectSymbols();
            event.consume();
            return;
        }
        if (DOCUMENT_LINKS.match(event) && canvas.canStructureProperty().get()) {
            canvas.showDocumentLinks();
            event.consume();
            return;
        }
        if (QUICK_OPEN.match(event) || GO_TO_LINE.match(event) || FILE_SYMBOLS.match(event)) {
            if (QUICK_OPEN.match(event)) quickOpen();
            else if (FILE_SYMBOLS.match(event)) openFileSymbols();
            else canvas.goToLine();
            event.consume();
            return;
        }
        if (NEW.match(event) && canvas.canNewProperty().get()) {
            if (!canvas.isComposing()) canvas.newDraft();
            event.consume();
            return;
        }
        if (SAVE_ALL.match(event) || CONTROL_SAVE_ALL.match(event)) {
            if (!canvas.isComposing()) {
                canvas.saveAll();
            }
            event.consume();
            return;
        }
        final var refresh = activeRefresh();
        final boolean dependencyTarget =
                event.getTarget() instanceof Node target && inside(target, bundledSources);
        if (event.getCode() == KeyCode.F5
                && !event.isControlDown()
                && !event.isMetaDown()
                && !event.isAltDown()
                && !event.isShiftDown()
                && refresh != null
                && !dependencyTarget) {
            if (canvas.isComposing()) {
                return;
            }
            useDependencyFooter(false);
            refresh.fire();
            event.consume();
            return;
        }
        if (event.getCode() != KeyCode.F6
                || event.isControlDown()
                || event.isMetaDown()
                || event.isAltDown()
                || !(event.getTarget() instanceof Node target)) {
            return;
        }
        if (isInsideCanvas(target)) {
            if (canvas.isComposing()) {
                return;
            }
            if (sourceViews.getSelectedToggle() == null && !dependencies.isSelected()) {
                preferredSourceView().setSelected(true);
            }
            if (sourceViews.getSelectedToggle() != null) {
                if (sourcesPanel.getCenter() instanceof CodeSources currentTree) {
                    currentTree.focusNavigation();
                } else {
                    sourceNotice.requestFocus();
                }
            } else if (bundledSources != null && dependenciesPanel.getCenter() == bundledSources) {
                bundledSources.focusNavigation();
            } else if (navigationAvailable) {
                inspector.focusNavigation();
            } else {
                dependencyNotice.requestFocus();
            }
        } else if (!canvas.focusEditor()) {
            documentNotice.requestFocus();
        }
        event.consume();
    }

    static boolean isTabSwitch(KeyEvent event) {
        return event.isControlDown()
                && !event.isAltDown()
                && !event.isMetaDown()
                && switch (event.getCode()) {
                    case TAB, PAGE_UP, PAGE_DOWN -> true;
                    default -> false;
                };
    }

    private boolean isInsideCanvas(Node target) {
        for (Node node = target; node != null; node = node.getParent()) {
            if (node == canvas) {
                return true;
            }
        }
        return false;
    }

    void showNotices(State state) {
        cancelPendingReveal();
        navigationAvailable = false;
        sourcesPanel.setCenter(sourceNotice);
        dependenciesPanel.setCenter(dependencyNotice);
        refreshReveal();
        sourceNotice.show(state);
        dependencyNotice.show(state);
        documentNotice.show(state);
        showDocumentNotice(state == State.ERROR || state == State.LOADING);
    }

    void showNavigation(List<CodeSources.Item> items, List<CodeDependencies.Entry> entries) {
        navigationAvailable = true;
        sourceTree.show(items);
        inspector.show(entries);
        sourcesPanel.setCenter(sourceTree);
        dependenciesPanel.setCenter(inspector);
        refreshReveal();
    }

    void addPreviewDependencyAction(Button action) {
        inspector.addPreviewAction(action);
    }

    void showDependencyOperation(
            CodeDependencies.Operation status, String library, Runnable cancel) {
        inspector.showOperation(status, library, cancel);
    }

    private void openFromNavigation(CodeDocuments.Document document) {
        openDocument(document);
        canvas.focusEditor();
    }

    void openDocument(CodeDocuments.Document document) {
        documentNotice.show(State.EMPTY);
        canvas.open(document);
    }

    public void configureCodeActivation(Runnable selectCode) {
        this.selectCode = java.util.Objects.requireNonNull(selectCode);
    }

    public void openBehaviourSource(String module, String type) {
        selectCode.run();
        canvas.openBehaviourSource(module, type);
    }

    /** Opens a public documentation destination in the Code workspace. */
    public void openDocumentation(String destination) {
        selectCode.run();
        rightTop.setSelected(true);
        documentation.openLink(destination);
    }

    public void configureDocumentationProject(String identity) {
        documentation.configureProject(identity);
    }

    public void configureLanguagePresentation(Executor executor) {
        documentation.configure(executor);
        canvas.configureLanguagePresentation(executor);
        documentSymbols.configure(executor);
        projectSymbols.configure(executor);
        syncLanguageVisibility();
    }

    public void setRestoringDocumentBindings(boolean restoring) {
        canvas.setRestoringDocumentBindings(restoring);
    }

    public void syncLanguageVisibility() {
        boolean visible = codeSelected.getAsBoolean() && !isDisabled();
        canvas.setLanguageVisible(visible);
        projectSymbols.visible(visible);
    }

    public void configureEditorZoom(CodeEditorState initial, Consumer<CodeEditorState> changed) {
        canvas.configureEditorZoom(initial, changed);
    }

    public void showBreakpointBindings(
            List<p.studio.api.execution.DebugBreakpointBinding> bindings) {
        canvas.showBreakpointBindings(bindings);
    }

    public void showCompiledDebugSources(DebugSources sources) {
        if (java.util.Objects.equals(compiledSources, sources)) return;
        compiledSources = sources;
        canvas.retainCapturedExecutionSources(sources == null ? List.of() : sources.sources());
        if (compiledSourcePicker != null) compiledSourcePicker.close();
        debugInspection.compiledSources(
                sources != null && sources.sources().stream().anyMatch(s -> s.reference() != null),
                this::showCompiledSourcePicker);
    }

    private void showCompiledSourcePicker() {
        var catalogue = compiledSources;
        if (compiledSourcePicker != null || catalogue == null || getScene() == null) return;
        var picker = new Dialog<Source>();
        var style = appearance.child();
        compiledSourcePicker = picker;
        picker.initOwner(getScene().getWindow());
        picker.initModality(Modality.NONE);
        picker.setTitle(style.text("code.debug.compiledSources"));
        var pane = picker.getDialogPane();
        style.attach(pane);
        var choices = new ListView<Source>();
        choices.setId("debug-compiled-source-list");
        choices.setAccessibleText(picker.getTitle());
        choices.getItems()
                .setAll(
                        catalogue.sources().stream()
                                .filter(s -> s.reference() != null)
                                .sorted(
                                        java.util.Comparator.comparing(Source::logicalPath)
                                                .thenComparing(Source::kind))
                                .toList());
        choices.setCellFactory(ignored ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(Source source, boolean empty) {
                        super.updateItem(source, empty);
                        setText(empty || source == null ? null : source.logicalPath());
                    }
                });
        choices.getSelectionModel().selectFirst();
        pane.setContent(choices);
        pane.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        pane.lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(choices.getSelectionModel().selectedItemProperty().isNull());
        picker.setResultConverter(button ->
                button == ButtonType.OK ? choices.getSelectionModel().getSelectedItem() : null);
        picker.setOnHidden(event -> {
            compiledSourcePicker = null;
            pane.lookupButton(ButtonType.OK).disableProperty().unbind();
            style.close();
            if (picker.getResult() != null) openCompiledSource(catalogue, picker.getResult());
        });
        picker.show();
        choices.requestFocus();
    }

    private void openCompiledSource(DebugSources catalogue, Source source) {
        if (compiledSources != catalogue || appearance.isClosed()) return;
        if (CodeExecutionSource.capturedTab(source)) {
            canvas.select(canvas.openCapturedExecutionSource(source), true);
            return;
        }
        var request = CodeExecutionSource.openRequest(source);
        var opener = executionSourceOpening;
        if (request == null || opener == null) return;
        var opened = new java.util.concurrent.atomic.AtomicReference<String>();
        BooleanSupplier current = () -> compiledSources == catalogue && !appearance.isClosed();
        opener.open(
                request,
                current,
                () -> !current.getAsBoolean(),
                snapshot -> {
                    if (!source.sha256().equals(snapshot.format().sha256())) return false;
                    opened.set(snapshot.id());
                    return true;
                },
                status -> {
                    if (!current.getAsBoolean()) return;
                    if (status == DefinitionStatus.FOUND && opened.get() != null)
                        canvas.select(opened.get(), true);
                    else if (status == DefinitionStatus.STALE)
                        showDocumentOpenFailure(ProjectSourceReader.Issue.CHANGED);
                    else if (status == DefinitionStatus.UNAVAILABLE)
                        showDocumentOpenFailure(ProjectSourceReader.Issue.UNAVAILABLE);
                });
    }

    private void showExecutionLocation(
            p.studio.api.execution.ExecutionDiagnostic.Excerpt location) {
        if (canvas.showExecutionLocation(location)
                || location == null
                || canvas.hasExecutionSource(location)) return;
        var source = CodeExecutionSource.confirmed(location);
        if (source != null) {
            if (CodeExecutionSource.capturedTab(source)) {
                canvas.openCapturedExecutionSource(source);
                return;
            }
            var request = CodeExecutionSource.openRequest(source);
            if (request != null && executionSourceOpening != null) {
                executionSourceOpening.open(
                        request,
                        () -> canvas.currentExecutionLocation(location),
                        () -> !canvas.currentExecutionLocation(location),
                        snapshot -> source.sha256().equals(snapshot.format().sha256()),
                        status -> {
                            if (status == DefinitionStatus.FOUND
                                    && canvas.currentExecutionLocation(location))
                                canvas.showExecutionLocation(location);
                        });
            }
            return;
        }
        if (location.source() != null
                || requestSource == null
                || !"source".equals(location.sourceKind())
                || !"available".equals(location.availability())
                || location.logicalPath().startsWith("@")) return;
        requestSource.accept(new ProjectSourceReader.FileEntry(location.logicalPath()));
    }

    public void showDebugState(
            p.studio.api.execution.ExecutionController controller,
            p.studio.api.execution.ExecutionState state) {
        boolean locked = controller != null && controller.ownsExecution();
        canvas.setExecutionEditingLocked(locked);
        if (locked) debugSourcesNeedRebinding = true;
        else if (debugSourcesNeedRebinding
                && requestSource != null
                && codeSelected.getAsBoolean()) {
            debugSourcesNeedRebinding = false;
            canvas.unboundProjectSources().forEach(requestSource);
        }
        canvas.setBreakpointMutationEnabled(
                state != p.studio.api.execution.ExecutionState.PREPARING
                        && state != p.studio.api.execution.ExecutionState.CONNECTING
                        && state != p.studio.api.execution.ExecutionState.PAUSING
                        && state != p.studio.api.execution.ExecutionState.RESUMING
                        && state != p.studio.api.execution.ExecutionState.STOPPING);
        debugInspection.show(controller, state);
    }

    public void revealDebugInspection() {
        analysis.setSelected(true);
    }

    public boolean debugStepShortcut(p.studio.api.execution.DebugInspection.Step step) {
        return debugInspection.shortcut(step);
    }

    public void setBreakpointMutationAllowed(java.util.function.BooleanSupplier allowed) {
        canvas.setBreakpointMutationAllowed(allowed);
    }

    public void configureEditorIndentation(EditorIndentationSetup indentation) {
        canvas.configureIndentation(indentation);
    }

    public void configureDocumentOpening(
            Consumer<ProjectSourceReader.Request> open,
            Runnable manualSelection,
            BiConsumer<String, CodeDocumentRef> documentClosed,
            Runnable reordered,
            BiConsumer<CodeDocumentRef, Boolean> pinned,
            BooleanSupplier codeSelected) {
        this.codeSelected = codeSelected;
        requestSource =
                request -> {
                    canvas.navigation().cancel();
                    cancelPendingReveal();
                    open.accept(request);
                };
        sourceTree.configureOpening(requestSource);
        solutionTree.configureOpening(requestSource);
        if (bundledSources != null) {
            bundledSources.configureOpening(requestSource);
        }
        canvas.onDocumentIntent(manualSelection, documentClosed, reordered, pinned);
        observeSourceDocumentFocus();
        clearDocumentOpening();
    }

    @FunctionalInterface
    public interface NavigationOpen {
        void open(
                ProjectSourceReader.Request request,
                BooleanSupplier current,
                BooleanSupplier cancelled,
                java.util.function.Predicate<ProjectSourceReader.Snapshot> accepts,
                Consumer<DefinitionStatus> complete);
    }

    public void configureSymbolNavigation(
            javafx.stage.Window owner, Supplier<AppearanceContext> dialogs) {
        pickerOwner = owner;
        pickerAppearance = dialogs;
        quickOpenDocument.setDisable(!filesReady);
        canvas.configureSymbolNavigation(owner, dialogs);
    }

    public void configureDefinitionOpening(NavigationOpen open) {
        canvas.navigation().opener(open);
        executionSourceOpening = open;
    }

    public void cancelDefinitionOpening() {
        canvas.navigation().cancel();
    }

    public void showDocumentOpening() {
        documentNotice.show(State.LOADING);
        showDocumentNotice(true);
    }

    public void showDocumentOpenFailure(ProjectSourceReader.Issue issue) {
        String reason = issue.name().toLowerCase(Locale.ROOT);
        documentNotice.show(State.ERROR, "code.documents.error." + reason);
        showDocumentNotice(true);
    }

    public void showDocumentOpenBusy() {
        documentNotice.show(State.ERROR, "code.documents.error.busy");
        showDocumentNotice(true);
    }

    private void showDocumentNotice(boolean preserveDocument) {
        canvas.showNotice(preserveDocument, documentNotice.statusKey());
    }

    public void clearDocumentOpening() {
        documentNotice.show(State.EMPTY);
        canvas.showOpenDocuments();
    }

    public static final class PreparedSource {
        final ProjectSourceReader.Snapshot snapshot;
        final String language;
        final String displayed;
        final List<CodeMarkup.Span> markup;
        final CodeLanguagePresentation.Paint paint;

        private PreparedSource(
                ProjectSourceReader.Snapshot snapshot,
                String language,
                String displayed,
                List<CodeMarkup.Span> markup,
                CodeLanguagePresentation.Paint paint) {
            this.snapshot = snapshot;
            this.language = language;
            this.displayed = displayed;
            this.markup = markup;
            this.paint = paint;
        }

        public ProjectSourceReader.Snapshot snapshot() {
            return snapshot;
        }
    }

    /** Prepares styled ranges on the source read worker, without accessing the scene. */
    public static PreparedSource prepareSource(
            ProjectSourceReader.Snapshot source, Optional<ViewPresentation> initial) {
        var displayed = source.text().replace("\r\n", "\n").replace('\r', '\n');
        var language = CodeMarkup.language(source.path());
        if (language != null) {
            return new PreparedSource(
                    source, language, displayed, CodeMarkup.scan(displayed, language), null);
        }
        var paint =
                initial.map(value -> CodeLanguagePresentation.prepareInitial(value, displayed))
                        .orElse(null);
        return new PreparedSource(source, source.languageId(), displayed, List.of(), paint);
    }

    /** Save feedback receives a message key or null to clear the previous document notice. */
    /** Transitional handoff prompt; remove when automation confirmation is owned by the editor. */
    public java.util.concurrent.CompletionStage<Boolean> confirmHandoffLineEndings(
            java.util.List<String> paths) {
        return canvas.confirmHandoffLineEndings(paths);
    }

    public void configureInstalledSources(ProjectSourceReader reader, Executor executor) {
        canvas.configureInstalledSources(reader, executor, this::showDocumentOpenFailure);
    }

    public void configureDocumentEditing(
            Executor executor,
            javafx.stage.Window owner,
            Supplier<AppearanceContext> dialogs,
            Consumer<String> saveFeedback) {
        canvas.configureEditing(executor, owner, dialogs, saveFeedback);
    }

    public void configureHighlightContext(p.studio.api.session.ProjectHighlightContext context) {
        canvas.configureHighlightContext(context);
        documentSymbols.context(context);
        projectSymbols.context(context);
    }

    public void configureWorkspaceEdits(ProjectDocuments documents, Consumer<Boolean> fence) {
        canvas.configureWorkspaceEdits(documents, fence);
    }

    public void configureDocumentDrafts(
            Supplier<ProjectDocuments.Editor> create, Consumer<CodeDocumentRef> bound) {
        canvas.configureDrafts(create, bound);
    }

    public void configureFileActions(
            Executor executor,
            javafx.stage.Window owner,
            Supplier<AppearanceContext> dialogs,
            ProjectFiles files,
            ProjectDocuments documents,
            ProjectSourceCreation templates,
            String projectName,
            Consumer<String> feedback,
            Consumer<ProjectDocuments.FileResult> changed) {
        var actions =
                new CodeFileActions(
                        appearance,
                        dialogs,
                        owner,
                        executor,
                        files,
                        documents,
                        templates,
                        projectName,
                        () -> !isDisabled() && canvas.manualFileActionsAllowed(),
                        feedback,
                        changed,
                        solutionTree::solutionImpact,
                        canvas::fenceSourceRelocation,
                        canvas::canRelocateSource);
        canvas.configureFileMutationPending(actions::busy);
        sourceTree.configureContextMenu(item -> actions.menu(item, false));
        solutionTree.configureContextMenu(item -> actions.menu(item, true));
        sourceNotice.setOnContextMenuRequested(event -> {
            var menu = actions.menu(null, solution.isSelected());
            if (!menu.getItems().isEmpty())
                menu.show(sourceNotice, event.getScreenX(), event.getScreenY());
            event.consume();
        });
        appearance.onClose(() -> sourceNotice.setOnContextMenuRequested(null));
    }

    public record RelocatedDocument(
            String previousId,
            String previousPath,
            CodeDocumentRef previousReference,
            CodeDocumentRef reference) {}

    public void onDocumentRelocated(Consumer<RelocatedDocument> changed) {
        canvas.onDocumentRelocated(changed);
    }

    public boolean relocateFile(ProjectDocuments.FileRelocation relocation) {
        return canvas.relocateFile(relocation);
    }

    public List<String> solutionSourceIds(String path) {
        return solutionTree.solutionSourceIds(path);
    }

    public void projectFilesChanged() {
        documentDiagnostics.clearProject();
        refreshDiagnosticRows();
        canvas.projectFilesChanged();
    }

    public void retireDeletedFile(String path, String sourceId) {
        canvas.retireDeleted(path, sourceId);
    }

    public void configureDocumentManualAuthority(BooleanSupplier authority) {
        canvas.configureManualAuthority(authority);
    }

    public void updateDocumentManualAccess(boolean allowed) {
        canvas.updateManualAccess(allowed);
    }

    public void configureDocumentRecovery(ProjectDocumentRecovery service, Runnable changed) {
        canvas.configureRecovery(service, changed);
    }

    public void setDocumentRecoveryRestoring(boolean restoring) {
        canvas.setRecoveryRestoring(restoring);
    }

    public void showDocumentRecoveryStatus(String key) {
        canvas.showRecoveryStatus(key);
    }

    public ProjectDocumentRecovery.Layout documentRecoveryLayout() {
        return canvas.recoveryLayout();
    }

    public void installRecoveredDocument(
            ProjectDocumentRecovery.Tab tab, ProjectDocuments.Editor editor) {
        canvas.installRecovered(tab, editor);
    }

    public void restoreDocumentView(String id, ProjectDocumentRecovery.Tab tab) {
        canvas.restoreView(id, tab);
    }

    public void finishDocumentRecoveryRestore(
            ProjectDocumentRecovery.Layout layout, boolean select) {
        canvas.finishRecoveryRestore(layout, select);
    }

    public boolean consumeProjectRecoveryDiscard() {
        return canvas.consumeProjectRecoveryDiscard();
    }

    public void confirmProjectDocumentClose(Consumer<Boolean> completion) {
        canvas.confirmProjectClose(completion);
    }

    public void confirmSaveBeforePlay(Consumer<Boolean> completion) {
        canvas.confirmPlay(completion);
    }

    public CodeDocumentRef installSourceDocument(
            PreparedSource prepared,
            CodeDocumentRef reference,
            List<CodeDocumentRef> preferredOrder,
            ProjectSourceReader.Request request) {
        return installSourceDocument(prepared, reference, preferredOrder, request, null);
    }

    public CodeDocumentRef installSourceDocument(
            PreparedSource prepared,
            CodeDocumentRef reference,
            List<CodeDocumentRef> preferredOrder,
            ProjectSourceReader.Request request,
            Supplier<ProjectDocuments.Editor> binding) {
        return installSourceDocument(prepared, reference, preferredOrder, false, request, binding);
    }

    public CodeDocumentRef installSourceDocument(
            PreparedSource prepared,
            CodeDocumentRef reference,
            List<CodeDocumentRef> preferredOrder,
            boolean pinned,
            ProjectSourceReader.Request request,
            Supplier<ProjectDocuments.Editor> binding) {
        var source = prepared.snapshot();
        var retained =
                canvas.install(
                        new CodeDocuments.Document(
                                source.id(),
                                source.path(),
                                null,
                                prepared.language,
                                prepared.displayed,
                                binding == null
                                        || source.origin() != ProjectSourceReader.Origin.PROJECT,
                                source.origin()),
                        reference,
                        preferredOrder,
                        pinned,
                        request,
                        prepared,
                        binding);
        if (documentNotice.state == State.LOADING || documentNotice.state == State.ERROR) {
            showDocumentNotice(true);
        } else {
            canvas.showOpenDocuments();
        }
        return retained;
    }

    public CodeDocumentsState liveDocumentState() {
        return canvas.liveDocumentState();
    }

    public void selectRestoredDocument(String id) {
        canvas.select(id, false);
    }

    public void showDocumentRestoreFailure() {
        documentNotice.show(State.ERROR, "code.documents.restore.unavailable");
        showDocumentNotice(true);
    }

    public void focusSourceDocument(String id) {
        canvas.select(id, true);
    }

    private final class Notice extends VBox {
        private final Label title = new Label();
        private final Label detail = new Label();
        private final ProgressIndicator progress = new ProgressIndicator();
        private final String surface;
        private State state = State.UNAVAILABLE;
        private String detailKey;

        Notice(String surface) {
            this.surface = surface;
            setId("code-" + surface + "-notice");
            getStyleClass().add("code-notice");
            setAlignment(Pos.CENTER_LEFT);
            setMinSize(0, 0);
            setFocusTraversable(true);
            title.getStyleClass().add("code-notice-title");
            title.setWrapText(true);
            title.setMinHeight(Region.USE_PREF_SIZE);
            detail.getStyleClass().add("code-notice-detail");
            detail.setWrapText(true);
            detail.setMinHeight(Region.USE_PREF_SIZE);
            progress.setMaxSize(22, 22);
            progress.setFocusTraversable(false);
            getChildren().addAll(progress, title, detail);
            appearance.observe(this::refresh);
        }

        double contentHeight(double availableWidth) {
            if (isBlank()) {
                return 0;
            }
            double width = getWidth() > 0 ? getWidth() : availableWidth;
            double textWidth = Math.max(1, width - snappedLeftInset() - snappedRightInset());
            double height =
                    snappedTopInset()
                            + snappedBottomInset()
                            + getSpacing()
                            + title.prefHeight(textWidth)
                            + detail.prefHeight(textWidth);
            return progress.isManaged()
                    ? height + getSpacing() + progress.prefHeight(textWidth)
                    : height;
        }

        void show(State state) {
            show(state, null);
        }

        void show(State state, String detailKey) {
            this.state = state;
            this.detailKey = detailKey;
            refresh();
        }

        String statusKey() {
            if (isBlank()) {
                return null;
            }
            if (detailKey != null) {
                return detailKey;
            }
            return "code."
                    + surface
                    + "."
                    + state.key
                    + (state == State.LOADING ? ".title" : ".detail");
        }

        private boolean isBlank() {
            return state == State.EMPTY && surface.equals("documents");
        }

        private void refresh() {
            boolean showText = !isBlank();
            String prefix = "code." + surface + "." + state.key;
            title.setText(showText ? appearance.text(prefix + ".title") : null);
            detail.setText(
                    showText
                            ? appearance.text(detailKey == null ? prefix + ".detail" : detailKey)
                            : null);
            title.setVisible(showText);
            title.setManaged(showText);
            detail.setVisible(showText);
            detail.setManaged(showText);
            setAccessibleText(showText ? title.getText() + ". " + detail.getText() : null);
            progress.setVisible(state == State.LOADING);
            progress.setManaged(state == State.LOADING);
            pseudoClassStateChanged(
                    javafx.css.PseudoClass.getPseudoClass("error"), state == State.ERROR);
        }
    }
}
