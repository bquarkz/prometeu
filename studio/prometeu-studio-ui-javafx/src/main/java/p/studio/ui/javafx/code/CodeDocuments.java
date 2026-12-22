package p.studio.ui.javafx.code;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.event.EventHandler;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.stage.Modality;
import javafx.stage.Window;
import javafx.util.Duration;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.PlainTextChange;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import org.reactfx.Subscription;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.CallHierarchyResult;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.ReadOnlyView;
import p.studio.api.session.ProjectLanguageService.SelectionResult;
import p.studio.api.session.ProjectLanguageService.StructureResult;
import p.studio.api.session.ProjectLanguageService.StructureStatus;
import p.studio.api.session.ProjectSemanticRename;
import p.studio.api.session.SemanticRenameCandidate;
import p.studio.api.session.SemanticRenameHistoryAction;
import p.studio.api.session.SemanticRenameIdentification;
import p.studio.api.session.SemanticRenameStatus;
import p.studio.editor.StudioEditorArea;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeDocuments extends BorderPane {
    private static final PseudoClass READ_ONLY = PseudoClass.getPseudoClass("read-only");
    private static final PseudoClass PROJECT_TABS = PseudoClass.getPseudoClass("project-tabs");
    private static final KeyCombination CONTROL_SAVE =
            new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN);
    private static final KeyCombination RENAME_SYMBOL = new KeyCodeCombination(KeyCode.F2);
    private static final KeyCombination FIND_REFERENCES =
            new KeyCodeCombination(KeyCode.F12, KeyCombination.SHIFT_DOWN);
    private static final KeyCombination SAVE =
            new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN);
    private static final PseudoClass DIRTY = PseudoClass.getPseudoClass("dirty");

    record Document(
            String id,
            String path,
            String origin,
            String language,
            String text,
            boolean readOnly,
            Origin sourceOrigin) {
        Document(
                String id,
                String path,
                String origin,
                String language,
                String text,
                boolean readOnly) {
            this(id, path, origin, language, text, readOnly, null);
        }

        String name() {
            return path.substring(path.lastIndexOf('/') + 1);
        }
    }

    private enum CloseScope {
        TAB("tab"),
        ALL("tabs-all"),
        OTHERS("tabs-others"),
        LEFT("tabs-left"),
        RIGHT("tabs-right"),
        UNPINNED("tabs-unpinned");

        private final String menuId;

        CloseScope(String menuId) {
            this.menuId = "code-close-" + menuId;
        }
    }

    private final AppearanceContext appearance;
    private final Node notice;
    private final TabPane tabs = new TabPane();
    private final InvalidationListener tabSizeChanged = ignored -> scheduleTabLayout();
    private final Runnable refreshTabLayout = this::refreshTabLayoutAfterPulse;
    private Scene pendingTabLayoutScene;
    private final Label access = new Label();
    private final Label recoveryStatus = new Label();
    private final Button reviewRecovery = new Button();
    private String recoveryStatusKey;
    private Runnable recoveryChanged = () -> {};
    private ProjectDocumentRecovery recovery;
    private Alert recoveryDialog;
    private final Label position = new Label();
    private final HBox status;
    private final Tooltip statusDetail = new Tooltip();
    private String noticeKey;
    private String noticeDetail;
    private final CodeLanguagePresentation recognition;

    void setLanguageCatalog(p.studio.language.api.LanguageCatalog catalog) {
        recognition.setLanguageCatalog(catalog);
        completion.setLanguageCatalog(catalog);
    }

    private final CodeCompletion completion;
    private final CodeSignatureHelp signatureHelp;
    private final CodeNavigation navigation;
    private final CodeSymbolPicker symbols;
    private final CodeStructureDialog structureDialog;
    private Window navigationDialogOwner;
    private Supplier<AppearanceContext> navigationDialogs;
    private TextInputDialog lineDialog;
    private final PauseTransition structureDelay = new PauseTransition(Duration.millis(280));
    private StructureIntent structureIntent;
    private StructureIntent structureInFlight;
    private StructureResult structureResult;
    private AtomicBoolean selectionQuery;
    private final ReadOnlyBooleanWrapper canStructure = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canFileSymbols = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canProjectSymbols = new ReadOnlyBooleanWrapper();
    private final EventHandler<MouseEvent> outsideNavigationPress =
            event -> {
                if (event.getTarget() instanceof Node node && outsideEditor(node))
                    navigation().cancel();
            };
    private final ChangeListener<Node> outsideNavigationFocus =
            (observable, before, after) -> {
                if (after != null && outsideEditor(after)) navigation().focusLeftEditor(after);
            };
    private final ChangeListener<Scene> navigationScene =
            (observable, before, after) -> {
                observeNavigationScene(before, false);
                observeNavigationScene(after, true);
            };
    private Supplier<ProjectLanguageService> navigationLanguage;
    private final Consumer<String> emptyNavigationNotice;
    private final ReadOnlyObjectWrapper<Document> activeDocument = new ReadOnlyObjectWrapper<>();
    private final ReadOnlyBooleanWrapper canNew = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canSave = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canSaveAll = new ReadOnlyBooleanWrapper();
    private Consumer<CodeWorkspace.RelocatedDocument> documentRelocated = ignored -> {};
    private final ReadOnlyBooleanWrapper canFormat = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canRename = new ReadOnlyBooleanWrapper();
    private ProjectDocuments workspaceDocuments;
    private Consumer<Boolean> workspaceEditFence = ignored -> {};
    private BooleanSupplier fileMutationPending = () -> false;
    private WorkspaceEditRequest workspaceEditRequest;
    private final Map<String, Map<Editor, Object>> semanticHistoryChanges = new HashMap<>();
    private Dialog<?> workspaceEditDialog;
    private boolean applyingWorkspaceEdit;
    private boolean pendingManualReconcile;
    private Executor languageExecutor;
    private FormatRequest formatting;
    private final AtomicBoolean disposed = new AtomicBoolean();
    private Executor saveExecutor;
    private ProjectSourceReader installedReader;
    private Executor installedExecutor;
    private Consumer<ProjectSourceReader.Issue> installedFailure = ignored -> {};
    private Window dialogOwner;
    private Supplier<AppearanceContext> dialogAppearance;
    private Consumer<String> saveFeedback = ignored -> {};
    private Alert closeDialog;
    private TextInputDialog destinationDialog;
    private Supplier<ProjectDocuments.Editor> createDraft;
    private Consumer<CodeDocumentRef> documentBound = ignored -> {};
    private boolean closePending;
    private boolean recoveryRestoring;
    private boolean projectRecoveryDiscard;
    private boolean saveAllPending;
    private boolean manualAllowed = true;
    private boolean executionEditingLocked;
    private BooleanSupplier manualAuthority = () -> true;
    private final Map<String, Editor> editors = new HashMap<>();
    private Runnable modificationChanged = () -> {};
    private Runnable manualSelection = () -> {};
    private BiConsumer<String, CodeDocumentRef> documentClosed = (id, ref) -> {};
    private Runnable documentReordered = () -> {};
    private BiConsumer<CodeDocumentRef, Boolean> documentPinned = (ref, pinned) -> {};
    private boolean selectingInternally;
    private boolean languageVisible;
    private EditorIndentationSetup indentation = EditorIndentationSetup.defaults();
    private CodeEditorState editorState = CodeEditorState.DEFAULT;
    private List<p.studio.api.execution.DebugBreakpointBinding> breakpointBindings = List.of();
    private p.studio.api.execution.ExecutionDiagnostic.Excerpt executionLocation;
    private boolean breakpointMutationEnabled = true;
    private BooleanSupplier breakpointMutationAllowed = () -> true;
    private Consumer<CodeEditorState> editorStateChanged = ignored -> {};

    CodeDocuments(
            AppearanceContext appearance,
            Node notice,
            Node commands,
            Consumer<String> emptyNavigationNotice) {
        this.appearance = appearance;
        this.emptyNavigationNotice = emptyNavigationNotice;
        this.notice = notice;
        recognition = new CodeLanguagePresentation(appearance, this::scheduleTabLayout);
        recognition.onLayoutChanged(this::refreshFormat);
        recognition
                .problems()
                .configureQuickFix(
                        this::quickFix,
                        () -> {
                            if (workspaceEditRequest == null) problems().showQuickFixStatus(null);
                            refreshQuickFix();
                        });
        completion = new CodeCompletion(appearance);
        signatureHelp = new CodeSignatureHelp(appearance);
        symbols = new CodeSymbolPicker(appearance);
        structureDialog = new CodeStructureDialog(appearance);
        structureDelay.setOnFinished(event -> loadStructure());
        navigation =
                new CodeNavigation(
                        appearance,
                        this::activeNavigationEditor,
                        editors::get,
                        this::navigationNotice,
                        this::showNavigationLocation);
        navigation.allowed(this::manualEditingAllowed);
        navigation.onReferencesRefresh((document, position) -> {
            if (document instanceof Editor editor) editor.findReferences(position);
        });
        recognition.onReferenceInvalidation(navigation::cancelStale);
        navigation.versionLookup(
                (request, id, path) -> recognition.navigationBackingVersion(request));
        status = new HBox(access, reviewRecovery, recoveryStatus, position);
        recoveryStatus.setId("code-document-recovery-status");
        reviewRecovery.setId("code-document-recovery-review");
        reviewRecovery.getStyleClass().add("studio-button");
        reviewRecovery.setOnAction(event -> reviewConflict(activeEditor()));
        recoveryStatus.managedProperty().bind(recoveryStatus.visibleProperty());
        reviewRecovery.managedProperty().bind(reviewRecovery.visibleProperty());
        recoveryStatus.setVisible(false);
        reviewRecovery.setVisible(false);
        setId("code-canvas");
        setMinWidth(0);
        getStyleClass().add("code-canvas");
        var toolbar = new BorderPane(commands);
        toolbar.getStyleClass().add("code-document-toolbar");
        setTop(toolbar);
        setCenter(notice);
        centerProperty().addListener((observable, before, after) -> refreshActive());
        sceneProperty().addListener(navigationScene);

        tabs.setId("code-document-tabs");
        tabs.getStyleClass().add("code-document-tabs");
        tabs.setTabDragPolicy(TabPane.TabDragPolicy.REORDER);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.SELECTED_TAB);
        tabs.setMinWidth(0);
        tabs.widthProperty().addListener(tabSizeChanged);
        tabs.heightProperty().addListener(tabSizeChanged);
        tabs.getSelectionModel()
                .selectedItemProperty()
                .addListener((observable, before, after) -> {
                    if (!selectingInternally) {
                        manualSelection.run();
                    }
                    refreshActive();
                    recoveryChanged.run();
                    scheduleTabLayout();
                });
        tabs.getTabs()
                .addListener(
                        (ListChangeListener<Tab>)
                                change -> {
                                    scheduleTabLayout();
                                    recoveryChanged.run();
                                    while (change.next()) {
                                        if (change.wasPermutated() && !selectingInternally) {
                                            documentReordered.run();
                                            break;
                                        }
                                    }
                                });
        tabs.addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                event -> {
                    if (event.getButton() == MouseButton.PRIMARY
                            && event.getTarget() instanceof Node node) {
                        // A click on the current tab header may leave the selection property
                        // unchanged.
                        for (; node != null && node != tabs; node = node.getParent()) {
                            if (node.getStyleClass().contains("tab")) {
                                manualSelection.run();
                                break;
                            }
                            if (node.getStyleClass().contains("tab-content-area")) {
                                break;
                            }
                        }
                    }
                });

        tabs.addEventFilter(
                ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                event -> {
                    var editor = activeEditor();
                    if (event.isKeyboardTrigger() && tabs.isFocused() && editor != null) {
                        editor.menu.show(tabs, Side.TOP, 0, 0);
                        event.consume();
                    }
                });

        access.setId("code-document-access");
        access.setMinWidth(0);
        access.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(access, Priority.ALWAYS);
        position.setId("code-document-position");
        status.getStyleClass().add("code-document-status");
        status.setAlignment(Pos.CENTER_LEFT);

        addEventFilter(KeyEvent.KEY_PRESSED, this::handleNavigation);
        appearance.observe(this::refreshLabels);
        appearance.observe(
                () -> editors.values().forEach(editor -> editor.area.refreshBreakpointGraphics()));
        appearance.onClose(this::dispose);
    }

    void open(Document document) {
        install(document, null, List.of(), false, null, null, null);
        showOpenDocuments();
        select(document.id(), false);
    }

    CodeDocumentRef install(
            Document document,
            CodeDocumentRef reference,
            List<CodeDocumentRef> order,
            boolean pinned,
            ProjectSourceReader.Request request,
            CodeWorkspace.PreparedSource prepared,
            Supplier<ProjectDocuments.Editor> binding) {
        // A read may reach the UI before the first save callback.
        if (prepared != null && !editors.containsKey(document.id())) {
            for (var candidate : List.copyOf(editors.values())) {
                if (candidate.document.path() == null
                        && candidate.binding != null
                        && document.id().equals(candidate.binding.snapshot().sourceId())) {
                    candidate.bindSource(prepared.snapshot());
                    break;
                }
            }
            if (!editors.containsKey(document.id())
                    && document.sourceOrigin() == Origin.PROJECT
                    && editors.values().stream()
                            .anyMatch(editor ->
                                    sameDestination(editor.savingDestination, document.path()))) {
                throw new IllegalStateException("A first save is pending at this source");
            }
        }
        var existing = editors.get(document.id());
        if (existing != null
                && existing.binding == null
                && binding != null
                && !executionEditingLocked) {
            var opened = binding.get();
            boolean selected = tabs.getSelectionModel().getSelectedItem() == existing.tab;
            int caret = existing.area.getCaretPosition();
            var restored =
                    new Editor(
                            document,
                            existing.reference,
                            existing.pinned,
                            request,
                            prepared,
                            opened);
            retire(List.of(existing), false);
            installEditor(restored, order);
            restored.area.moveTo(Math.min(caret, restored.area.getLength()));
            if (selected) select(restored.document.id(), true);
            return restored.reference;
        }
        if (existing != null) {
            if (pinned && !existing.pinned) {
                existing.pinned = true;
                refreshLabels();
                scheduleTabLayout();
            }
            return existing.reference;
        }
        var editor =
                new Editor(
                        document,
                        reference,
                        pinned,
                        request,
                        prepared,
                        binding == null ? null : binding.get());
        installEditor(editor, order);
        return reference;
    }

    private void installEditor(Editor editor, List<CodeDocumentRef> order) {
        editors.put(editor.document.id(), editor);
        editor.observeInstalled();
        if (editor.binding != null) editor.synchronize();
        // JavaFX selects the first tab automatically when it is added.
        selectingInternally = true;
        try {
            tabs.getTabs().add(insertionIndex(editor.reference, order), editor.tab);
        } finally {
            selectingInternally = false;
        }
        if (!applyingWorkspaceEdit) refreshLabels();
        if (executionLocation != null)
            Platform.runLater(() -> {
                if (!disposed.get() && contains(editor)) showExecutionLocation(executionLocation);
            });
    }

    private int insertionIndex(CodeDocumentRef reference, List<CodeDocumentRef> order) {
        if (reference == null || tabs.getTabs().isEmpty()) {
            return tabs.getTabs().size();
        }
        var positions = new HashMap<CodeDocumentRef, Integer>();
        for (int i = 0; i < order.size(); i++) {
            positions.put(order.get(i), i);
        }
        int position = positions.getOrDefault(reference, Integer.MAX_VALUE);
        for (int i = 0; i < tabs.getTabs().size(); i++) {
            var other = (Editor) tabs.getTabs().get(i).getUserData();
            if (positions.getOrDefault(other.reference, -1) > position) {
                return i;
            }
        }
        return tabs.getTabs().size();
    }

    void keepActiveDocument() {
        manualSelection.run();
    }

    CodeDocumentRef activeReference() {
        var active = activeEditor();
        return active == null ? null : active.reference;
    }

    CodeDocumentsState liveDocumentState() {
        var active = activeEditor();
        var ordered = new ArrayList<CodeDocumentRef>();
        var pinned = new ArrayList<CodeDocumentRef>();
        for (var tab : tabs.getTabs()) {
            var editor = (Editor) tab.getUserData();
            if (editor.reference != null) {
                ordered.add(editor.reference);
                if (editor.pinned) {
                    pinned.add(editor.reference);
                }
            }
        }
        return new CodeDocumentsState(ordered, active == null ? null : active.reference, pinned);
    }

    void select(String id, boolean focus) {
        var editor = editors.get(id);
        if (editor == null || applyingWorkspaceEdit) {
            return;
        }
        selectingInternally = true;
        try {
            tabs.getSelectionModel().select(editor.tab);
        } finally {
            selectingInternally = false;
        }
        refreshActive();
        if (focus) {
            focusEditor();
        }
    }

    void onDocumentIntent(
            Runnable selection,
            BiConsumer<String, CodeDocumentRef> closed,
            Runnable reordered,
            BiConsumer<CodeDocumentRef, Boolean> pinned) {
        manualSelection =
                () -> {
                    navigation.cancel();
                    selection.run();
                };
        documentClosed =
                (id, reference) -> {
                    navigation.cancel();
                    closed.accept(id, reference);
                };
        documentReordered =
                () -> {
                    navigation.cancel();
                    reordered.run();
                };
        documentPinned =
                (reference, isPinned) -> {
                    navigation.cancel();
                    pinned.accept(reference, isPinned);
                };
    }

    CodeNavigation navigation() {
        return navigation;
    }

    private void observeNavigationScene(Scene scene, boolean observe) {
        if (scene == null) return;
        if (observe) {
            scene.addEventFilter(MouseEvent.MOUSE_PRESSED, outsideNavigationPress);
            scene.focusOwnerProperty().addListener(outsideNavigationFocus);
        } else {
            scene.removeEventFilter(MouseEvent.MOUSE_PRESSED, outsideNavigationPress);
            scene.focusOwnerProperty().removeListener(outsideNavigationFocus);
        }
    }

    private boolean outsideEditor(Node node) {
        for (Node ancestor = node; ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor == this) return false;
        }
        return true;
    }

    private void navigationNotice(String key) {
        if (getCenter() == tabs) {
            noticeKey = key;
            noticeDetail = null;
            refreshAccess();
        } else {
            emptyNavigationNotice.accept(key);
        }
    }

    private void showNavigationLocation(CodeNavigation.Location location) {
        final var editor = editors.get(location.id());
        if (editor == null) return;
        select(location.id(), true);
        manualSelection.run();
        editor.show(location);
    }

    void configureIndentation(EditorIndentationSetup indentation) {
        this.indentation = indentation;
        recognition.configureIndentation(indentation);
        editors.values().forEach(Editor::applyFont);
        refreshFormat();
    }

    void onDiagnostics(
            BiConsumer<ProjectSourceReader.Snapshot, ProjectLanguageService.ViewPresentation>
                    completed,
            Consumer<ProjectSourceReader.Snapshot> retired) {
        recognition.onDiagnostics(completed, retired);
    }

    void showNotice(boolean preserveDocument, String messageKey) {
        if (preserveDocument && !editors.isEmpty()) {
            noticeKey = messageKey;
            mountOpenDocuments();
            refreshAccess();
        } else {
            navigation.cancel();
            noticeKey = null;
            cancelTabLayout();
            setCenter(notice);
            setBottom(recovery == null ? null : status);
        }
    }

    void showOpenDocuments() {
        noticeKey = null;
        if (!editors.isEmpty()) {
            mountOpenDocuments();
            refreshAccess();
        }
    }

    private void mountOpenDocuments() {
        if (getCenter() != tabs) {
            setBottom(status);
            setCenter(tabs);
            scheduleTabLayout();
        }
    }

    private void scheduleTabLayout() {
        var scene = tabs.getScene();
        if (scene == pendingTabLayoutScene || disposed.get()) {
            return;
        }
        cancelTabLayout();
        if (scene != null) {
            pendingTabLayoutScene = scene;
            scene.addPostLayoutPulseListener(refreshTabLayout);
            Platform.requestNextPulse();
        }
    }

    private void refreshTabLayoutAfterPulse() {
        var scene = pendingTabLayoutScene;
        cancelTabLayout();
        if (scene == null || tabs.getScene() != scene) {
            return;
        }
        // The native skin can invalidate selected-tab visibility on resize without
        // marking the headers for layout. Flush it before the next wheel gesture.
        for (var child : tabs.getChildrenUnmodifiable()) {
            if (child instanceof Parent header
                    && header.getStyleClass().contains("tab-header-area")) {
                if (header.lookup(".headers-region") instanceof Parent headers) {
                    headers.requestLayout();
                }
                header.requestLayout();
                break;
            }
        }
        tabs.requestLayout();
        var editor = activeEditor();
        if (editor != null) editor.applyRecoveryViewport();
    }

    private void cancelTabLayout() {
        if (pendingTabLayoutScene != null) {
            pendingTabLayoutScene.removePostLayoutPulseListener(refreshTabLayout);
            pendingTabLayoutScene = null;
        }
    }

    boolean isModified(String id) {
        final var editor = editors.get(id);
        return editor != null && editor.dirty;
    }

    void onModificationChanged(Runnable listener) {
        modificationChanged = listener;
    }

    ReadOnlyObjectProperty<Document> activeDocumentProperty() {
        return activeDocument.getReadOnlyProperty();
    }

    ReadOnlyDoubleProperty tabsMinHeightProperty() {
        return tabs.minHeightProperty();
    }

    double openMinimumHeight(double width) {
        return super.computeMinHeight(width);
    }

    boolean isComposing() {
        var active = activeEditor();
        return active != null && active.composing;
    }

    boolean focusEditor() {
        var active = activeEditor();
        var scene = tabs.getScene();
        if (getCenter() != tabs || active == null || scene == null) {
            return false;
        }
        if (active.area.getScene() != scene) {
            // The first open may need the TabPane skin to attach its content before the next pulse.
            tabs.applyCss();
            tabs.layout();
        }
        if (activeEditor() != active || active.area.getScene() != scene) {
            return false;
        }
        active.area.requestFocus();
        return true;
    }

    private Editor activeEditor() {
        var tab = tabs.getSelectionModel().getSelectedItem();
        return tab == null ? null : (Editor) tab.getUserData();
    }

    private Editor activeNavigationEditor() {
        final var editor = activeEditor();
        return getCenter() == tabs && editor != null ? editor : null;
    }

    private void refreshLabels() {
        refreshRecoveryStatus();
        for (var editor : editors.values()) {
            editor.applyFont();
            var document = editor.document;
            editor.tab.setText(
                    editor.conflict()
                            .map(conflict ->
                                    appearance.text(
                                            "code.documents.recovery.recoveredName",
                                            conflict.originalPath()))
                            .orElseGet(() -> documentTitle(document)));
            String state = accessName(editor);
            editor.mark.pseudoClassStateChanged(READ_ONLY, editor.readOnly());
            editor.mark.pseudoClassStateChanged(DIRTY, editor.dirty && !document.readOnly());
            editor.dot.setVisible(editor.readOnly() || editor.dirty);
            editor.refreshPin();
            String description = fullName(document) + (state.isEmpty() ? "" : " · " + state);
            if (editor.pinned) {
                description += " · " + appearance.text("code.documents.pinned");
            }
            editor.tabGraphic.setAccessibleText(description);
            editor.tooltip.setText(description);
            editor.area.setAccessibleText(description);
        }
        refreshSaveAll();
        refreshActive();
        for (var editor : editors.values()) {
            if (editor.menu.isShowing()) {
                refreshMenu(editor);
            }
        }
    }

    private String documentTitle(Document document) {
        return document.path() == null
                ? appearance.text("code.documents.untitled")
                : document.name();
    }

    private String fullName(Document document) {
        if (document.path() == null) return documentTitle(document);
        String origin =
                switch (document.sourceOrigin()) {
                    case null -> document.origin();
                    case PROJECT -> appearance.text("code.documents.origin.project");
                    case STUDIO_MANAGED -> appearance.text("code.documents.origin.managed");
                    case SDK -> "SDK";
                    case CORE -> "Core";
                };
        return origin + " / " + document.path();
    }

    String activeSourceDescription() {
        var active = activeEditor();
        if (active == null || active.document.sourceOrigin() == null) {
            return null;
        }
        return fullName(active.document) + " · " + documentAccess(active);
    }

    private String documentAccess(Editor editor) {
        var document = editor.document;
        String language =
                switch (document.language()) {
                    case "json" -> "JSON";
                    case "markdown" -> "Markdown";
                    case "text" ->
                            document.sourceOrigin() == null && document.path() != null
                                    ? document.language()
                                    : appearance.text("code.documents.plainText");
                    default -> document.language();
                };
        String state = accessName(editor);
        return state.isEmpty() ? language : language + " · " + state;
    }

    private String accessName(Editor editor) {
        if (editor.state != null) {
            if (editor.binding != null && editor.binding.sourceUnavailable()) {
                return appearance.text("code.documents.sourceUnavailable");
            }
            if (editor.binding != null && editor.binding.observationDegraded()) {
                return appearance.text("code.documents.observationDegraded");
            }
            if (editor.saveIssue != null) {
                return editor.dirty
                        ? appearance.text("code.documents.modified")
                                + " · "
                                + appearance.text(editor.saveIssue)
                        : appearance.text(editor.saveIssue);
            }
            if (editor.saving != null) {
                return appearance.text("code.documents.saving");
            }
            if (!editor.state.available()) {
                return appearance.text("code.documents.editUnavailable");
            }
            if (!manualAllowed) {
                return editor.dirty
                        ? appearance.text("code.documents.modified")
                                + " · "
                                + appearance.text("code.documents.editPaused")
                        : appearance.text("code.documents.editPaused");
            }
            var conflict = editor.conflict();
            if (conflict.isPresent()) {
                return appearance.text(
                        "code.documents.recovery.conflict", conflict.get().originalPath());
            }
        }
        if (editor.mixedEndings) {
            return appearance.text("code.documents.mixedEndings");
        }
        if (editor.document.readOnly()) {
            return appearance.text(
                    editor.document.sourceOrigin() == Origin.PROJECT
                            ? "code.documents.consultation"
                            : "code.documents.readOnly");
        }
        return editor.dirty ? appearance.text("code.documents.modified") : "";
    }

    private void refreshActive() {
        if (applyingWorkspaceEdit) {
            refreshActivePresentation(activeEditor());
            return;
        }
        var editor = activeEditor();
        activeDocument.set(editor == null ? null : editor.document);
        refreshRecoveryStatus();
        if (editor != null) editor.restoreViewport();
        tabs.setAccessibleHelp(editor == null ? null : editor.tooltip.getText());
        recognition.activate(
                languageVisible && getCenter() == tabs && editor != null
                        ? editor.languageEditor
                        : null);
        refreshActivePresentation(editor);
    }

    private void refreshActivePresentation(Editor editor) {
        canNew.set(createDraft != null && manualFileActionsAllowed());
        canSave.set(canSaveEditor(editor) && !closePending && destinationDialog == null);
        refreshFormat();
        refreshSymbolCommands();
        refreshEditorTarget();
        refreshAccess();
        if (editor == null) {
            position.setText("");
            return;
        }
        position.setText(
                appearance.text(
                        "code.documents.position",
                        editor.area.getCurrentParagraph() + 1,
                        editor.area.getCaretColumn() + 1));
    }

    private void refreshEditorTarget() {
        var editor = activeEditor();
        var target =
                languageVisible && getCenter() == tabs && editor != null
                        ? editor.editorTarget
                        : null;
        completion.activate(target);
        signatureHelp.activate(target);
    }

    private void refreshAccess() {
        var editor = activeEditor();
        String basic =
                editor != null
                                && editor.languageEditor != null
                                && editor.languageEditor.basicColors()
                        ? " · " + appearance.text("code.documents.basicColors")
                        : "";
        if (noticeKey == null) {
            access.setText(editor == null ? "" : documentAccess(editor) + basic);
            access.setTooltip(null);
        } else {
            String message = appearance.text(noticeKey) + basic;
            access.setText(message);
            statusDetail.setText(
                    noticeDetail == null || noticeDetail.isBlank()
                            ? message
                            : message + "\n" + noticeDetail);
            access.setTooltip(statusDetail);
        }
    }

    CodeProblems problems() {
        return recognition.problems();
    }

    void configureDocumentation(
            java.util.function.BiFunction<
                            String, CodeLanguagePresentation.DocumentationRequest, Boolean>
                    preview,
            Consumer<CodeLanguagePresentation.DocumentationRequest> updateIdentity,
            Runnable dismiss,
            Runnable cancel,
            Consumer<CodeLanguagePresentation.DocumentationRequest> open,
            Consumer<String> link,
            Runnable invalidate,
            Runnable discard) {
        recognition.configureDocumentation(
                preview, updateIdentity, dismiss, cancel, open, link, invalidate, discard);
    }

    void cancelDocumentationRequests() {
        recognition.cancelDocumentationRequests();
    }

    void openBehaviourSource(String module, String type) {
        var language = navigationLanguage;
        navigation.resolveDeclaration(
                cancelled -> language.get().behaviourDefinition(module, type, cancelled));
    }

    void configureLanguagePresentation(
            Executor executor, Supplier<ProjectLanguageService> service) {
        navigation.cancel();
        recognition.configure(executor, service);
        completion.configure(executor);
        signatureHelp.configure(executor, service);
        navigationLanguage = service;
        languageExecutor = executor;
        clearStructure();
        navigation.configure(executor);
        refreshFormat();
        refreshSymbolCommands();
    }

    void configureRecovery(ProjectDocumentRecovery service, Runnable changed) {
        recovery = service;
        recoveryChanged = changed;
        setBottom(status);
    }

    void setRecoveryRestoring(boolean restoring) {
        recoveryRestoring = restoring;
        tabs.setTabDragPolicy(
                restoring ? TabPane.TabDragPolicy.FIXED : TabPane.TabDragPolicy.REORDER);
        refreshEditing();
    }

    void showRecoveryStatus(String key) {
        recoveryStatusKey = key;
        refreshRecoveryStatus();
    }

    private void refreshRecoveryStatus() {
        var message = recoveryStatusKey == null ? "" : appearance.text(recoveryStatusKey);
        recoveryStatus.setText(message);
        recoveryStatus.setAccessibleText(message);
        recoveryStatus.setVisible(!message.isEmpty());
        reviewRecovery.setText(appearance.text("code.documents.recovery.review"));
        var editor = activeEditor();
        reviewRecovery.setVisible(editor != null && editor.conflict().isPresent());
        reviewRecovery.setDisable(!manualFileActionsAllowed() || recoveryDialog != null);
    }

    ProjectDocumentRecovery.Layout recoveryLayout() {
        var active = activeEditor();
        var ordered =
                tabs.getTabs().stream()
                        .map(tab -> ((Editor) tab.getUserData()).recoveryTab())
                        .toList();
        return new ProjectDocumentRecovery.Layout(
                ordered, active == null ? null : active.recoveryId());
    }

    void installRecovered(ProjectDocumentRecovery.Tab saved, ProjectDocuments.Editor binding) {
        var state = binding.snapshot();
        var source = state.path() == null ? null : Origin.PROJECT;
        var request = state.path() == null ? null : new ProjectSourceReader.FileEntry(state.path());
        String id = state.bound() ? state.sourceId() : detachedPresentationId(binding, state);
        var document =
                new Document(
                        id, state.path(), null, state.languageId(), state.text(), false, source);
        install(document, saved.source(), List.of(), saved.pinned(), request, null, () -> binding);
        restoreView(id, saved);
        showOpenDocuments();
    }

    private static String detachedPresentationId(
            ProjectDocuments.Editor binding, ProjectDocuments.Document state) {
        return binding.recoveryConflict().isPresent() ? "recovery:" + state.binding() : state.id();
    }

    void restoreView(String id, ProjectDocumentRecovery.Tab saved) {
        var editor = editors.get(id);
        if (editor == null
                || editor.state != null
                        && saved.revision() != 0
                        && editor.state.revision() != saved.revision()) return;
        editor.area.selectRange(
                Math.min(editor.area.getLength(), saved.anchor()),
                Math.min(editor.area.getLength(), saved.caret()));
        editor.recoveryViewport = saved;
        editor.restoreViewport();
    }

    void finishRecoveryRestore(ProjectDocumentRecovery.Layout layout, boolean select) {
        if (layout == null) return;
        var order = new HashMap<String, Integer>();
        var sourceOrder = new HashMap<CodeDocumentRef, Integer>();
        for (int i = 0; i < layout.tabs().size(); i++) {
            var tab = layout.tabs().get(i);
            order.put(tab.id(), i);
            if (tab.source() != null) sourceOrder.put(tab.source(), i);
        }
        var active = activeEditor();
        selectingInternally = true;
        try {
            javafx.collections.FXCollections.sort(
                    tabs.getTabs(),
                    java.util.Comparator.comparingInt(tab -> {
                        var editor = (Editor) tab.getUserData();
                        return order.getOrDefault(
                                editor.recoveryId(),
                                sourceOrder.getOrDefault(editor.reference, Integer.MAX_VALUE));
                    }));
            if (active != null) tabs.getSelectionModel().select(active.tab);
        } finally {
            selectingInternally = false;
        }
        if (select && layout.activeId() != null) {
            var requested =
                    layout.tabs().stream()
                            .filter(tab -> tab.id().equals(layout.activeId()))
                            .findFirst()
                            .orElse(null);
            if (requested != null) {
                for (var editor : editors.values()) {
                    if (editor.recoveryId().equals(requested.id())
                            || requested.source() != null
                                    && requested.source().equals(editor.reference)) {
                        select(editor.document.id(), false);
                        break;
                    }
                }
            }
        }
        refreshActive();
    }

    private void reviewConflict(Editor editor) {
        if (editor == null
                || dialogOwner == null
                || recoveryDialog != null
                || !manualFileActionsAllowed()) return;
        var conflict = editor.conflict().orElse(null);
        if (conflict == null) return;
        if (editor.state.bound()) {
            reviewDiskConflict(editor, conflict);
            return;
        }
        var reviewed = editor.binding.snapshot();
        if (!reviewed.text().equals(editor.area.getText())) return;
        var save =
                new ButtonType(
                        appearance.text("code.documents.recovery.saveCopy"), ButtonData.OTHER);
        var discard =
                new ButtonType(appearance.text("code.documents.close.discard"), ButtonData.OTHER);
        var done = new ButtonType(appearance.text("settings.cancel"), ButtonData.CANCEL_CLOSE);
        var dialog = new Alert(Alert.AlertType.WARNING, "", save, discard, done);
        recoveryDialog = dialog;
        dialog.initOwner(dialogOwner);
        dialog.setTitle(appearance.text("code.documents.recovery.title"));
        dialog.setHeaderText(
                appearance.text("code.documents.recovery.conflict", conflict.originalPath()));
        var pane = dialog.getDialogPane();
        pane.setId("code-document-recovery-dialog");
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        if (child != null) child.attach(pane);
        var versions =
                new TabPane(
                        recoveryVersion("draft", editor.area.getText()),
                        recoveryVersion("base", conflict.baseText()),
                        recoveryVersion(
                                "disk",
                                conflict.diskText()
                                        .orElseGet(() ->
                                                appearance.text(
                                                        "code.documents.recovery.diskUnavailable"))));
        versions.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        versions.setPrefSize(680, 340);
        pane.setContent(versions);
        pane.lookupButton(save).setId("code-document-recovery-save-copy");
        pane.lookupButton(save).setDisable(!isSavable(editor));
        dialog.setOnHidden(event -> {
            recoveryDialog = null;
            if (child != null) child.close();
            if (appearance.isClosed() || !contains(editor)) return;
            refreshRecoveryStatus();
            if (dialog.getResult() == save)
                Platform.runLater(() -> {
                    if (!contains(editor) || !canSaveEditor(editor) || closePending) return;
                    if (!reviewed.equals(editor.binding.snapshot())
                            || !editor.binding.reviewRecoveryConflict(reviewed.revision())) {
                        saveFeedback.accept("code.documents.save.stale");
                        return;
                    }
                    editor.reviewedConflictRevision = reviewed.revision();
                    select(editor.document.id(), false);
                    saveActive();
                });
            if (dialog.getResult() == discard)
                Platform.runLater(() -> close(editor, CloseScope.TAB));
        });
        refreshRecoveryStatus();
        dialog.show();
    }

    private void reviewDiskConflict(Editor editor, ProjectDocumentRecovery.Conflict conflict) {
        var reviewed = editor.binding.snapshot();
        var load =
                new ButtonType(appearance.text("code.documents.conflict.load"), ButtonData.OTHER);
        var keep =
                new ButtonType(appearance.text("code.documents.conflict.keep"), ButtonData.OTHER);
        var copy =
                new ButtonType(
                        appearance.text("code.documents.recovery.saveCopy"), ButtonData.OTHER);
        var cancel = new ButtonType(appearance.text("settings.cancel"), ButtonData.CANCEL_CLOSE);
        var dialog = new Alert(Alert.AlertType.WARNING, "", load, keep, copy, cancel);
        recoveryDialog = dialog;
        dialog.initOwner(dialogOwner);
        dialog.setTitle(appearance.text("code.documents.recovery.title"));
        dialog.setHeaderText(
                appearance.text("code.documents.recovery.conflict", conflict.originalPath()));
        var pane = dialog.getDialogPane();
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        if (child != null) child.attach(pane);
        var versions =
                new TabPane(
                        recoveryVersion("draft", reviewed.text()),
                        recoveryVersion("base", conflict.baseText()),
                        recoveryVersion("disk", conflict.diskText().orElse("")));
        versions.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        versions.setPrefSize(680, 340);
        pane.setContent(versions);
        dialog.setOnHidden(event -> {
            recoveryDialog = null;
            if (child != null) child.close();
            var decision = dialog.getResult();
            if (decision != load && decision != keep && decision != copy) return;
            var destination =
                    decision == copy ? chooseDestination(editor) : Optional.<String>empty();
            if (decision == copy && destination.isEmpty()) return;
            if (decision == copy) {
                if (!editor.binding.reviewRecoveryConflict(reviewed.revision())) {
                    saveFeedback.accept("code.documents.save.stale");
                    return;
                }
                destination.ifPresent(
                        path -> save(new SaveRequest(editor, reviewed.revision(), path)));
                return;
            }
            CompletableFuture.supplyAsync(
                            () ->
                                    editor.binding.resolveDiskConflict(
                                            reviewed.revision(),
                                            decision == load,
                                            () -> disposed.get()),
                            saveExecutor)
                    .whenComplete((resolved, failure) ->
                            Platform.runLater(() -> {
                                if (disposed.get() || !contains(editor)) return;
                                editor.synchronize();
                                refreshRecoveryStatus();
                                if (failure != null || !Boolean.TRUE.equals(resolved)) {
                                    saveFeedback.accept("code.documents.save.stale");
                                    return;
                                }
                            }));
        });
        refreshRecoveryStatus();
        dialog.show();
    }

    private Tab recoveryVersion(String key, String text) {
        var area = new TextArea(text);
        area.setEditable(false);
        var title = appearance.text("code.documents.recovery." + key);
        area.setAccessibleText(title);
        var tab = new Tab(title, area);
        tab.setId("code-recovery-" + key);
        return tab;
    }

    void setRestoringDocumentBindings(boolean restoring) {
        recognition.setRestoringDocumentBindings(restoring);
    }

    void configureSymbolNavigation(Window owner, Supplier<AppearanceContext> dialogs) {
        navigationDialogOwner = owner;
        navigationDialogs = dialogs;
        symbols.configure(owner, dialogs);
        structureDialog.configure(owner, dialogs);
        refreshSymbolCommands();
    }

    ReadOnlyBooleanProperty canFileSymbolsProperty() {
        return canFileSymbols.getReadOnlyProperty();
    }

    ReadOnlyBooleanProperty canProjectSymbolsProperty() {
        return canProjectSymbols.getReadOnlyProperty();
    }

    private void refreshSymbolCommands() {
        var editor = activeNavigationEditor();
        boolean project =
                languageVisible
                        && languageExecutor != null
                        && symbols.available()
                        && !applyingWorkspaceEdit
                        && !recoveryRestoring
                        && !disposed.get()
                        && !isComposing();
        canProjectSymbols.set(project);
        canFileSymbols.set(project && editor != null && editor.request() != null);
        symbols.invalidateChanged();
        canStructure.set(canFileSymbols.get());
        refreshStructure();
    }

    void showSymbols(boolean project) {
        refreshSymbolCommands();
        if (!(project ? canProjectSymbols : canFileSymbols).get()) return;
        var editor = activeNavigationEditor();
        var revision = editor == null ? null : editor.navigationRevision();
        var context = editor == null ? null : editor.navigationContext();
        var overlays = symbolOverlayRevisions();
        var provider = navigationLanguage;
        var worker = languageExecutor;
        var unavailable =
                new ProjectLanguageService.SymbolResult(
                        ProjectLanguageService.SymbolStatus.UNAVAILABLE);
        CodeSymbolPicker.Search search =
                project
                        ? (query, cancelled) ->
                                provider.get().workspaceSymbolsEditor(query, cancelled)
                        : (query, cancelled) ->
                                revision != null
                                        ? provider.get().documentSymbolsEditor(revision, cancelled)
                                        : context == null
                                                ? CompletableFuture.completedFuture(unavailable)
                                                : context.thenComposeAsync(
                                                        view ->
                                                                view == null
                                                                                || cancelled
                                                                                        .getAsBoolean()
                                                                        ? CompletableFuture
                                                                                .completedFuture(
                                                                                        unavailable)
                                                                        : view.documentSymbols(
                                                                                cancelled),
                                                        worker);
        navigation.cancel();
        symbols.open(
                project,
                worker,
                search,
                () ->
                        languageVisible
                                && !disposed.get()
                                && !applyingWorkspaceEdit
                                && activeNavigationEditor() == editor
                                && (editor == null
                                        || Objects.equals(revision, editor.navigationRevision())
                                                && context == editor.navigationContext())
                                && overlays.equals(symbolOverlayRevisions()),
                symbol -> navigation.visitSymbol(symbol.target()));
    }

    ReadOnlyBooleanProperty canStructureProperty() {
        return canStructure.getReadOnlyProperty();
    }

    private record Selection(int anchor, int caret) {
        int start() {
            return Math.min(anchor, caret);
        }

        int end() {
            return Math.max(anchor, caret);
        }
    }

    private final class StructureIntent {
        final Editor editor;
        final ProjectDocuments.Document revision;
        final CompletionStage<ReadOnlyView> context;
        final AtomicBoolean cancelled = new AtomicBoolean();

        StructureIntent(Editor editor) {
            this.editor = editor;
            revision = editor.navigationRevision();
            context = editor.navigationContext();
        }

        boolean current() {
            return !cancelled.get()
                    && canStructure.get()
                    && activeNavigationEditor() == editor
                    && Objects.equals(revision, editor.navigationRevision())
                    && context == editor.navigationContext();
        }

        <T> CompletionStage<T> query(
                java.util.function.Function<ProjectLanguageService, CompletionStage<T>> editable,
                java.util.function.Function<ReadOnlyView, CompletionStage<T>> readOnly,
                T unavailable,
                Executor worker) {
            if (revision != null) return editable.apply(navigationLanguage.get());
            return context == null
                    ? CompletableFuture.completedFuture(unavailable)
                    : context.thenComposeAsync(
                            view ->
                                    view == null || cancelled.get()
                                            ? CompletableFuture.completedFuture(unavailable)
                                            : readOnly.apply(view),
                            worker);
        }
    }

    private void refreshStructure() {
        structureDialog.invalidateChanged();
        if (structureIntent != null && structureIntent.current()) return;
        clearStructure();
        var editor = activeNavigationEditor();
        if (canStructure.get() && editor != null && editor.request() != null) {
            structureIntent = new StructureIntent(editor);
            structureDelay.playFromStart();
        }
    }

    private void clearStructure() {
        structureDelay.stop();
        if (structureIntent != null) structureIntent.cancelled.set(true);
        structureIntent = null;
        structureResult = null;
        if (selectionQuery != null) selectionQuery.set(true);
        selectionQuery = null;
    }

    private void loadStructure() {
        var request = structureIntent;
        if (structureInFlight != null || request == null || !request.current()) return;
        structureInFlight = request;
        var worker = languageExecutor;
        var unavailable = new StructureResult(StructureStatus.UNAVAILABLE);
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    request.query(
                                            service ->
                                                    service.structureEditor(
                                                            request.revision,
                                                            request.cancelled::get),
                                            view -> view.structure(request.cancelled::get),
                                            unavailable,
                                            worker),
                            worker)
                    .thenCompose(stage -> stage)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() ->
                                    finishStructure(
                                            request,
                                            failure == null && result != null
                                                    ? result
                                                    : unavailable)));
        } catch (RuntimeException rejected) {
            finishStructure(request, unavailable);
        }
    }

    private void finishStructure(StructureIntent request, StructureResult result) {
        structureInFlight = null;
        if (request == structureIntent && request.current()) {
            structureResult = result;
            request.editor.folding.publish(result.folds());
        } else if (structureIntent != null
                && structureDelay.getStatus() != javafx.animation.Animation.Status.RUNNING) {
            structureDelay.playFromStart();
        }
    }

    void foldCode(boolean all, boolean collapse) {
        var editor = activeNavigationEditor();
        if (!canStructure.get() || editor == null) return;
        if (editor.folding.available()) {
            if (all) editor.folding.all(collapse);
            else editor.folding.current(collapse);
        } else {
            structureNotice(structureStatus(false));
        }
    }

    void expandSelection() {
        var request = structureIntent;
        if (request == null || !request.current() || selectionQuery != null) return;
        var editor = request.editor;
        var selection = editor.selection();
        var point = editor.area.offsetToPosition(selection.start(), Bias.Forward);
        var position = new Position(point.getMajor(), point.getMinor());
        if (!editor.selectionTrail.isEmpty()) {
            editor.advanceSelection();
            return;
        }
        var token = new AtomicBoolean();
        selectionQuery = token;
        var worker = languageExecutor;
        BooleanSupplier cancelled = () -> token.get() || request.cancelled.get();
        var unavailable = new SelectionResult(StructureStatus.UNAVAILABLE);
        CompletableFuture.supplyAsync(
                        () ->
                                request.query(
                                        service ->
                                                service.selectionRangesEditor(
                                                        request.revision, position, cancelled),
                                        view -> view.selectionRanges(position, cancelled),
                                        unavailable,
                                        worker),
                        worker)
                .thenCompose(stage -> stage)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (selectionQuery != token) return;
                            selectionQuery = null;
                            if (!request.current() || !selection.equals(editor.selection())) return;
                            if (failure != null
                                    || result == null
                                    || result.status() != StructureStatus.READY) {
                                structureNotice(
                                        result == null
                                                ? StructureStatus.UNAVAILABLE
                                                : result.status());
                                return;
                            }
                            editor.expansion =
                                    result.ranges().stream()
                                            .map(range ->
                                                    new Selection(
                                                            structureOffset(
                                                                    editor.area, range.start()),
                                                            structureOffset(
                                                                    editor.area, range.end())))
                                            .filter(range ->
                                                    range.anchor() >= 0
                                                            && range.caret() >= range.anchor())
                                            .toList();
                            editor.advanceSelection();
                        }));
    }

    void shrinkSelection() {
        var editor = activeNavigationEditor();
        if (!canStructure.get() || editor == null || editor.selectionTrail.isEmpty()) return;
        editor.showSelection(editor.selectionTrail.removeLast());
    }

    void goToLine() {
        var request = structureIntent;
        if (lineDialog != null
                || request == null
                || !request.current()
                || navigationDialogOwner == null) return;
        var area = request.editor.area;
        int lines = area.getParagraphs().size();
        var dialog = new TextInputDialog(Integer.toString(area.getCurrentParagraph() + 1));
        lineDialog = dialog;
        dialog.initOwner(navigationDialogOwner);
        dialog.setTitle(appearance.text("code.structure.goToLine"));
        dialog.setHeaderText(appearance.text("code.structure.lineRange", lines));
        dialog.getEditor().setId("code-go-to-line-value");
        dialog.getEditor().getStyleClass().add("studio-field");
        var pane = dialog.getDialogPane();
        pane.setId("code-go-to-line-dialog");
        var confirm = (Button) pane.lookupButton(ButtonType.OK);
        confirm.setId("code-go-to-line-confirm");
        confirm.setText(appearance.text("code.structure.open"));
        confirm.disableProperty()
                .bind(
                        javafx.beans.binding.Bindings.createBooleanBinding(
                                () -> validLine(dialog.getEditor().getText(), lines) < 0,
                                dialog.getEditor().textProperty()));
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setText(appearance.text("settings.cancel"));
        var child = navigationDialogs.get();
        child.attach(pane);
        dialog.setOnShown(event -> dialog.getEditor().selectAll());
        dialog.setOnHidden(event -> {
            lineDialog = null;
            child.close();
            if (dialog.getResult() != null && request.current()) {
                int selected = validLine(dialog.getResult(), lines);
                if (selected >= 0) navigation.visitLine(selected);
            }
        });
        dialog.show();
    }

    private static int validLine(String text, int lines) {
        try {
            int value = Integer.parseInt(text.strip());
            return value <= 0 || value > lines ? -1 : value - 1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    void showDocumentLinks() {
        var request = structureIntent;
        if (request == null || !request.current()) return;
        if (structureStatus(true) != StructureStatus.READY) {
            structureNotice(structureStatus(true));
            return;
        }
        var area = request.editor.area;
        structureDialog.links(
                structureResult.links(),
                link -> {
                    int from = structureOffset(area, link.range().start());
                    int to = structureOffset(area, link.range().end());
                    return from >= 0 && to >= from ? area.getText(from, to) : link.target().path();
                },
                request::current,
                navigation::visitSymbol);
    }

    void showCallHierarchy() {
        var request = structureIntent;
        if (request == null || !request.current()) return;
        var selection = request.editor.selection();
        var point = request.editor.area.offsetToPosition(selection.caret(), Bias.Forward);
        var position = new Position(point.getMajor(), point.getMinor());
        var worker = languageExecutor;
        var unavailable = new CallHierarchyResult(StructureStatus.UNAVAILABLE);
        var provider = navigationLanguage;
        structureDialog.calls(
                worker,
                cancelled ->
                        request.query(
                                service ->
                                        service.prepareCallHierarchyEditor(
                                                request.revision, position, cancelled),
                                view -> view.prepareCallHierarchy(position, cancelled),
                                unavailable,
                                worker),
                (item, direction, cancelled) ->
                        provider.get().callHierarchy(item, direction, cancelled),
                () -> request.current() && selection.equals(request.editor.selection()),
                navigation::visitSymbol);
    }

    private static int structureOffset(CodeArea area, Position point) {
        if (point.line() >= area.getParagraphs().size()) return -1;
        String line = area.getParagraph(point.line()).getText();
        int column = point.character();
        if (column > line.length()
                || column > 0
                        && column < line.length()
                        && Character.isSurrogatePair(line.charAt(column - 1), line.charAt(column)))
            return -1;
        return area.getAbsolutePosition(point.line(), column);
    }

    private StructureStatus structureStatus(boolean links) {
        if (structureResult == null) return null;
        if (structureResult.status() != StructureStatus.READY) return structureResult.status();
        return (links ? structureResult.linksSupported() : structureResult.foldingSupported())
                ? StructureStatus.READY
                : StructureStatus.UNSUPPORTED;
    }

    private void structureNotice(StructureStatus status) {
        navigationNotice(
                "code.structure."
                        + (status == null
                                ? "pending"
                                : switch (status) {
                                    case READY -> "empty";
                                    case STALE -> "stale";
                                    case UNSUPPORTED -> "unsupported";
                                    case UNAVAILABLE -> "unavailable";
                                }));
    }

    private Map<String, ProjectDocuments.Document> symbolOverlayRevisions() {
        var revisions = new HashMap<String, ProjectDocuments.Document>();
        for (var editor : editors.values()) {
            if (editor.state != null && editor.state.bound())
                revisions.put(editor.state.id(), editor.state);
        }
        return revisions;
    }

    void setLanguageVisible(boolean visible) {
        languageVisible = visible;
        if (!visible) {
            symbols.close();
            structureDialog.close();
            if (lineDialog != null) lineDialog.close();
        }
        navigation.visible(visible);
        refreshActive();
    }

    private void refreshMenu(Editor editor) {
        var title = documentMenuItem(editor.tooltip.getText(), CodeIcon.FILE);
        title.setDisable(true);
        title.getStyleClass().add("code-document-context-title");
        var pin =
                documentMenuItem(
                        appearance.text(
                                editor.pinned ? "code.documents.unpin" : "code.documents.pin"),
                        editor.pinned ? CodeIcon.UNPIN_TAB : CodeIcon.PIN_TAB);
        pin.setId(editor.pinned ? "code-unpin-tab" : "code-pin-tab");
        pin.setDisable(!canChangeTabs(editor));
        pin.setOnAction(event -> togglePin(editor));
        editor.menu
                .getItems()
                .setAll(
                        title,
                        new SeparatorMenuItem(),
                        moveItem(editor, -1, "left"),
                        moveItem(editor, 1, "right"),
                        pin,
                        new SeparatorMenuItem(),
                        closeItem(editor, CloseScope.TAB, "close"),
                        closeItem(editor, CloseScope.ALL, "close.all"),
                        closeItem(editor, CloseScope.OTHERS, "close.others"),
                        closeItem(editor, CloseScope.LEFT, "close.left"),
                        closeItem(editor, CloseScope.RIGHT, "close.right"),
                        closeItem(editor, CloseScope.UNPINNED, "close.unpinned"));
    }

    private MenuItem closeItem(Editor editor, CloseScope scope, String key) {
        var item = documentMenuItem(appearance.text("code.documents." + key), CodeIcon.CLOSE_TAB);
        item.setId(scope.menuId);
        item.setDisable(
                !manualFileActionsAllowed()
                        || !canChangeTabs(editor)
                        || closeTargets(editor, scope).isEmpty());
        item.setOnAction(event -> close(editor, scope));
        return item;
    }

    private MenuItem documentMenuItem(String label, CodeIcon icon) {
        var glyph = icon.glyph(appearance);
        double scale = appearance.settings().scale();
        glyph.setScaleX(scale);
        glyph.setScaleY(scale);
        var iconSlot = new StackPane(glyph);
        iconSlot.setMinSize(16 * scale, 16 * scale);
        var item = new MenuItem(label, iconSlot);
        item.getStyleClass().add("code-document-menu-item");
        return item;
    }

    private MenuItem moveItem(Editor editor, int offset, String direction) {
        var move =
                documentMenuItem(
                        appearance.text("code.documents.move." + direction),
                        offset < 0 ? CodeIcon.MOVE_TAB_LEFT : CodeIcon.MOVE_TAB_RIGHT);
        move.setId("code-move-tab-" + direction);
        int target = tabs.getTabs().indexOf(editor.tab) + offset;
        move.setDisable(!canChangeTabs(editor) || target < 0 || target >= tabs.getTabs().size());
        move.setOnAction(event -> move(editor, offset));
        return move;
    }

    private void select(Editor editor) {
        if (editors.get(editor.document.id()) == editor) {
            select(editor.document.id(), true);
            manualSelection.run();
        }
    }

    private void move(Editor editor, int offset) {
        if (!canChangeTabs(editor)) {
            return;
        }
        List<Tab> current = tabs.getTabs();
        int index = current.indexOf(editor.tab);
        int target = index + offset;
        if (index >= 0 && target >= 0 && target < current.size()) {
            var selected = tabs.getSelectionModel().getSelectedItem();
            selectingInternally = true;
            try {
                current.remove(index);
                current.add(target, editor.tab);
                tabs.getSelectionModel().select(selected);
            } finally {
                selectingInternally = false;
            }
            documentReordered.run();
        }
    }

    private boolean canChangeTabs(Editor editor) {
        return !applyingWorkspaceEdit
                && !recoveryRestoring
                && !closePending
                && destinationDialog == null
                && !disposed.get()
                && contains(editor);
    }

    private boolean contains(Editor editor) {
        return editors.get(editor.document.id()) == editor;
    }

    private void togglePin(Editor editor) {
        if (canChangeTabs(editor)) {
            editor.pinned = !editor.pinned;
            refreshLabels();
            scheduleTabLayout();
            documentPinned.accept(editor.reference, editor.pinned);
            recoveryChanged.run();
        }
    }

    void configureInstalledSources(
            ProjectSourceReader reader,
            Executor executor,
            Consumer<ProjectSourceReader.Issue> failure) {
        installedReader = reader;
        installedExecutor = executor;
        installedFailure = failure;
    }

    void configureEditing(
            Executor executor,
            Window owner,
            Supplier<AppearanceContext> dialogs,
            Consumer<String> feedback) {
        saveExecutor = executor;
        dialogOwner = owner;
        dialogAppearance = dialogs;
        saveFeedback = feedback;
        refreshLabels();
    }

    boolean manualFileActionsAllowed() {
        return manualEditingAllowed()
                && !disposed.get()
                && !recoveryRestoring
                && !closePending
                && destinationDialog == null;
    }

    private boolean manualEditingAllowed() {
        return !applyingWorkspaceEdit && manualAllowed && manualAuthority.getAsBoolean();
    }

    void configureManualAuthority(BooleanSupplier authority) {
        manualAuthority = authority;
        updateManualAccess(authority.getAsBoolean());
    }

    void projectFilesChanged() {
        clearStructure();
        symbols.invalidate();
        navigation.cancelStale();
        completion.activate(null);
        signatureHelp.activate(null);
        recognition.activate(null);
        refreshActive();
    }

    void retireDeleted(String path, String sourceId) {
        var deleted =
                editors.values().stream()
                        .filter(editor ->
                                editor.document.sourceOrigin() == Origin.PROJECT
                                        && path.equals(editor.document.path())
                                        && (sourceId.equals(editor.document.id())
                                                || editor.state != null
                                                        && sourceId.equals(
                                                                editor.state.sourceId())))
                        .toList();
        retire(deleted);
    }

    void updateManualAccess(boolean allowed) {
        if (!allowed && workspaceEditRequest != null) {
            // A later return of manual control must not revive an earlier analysis or preview.
            workspaceEditRequest.cancelled.set(true);
            if (!applyingWorkspaceEdit) {
                var request = workspaceEditRequest;
                if (workspaceEditDialog != null) {
                    workspaceEditDialog.setResult(null);
                    workspaceEditDialog.close();
                }
                endWorkspaceEdit(request, request.message("stale"));
            }
        }
        if (applyingWorkspaceEdit) {
            manualAllowed = allowed;
            pendingManualReconcile = true;
            return;
        }
        boolean changed = manualAllowed != allowed;
        if (!allowed) {
            manualAllowed = false;
            if (changed) {
                navigation.cancel();
            }
        }
        // Keep authoring paused until every tab reflects Core's reconciled document generation.
        List.copyOf(editors.values()).forEach(Editor::synchronize);
        manualAllowed = allowed;
        navigation.accessChanged();
        if (changed) {
            refreshEditing();
        }
    }

    void configureDrafts(
            Supplier<ProjectDocuments.Editor> create, Consumer<CodeDocumentRef> bound) {
        createDraft = create;
        documentBound = bound;
        refreshActive();
    }

    ReadOnlyBooleanProperty canNewProperty() {
        return canNew.getReadOnlyProperty();
    }

    void newDraft() {
        if (!canNew.get() || !manualFileActionsAllowed()) return;
        try {
            var binding = createDraft.get();
            var state = binding.snapshot();
            install(
                    new Document(state.id(), null, null, state.languageId(), state.text(), false),
                    null,
                    List.of(),
                    false,
                    null,
                    null,
                    () -> binding);
            showOpenDocuments();
            select(state.id(), true);
            manualSelection.run();
        } catch (IllegalStateException | UnsupportedOperationException rejected) {
            saveFeedback.accept("code.documents.new.failed");
        }
    }

    ReadOnlyBooleanProperty canFormatProperty() {
        return canFormat.getReadOnlyProperty();
    }

    private boolean formatAvailable(Editor editor) {
        return editor != null
                && languageVisible
                && languageExecutor != null
                && !disposed.get()
                && destinationDialog == null
                && editor.authoringWritable()
                && editor.area.isEditable()
                && !editor.area.isDisabled()
                && editor.languageEditor != null
                && editor.languageEditor.formattingSupported;
    }

    private void refreshFormat() {
        var editor = activeEditor();
        if (formatting != null && !formatting.current(editor, indentation)) {
            formatting.cancelled.set(true);
            formatting = null;
        }
        canFormat.set(formatting == null && formatAvailable(editor));
        canRename.set(
                workspaceEditRequest == null
                        && workspaceEditAvailable(editor)
                        && workspaceDocuments.semanticRename().isPresent());
        refreshQuickFix();
    }

    void configureHighlightContext(p.studio.api.session.ProjectHighlightContext context) {
        recognition.configureHighlightContext(context);
        completion.configureHighlightContext(context);
    }

    void configureWorkspaceEdits(ProjectDocuments documents, Consumer<Boolean> fence) {
        workspaceDocuments = documents;
        workspaceEditFence = fence;
        refreshFormat();
    }

    void configureFileMutationPending(BooleanSupplier pending) {
        fileMutationPending = pending;
    }

    ReadOnlyBooleanProperty canRenameProperty() {
        return canRename.getReadOnlyProperty();
    }

    private boolean workspaceEditAvailable(Editor editor) {
        return workspaceDocuments != null
                && workspaceDocuments.supportsWorkspaceEdits()
                && dialogOwner != null
                && dialogOwner.isShowing()
                && editor != null
                && languageVisible
                && getCenter() == tabs
                && languageExecutor != null
                && manualFileActionsAllowed()
                && recoveryDialog == null
                && editor.authoringWritable()
                && editor.state.bound()
                && editor.document.sourceOrigin() == Origin.PROJECT
                && editor.area.isEditable()
                && !editor.area.isDisabled();
    }

    private boolean quickFixCurrent(CodeProblems.Problem problem, Editor editor) {
        return problems().permitsQuickFix(problem)
                && editor != null
                && problem == problems().selected()
                && problems().contains(problem)
                && Objects.equals(problem.revision(), editor.state)
                && problem.start() >= 0
                && problem.end() >= problem.start()
                && problem.end() <= editor.area.getLength();
    }

    private void refreshQuickFix() {
        var editor = activeEditor();
        var problem = problems().selected();
        if (workspaceEditRequest != null
                && workspaceEditRequest.kind == WorkspaceEditKind.QUICK_FIX
                && !applyingWorkspaceEdit
                && !workspaceEditRequest.current()) {
            workspaceEditRequest.cancelled.set(true);
        }
        String hint = null;
        if (editor != null) {
            if (editor.readOnly()) hint = "code.quickFix.readOnly";
            else if (editor.state != null && !editor.state.bound())
                hint = "code.quickFix.saveFirst";
        }
        problems()
                .updateQuickFix(
                        workspaceEditRequest == null
                                && workspaceEditAvailable(editor)
                                && quickFixCurrent(problem, editor),
                        hint);
    }

    private void quickFix(CodeProblems.Problem problem) {
        var editor = activeEditor();
        if (workspaceEditRequest != null
                || !workspaceEditAvailable(editor)
                || !quickFixCurrent(problem, editor)) return;
        var request = new WorkspaceEditRequest(WorkspaceEditKind.QUICK_FIX, editor, problem);
        beginWorkspaceEdit(request);
        workspaceEditNotice(request, request.message("pending"));
        var provider = navigationLanguage;
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    provider.get()
                                            .codeActionsEditor(
                                                    request.revision,
                                                    problem.diagnostic(),
                                                    request.indentation,
                                                    request.cancelled::get),
                            languageExecutor)
                    .thenCompose(stage -> stage)
                    .whenComplete((actions, failure) ->
                            Platform.runLater(
                                    () -> showQuickFixActions(request, actions, failure)));
        } catch (RuntimeException failure) {
            endWorkspaceEdit(request, request.message("unavailable"));
        }
    }

    private void showQuickFixActions(
            WorkspaceEditRequest request,
            ProjectLanguageService.EditorCodeActions actions,
            Throwable failure) {
        if (!request.current()) {
            endWorkspaceEdit(request, request.message("stale"));
            return;
        }
        if (failure != null || actions == null) {
            endWorkspaceEdit(request, request.message("unavailable"));
            return;
        }
        String issue =
                switch (actions.status()) {
                    case STALE -> "stale";
                    case UNSUPPORTED -> "unsupported";
                    case UNAVAILABLE -> "unavailable";
                    case AVAILABLE -> actions.actions().isEmpty() ? "empty" : null;
                };
        if (issue != null) {
            endWorkspaceEdit(request, request.message(issue));
            return;
        }
        workspaceEditNotice(request, null);
        var dialog = new Dialog<ProjectLanguageService.EditorCodeAction>();
        dialog.initModality(Modality.NONE);
        dialog.setTitle(appearance.text("code.quickFix.command"));
        var pane = dialog.getDialogPane();
        pane.setId("code-quick-fix-actions-dialog");
        pane.setHeaderText(appearance.text("code.quickFix.choose"));
        var choices = new ListView<ProjectLanguageService.EditorCodeAction>();
        choices.setId("code-quick-fix-actions");
        choices.setAccessibleText(appearance.text("code.quickFix.choose"));
        choices.getItems().setAll(actions.actions());
        choices.setCellFactory(view ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(
                            ProjectLanguageService.EditorCodeAction action, boolean empty) {
                        super.updateItem(action, empty);
                        setText(empty || action == null ? null : action.title());
                    }
                });
        choices.getSelectionModel().selectFirst();
        choices.setPrefSize(420, 160);
        pane.setContent(choices);
        var review = new ButtonType(appearance.text("code.quickFix.review"), ButtonData.OK_DONE);
        pane.getButtonTypes().setAll(review, ButtonType.CANCEL);
        var button = (Button) pane.lookupButton(review);
        button.setId("code-quick-fix-review");
        button.disableProperty().bind(choices.getSelectionModel().selectedItemProperty().isNull());
        dialog.setResultConverter(
                choice -> choice == review ? choices.getSelectionModel().getSelectedItem() : null);
        configureWorkspaceEditDialog(
                request,
                dialog,
                () -> {
                    var action = dialog.getResult();
                    if (action == null) endWorkspaceEdit(request, null);
                    else prepareQuickFixPreview(request, action);
                });
    }

    private void prepareQuickFixPreview(
            WorkspaceEditRequest request, ProjectLanguageService.EditorCodeAction action) {
        if (!request.current()) {
            endWorkspaceEdit(request, request.message("stale"));
            return;
        }
        workspaceEditNotice(request, request.message("pending"));
        var documents = workspaceDocuments;
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    documents.prepareWorkspaceEdit(
                                            action.edit(), request.cancelled::get),
                            languageExecutor)
                    .whenComplete((review, failure) ->
                            Platform.runLater(() -> {
                                if (!request.current())
                                    endWorkspaceEdit(request, request.message("stale"));
                                else if (failure != null)
                                    endWorkspaceEdit(request, request.message("unavailable"));
                                else if (review
                                        instanceof ProjectDocuments.WorkspaceEditPreview preview) {
                                    workspaceEditNotice(request, null);
                                    showWorkspaceEditPreview(request, preview);
                                } else {
                                    endWorkspaceEdit(request, request.message("stale"));
                                }
                            }));
        } catch (RuntimeException failure) {
            endWorkspaceEdit(request, request.message("unavailable"));
        }
    }

    private enum WorkspaceEditKind {
        RENAME("code.rename.", "code-rename"),
        QUICK_FIX("code.quickFix.", "code-quick-fix");

        final String messages;
        final String controlId;

        WorkspaceEditKind(String messages, String controlId) {
            this.messages = messages;
            this.controlId = controlId;
        }
    }

    private final class WorkspaceEditRequest {
        final WorkspaceEditKind kind;
        final Editor editor;
        final ProjectDocuments.Document revision;
        final CodeProblems.Problem problem;
        final EditorIndentationSetup indentation;
        final int anchor;
        final int caret;
        final AtomicBoolean cancelled = new AtomicBoolean();
        ProjectSemanticRename renameService;
        SemanticRenameCandidate renameCandidate;
        Boolean historyRedo;

        WorkspaceEditRequest(WorkspaceEditKind kind, Editor editor, CodeProblems.Problem problem) {
            this.kind = kind;
            this.editor = editor;
            this.problem = problem;
            revision = editor.state;
            indentation = CodeDocuments.this.indentation;
            anchor = editor.area.getAnchor();
            caret = editor.area.getCaretPosition();
        }

        ProjectLanguageService.Position position() {
            var point = editor.area.offsetToPosition(Math.min(anchor, caret), Bias.Forward);
            return new ProjectLanguageService.Position(point.getMajor(), point.getMinor());
        }

        String message(String suffix) {
            return kind.messages + suffix;
        }

        boolean current() {
            return workspaceEditRequest == this
                    && !cancelled.get()
                    && editor == activeEditor()
                    && workspaceEditAvailable(editor)
                    && (kind != WorkspaceEditKind.RENAME
                            || workspaceDocuments.semanticRename().orElse(null) == renameService)
                    && revision.equals(editor.binding.snapshot())
                    && revision.text().equals(editor.area.getText())
                    && anchor == editor.area.getAnchor()
                    && caret == editor.area.getCaretPosition()
                    && (problem == null
                            || quickFixCurrent(problem, editor)
                                    && indentation.equals(CodeDocuments.this.indentation));
        }
    }

    private void beginWorkspaceEdit(WorkspaceEditRequest request) {
        workspaceEditRequest = request;
        navigationNotice(null);
        problems().showQuickFixStatus(null);
        refreshFormat();
        navigation.cancel();
        completion.dismiss(request.editor.editorTarget);
        signatureHelp.dismiss(request.editor.editorTarget);
    }

    private boolean semanticHistory(Editor editor, boolean redo) {
        if (workspaceDocuments == null || editor.state == null) return false;
        var service = workspaceDocuments.semanticRename().orElse(null);
        if (service == null) return false;
        var action = service.historyAction(editor.state, redo);
        var history = service.history(redo).orElse(null);
        var changes = history == null ? null : semanticHistoryChanges.get(history.commandId());
        var marker = changes == null ? null : changes.get(editor);
        var manager = editor.area.getUndoManager();
        var next = redo ? manager.getNextRedo() : manager.getNextUndo();
        if (next != null
                && next != marker
                && semanticHistoryChanges.values().stream()
                        .anyMatch(markers -> markers.get(editor) == next)) {
            navigationNotice("code.rename.stale");
            return true;
        }
        if (marker != null && next == marker && action != SemanticRenameHistoryAction.BLOCKED)
            action = SemanticRenameHistoryAction.SHARED;
        else if (action == SemanticRenameHistoryAction.NATIVE
                || (action != SemanticRenameHistoryAction.BLOCKED
                        && marker != null
                        && next != null)) return false;
        if (action != SemanticRenameHistoryAction.SHARED
                || workspaceEditRequest != null
                || !workspaceEditAvailable(editor)) {
            navigationNotice("code.rename.stale");
            return true;
        }
        if (changes == null
                || history.documents().size() != changes.size()
                || history.documents().stream()
                        .anyMatch(document -> {
                            var target =
                                    changes.keySet().stream()
                                            .filter(item -> document.equals(item.state))
                                            .findFirst()
                                            .orElse(null);
                            if (target == null || !document.text().equals(target.area.getText()))
                                return true;
                            var targetManager = target.area.getUndoManager();
                            return (redo
                                            ? targetManager.getNextRedo()
                                            : targetManager.getNextUndo())
                                    != changes.get(target);
                        })) {
            navigationNotice("code.rename.stale");
            return true;
        }
        var request = new WorkspaceEditRequest(WorkspaceEditKind.RENAME, editor, null);
        request.renameService = service;
        request.historyRedo = redo;
        beginWorkspaceEdit(request);
        applyingWorkspaceEdit = true;
        problems().setWorkspaceEditApplying(true);
        workspaceEditFence.accept(true);
        tabs.setDisable(true);
        refreshEditing();
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    redo
                                            ? service.redo(request.cancelled::get)
                                            : service.undo(request.cancelled::get),
                            languageExecutor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> finishWorkspaceEdit(request, result, failure)));
        } catch (RuntimeException failure) {
            finishWorkspaceEdit(request, null, failure);
        }
        return true;
    }

    void renameActive() {
        if (workspaceEditRequest != null) return;
        var editor = activeEditor();
        if (!workspaceEditAvailable(editor)) {
            if (editor != null
                    && editor.state != null
                    && !editor.state.bound()
                    && !editor.readOnly()) {
                navigationNotice("code.rename.saveFirst");
            }
            return;
        }
        var request = new WorkspaceEditRequest(WorkspaceEditKind.RENAME, editor, null);
        beginWorkspaceEdit(request);
        var service = workspaceDocuments.semanticRename().orElse(null);
        if (service == null) {
            endWorkspaceEdit(request, "code.rename.unavailable");
            return;
        }
        request.renameService = service;
        var position = request.position();
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    service.identify(
                                            request.revision, position, request.cancelled::get),
                            languageExecutor)
                    .whenComplete((prepared, failure) ->
                            Platform.runLater(() -> showRenamePrompt(request, prepared, failure)));
        } catch (RuntimeException failure) {
            endWorkspaceEdit(request, "code.rename.unavailable");
        }
    }

    static boolean renameSelectionMatches(
            int anchor, int caret, SemanticRenameIdentification identification) {
        return anchor == caret
                || (Math.min(anchor, caret) == identification.occurrenceStart()
                        && Math.max(anchor, caret) == identification.occurrenceEnd());
    }

    private void showRenamePrompt(
            WorkspaceEditRequest request,
            SemanticRenameIdentification identification,
            Throwable failure) {
        if (!request.current()) {
            endWorkspaceEdit(request, "code.rename.stale");
            return;
        }
        if (failure != null || identification == null) {
            endWorkspaceEdit(request, "code.rename.unavailable");
            return;
        }
        if (identification.status() != SemanticRenameStatus.READY) {
            rejectSemanticRename(request, identification.status(), identification.message());
            return;
        }
        if (!renameSelectionMatches(request.anchor, request.caret, identification)) {
            endWorkspaceEdit(request, "code.rename.unavailable");
            return;
        }
        if (identification.candidates().isEmpty()) {
            endWorkspaceEdit(request, "code.rename.unavailable");
            return;
        }
        if (identification.candidates().size() == 1) {
            showRenameName(request, identification.candidates().getFirst());
            return;
        }
        var dialog = new Dialog<ButtonType>();
        dialog.setTitle(appearance.text("code.commands.renameSymbol"));
        dialog.getDialogPane().setId("code-rename-choices-dialog");
        var choices = new LinkedHashMap<ButtonType, SemanticRenameCandidate>();
        for (var candidate : identification.candidates()) {
            var button = new ButtonType(candidate.label(), ButtonData.OTHER);
            choices.put(button, candidate);
            dialog.getDialogPane().getButtonTypes().add(button);
        }
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
        configureWorkspaceEditDialog(
                request,
                dialog,
                () -> {
                    var choice = choices.get(dialog.getResult());
                    if (choice == null) endWorkspaceEdit(request, null);
                    else if (!request.current()) endWorkspaceEdit(request, "code.rename.stale");
                    else showRenameName(request, choice);
                });
    }

    private void showRenameName(WorkspaceEditRequest request, SemanticRenameCandidate candidate) {
        request.renameCandidate = candidate;
        var dialog = new TextInputDialog(candidate.placeholder());
        dialog.setTitle(appearance.text("code.commands.renameSymbol"));
        dialog.setHeaderText(appearance.text("code.rename.prompt", candidate.placeholder()));
        dialog.setContentText(appearance.text("code.rename.newName"));
        dialog.getEditor().getStyleClass().add("studio-field");
        dialog.setOnShown(event -> dialog.getEditor().selectAll());
        var pane = dialog.getDialogPane();
        pane.setId("code-rename-name-dialog");
        var next = (Button) pane.lookupButton(ButtonType.OK);
        next.setId("code-rename-review");
        next.setText(appearance.text("code.rename.review"));
        next.disableProperty()
                .bind(
                        javafx.beans.binding.Bindings.createBooleanBinding(
                                () -> {
                                    String name = dialog.getEditor().getText();
                                    return name.isBlank() || name.equals(candidate.placeholder());
                                },
                                dialog.getEditor().textProperty()));
        configureWorkspaceEditDialog(
                request,
                dialog,
                () -> {
                    var name = dialog.getResult();
                    if (name == null) endWorkspaceEdit(request, null);
                    else proposeRename(request, name);
                });
    }

    private void configureWorkspaceEditDialog(
            WorkspaceEditRequest request, Dialog<?> dialog, Runnable hidden) {
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        if (child != null) child.attach(dialog.getDialogPane());
        var cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
        cancel.setText(appearance.text("settings.cancel"));
        cancel.setId(request.kind.controlId + "-cancel");
        workspaceEditDialog = dialog;
        dialog.initOwner(dialogOwner);
        dialog.setOnHidden(event -> {
            workspaceEditDialog = null;
            if (child != null) child.close();
            if (!disposed.get()) hidden.run();
        });
        dialog.show();
    }

    private void proposeRename(WorkspaceEditRequest request, String name) {
        if (!request.current()) {
            endWorkspaceEdit(request, "code.rename.stale");
            return;
        }
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    request.renameService.analyze(
                                            request.renameCandidate, name, request.cancelled::get),
                            languageExecutor)
                    .whenComplete((review, failure) ->
                            Platform.runLater(() -> {
                                if (!request.current())
                                    endWorkspaceEdit(request, "code.rename.stale");
                                else if (failure != null || review == null)
                                    endWorkspaceEdit(request, "code.rename.unavailable");
                                else if (review.preview() != null)
                                    showWorkspaceEditPreview(request, review.preview());
                                else
                                    rejectSemanticRename(
                                            request, review.status(), review.message());
                            }));
        } catch (RuntimeException failure) {
            endWorkspaceEdit(request, "code.rename.unavailable");
        }
    }

    private void rejectSemanticRename(
            WorkspaceEditRequest request, SemanticRenameStatus status, String detail) {
        String key =
                switch (status) {
                    case INVALID_NAME -> "code.rename.invalidName";
                    case CONFLICT -> "code.rename.collision";
                    case STALE -> "code.rename.stale";
                    case UNAVAILABLE, FAILED, CANCELLED -> "code.rename.unavailable";
                    default -> "code.rename.refused";
                };
        endWorkspaceEdit(request, key);
        if (detail != null && !detail.isBlank()) {
            noticeDetail = detail;
            refreshAccess();
        }
    }

    private void showWorkspaceEditPreview(
            WorkspaceEditRequest request, ProjectDocuments.WorkspaceEditPreview preview) {
        var dialog = new Dialog<ButtonType>();
        dialog.initModality(Modality.NONE);
        dialog.setTitle(appearance.text(request.message("preview")));
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        pane.setId(request.kind.controlId + "-preview-dialog");
        int changes = preview.files().stream().mapToInt(file -> file.edits().size()).sum();
        pane.setHeaderText(
                appearance.text("code.workspaceEdit.summary", preview.files().size(), changes));
        pane.setContent(
                new CodeWorkspaceEditPreview(appearance, request.kind.controlId, preview.files()));
        var apply = new ButtonType(appearance.text(request.message("apply")), ButtonData.OK_DONE);
        pane.getButtonTypes().setAll(apply, ButtonType.CANCEL);
        var button = (Button) pane.lookupButton(apply);
        button.setId(request.kind.controlId + "-apply");
        button.setDefaultButton(false);
        configureWorkspaceEditDialog(
                request,
                dialog,
                () -> {
                    if (dialog.getResult() == apply) applyWorkspaceEdit(request, preview);
                    else endWorkspaceEdit(request, null);
                });
    }

    private void applyWorkspaceEdit(
            WorkspaceEditRequest request, ProjectDocuments.WorkspaceEditPreview preview) {
        if (!request.current()
                || saveAllPending
                || fileMutationPending.getAsBoolean()
                || editors.values().stream()
                        .anyMatch(editor -> blocksWorkspaceEdit(editor, preview))) {
            endWorkspaceEdit(request, request.message("stale"));
            return;
        }
        manualSelection.run(); // Retire pending navigation and source-focus intents.
        navigation.cancel();
        completion.activate(null);
        signatureHelp.activate(null);
        applyingWorkspaceEdit = true;
        problems().setWorkspaceEditApplying(true);
        workspaceEditNotice(request, request.message("applying"));
        workspaceEditFence.accept(true);
        tabs.setDisable(true);
        refreshEditing();
        refreshActivePresentation(activeEditor());
        var documents = workspaceDocuments;
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    request.kind == WorkspaceEditKind.RENAME
                                            ? request.renameService.apply(
                                                    preview, request.cancelled::get)
                                            : documents.applyWorkspaceEdit(
                                                    preview, request.cancelled::get),
                            languageExecutor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> finishWorkspaceEdit(request, result, failure)));
        } catch (RuntimeException failure) {
            finishWorkspaceEdit(request, null, failure);
        }
    }

    private boolean blocksWorkspaceEdit(
            Editor editor, ProjectDocuments.WorkspaceEditPreview preview) {
        if (editor.saving != null || editor.reconciling || editor.composing) return true;
        if (editor.document.sourceOrigin() != Origin.PROJECT || !editor.readOnly()) return false;
        return preview.files().stream()
                .anyMatch(file -> sameDestination(editor.document.path(), file.path()));
    }

    private void finishWorkspaceEdit(
            WorkspaceEditRequest request,
            ProjectDocuments.WorkspaceEditResult result,
            Throwable failure) {
        if (disposed.get()) return;
        String notice = request.message("unavailable");
        String detail = null;
        try {
            if (failure == null && result != null) {
                notice =
                        request.message(
                                result.status() == ProjectDocuments.WorkspaceEditStatus.UNCERTAIN
                                        ? "uncertain"
                                        : "stale");
                detail = result.message();
                if (result.success()) {
                    notice = request.message("refreshed");
                    if (renderWorkspaceEdit(result.files(), request))
                        notice = request.message("applied");
                }
            }
        } finally {
            applyingWorkspaceEdit = false;
            problems().setWorkspaceEditApplying(false);
            tabs.setDisable(false);
            if (pendingManualReconcile) {
                pendingManualReconcile = false;
                updateManualAccess(manualAuthority.getAsBoolean());
            }
            endWorkspaceEdit(request, notice);
            noticeDetail = detail;
            refreshEditing();
            focusEditor();
            workspaceEditFence.accept(false);
        }
    }

    private boolean renderWorkspaceEdit(
            List<ProjectDocuments.AppliedWorkspaceFile> files, WorkspaceEditRequest request) {
        var targets = new LinkedHashMap<Editor, ProjectDocuments.AppliedWorkspaceFile>();
        var introduced = new ArrayList<CodeDocumentRef>();
        for (var file : files) {
            var source = file.source();
            var editor =
                    editors.values().stream()
                            .filter(candidate ->
                                    candidate.binding == file.editor()
                                            || candidate.state != null
                                                    && candidate
                                                            .state
                                                            .binding()
                                                            .equals(file.before().binding()))
                            .findFirst()
                            .orElse(null);
            if (editor == null) {
                var before = file.before();
                var reference = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, source.path());
                editor =
                        new Editor(
                                new Document(
                                        source.id(),
                                        source.path(),
                                        null,
                                        source.languageId(),
                                        before.text(),
                                        false,
                                        source.origin()),
                                reference,
                                false,
                                new ProjectSourceReader.FileEntry(source.path()),
                                null,
                                source,
                                file.editor(),
                                before);
                installEditor(editor, List.of());
                introduced.add(reference);
            }
            targets.put(editor, file);
        }
        boolean exact =
                targets.entrySet().stream()
                        .allMatch(target -> {
                            var editor = target.getKey();
                            var file = target.getValue();
                            return file.before().equals(editor.state)
                                    && file.before().text().equals(editor.area.getText())
                                    && file.after().equals(editor.binding.snapshot());
                        });
        if (!exact) {
            pendingManualReconcile = true;
            introduced.forEach(documentBound);
            return false;
        }
        String commandId = null;
        if (request.kind == WorkspaceEditKind.RENAME && request.historyRedo == null) {
            var history = request.renameService.history(false).orElse(null);
            if (history == null) {
                pendingManualReconcile = true;
                return false;
            }
            commandId = history.commandId();
        }
        var recordedChanges = new HashMap<Editor, Object>();
        targets.forEach((editor, file) -> {
            editor.state = file.after();
            editor.rendering = true;
        });
        try {
            targets.forEach((editor, file) -> {
                var area = editor.area;
                int anchor = editedOffset(area.getAnchor(), file.edits());
                int caret = editedOffset(area.getCaretPosition(), file.edits());
                var undo = area.getUndoManager();
                undo.preventMerge();
                if (request.historyRedo == null) area.replaceText(file.after().text());
                else if (request.historyRedo) area.getUndoManager().redo();
                else area.getUndoManager().undo();
                if (!area.getText().equals(file.after().text()))
                    throw new IllegalStateException("Editor history does not match shared rename");
                undo.preventMerge();
                if (request.kind == WorkspaceEditKind.RENAME && request.historyRedo == null)
                    recordedChanges.put(editor, undo.getNextUndo());
                area.selectRange(anchor, caret);
                if (editor == activeEditor()) area.requestFollowCaret();
                editor.recoveryViewport = null;
            });
        } catch (RuntimeException failure) {
            // Core already committed. Reconcile from its snapshots even if native replay fails.
            targets.forEach((editor, file) -> editor.state = file.before());
            pendingManualReconcile = true;
            throw failure;
        } finally {
            targets.keySet().forEach(editor -> editor.rendering = false);
        }
        if (commandId != null) semanticHistoryChanges.put(commandId, recordedChanges);
        targets.forEach((editor, file) -> editor.updateState(file.after(), null));
        introduced.forEach(documentBound);
        recoveryChanged.run();
        return true;
    }

    private static int editedOffset(int offset, List<ProjectDocuments.WorkspaceTextEdit> edits) {
        int delta = 0;
        for (var edit :
                edits.stream()
                        .sorted(Comparator.comparingInt(ProjectDocuments.WorkspaceTextEdit::start))
                        .toList()) {
            if (offset <= edit.start()) break;
            if (offset < edit.end())
                return edit.start()
                        + delta
                        + Math.min(offset - edit.start(), edit.newText().length());
            delta += edit.newText().length() - (edit.end() - edit.start());
        }
        return offset + delta;
    }

    private void endWorkspaceEdit(WorkspaceEditRequest request, String key) {
        if (workspaceEditRequest != request) return;
        request.cancelled.set(true);
        workspaceEditRequest = null;
        if (disposed.get()) return;
        workspaceEditNotice(request, key);
        refreshFormat();
    }

    private void workspaceEditNotice(WorkspaceEditRequest request, String key) {
        if (request.kind == WorkspaceEditKind.QUICK_FIX) {
            problems().showQuickFixStatus(key);
            navigationNotice(key);
        } else if (key != null) {
            navigationNotice(key);
        }
    }

    private record FormatPosition(int paragraph, int column, int indentation) {
        static FormatPosition capture(CodeArea area, int offset) {
            var position =
                    area.offsetToPosition(
                            offset, org.fxmisc.richtext.model.TwoDimensional.Bias.Forward);
            String line = area.getParagraph(position.getMajor()).getText();
            return new FormatPosition(
                    position.getMajor(),
                    position.getMinor(),
                    CodeIndentation.prefixLength(line, line.length()));
        }

        int restore(CodeArea area) {
            int target = Math.min(paragraph, area.getParagraphs().size() - 1);
            String line = area.getParagraph(target).getText();
            int newIndentation = CodeIndentation.prefixLength(line, line.length());
            int newColumn =
                    column >= indentation
                            ? column - indentation + newIndentation
                            : Math.min(column, newIndentation);
            return area.getAbsolutePosition(target, Math.min(newColumn, line.length()));
        }
    }

    private final class FormatRequest {
        final Editor editor;
        final ProjectDocuments.Document revision;
        final EditorIndentationSetup indentation;
        final int anchor;
        final int caret;
        final FormatPosition anchorPosition;
        final FormatPosition caretPosition;
        final AtomicBoolean cancelled = new AtomicBoolean();

        FormatRequest(Editor editor) {
            this.editor = editor;
            revision = editor.state;
            indentation = CodeDocuments.this.indentation;
            anchor = editor.area.getAnchor();
            caret = editor.area.getCaretPosition();
            anchorPosition = FormatPosition.capture(editor.area, anchor);
            caretPosition = FormatPosition.capture(editor.area, caret);
        }

        boolean current(Editor active, EditorIndentationSetup activeIndentation) {
            return editor == active
                    && indentation.equals(activeIndentation)
                    && editor.state == revision
                    && editor.area.getAnchor() == anchor
                    && editor.area.getCaretPosition() == caret
                    && formatAvailable(editor);
        }
    }

    void formatActive() {
        var editor = activeEditor();
        if (formatting != null || !formatAvailable(editor)) return;
        var request = new FormatRequest(editor);
        formatting = request;
        refreshFormat();
        var provider = navigationLanguage;
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    provider.get()
                                            .formatEditor(
                                                    request.revision,
                                                    request.indentation,
                                                    request.cancelled::get),
                            languageExecutor)
                    .thenCompose(stage -> stage)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> finishFormat(request, result, failure)));
        } catch (RuntimeException rejected) {
            finishFormat(request, null, rejected);
        }
    }

    private void finishFormat(
            FormatRequest request, Optional<String> replacement, Throwable failure) {
        if (request != formatting) return;
        formatting = null;
        refreshFormat();
        if (!request.current(activeEditor(), indentation)
                || !request.revision.equals(request.editor.binding.snapshot())
                || !request.revision.text().equals(request.editor.area.getText())) return;
        if (failure != null || replacement.isEmpty()) {
            navigationNotice("code.documents.formatUnavailable");
            return;
        }
        String text = replacement.orElseThrow();
        if (text.equals(request.revision.text())) return;
        var area = request.editor.area;
        var undo = area.getUndoManager();
        undo.preventMerge();
        area.replaceText(text);
        undo.preventMerge();
        area.selectRange(request.anchorPosition.restore(area), request.caretPosition.restore(area));
        area.requestFollowCaret();
        if ("code.documents.formatUnavailable".equals(noticeKey)) {
            noticeKey = null;
            refreshAccess();
        }
    }

    ReadOnlyBooleanProperty canSaveProperty() {
        return canSave.getReadOnlyProperty();
    }

    ReadOnlyBooleanProperty canSaveAllProperty() {
        return canSaveAll.getReadOnlyProperty();
    }

    private void refreshSaveAll() {
        canSaveAll.set(
                !closePending
                        && !saveAllPending
                        && destinationDialog == null
                        && editors.values().stream().anyMatch(this::canSaveEditor));
    }

    void saveAll() {
        if (!canSaveAll.get() || !manualFileActionsAllowed()) {
            return;
        }
        var requests =
                tabs.getTabs().stream()
                        .map(tab -> (Editor) tab.getUserData())
                        .filter(this::canSaveEditor)
                        .map(editor -> new SaveRequest(editor, editor.state.revision(), null))
                        .toList();
        saveAllPending = true;
        refreshLabels();
        var destinations = chooseDestinations(requests);
        if (destinations == null) {
            saveAllPending = false;
            refreshLabels();
            return;
        }
        destinations = confirmLineEndings(destinations);
        if (destinations == null) {
            saveAllPending = false;
            refreshLabels();
            return;
        }
        saveFeedback.accept(null);
        // Reserve every captured editor before dispatch so repeated saves and close
        // observe the queued work as well as the write currently on the executor.
        var targets = destinations.stream().map(this::prepareSave).toList();
        refreshLabels();
        var previous = CompletableFuture.completedFuture(true);
        for (var target : targets) {
            previous = previous.thenCompose(ignored -> persist(target));
        }
        previous.thenRun(() -> {
            saveAllPending = false;
            refreshSaveAll();
        });
    }

    void saveActive() {
        var editor = activeEditor();
        if (canSave.get() && canSaveEditor(editor)) {
            var requests =
                    chooseDestinations(
                            List.of(new SaveRequest(editor, editor.state.revision(), null)));
            if (requests != null) {
                saveFeedback.accept(null);
                save(requests.getFirst());
            }
        }
    }

    void onDocumentRelocated(Consumer<CodeWorkspace.RelocatedDocument> changed) {
        documentRelocated = changed;
    }

    boolean canRelocateSource() {
        return manualFileActionsAllowed()
                && !saveAllPending
                && editors.values().stream()
                        .noneMatch(editor ->
                                editor.saving != null || editor.composing || editor.reconciling);
    }

    void fenceSourceRelocation(boolean active) {
        if (active) {
            manualSelection.run();
            navigation.cancel();
        }
        applyingWorkspaceEdit = active;
        tabs.setDisable(active);
        problems().setWorkspaceEditApplying(active);
        if (active) workspaceEditFence.accept(true);
        if (!active && pendingManualReconcile) {
            pendingManualReconcile = false;
            updateManualAccess(manualAuthority.getAsBoolean());
        }
        refreshEditing();
        if (!active) workspaceEditFence.accept(false);
    }

    boolean relocateFile(ProjectDocuments.FileRelocation relocation) {
        var editor = editors.get(relocation.previousSourceId());
        if (editor == null || editor.binding == null || relocation.document().isEmpty())
            return false;
        var next = editor.binding.snapshot();
        if (!next.id().equals(relocation.document().orElseThrow().id())) return false;
        if (relocation.source().isPresent() && next.bound())
            return editor.bindSource(relocation.source().orElseThrow());
        if (!next.bound()) {
            editor.detachSource(next);
            editor.updateState(next, null);
            refreshLabels();
            return true;
        }
        return false;
    }

    private boolean canSaveEditor(Editor editor) {
        return isSavable(editor);
    }

    private boolean isSavable(Editor editor) {
        return !recoveryRestoring
                && editor != null
                && editor.state != null
                && !editor.readOnly()
                && editor.dirty
                && editor.saving == null
                && manualEditingAllowed()
                && saveExecutor != null
                && !disposed.get();
    }

    private List<SaveRequest> chooseDestinations(List<SaveRequest> requests) {
        var needsReview =
                requests.stream()
                        .filter(request ->
                                request.editor().conflict().isPresent()
                                        && request.editor().reviewedConflictRevision
                                                != request.revision())
                        .findFirst();
        if (needsReview.isPresent()) {
            var editor = needsReview.get().editor();
            Platform.runLater(() -> {
                if (!contains(editor) || closePending) return;
                select(editor.document.id(), false);
                reviewConflict(editor);
            });
            return null;
        }
        var ready = new ArrayList<SaveRequest>();
        for (var request : requests) {
            var editor = request.editor();
            if (!contains(editor)
                    || !isSavable(editor)
                    || editor.state.revision() != request.revision()) {
                saveFeedback.accept("code.documents.save.stale");
                return null;
            }
            if (editor.state.bound()) {
                ready.add(request);
            } else {
                var destination =
                        editor.binding.pendingDestination().or(() -> chooseDestination(editor));
                if (destination.isEmpty()) return null;
                if (destinationHeld(editor, destination.get())
                        || ready.stream()
                                .anyMatch(other ->
                                        sameDestination(other.destination(), destination.get()))) {
                    saveFeedback.accept("code.documents.saveAs.open");
                    return null;
                }
                ready.add(new SaveRequest(editor, request.revision(), destination.get()));
            }
        }
        return ready;
    }

    private boolean destinationHeld(Editor owner, String destination) {
        return editors.values().stream()
                .anyMatch(editor ->
                        editor != owner
                                && (sameDestination(editor.savingDestination, destination)
                                        || editor.document.sourceOrigin() == Origin.PROJECT
                                                && sameDestination(
                                                        editor.document.path(), destination)));
    }

    private static boolean sameDestination(String first, String second) {
        return first != null
                && second != null
                && ProjectDocuments.destinationAliasKey(first)
                        .equals(ProjectDocuments.destinationAliasKey(second));
    }

    private Optional<String> chooseDestination(Editor editor) {
        if (dialogOwner == null || !dialogOwner.isShowing() || appearance.isClosed())
            return Optional.empty();
        var dialog = new TextInputDialog();
        destinationDialog = dialog;
        dialog.initOwner(dialogOwner);
        dialog.setTitle(appearance.text("code.documents.saveAs.title"));
        dialog.setHeaderText(appearance.text("code.documents.saveAs.prompt", editor.tab.getText()));
        dialog.setContentText(appearance.text("code.documents.saveAs.path"));
        dialog.getEditor().getStyleClass().add("studio-field");
        dialog.getEditor().setPromptText(appearance.text("code.documents.saveAs.example"));
        var pane = dialog.getDialogPane();
        pane.setId("code-document-save-as-dialog");
        var save = (Button) pane.lookupButton(ButtonType.OK);
        save.setId("code-document-save-as-confirm");
        save.setText(appearance.text("code.documents.close.save"));
        save.disableProperty()
                .bind(
                        javafx.beans.binding.Bindings.createBooleanBinding(
                                () -> dialog.getEditor().getText().isBlank(),
                                dialog.getEditor().textProperty()));
        var cancel = (Button) pane.lookupButton(ButtonType.CANCEL);
        cancel.setId("code-document-save-as-cancel");
        cancel.setText(appearance.text("settings.cancel"));
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        if (child != null) child.attach(pane);
        refreshLabels();
        try {
            return dialog.showAndWait().filter(path -> !path.isBlank());
        } finally {
            if (child != null) child.close();
            destinationDialog = null;
            if (!appearance.isClosed()) refreshLabels();
        }
    }

    private CompletableFuture<Boolean> save(SaveRequest request) {
        if (!request.conversionApproved()) {
            var approved = confirmLineEndings(List.of(request));
            if (approved == null) return CompletableFuture.completedFuture(false);
            request = approved.getFirst();
        }
        var target = prepareSave(request);
        refreshLabels();
        return persist(target);
    }

    private record SaveRequest(
            Editor editor, int revision, String destination, boolean conversionApproved) {
        SaveRequest(Editor editor, int revision, String destination) {
            this(editor, revision, destination, false);
        }
    }

    private List<SaveRequest> confirmLineEndings(List<SaveRequest> requests) {
        var converting =
                requests.stream()
                        .filter(request ->
                                request.editor().binding != null
                                        && request.editor().binding.conversionRequired())
                        .map(request -> request.editor().tab.getText())
                        .toList();
        if (!converting.isEmpty() && !showLineEndings(converting)) return null;
        return requests.stream()
                .map(request ->
                        new SaveRequest(
                                request.editor(), request.revision(), request.destination(), true))
                .toList();
    }

    private record SaveTarget(SaveRequest request, CompletableFuture<Boolean> completion) {}

    CompletableFuture<Boolean> confirmHandoffLineEndings(List<String> paths) {
        var result = new CompletableFuture<Boolean>();
        Platform.runLater(() -> {
            try {
                result.complete(!appearance.isClosed() && showLineEndings(paths));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private boolean showLineEndings(List<String> paths) {
        if (dialogOwner == null || !dialogOwner.isShowing()) return false;
        var dialog = new Alert(Alert.AlertType.CONFIRMATION);
        dialog.initOwner(dialogOwner);
        dialog.getDialogPane().setId("code-document-line-endings-dialog");
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .setId("code-document-line-endings-confirm");
        dialog.getDialogPane()
                .lookupButton(ButtonType.CANCEL)
                .setId("code-document-line-endings-cancel");
        dialog.setTitle(appearance.text("code.documents.lineEndings.title"));
        dialog.setHeaderText(appearance.text("code.documents.lineEndings.prompt"));
        dialog.setContentText(String.join("\n", paths));
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        if (child != null) child.attach(dialog.getDialogPane());
        try {
            return dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
        } finally {
            if (child != null) child.close();
        }
    }

    private SaveTarget prepareSave(SaveRequest request) {
        var completion = new CompletableFuture<Boolean>();
        request.editor().saving = completion;
        request.editor().savingDestination = request.destination();
        request.editor().saveIssue = null;
        return new SaveTarget(request, completion);
    }

    private CompletableFuture<Boolean> persist(SaveTarget target) {
        var request = target.request();
        var editor = request.editor();
        var completion = target.completion();
        if (disposed.get()) {
            completion.complete(false);
            return completion;
        }
        if (request.destination() != null && destinationHeld(editor, request.destination())) {
            finishSave(target, null, "code.documents.saveAs.open");
            return completion;
        }
        try {
            var checkpoint =
                    request.destination() != null && recovery != null
                            ? recovery.capture(recoveryLayout())
                            : null;
            CompletableFuture.supplyAsync(
                            () -> {
                                if (checkpoint != null
                                        && recovery.publish(checkpoint).state()
                                                != ProjectDocumentRecovery.State.DURABLE)
                                    return new ProjectDocuments.SaveResult(
                                            ProjectDocuments.SaveStatus.FAILED,
                                            "Recovery checkpoint could not be published");
                                return request.destination() == null
                                        ? editor.binding.save(
                                                request.revision(),
                                                request.conversionApproved(),
                                                disposed::get)
                                        : editor.binding.saveAs(
                                                request.revision(),
                                                request.destination(),
                                                request.conversionApproved(),
                                                disposed::get);
                            },
                            saveExecutor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                finishSave(
                                        target,
                                        result,
                                        failure != null || result == null
                                                ? "code.documents.save.failed"
                                                : result.success()
                                                        ? null
                                                        : saveIssue(result, request.destination()));
                            }));
        } catch (RuntimeException failure) {
            finishSave(target, null, "code.documents.save.failed");
        }
        return completion;
    }

    private void finishSave(SaveTarget target, ProjectDocuments.SaveResult result, String issue) {
        var editor = target.request().editor();
        if (appearance.isClosed() || !contains(editor)) {
            target.completion().complete(false);
            return;
        }
        editor.saving = null;
        editor.savingDestination = null;
        if (issue == null
                && result.source().isPresent()
                && !editor.bindSource(result.source().get())) {
            issue = "code.documents.saveAs.open";
        }
        if (issue == null && result.receipt().isPresent()) {
            editor.breakpointSavedRevision = result.receipt().get().sha256();
            editor.breakpointRevision = null;
        }
        editor.saveIssue = issue;
        editor.synchronize();
        recoveryChanged.run();
        refreshLabels();
        if (issue != null) saveFeedback.accept(issue);
        target.completion().complete(issue == null);
    }

    private static String saveIssue(ProjectDocuments.SaveResult result, String destination) {
        if (destination != null) {
            if (result.status() == ProjectDocuments.SaveStatus.CONFLICT)
                return "code.documents.saveAs.conflict";
            if (result.status() == ProjectDocuments.SaveStatus.UNSUPPORTED)
                return "code.documents.saveAs.unsupported";
        }
        return "code.documents.save." + result.status().name().toLowerCase(Locale.ROOT);
    }

    private record CloseDecision(
            CloseScope scope,
            List<Editor> editors,
            Map<Editor, ProjectDocuments.Document> targets,
            boolean discard) {}

    void confirmProjectClose(Consumer<Boolean> completion) {
        if (applyingWorkspaceEdit) {
            completion.accept(false);
            return;
        }
        confirmClose(
                CloseScope.ALL,
                tabs.getTabs().stream().map(tab -> (Editor) tab.getUserData()).toList(),
                decision -> completion.accept(decision != null),
                true,
                false);
    }

    void confirmPlay(Consumer<Boolean> completion) {
        if (applyingWorkspaceEdit) {
            completion.accept(false);
            return;
        }
        confirmClose(
                CloseScope.ALL,
                tabs.getTabs().stream().map(tab -> (Editor) tab.getUserData()).toList(),
                decision -> completion.accept(decision != null),
                false,
                true);
    }

    private List<Editor> closeTargets(Editor editor, CloseScope scope) {
        var current = tabs.getTabs();
        int index = current.indexOf(editor.tab);
        if (index < 0) {
            return List.of();
        }
        return switch (scope) {
            case TAB -> List.of(editor);
            case LEFT ->
                    current.subList(0, index).stream()
                            .map(tab -> (Editor) tab.getUserData())
                            .toList();
            case RIGHT ->
                    current.subList(index + 1, current.size()).stream()
                            .map(tab -> (Editor) tab.getUserData())
                            .toList();
            case ALL -> current.stream().map(tab -> (Editor) tab.getUserData()).toList();
            case OTHERS ->
                    current.stream()
                            .map(tab -> (Editor) tab.getUserData())
                            .filter(tab -> tab != editor)
                            .toList();
            case UNPINNED ->
                    current.stream()
                            .map(tab -> (Editor) tab.getUserData())
                            .filter(tab -> !tab.pinned)
                            .toList();
        };
    }

    private void close(Editor editor, CloseScope scope) {
        if (!manualFileActionsAllowed() || !canChangeTabs(editor)) {
            return;
        }
        var targets = closeTargets(editor, scope);
        if (!targets.isEmpty()) {
            confirmClose(scope, targets, this::closeConfirmed, false, false);
        }
    }

    private void closeConfirmed(CloseDecision decision) {
        if (decision == null) return;
        // finishClose releases its prompt lock after this callback returns.
        Platform.runLater(() -> {
            if (appearance.isClosed()) return;
            closePending = true;
            tabs.setTabDragPolicy(TabPane.TabDragPolicy.FIXED);
            refreshEditing();
            closeNext(decision, 0, new ArrayList<>());
        });
    }

    private void closeNext(CloseDecision decision, int index, List<Editor> closed) {
        if (index >= decision.editors().size()) {
            finishAsyncClose(closed, false);
            return;
        }
        var editor = decision.editors().get(index);
        if (!contains(editor)) {
            closeNext(decision, index + 1, closed);
            return;
        }
        var observed = decision.targets().get(editor);
        if (!manualEditingAllowed()) {
            finishAsyncClose(closed, true);
            return;
        }
        if (observed == null) {
            closed.add(editor);
            closeNext(decision, index + 1, closed);
            return;
        }
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    editor.binding.close(
                                            observed.revision(),
                                            decision.discard() && observed.dirty()),
                            saveExecutor)
                    .whenComplete((success, failure) ->
                            Platform.runLater(() -> {
                                if (failure != null || !Boolean.TRUE.equals(success)) {
                                    finishAsyncClose(closed, true);
                                } else {
                                    closed.add(editor);
                                    closeNext(decision, index + 1, closed);
                                }
                            }));
        } catch (RuntimeException failure) {
            finishAsyncClose(closed, true);
        }
    }

    private void finishAsyncClose(List<Editor> closed, boolean failed) {
        retire(closed);
        closePending = false;
        if (!appearance.isClosed()) {
            tabs.setTabDragPolicy(TabPane.TabDragPolicy.REORDER);
            refreshEditing();
            if (failed)
                saveFeedback.accept(
                        closed.isEmpty()
                                ? "code.documents.close.changed"
                                : "code.documents.close.partial");
        }
    }

    private void confirmClose(
            CloseScope scope,
            List<Editor> targets,
            Consumer<CloseDecision> completion,
            boolean projectClose,
            boolean play) {
        if (closePending
                || recoveryRestoring
                || recoveryDialog != null
                || destinationDialog != null) {
            completion.accept(null);
            return;
        }
        closePending = true;
        tabs.setTabDragPolicy(TabPane.TabDragPolicy.FIXED);
        refreshEditing();
        var pending =
                targets.stream()
                        .map(editor -> editor.saving)
                        .filter(Objects::nonNull)
                        .toArray(CompletableFuture<?>[]::new);
        CompletableFuture.allOf(pending)
                .thenRun(() -> promptClose(scope, targets, completion, projectClose, play));
    }

    private void promptClose(
            CloseScope scope,
            List<Editor> targets,
            Consumer<CloseDecision> completion,
            boolean projectClose,
            boolean play) {
        if (appearance.isClosed()) {
            return;
        }
        var observed = new java.util.LinkedHashMap<Editor, ProjectDocuments.Document>();
        for (var editor : targets) {
            if (editor.binding != null) {
                editor.synchronize();
                observed.put(editor, editor.state);
            }
        }
        var savedDecision = new CloseDecision(scope, targets, observed, false);
        var discardDecision = new CloseDecision(scope, targets, observed, true);
        var dirty =
                observed.keySet().stream().filter(editor -> observed.get(editor).dirty()).toList();
        if (dirty.isEmpty()) {
            finishClose(completion, savedDecision);
            return;
        }
        if (dialogOwner == null || !dialogOwner.isShowing()) {
            finishClose(completion, null);
            return;
        }

        var save =
                new ButtonType(
                        appearance.text(
                                play ? "code.documents.play.save" : "code.documents.close.save"),
                        ButtonData.OTHER);
        var discard =
                new ButtonType(appearance.text("code.documents.close.discard"), ButtonData.OTHER);
        var cancel = new ButtonType(appearance.text("settings.cancel"), ButtonData.CANCEL_CLOSE);
        var dialog =
                play
                        ? new Alert(Alert.AlertType.CONFIRMATION, "", save, cancel)
                        : new Alert(Alert.AlertType.CONFIRMATION, "", save, discard, cancel);
        closeDialog = dialog;
        dialog.initOwner(dialogOwner);
        var child = dialogAppearance == null ? null : dialogAppearance.get();
        var pane = dialog.getDialogPane();
        pane.setId(play ? "code-document-play-dialog" : "code-document-close-dialog");
        if (child != null) {
            child.attach(pane);
        }
        dialog.setTitle(appearance.text("code.documents.close.title"));
        dialog.setHeaderText(
                appearance.text(
                        play ? "code.documents.play.prompt" : "code.documents.close.prompt",
                        dirty.size()));
        dialog.setContentText(
                dirty.stream()
                        .limit(8)
                        .map(editor -> editor.tab.getText())
                        .collect(java.util.stream.Collectors.joining("\n")));
        var saveButton = (Button) pane.lookupButton(save);
        saveButton.setId(play ? "code-document-play-save" : "code-document-close-save");
        saveButton.setDisable(dirty.stream().anyMatch(editor -> !isSavable(editor)));
        if (!play) pane.lookupButton(discard).setId("code-document-close-discard");
        var cancelButton = (Button) pane.lookupButton(cancel);
        cancelButton.setId(play ? "code-document-play-cancel" : "code-document-close-cancel");
        cancelButton.setDefaultButton(true);
        dialog.setOnHidden(event -> {
            closeDialog = null;
            if (child != null) {
                child.close();
            }
            if (appearance.isClosed()) {
                return;
            }
            var choice = dialog.getResult();
            if (choice != discard && choice != save) {
                finishClose(completion, null);
            } else if (choice == discard) {
                discardForClose(discardDecision, completion, projectClose);
            } else if (!matchesCloseDecision(discardDecision)) {
                saveFeedback.accept("code.documents.close.changed");
                finishClose(completion, null);
            } else {
                // Let the confirmation finish hiding before opening destination dialogs.
                Platform.runLater(() -> saveForClose(dirty, observed, savedDecision, completion));
            }
        });
        dialog.show();
        cancelButton.requestFocus();
    }

    private void discardForClose(
            CloseDecision decision, Consumer<CloseDecision> completion, boolean projectClose) {
        if (recovery == null || !matchesCloseDecision(decision)) {
            finishClose(completion, decision);
            return;
        }
        var revisions = new HashMap<String, Integer>();
        decision.targets().values().stream()
                .filter(ProjectDocuments.Document::dirty)
                .forEach(document -> revisions.put(document.id(), document.revision()));
        var beforeClose = recoveryLayout();
        var activeAtConfirmation = activeEditor();
        var removed =
                decision.editors().stream()
                        .map(Editor::recoveryId)
                        .collect(java.util.stream.Collectors.toSet());
        var remaining = new ArrayList<ProjectDocumentRecovery.Tab>();
        for (var tab : beforeClose.tabs()) {
            if (!projectClose && removed.contains(tab.id())) continue;
            if (!revisions.containsKey(tab.id())) {
                remaining.add(tab);
            } else if (tab.source() != null) {
                remaining.add(
                        new ProjectDocumentRecovery.Tab(
                                tab.id(), tab.source(), 0, tab.pinned(), 0, 0, 0, 0));
            }
        }
        var afterClose =
                new ProjectDocumentRecovery.Layout(
                        remaining, selectionAfterClose(beforeClose, remaining));
        try {
            CompletableFuture.supplyAsync(
                            () -> recovery.discard(afterClose, revisions), saveExecutor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (appearance.isClosed()) return;
                                var accepted =
                                        failure == null
                                                && result != null
                                                && result.state()
                                                        == ProjectDocumentRecovery.State.DURABLE;
                                if (!accepted) {
                                    showRecoveryStatus("code.documents.recovery.degraded");
                                    saveFeedback.accept("code.documents.recovery.discardFailed");
                                    finishClose(completion, null);
                                    return;
                                }
                                showRecoveryStatus("code.documents.recovery.durable");
                                // The service has retired these exact dirty editors after
                                // publishing the discard.
                                closePending = false;
                                tabs.setTabDragPolicy(TabPane.TabDragPolicy.REORDER);
                                if (projectClose) projectRecoveryDiscard = true;
                                var activeBeforeRetiring = activeEditor();
                                boolean selectConfirmed =
                                        activeBeforeRetiring == activeAtConfirmation
                                                || activeBeforeRetiring != null
                                                        && decision.editors()
                                                                .contains(activeBeforeRetiring);
                                retire(
                                        decision.editors().stream()
                                                .filter(editor ->
                                                        revisions.containsKey(editor.recoveryId()))
                                                .toList(),
                                        !projectClose);
                                completion.accept(decision);
                                if (!appearance.isClosed()) {
                                    if (!projectClose && selectConfirmed)
                                        selectRecoveryId(afterClose.activeId());
                                    refreshEditing();
                                }
                            }));
        } catch (RuntimeException failure) {
            saveFeedback.accept("code.documents.recovery.discardFailed");
            finishClose(completion, null);
        }
    }

    private String selectionAfterClose(
            ProjectDocumentRecovery.Layout beforeClose,
            List<ProjectDocumentRecovery.Tab> remaining) {
        if (remaining.isEmpty()) return null;
        var active = activeEditor();
        if (active == null) return remaining.getFirst().id();
        var remainingIds =
                remaining.stream()
                        .map(ProjectDocumentRecovery.Tab::id)
                        .collect(java.util.stream.Collectors.toSet());
        var items = beforeClose.tabs();
        var index = tabs.getSelectionModel().getSelectedIndex();
        for (int i = index; i >= 0; i--) {
            if (remainingIds.contains(items.get(i).id())) return items.get(i).id();
        }
        return remaining.getFirst().id();
    }

    private void selectRecoveryId(String id) {
        if (id == null) return;
        for (var editor : editors.values()) {
            if (editor.recoveryId().equals(id)) {
                select(editor.document.id(), false);
                return;
            }
        }
    }

    private void saveForClose(
            List<Editor> dirty,
            Map<Editor, ProjectDocuments.Document> observed,
            CloseDecision decision,
            Consumer<CloseDecision> completion) {
        if (appearance.isClosed()) return;
        var requests =
                dirty.stream()
                        .map(editor ->
                                new SaveRequest(editor, observed.get(editor).revision(), null))
                        .toList();
        var destinations = chooseDestinations(requests);
        if (destinations == null) {
            finishClose(completion, null);
            return;
        }
        destinations = confirmLineEndings(destinations);
        if (destinations == null) {
            finishClose(completion, null);
            return;
        }
        saveFeedback.accept(null);
        var saved = CompletableFuture.completedFuture(true);
        for (var request : destinations) {
            saved =
                    saved.thenCompose(success ->
                            success && isSavable(request.editor())
                                    ? save(request)
                                    : CompletableFuture.completedFuture(false));
        }
        saved.thenAccept(success -> finishClose(completion, success ? decision : null));
    }

    private boolean matchesCloseDecision(CloseDecision decision) {
        if (!decision.editors().stream().allMatch(this::contains)) {
            return false;
        }
        // A saved alias can transfer a pin while confirmation or saving is pending.
        if (decision.scope() == CloseScope.UNPINNED
                && decision.editors().stream().anyMatch(editor -> editor.pinned)) {
            return false;
        }
        for (var target : decision.targets().entrySet()) {
            var current = target.getKey().binding.snapshot();
            var observed = target.getValue();
            // A confirmed draft can legitimately bind while its captured revision is being saved.
            boolean sameBinding =
                    Objects.equals(current.binding(), observed.binding())
                            || !decision.discard() && !observed.bound() && current.bound();
            if (!sameBinding
                    || current.revision() != observed.revision()
                    || current.available() != observed.available()
                    || current.dirty() != (decision.discard() && observed.dirty())) {
                return false;
            }
        }
        return true;
    }

    private void finishClose(Consumer<CloseDecision> completion, CloseDecision decision) {
        try {
            if (decision != null && !matchesCloseDecision(decision)) {
                saveFeedback.accept("code.documents.close.changed");
                decision = null;
            }
            completion.accept(decision);
        } finally {
            closePending = false;
            if (!appearance.isClosed()) {
                tabs.setTabDragPolicy(TabPane.TabDragPolicy.REORDER);
                refreshEditing();
            }
        }
    }

    private void refreshEditing() {
        editors.values().forEach(Editor::refreshEditable);
        refreshLabels();
    }

    boolean consumeProjectRecoveryDiscard() {
        var discarded = projectRecoveryDiscard;
        projectRecoveryDiscard = false;
        return discarded;
    }

    private void retire(List<Editor> closed) {
        retire(closed, true);
    }

    private void retire(List<Editor> closed, boolean notifyClosed) {
        if (closed.isEmpty()) {
            return;
        }
        var selected = tabs.getSelectionModel().getSelectedItem();
        var removed = closed.stream().map(editor -> editor.tab).toList();
        selectingInternally = true;
        try {
            tabs.getTabs().removeAll(removed);
            if (selected != null && !removed.contains(selected)) {
                tabs.getSelectionModel().select(selected);
            }
        } finally {
            selectingInternally = false;
        }
        closed.forEach(editor -> editors.remove(editor.document.id(), editor));
        for (var editor : closed) {
            if (notifyClosed) documentClosed.accept(editor.document.id(), editor.reference);
            editor.dispose();
        }
        if (closed.stream().anyMatch(editor -> editor.dirty)) {
            modificationChanged.run();
        }
        refreshLabels();
        if (editors.isEmpty()) {
            showNotice(false, null);
            setFocusTraversable(true);
            requestFocus();
        } else if (selected != null && removed.contains(selected)) {
            focusEditor();
        }
    }

    private void handleNavigation(KeyEvent event) {
        if (SAVE.match(event) || CONTROL_SAVE.match(event)) {
            if (!isComposing()) {
                saveActive();
            }
            event.consume();
            return;
        }
        if (!CodeWorkspace.isTabSwitch(event) || getCenter() != tabs || tabs.getTabs().isEmpty()) {
            return;
        }
        if (isComposing()) {
            event.consume();
        } else if (event.getCode() == KeyCode.TAB) {
            int index = tabs.getSelectionModel().getSelectedIndex();
            int offset = event.isShiftDown() ? -1 : 1;
            var tab = tabs.getTabs().get(Math.floorMod(index + offset, tabs.getTabs().size()));
            select((Editor) tab.getUserData());
            event.consume();
        }
    }

    void configureEditorZoom(CodeEditorState initial, Consumer<CodeEditorState> changed) {
        editorStateChanged = changed;
        applyEditorZoom(initial);
    }

    private void applyEditorZoom(CodeEditorState state) {
        if (!editorState.equals(state)) {
            editorState = state;
            editors.values().forEach(Editor::applyFont);
        }
    }

    private void updateBreakpoints(List<CodeBreakpoint> points) {
        var next = editorState.withBreakpoints(points);
        if (next.equals(editorState)) return;
        editorState = next;
        editors.values().forEach(editor -> editor.area.refreshBreakpointGraphics());
        editorStateChanged.accept(next);
    }

    void showBreakpointBindings(List<p.studio.api.execution.DebugBreakpointBinding> bindings) {
        var next = List.copyOf(bindings);
        if (next.equals(breakpointBindings)) return;
        breakpointBindings = next;
        editors.values()
                .forEach(editor -> {
                    editor.breakpointRevision = null;
                    editor.breakpointTextChanged = false;
                    editor.area.refreshBreakpointGraphics();
                });
    }

    boolean showExecutionLocation(p.studio.api.execution.ExecutionDiagnostic.Excerpt location) {
        executionLocation = location;
        Editor target = null;
        for (var editor : editors.values()) {
            editor.clearExecutionHighlight();
            if (location != null
                    && "available".equals(location.availability())
                    && editor.matchesExecutionSource(location)
                    && location.revision().equals(editor.breakpointRevision())
                    && location.line() > 0
                    && location.line() <= editor.area.getParagraphs().size()) target = editor;
        }
        if (target == null) return false;
        int offset = target.area.getAbsolutePosition(location.line() - 1, 0);
        target.area.revealFold(offset, offset);
        target.highlightExecutionLine(location.line() - 1);
        select(target.document.id(), true);
        target.area.moveTo(location.line() - 1, 0);
        target.area.requestFollowCaret();
        var editor = target;
        Platform.runLater(() -> {
            if (!disposed.get()
                    && contains(editor)
                    && Objects.equals(executionLocation, location)
                    && editor == activeEditor()) editor.revealExecutionContext(location.line() - 1);
        });
        return true;
    }

    boolean hasExecutionSource(p.studio.api.execution.ExecutionDiagnostic.Excerpt location) {
        return location != null
                && editors.values().stream()
                        .anyMatch(editor -> editor.matchesExecutionSource(location));
    }

    void setBreakpointMutationEnabled(boolean enabled) {
        if (breakpointMutationEnabled == enabled) return;
        breakpointMutationEnabled = enabled;
        editors.values().forEach(editor -> editor.area.refreshBreakpointGraphics());
    }

    void setExecutionEditingLocked(boolean locked) {
        if (executionEditingLocked == locked) return;
        executionEditingLocked = locked;
        editors.values().forEach(Editor::refreshEditable);
    }

    List<ProjectSourceReader.Request> unboundProjectSources() {
        return editors.values().stream()
                .filter(editor ->
                        editor.binding == null
                                && !editor.mixedEndings
                                && editor.document.sourceOrigin() == Origin.PROJECT
                                && editor.request != null)
                .map(editor -> editor.request)
                .toList();
    }

    void setBreakpointMutationAllowed(BooleanSupplier allowed) {
        breakpointMutationAllowed = Objects.requireNonNull(allowed);
    }

    private void zoomEditor(ScrollEvent event) {
        double vertical = event.getDeltaY();
        if (!event.isControlDown()
                || !Double.isFinite(vertical)
                || Math.abs(vertical) <= Math.abs(event.getDeltaX())) {
            return;
        }
        event.consume();
        if (!event.isInertia()) {
            // Use delta magnitude so a fine trackpad scroll can adjust the font incrementally.
            double units = Math.clamp(vertical, -120., 120.) / 40.;
            double scaled =
                    Math.clamp(
                            editorState.fontScale() * Math.pow(1.1, units),
                            CodeEditorState.MIN_FONT_SCALE,
                            CodeEditorState.MAX_FONT_SCALE);
            var next = editorState.withFontScale(scaled);
            if (!editorState.equals(next)) {
                applyEditorZoom(next);
                editorStateChanged.accept(next);
            }
        }
    }

    private void dispose() {
        disposed.set(true);
        symbols.close();
        structureDialog.close();
        if (lineDialog != null) lineDialog.close();
        clearStructure();
        if (workspaceEditRequest != null) workspaceEditRequest.cancelled.set(true);
        if (workspaceEditDialog != null) workspaceEditDialog.close();
        sceneProperty().removeListener(navigationScene);
        observeNavigationScene(getScene(), false);
        navigation.visible(false);
        cancelTabLayout();
        tabs.widthProperty().removeListener(tabSizeChanged);
        tabs.heightProperty().removeListener(tabSizeChanged);
        completion.activate(null);
        signatureHelp.activate(null);
        if (destinationDialog != null) destinationDialog.close();
        if (recoveryDialog != null) recoveryDialog.hide();
        recoveryChanged = () -> {};
        if (closeDialog != null) {
            closeDialog.hide();
        }
        editorStateChanged = ignored -> {};
        modificationChanged = () -> {};
        manualSelection = () -> {};
        documentClosed = (id, ref) -> {};
        documentReordered = () -> {};
        documentPinned = (ref, pinned) -> {};
        editors.values().forEach(Editor::dispose);
        completion.close();
        recognition.close();
        editors.clear();
        tabs.getTabs().clear();
    }

    private final class Editor implements CodeNavigation.Document {
        Document document;
        ProjectSourceReader.Request request;
        ProjectDocumentRecovery.Tab recoveryViewport;
        CodeDocumentRef reference;
        final StudioEditorArea area = new StudioEditorArea(indentation.width());
        final CodeFolding folding = new CodeFolding(area, appearance);
        final ArrayDeque<Selection> selectionTrail = new ArrayDeque<>();
        List<Selection> expansion = List.of();
        boolean growingSelection;
        final Tab tab = new Tab();
        final Tooltip tooltip = new Tooltip();
        final ContextMenu menu = new ContextMenu();
        final Region dot = new Region();
        final StackPane mark = new StackPane(dot);
        final SVGPath pinGlyph = CodeIcon.PIN_TAB.glyph(appearance);
        final Group pinMark = new Group(pinGlyph);
        final HBox tabGraphic = new HBox(mark, pinMark);
        final ProjectDocuments.Editor binding;
        final Subscription edits;
        final Runnable stopObserving;
        Runnable stopTextChanges = () -> {};
        AutoCloseable installedObservation;
        long installedGeneration;
        boolean installedUnavailable;
        final java.util.concurrent.atomic.AtomicBoolean documentUpdateQueued =
                new java.util.concurrent.atomic.AtomicBoolean();
        boolean mixedEndings;
        final VirtualizedScrollPane<CodeArea> viewport;
        ProjectDocuments.Document state;
        CompletableFuture<Boolean> saving;
        String savingDestination;
        String saveIssue;
        int reviewedConflictRevision = -1;
        boolean rendering;
        boolean reconciling;
        boolean dirty;
        boolean composing;
        boolean pinned;
        CodeLanguagePresentation.Editor languageEditor;
        final CodeEditorTarget editorTarget;
        String breakpointRevision;
        ProjectSourceReader.Format breakpointFormat;
        String breakpointSavedRevision;
        boolean breakpointTextChanged;
        int executionLine = -1;

        Editor(
                Document document,
                CodeDocumentRef reference,
                boolean pinned,
                ProjectSourceReader.Request request,
                CodeWorkspace.PreparedSource prepared,
                ProjectDocuments.Editor binding) {
            this(
                    document,
                    reference,
                    pinned,
                    request,
                    prepared,
                    prepared == null ? null : prepared.snapshot,
                    binding,
                    binding == null ? null : binding.snapshot());
        }

        Editor(
                Document document,
                CodeDocumentRef reference,
                boolean pinned,
                ProjectSourceReader.Request request,
                CodeWorkspace.PreparedSource prepared,
                ProjectSourceReader.Snapshot source,
                ProjectDocuments.Editor binding,
                ProjectDocuments.Document initial) {
            this.binding = binding;
            this.state = initial;
            this.stopObserving =
                    binding == null
                            ? () -> {}
                            : binding.observe(() -> {
                                if (documentUpdateQueued.compareAndSet(false, true)) {
                                    Platform.runLater(() -> {
                                        documentUpdateQueued.set(false);
                                        if (!disposed.get() && contains(this)) synchronize();
                                    });
                                }
                            });
            this.breakpointFormat = source == null ? null : source.format();
            this.breakpointSavedRevision = source == null ? null : source.format().sha256();
            this.mixedEndings =
                    source != null
                            && document.sourceOrigin() == Origin.PROJECT
                            && source.format().lineEndings()
                                    == ProjectSourceReader.LineEndings.MIXED;
            this.document = document;
            this.request = request;
            this.reference = reference;
            this.pinned = pinned;
            area.breakpointControl(this::breakpointGraphic);
            area.setId("code-editor-" + document.id());
            area.getStyleClass().add("code-editor");
            applyFont();
            area.replaceText(state == null ? document.text() : state.text());
            dirty = state != null && state.dirty();
            boolean exactPrepared = prepared != null && prepared.displayed.equals(area.getText());
            languageEditor =
                    prepared == null && binding == null
                            ? null
                            : new CodeLanguagePresentation.Editor(
                                    area,
                                    request,
                                    source,
                                    state,
                                    binding == null ? null : binding::snapshot,
                                    exactPrepared,
                                    this::initialPaintChanged);
            if (languageEditor != null) {
                if (binding != null) {
                    var observation = binding.observeTextChanges(languageEditor.textChange::set);
                    if (observation.isPresent()) {
                        var observed = observation.orElseThrow();
                        stopTextChanges = observed.unsubscribe();
                        if (state == null || !state.equals(observed.snapshot())) {
                            Platform.runLater(() -> {
                                if (!disposed.get() && contains(this)) synchronize();
                            });
                        }
                    }
                }
                if (exactPrepared) {
                    recognition.paintInitial(languageEditor, prepared.paint, prepared.markup);
                }
                recognition.observe(languageEditor);
            }
            area.moveTo(0);
            // Bulk insertion can move the virtualized viewport to its last paragraph.
            area.showParagraphAtTop(0);
            area.getUndoManager().forgetHistory();
            editorTarget =
                    binding == null
                            ? null
                            : new CodeEditorTarget(
                                    area,
                                    binding::snapshot,
                                    () -> authoringWritable() && state.bound());
            if (editorTarget != null) {
                area.addEventFilter(
                        KeyEvent.KEY_PRESSED,
                        event -> {
                            if (event.getCode() == KeyCode.ESCAPE) {
                                boolean completionDismissed =
                                        completion.dismissPending(editorTarget);
                                boolean signatureDismissed =
                                        signatureHelp.dismissPending(editorTarget);
                                if (completionDismissed || signatureDismissed) event.consume();
                            }
                        });
                completion.observe(editorTarget);
                signatureHelp.observe(editorTarget);
            }
            refreshEditable();
            navigation.observe(this, this::definitionQuery);
            area.addEventHandler(
                    ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                    event -> {
                        if (closePending || composing || !manualEditingAllowed()) return;
                        int index = area.getCaretPosition();
                        if (!event.isKeyboardTrigger()) {
                            var local = area.sceneToLocal(event.getSceneX(), event.getSceneY());
                            var hit = area.hit(local.getX(), local.getY()).getCharacterIndex();
                            if (hit.isEmpty() || hit.getAsInt() >= area.getLength()) return;
                            index = hit.getAsInt();
                        }
                        var point = area.offsetToPosition(index, Bias.Forward);
                        var position = new Position(point.getMajor(), point.getMinor());
                        var item = new MenuItem(appearance.text("code.references.find"));
                        item.setOnAction(action -> findReferences(position));
                        var rename = new MenuItem(appearance.text("code.commands.renameSymbol"));
                        rename.setId("code-rename-context");
                        rename.setDisable(!canRename.get());
                        int targetOffset = index;
                        rename.setOnAction(action -> {
                            if (!event.isKeyboardTrigger()) area.moveTo(targetOffset);
                            renameActive();
                        });
                        new ContextMenu(item, rename)
                                .show(area, event.getScreenX(), event.getScreenY());
                        event.consume();
                    });
            area.addEventFilter(
                    ScrollEvent.SCROLL,
                    event -> {
                        recoveryViewport = null;
                        navigation.cancel();
                        zoomEditor(event);
                    });
            area.addEventFilter(
                    InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    event -> {
                        if (!manualEditingAllowed() || executionEditingLocked) {
                            event.consume();
                            return;
                        }
                        composing = area.isEditable() && !event.getComposed().isEmpty();
                        refreshFormat();
                        refreshSymbolCommands();
                        completion.dismiss(editorTarget);
                        signatureHelp.dismiss(editorTarget);
                    });
            area.focusedProperty()
                    .addListener((observable, before, focused) -> {
                        if (!focused) {
                            composing = false;
                            refreshFormat();
                            refreshSymbolCommands();
                        }
                    });
            // The project can lose authority on a worker before the FX notification is applied.
            area.addEventFilter(
                    KeyEvent.ANY,
                    event -> {
                        if (applyingWorkspaceEdit) event.consume();
                        if ((!manualEditingAllowed() || executionEditingLocked)
                                && area.isEditable()) refreshEditable();
                    });
            area.addEventFilter(
                    KeyEvent.KEY_PRESSED,
                    event -> {
                        if (event.isConsumed()) return;
                        if (event.isShortcutDown()
                                && !event.isAltDown()
                                && (event.getCode() == KeyCode.Z || event.getCode() == KeyCode.Y)
                                && activeEditor() == this
                                && semanticHistory(
                                        this,
                                        event.getCode() == KeyCode.Y || event.isShiftDown())) {
                            event.consume();
                        } else if (event.getCode() == KeyCode.F9
                                && !event.isAltDown()
                                && !event.isControlDown()
                                && !event.isMetaDown()
                                && !event.isShiftDown()) {
                            toggleBreakpoint(area.getCurrentParagraph() + 1);
                            event.consume();
                        } else if (FIND_REFERENCES.match(event) && activeEditor() == this) {
                            var point =
                                    area.offsetToPosition(area.getCaretPosition(), Bias.Forward);
                            findReferences(new Position(point.getMajor(), point.getMinor()));
                            event.consume();
                        } else if (RENAME_SYMBOL.match(event) && activeEditor() == this) {
                            renameActive();
                            event.consume();
                        } else if (event.getCode() == KeyCode.TAB) {
                            CodeIndentation.onTab(area, event, composing);
                        } else if (event.getCode() == KeyCode.ENTER) {
                            CodeIndentation.onEnter(
                                    area, event, composing, enterLayout(), indentation);
                        }
                    });
            area.addEventFilter(
                    KeyEvent.KEY_TYPED,
                    event ->
                            CodeIndentation.onTyped(
                                    area, event, composing, currentLayout(), indentation));
            edits = area.plainTextChanges().subscribe(this::textChanged);
            area.caretPositionProperty()
                    .addListener((observable, before, after) -> {
                        clearSelectionTrail();
                        if (applyingWorkspaceEdit) return;
                        refreshActive();
                        recoveryChanged.run();
                    });
            area.anchorProperty()
                    .addListener(ignored -> {
                        clearSelectionTrail();
                        structureDialog.invalidateChanged();
                        if (applyingWorkspaceEdit) return;
                        refreshFormat();
                        recoveryChanged.run();
                    });
            area.estimatedScrollXProperty().addListener(ignored -> recoveryChanged.run());
            area.estimatedScrollYProperty().addListener(ignored -> recoveryChanged.run());
            viewport = new VirtualizedScrollPane<>(area);
            viewport.setMinSize(0, 0);
            area.heightProperty().addListener(ignored -> restoreViewport());
            area.totalHeightEstimateProperty().addListener(ignored -> restoreViewport());
            viewport.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> recoveryViewport = null);
            viewport.addEventFilter(ScrollEvent.SCROLL, event -> recoveryViewport = null);
            viewport.addEventHandler(
                    ScrollEvent.SCROLL,
                    event -> {
                        // Flowless and the scroll bars already handle scrolls routed through them.
                        // Cover the remaining viewport, such as the corner between both bars.
                        zoomEditor(event);
                        if (event.isConsumed()) {
                            return;
                        }
                        double horizontal = event.getDeltaX();
                        double vertical = event.getDeltaY();
                        if (Double.isFinite(horizontal)
                                && Double.isFinite(vertical)
                                && (horizontal != 0.0 || vertical != 0.0)) {
                            area.scrollBy(new Point2D(-horizontal, -vertical));
                            event.consume();
                        }
                    });
            tab.setId("code-tab-" + document.id());
            tab.setText(documentTitle(document));
            tab.setUserData(this);
            tab.setTooltip(tooltip);
            menu.getStyleClass().add("code-document-context-menu");
            refreshMenu(this);
            menu.setOnShowing(event -> refreshMenu(this));
            tab.setContextMenu(menu);
            mark.getStyleClass().add("code-document-mark");
            dot.getStyleClass().add("code-document-dot");
            pinMark.getStyleClass().add("code-document-pin");
            tabGraphic.getStyleClass().add("code-document-tab-graphic");
            tabGraphic.setMouseTransparent(true);
            tabGraphic.setAlignment(Pos.CENTER_LEFT);
            tab.setGraphic(tabGraphic);
            tab.setContent(viewport);
            // The native close button is only shown on the selected tab.
            tab.setOnCloseRequest(event -> {
                event.consume();
                close(this, CloseScope.TAB);
            });
        }

        void observeInstalled() {
            if (!(request instanceof ProjectSourceReader.InstalledSource source)
                    || installedReader == null
                    || installedExecutor == null) return;
            installedObservation =
                    installedReader.observeInstalled(source, () -> reloadInstalled(source));
        }

        void reloadInstalled(ProjectSourceReader.InstalledSource source) {
            Platform.runLater(() -> {
                if (disposed.get() || !contains(this)) return;
                long generation = ++installedGeneration;
                CompletableFuture.supplyAsync(
                                () -> {
                                    var result =
                                            installedReader.readPrepared(
                                                    source, () -> disposed.get());
                                    if (result.result()
                                            instanceof ProjectSourceReader.Snapshot snapshot) {
                                        return (Object)
                                                CodeWorkspace.prepareSource(
                                                        snapshot, result.initial());
                                    }
                                    return result.result();
                                },
                                installedExecutor)
                        .whenComplete((prepared, failure) ->
                                Platform.runLater(() -> {
                                    if (disposed.get()
                                            || !contains(this)
                                            || generation != installedGeneration) return;
                                    if (failure != null || prepared == null) {
                                        installedUnavailable = true;
                                        installedFailure.accept(
                                                ProjectSourceReader.Issue.UNAVAILABLE);
                                    } else if (prepared
                                            instanceof ProjectSourceReader.Problem problem) {
                                        installedUnavailable = true;
                                        installedFailure.accept(problem.issue());
                                    } else if (prepared
                                            instanceof CodeWorkspace.PreparedSource sourceText) {
                                        var revision = sourceText.snapshot().revision();
                                        if (revision.isPresent()
                                                && !installedReader.publishCurrentInstalled(
                                                        source,
                                                        revision.orElseThrow(),
                                                        () -> publishInstalled(sourceText))) {
                                            reloadInstalled(source);
                                        } else if (revision.isEmpty()) {
                                            publishInstalled(sourceText);
                                        }
                                    }
                                }));
            });
        }

        void publishInstalled(CodeWorkspace.PreparedSource prepared) {
            if (installedUnavailable) {
                installedUnavailable = false;
                showOpenDocuments();
            }
            updateInstalled(prepared);
        }

        void updateInstalled(CodeWorkspace.PreparedSource prepared) {
            var source = prepared.snapshot();
            if (Objects.equals(document.id(), source.id())
                    && Objects.equals(document.path(), source.path())
                    && document.sourceOrigin() == source.origin()
                    && prepared.displayed.equals(area.getText())) return;
            String previousText = document.text();
            boolean sameSource =
                    Objects.equals(document.id(), source.id())
                            && Objects.equals(document.path(), source.path())
                            && document.sourceOrigin() == source.origin()
                            && previousText.equals(area.getText());
            int anchor = area.getAnchor();
            int caret = area.getCaretPosition();
            double scrollX = area.estimatedScrollXProperty().getValue();
            double scrollY = area.estimatedScrollYProperty().getValue();
            document =
                    new Document(
                            source.id(),
                            source.path(),
                            null,
                            prepared.language,
                            prepared.displayed,
                            true,
                            source.origin());
            rendering = true;
            try {
                if (sameSource) {
                    var edit = CodeTextSplice.between(previousText, prepared.displayed);
                    area.replaceText(edit.start(), edit.end(), edit.inserted());
                } else {
                    area.replaceText(prepared.displayed);
                }
            } finally {
                rendering = false;
            }
            area.selectRange(Math.min(anchor, area.getLength()), Math.min(caret, area.getLength()));
            area.estimatedScrollXProperty().setValue(scrollX);
            area.estimatedScrollYProperty().setValue(scrollY);
            area.getUndoManager().forgetHistory();
            if (languageEditor != null) recognition.retire(languageEditor);
            languageEditor =
                    new CodeLanguagePresentation.Editor(
                            area, request, source, null, null, true, this::initialPaintChanged);
            recognition.paintInitial(languageEditor, prepared.paint, prepared.markup);
            recognition.observe(languageEditor);
            refreshEditable();
            refreshLabels();
            if (activeEditor() == this) refreshActive();
        }

        String recoveryId() {
            return state == null ? document.id() : state.id();
        }

        Optional<ProjectDocumentRecovery.Conflict> conflict() {
            return binding == null ? Optional.empty() : binding.recoveryConflict();
        }

        ProjectDocumentRecovery.Tab recoveryTab() {
            var queued = recoveryViewport;
            var revision = state == null ? 0 : state.revision();
            var x = queued == null ? area.estimatedScrollXProperty().getValue() : queued.scrollX();
            var y = queued == null ? area.estimatedScrollYProperty().getValue() : queued.scrollY();
            return new ProjectDocumentRecovery.Tab(
                    recoveryId(),
                    reference,
                    revision,
                    pinned,
                    area.getCaretPosition(),
                    area.getAnchor(),
                    scrollPosition(x),
                    scrollPosition(y));
        }

        private double scrollPosition(double value) {
            return Double.isFinite(value) ? Math.max(0, value) : 0;
        }

        void restoreViewport() {
            if (canRestoreViewport()) scheduleTabLayout();
        }

        private boolean canRestoreViewport() {
            return recoveryViewport != null
                    && !recoveryRestoring
                    && languageVisible
                    && activeEditor() == this
                    && area.getScene() != null
                    && area.getScene().getWindow() != null
                    && area.getScene().getWindow().isShowing()
                    && area.getWidth() > 0
                    && area.getHeight() > 0;
        }

        void applyRecoveryViewport() {
            if (!canRestoreViewport()) return;
            var saved = recoveryViewport;
            if (state != null && saved.revision() != 0 && state.revision() != saved.revision()
                    || area.getCaretPosition() != Math.min(area.getLength(), saved.caret())
                    || area.getAnchor() != Math.min(area.getLength(), saved.anchor())) {
                recoveryViewport = null;
                return;
            }
            // RichTextFX applies pending caret follow during layout and Flowless needs measured
            // cells.
            area.layout();
            if (area.getVisibleParagraphs().isEmpty()) return;
            recoveryViewport = null;
            area.scrollYToPixel(saved.scrollY());
            area.firstVisibleParToAllParIndex();
            area.scrollXToPixel(saved.scrollX());
        }

        @Override
        public String id() {
            return document.id();
        }

        @Override
        public ProjectSourceReader.Request request() {
            return request;
        }

        @Override
        public CodeArea area() {
            return area;
        }

        @Override
        public ProjectDocuments.Document navigationRevision() {
            return binding == null ? null : binding.snapshot();
        }

        @Override
        public CompletionStage<ProjectLanguageService.ReadOnlyView> navigationContext() {
            return binding == null ? recognition.navigationContext(languageEditor) : null;
        }

        private void findReferences(Position position) {
            if (closePending || composing || !manualEditingAllowed()) return;
            navigation.findReferences(this, recognition.references(languageEditor), position);
        }

        private CodeNavigation.DefinitionQuery definitionQuery() {
            if (closePending || composing || !manualEditingAllowed()) return null;
            return recognition.definition(languageEditor);
        }

        private void show(CodeNavigation.Location location) {
            recoveryViewport = null;
            folding.reveal(location.anchor(), location.caret());
            area.selectRange(location.anchor(), location.caret());
            final long intent = navigation.generation();
            final Runnable viewport =
                    () -> {
                        if (disposed.get()
                                || !languageVisible
                                || activeEditor() != this
                                || navigation.generation() != intent
                                || area.getCaretPosition() != location.caret()
                                || area.getAnchor() != location.anchor()) return;
                        if (location.scroll() == null) {
                            // Lay out the centered paragraph before the caret's horizontal reveal.
                            area.showParagraphAtCenter(area.getCurrentParagraph());
                            area.layout();
                            area.requestFollowCaret();
                        } else {
                            area.estimatedScrollXProperty().setValue(location.scroll().getX());
                            area.estimatedScrollYProperty().setValue(location.scroll().getY());
                        }
                    };
            Platform.runLater(viewport);
        }

        private void refreshPin() {
            pinMark.setManaged(pinned);
            pinMark.setVisible(pinned);
            double scale = appearance.settings().scale() * .82;
            pinGlyph.setScaleX(scale);
            pinGlyph.setScaleY(scale);
        }

        Selection selection() {
            return new Selection(area.getAnchor(), area.getCaretPosition());
        }

        void clearSelectionTrail() {
            if (growingSelection) return;
            selectionTrail.clear();
            expansion = List.of();
            if (activeEditor() == this && selectionQuery != null) {
                selectionQuery.set(true);
                selectionQuery = null;
            }
        }

        void advanceSelection() {
            var current = selection();
            if (selectionTrail.size() >= 32) return;
            expansion.stream()
                    .filter(range ->
                            range.start() <= current.start()
                                    && range.end() >= current.end()
                                    && (range.start() < current.start()
                                            || range.end() > current.end()))
                    .findFirst()
                    .ifPresent(range -> {
                        selectionTrail.addLast(current);
                        showSelection(
                                current.anchor() <= current.caret()
                                        ? range
                                        : new Selection(range.caret(), range.anchor()));
                    });
        }

        void showSelection(Selection selection) {
            growingSelection = true;
            try {
                folding.reveal(selection.anchor(), selection.caret());
                area.selectRange(selection.anchor(), selection.caret());
                area.requestFollowCaret();
            } finally {
                growingSelection = false;
            }
        }

        private boolean readOnly() {
            return document.readOnly() || state != null && !state.available();
        }

        private void initialPaintChanged() {
            if (disposed.get() || !contains(this)) return;
            refreshEditable();
            refreshSaveAll();
            if (activeEditor() == this) refreshActivePresentation(this);
        }

        private p.studio.api.session.ProjectLanguageService.EditorLayout currentLayout() {
            if (state == null
                    || languageEditor == null
                    || languageEditor.edited != state
                    || !state.available()
                    || reconciling
                    || !languageVisible
                    || activeEditor() != this) return null;
            return languageEditor.layout;
        }

        private OptionalInt enterLayout() {
            if (area.getSelection().getLength() != 0
                    || state == null
                    || languageEditor == null
                    || languageEditor.edited != state
                    || !state.available()
                    || reconciling
                    || !languageVisible
                    || activeEditor() != this) {
                return OptionalInt.empty();
            }
            int position = area.getCaretPosition();
            if (languageEditor.insertedOpeningEnd == position) {
                return OptionalInt.of(languageEditor.insertedOpeningLevel);
            }
            var layout = currentLayout();
            return layout == null ? OptionalInt.empty() : layout.afterOpening(position);
        }

        private boolean authoringWritable() {
            return binding != null
                    && !recoveryRestoring
                    && !closePending
                    && !reconciling
                    && manualEditingAllowed()
                    && !executionEditingLocked
                    && (binding == null || !binding.editingBlocked())
                    && !readOnly()
                    && !composing;
        }

        private void refreshEditable() {
            area.setEditable(
                    !recoveryRestoring
                            && !closePending
                            && !reconciling
                            && manualEditingAllowed()
                            && !executionEditingLocked
                            && (binding == null || !binding.editingBlocked())
                            && !readOnly());
            tab.setClosable(manualEditingAllowed());
        }

        private void textChanged(PlainTextChange change) {
            if (executionLine >= 0) {
                clearExecutionHighlight();
                executionLocation = null;
            }
            breakpointRevision = null;
            boolean firstBreakpointChange = !breakpointTextChanged;
            breakpointTextChanged = true;
            if (firstBreakpointChange
                    && reference != null
                    && editorState.breakpoints().stream()
                            .anyMatch(p -> matchesBreakpointSource(p.source()))) {
                Platform.runLater(() -> {
                    if (!disposed.get() && contains(this)) area.refreshBreakpointGraphics();
                });
            }
            clearSelectionTrail();
            if (folding.available()) {
                // Styling changes must follow the native text-change notification.
                Platform.runLater(() -> {
                    if (!disposed.get() && contains(this)) folding.edited();
                });
            }
            navigation.cancelStale();
            completion.changed(editorTarget);
            if (rendering) {
                signatureHelp.dismiss(editorTarget);
                return;
            }
            if (binding == null) {
                updateDirty(!document.text().equals(area.getText()));
                return;
            }
            try {
                var next =
                        binding.replace(
                                state.revision(),
                                change.getPosition(),
                                change.getPosition() + change.getRemoved().length(),
                                change.getInserted());
                updateState(next, change);
            } catch (IllegalStateException
                    | IllegalArgumentException
                    | IndexOutOfBoundsException rejected) {
                saveIssue = "code.documents.editRejected";
                reconciling = true;
                refreshEditable();
                Platform.runLater(() -> {
                    if (editors.get(document.id()) == this && !appearance.isClosed()) {
                        synchronize();
                        reconciling = false;
                        refreshEditable();
                        refreshLabels();
                    }
                });
            }
        }

        private String breakpointRevision() {
            if (breakpointRevision == null) {
                if (!dirty && breakpointSavedRevision != null) {
                    breakpointRevision = breakpointSavedRevision;
                } else {
                    String text = area.getText();
                    if (breakpointFormat != null) {
                        String separator =
                                switch (breakpointFormat.lineEndings()) {
                                    case CRLF -> "\r\n";
                                    case CR -> "\r";
                                    case LF, NONE, MIXED -> "\n";
                                };
                        text =
                                (breakpointFormat.utf8Bom() ? "\ufeff" : "")
                                        + text.replace("\n", separator);
                    }
                    breakpointRevision =
                            p.studio.api.execution.ExecutionSources.digest(
                                    text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            return breakpointRevision;
        }

        private boolean matchesExecutionSource(
                p.studio.api.execution.ExecutionDiagnostic.Excerpt location) {
            return document.sourceOrigin() == Origin.PROJECT
                    && "source".equals(location.sourceKind())
                    && Objects.equals(document.path(), location.logicalPath());
        }

        private void clearExecutionHighlight() {
            if (executionLine >= 0 && executionLine < area.getParagraphs().size()) {
                var styles = new ArrayList<>(area.getParagraph(executionLine).getParagraphStyle());
                if (styles.remove("debug-execution-line"))
                    area.setParagraphStyle(executionLine, List.copyOf(styles));
            }
            executionLine = -1;
        }

        private void highlightExecutionLine(int line) {
            executionLine = line;
            var styles = new ArrayList<>(area.getParagraph(line).getParagraphStyle());
            if (!styles.contains("debug-execution-line")) {
                styles.add("debug-execution-line");
                area.setParagraphStyle(line, List.copyOf(styles));
            }
        }

        private void revealExecutionContext(int line) {
            area.layout();
            int visible = area.getVisibleParagraphs().size();
            if (visible == 0) {
                area.showParagraphAtCenter(line);
                area.layout();
                area.requestFollowCaret();
                return;
            }
            int first = area.visibleParToAllParIndex(0);
            int last = area.visibleParToAllParIndex(visible - 1);
            int before = Math.min(4, line);
            int after = Math.min(4, area.getParagraphs().size() - 1 - line);
            if (line - first < before || last - line < after) {
                area.showParagraphAtCenter(line);
                area.layout();
                area.requestFollowCaret();
            }
        }

        private CodeBreakpoint breakpointAt(int line) {
            if (reference == null) return null;
            return editorState.breakpoints().stream()
                    .filter(p -> matchesBreakpointSource(p.source()) && p.line() == line)
                    .findFirst()
                    .orElse(null);
        }

        private boolean matchesBreakpointSource(CodeDocumentRef source) {
            if (source.equals(reference)) return true;
            if (document.sourceOrigin() != Origin.PROJECT) return false;
            return source.kind() == CodeDocumentRef.Kind.FILE
                            && Objects.equals(source.value(), document.path())
                    || source.kind() == CodeDocumentRef.Kind.SOLUTION
                            && (Objects.equals(source.value(), document.id())
                                    || Objects.equals("local:" + source.value(), document.id()));
        }

        private void toggleBreakpoint(int line) {
            if (reference == null
                    || !breakpointMutationEnabled
                    || !breakpointMutationAllowed.getAsBoolean()) return;
            var old = breakpointAt(line);
            var points = new ArrayList<>(editorState.breakpoints());
            points.removeIf(p -> matchesBreakpointSource(p.source()) && p.line() == line);
            if (old == null) {
                var source =
                        document.sourceOrigin() == Origin.PROJECT && document.path() != null
                                ? new CodeDocumentRef(CodeDocumentRef.Kind.FILE, document.path())
                                : reference;
                points.add(new CodeBreakpoint(source, breakpointRevision(), line, true));
                breakpointTextChanged = false;
            }
            updateBreakpoints(points);
        }

        private Node breakpointGraphic(int index) {
            int line = index + 1;
            var point = breakpointAt(line);
            boolean changed =
                    point != null
                            && (breakpointTextChanged
                                    || !point.revision().equals(breakpointRevision()));
            var binding =
                    breakpointBindings.stream()
                            .filter(b ->
                                    reference != null
                                            && matchesBreakpointSource(b.intent().source())
                                            && b.intent().line() == line)
                            .findFirst()
                            .orElse(null);
            boolean updating =
                    binding != null
                            && binding.status()
                                    == p.studio.api.execution.DebugBreakpointBinding.Status
                                            .UPDATING;
            boolean hit =
                    binding != null
                            && binding.status()
                                    == p.studio.api.execution.DebugBreakpointBinding.Status.HIT;
            boolean confirmed =
                    hit
                            || binding != null
                                    && binding.status()
                                            == p.studio.api.execution.DebugBreakpointBinding.Status
                                                    .CONFIRMED;
            boolean rejected =
                    binding != null
                            && !confirmed
                            && !updating
                            && binding.status()
                                    != p.studio.api.execution.DebugBreakpointBinding.Status
                                            .DISABLED;
            String key =
                    updating
                            ? "code.breakpoint.updating"
                            : point == null
                                    ? "code.breakpoint.add"
                                    : !point.enabled()
                                            ? "code.breakpoint.disabled"
                                            : changed
                                                    ? "code.breakpoint.changed"
                                                    : hit
                                                            ? "code.breakpoint.hit"
                                                            : confirmed
                                                                    ? "code.breakpoint.confirmed"
                                                                    : rejected
                                                                            ? "code.breakpoint."
                                                                                    + binding.status()
                                                                                            .name()
                                                                                            .toLowerCase(
                                                                                                    java
                                                                                                            .util
                                                                                                            .Locale
                                                                                                            .ROOT)
                                                                            : "code.breakpoint.pending";
            var button = new Button();
            button.setId("code-breakpoint-" + line);
            button.getStyleClass().add("code-breakpoint-button");
            String markerState =
                    updating
                            ? "updating"
                            : point == null
                                    ? "empty"
                                    : !point.enabled()
                                            ? "disabled"
                                            : changed
                                                    ? "changed"
                                                    : hit
                                                            ? "hit"
                                                            : confirmed
                                                                    ? "confirmed"
                                                                    : rejected
                                                                            ? "rejected"
                                                                            : "pending";
            button.getStyleClass().add("breakpoint-" + markerState);
            var pixel = new SVGPath();
            pixel.setContent("M3 0H9V1H11V3H12V9H11V11H9V12H3V11H1V9H0V3H1V1H3Z");
            pixel.getStyleClass().add("breakpoint-pixel");
            var shine = new SVGPath();
            shine.setContent("M3 2H7V3H4V5H3Z M8 8H10V9H9V10H7V9H8Z");
            shine.getStyleClass().add("breakpoint-pixel-shine");
            var marker = new StackPane(pixel, shine);
            marker.setMouseTransparent(true);
            marker.setMinSize(14, 14);
            marker.setPrefSize(14, 14);
            marker.setMaxSize(14, 14);
            button.setGraphic(marker);
            button.setFocusTraversable(false);
            button.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
            button.setDisable(reference == null || !breakpointMutationEnabled);
            String label = appearance.text(key, line);
            button.setAccessibleText(label);
            button.setTooltip(new Tooltip(label));
            button.setOnAction(event -> toggleBreakpoint(line));
            if (point != null) {
                var enable =
                        new MenuItem(
                                appearance.text(
                                        point.enabled()
                                                ? "code.breakpoint.disable"
                                                : "code.breakpoint.enable"));
                enable.setOnAction(event -> {
                    if (!breakpointMutationEnabled || !breakpointMutationAllowed.getAsBoolean())
                        return;
                    var points = new ArrayList<>(editorState.breakpoints());
                    if (points.remove(point)) {
                        points.add(
                                new CodeBreakpoint(
                                        point.source(),
                                        point.revision(),
                                        point.line(),
                                        !point.enabled()));
                        updateBreakpoints(points);
                    }
                });
                var remove = new MenuItem(appearance.text("code.breakpoint.remove", line));
                remove.setOnAction(event -> toggleBreakpoint(line));
                button.setContextMenu(new ContextMenu(enable, remove));
            }
            return button;
        }

        private boolean bindSource(ProjectSourceReader.Snapshot source) {
            var previousId = document.id();
            var previousPath = document.path();
            var previousReference = reference;
            if (source.id().equals(previousId)) return true;
            if (editors.containsKey(source.id())) return false;
            var next = binding.snapshot();
            if (!next.bound() || !source.id().equals(next.sourceId())) return false;
            navigation.invalidateOrigin(this);
            completion.dismiss(editorTarget);
            signatureHelp.dismiss(editorTarget);
            editors.remove(previousId, this);
            document =
                    new Document(
                            source.id(),
                            source.path(),
                            null,
                            next.languageId(),
                            next.text(),
                            false,
                            source.origin());
            breakpointFormat = source.format();
            breakpointSavedRevision = source.format().sha256();
            breakpointRevision = null;
            mixedEndings = source.format().lineEndings() == ProjectSourceReader.LineEndings.MIXED;
            request = new ProjectSourceReader.FileEntry(source.path());
            reference = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, source.path());
            area.refreshBreakpointGraphics();
            editors.put(document.id(), this);
            area.setId("code-editor-" + document.id());
            tab.setId("code-tab-" + document.id());
            if (languageEditor != null) recognition.retire(languageEditor);
            languageEditor =
                    new CodeLanguagePresentation.Editor(
                            area,
                            request,
                            source,
                            next,
                            binding::snapshot,
                            false,
                            this::initialPaintChanged);
            recognition.observe(languageEditor);
            if (previousPath != null) navigation.relocate(previousId, source.id(), request);
            if (next.text().equals(area.getText())) {
                updateState(next, null);
            } else {
                synchronize();
            }
            refreshLabels();
            scheduleTabLayout();
            if (previousPath == null) documentBound.accept(reference);
            else
                documentRelocated.accept(
                        new CodeWorkspace.RelocatedDocument(
                                previousId, previousPath, previousReference, reference));
            modificationChanged.run();
            return true;
        }

        private void synchronize() {
            if (binding == null || applyingWorkspaceEdit) {
                return;
            }
            var latest = binding.snapshot();
            if (!latest.available()) {
                retire(List.of(this));
                return;
            }
            if (savingDestination != null
                    && latest.bound()
                    && !Objects.equals(document.path(), latest.path())) return;
            boolean revisionChanged = latest.revision() != state.revision();
            boolean changedText =
                    (revisionChanged || reconciling) && !latest.text().equals(area.getText());
            if (changedText) {
                int anchor = area.getAnchor();
                int caret = area.getCaretPosition();
                double scrollX = area.estimatedScrollXProperty().getValue();
                double scrollY = area.estimatedScrollYProperty().getValue();
                boolean continuous =
                        state.id().equals(latest.id())
                                && Objects.equals(state.binding(), latest.binding())
                                && Objects.equals(state.sourceId(), latest.sourceId())
                                && state.bound() == latest.bound()
                                && latest.revision() > state.revision()
                                && state.text().equals(area.getText());
                rendering = true;
                try {
                    if (continuous) {
                        var edit = CodeTextSplice.between(state.text(), latest.text());
                        area.replaceText(edit.start(), edit.end(), edit.inserted());
                    } else {
                        area.replaceText(latest.text());
                    }
                    area.selectRange(
                            Math.min(anchor, area.getLength()), Math.min(caret, area.getLength()));
                    area.estimatedScrollXProperty().setValue(scrollX);
                    area.estimatedScrollYProperty().setValue(scrollY);
                } finally {
                    rendering = false;
                }
            }
            if (changedText) {
                area.getUndoManager().forgetHistory();
            }
            refreshLabels();
            boolean availabilityChanged = latest.available() != state.available();
            boolean detached = state.bound() && !latest.bound();
            if (detached) detachSource(latest);
            updateState(latest, null);
            refreshEditable();
            if (availabilityChanged || detached) {
                refreshEditable();
                refreshLabels();
            }
        }

        private void detachSource(ProjectDocuments.Document latest) {
            var previousId = document.id();
            var previousReference = reference;
            navigation.invalidateOrigin(this);
            completion.dismiss(editorTarget);
            signatureHelp.dismiss(editorTarget);
            editors.remove(previousId, this);
            var id = detachedPresentationId(binding, latest);
            document = new Document(id, null, null, latest.languageId(), latest.text(), false);
            request = null;
            reference = null;
            mixedEndings = false;
            saveIssue = null;
            editors.put(id, this);
            area.setId("code-editor-" + id);
            tab.setId("code-tab-" + id);
            if (languageEditor != null) recognition.retire(languageEditor);
            CodeVisualSpans.apply(area, List.of());
            languageEditor =
                    new CodeLanguagePresentation.Editor(
                            area,
                            null,
                            null,
                            latest,
                            binding::snapshot,
                            false,
                            this::initialPaintChanged);
            recognition.observe(languageEditor);
            documentClosed.accept(previousId, previousReference);
            scheduleTabLayout();
        }

        private void updateState(ProjectDocuments.Document next, PlainTextChange change) {
            if (next.revision() != state.revision() || next.available() != state.available()) {
                navigation.cancelStale();
                completion.changed(editorTarget);
                if (change == null) signatureHelp.dismiss(editorTarget);
            }
            var changed = !Objects.equals(state, next);
            state = next;
            if (changed) {
                recoveryChanged.run();
                refreshRecoveryStatus();
            }
            if (languageEditor != null) recognition.update(languageEditor, next, change);
            if (activeEditor() == this) refreshFormat();
            symbols.invalidateChanged();
            if (activeEditor() == this) refreshStructure();
            updateDirty(next.dirty());
            completion.committed(editorTarget, next, change);
            signatureHelp.committed(editorTarget, change);
        }

        private void updateDirty(boolean modified) {
            if (dirty != modified) {
                dirty = modified;
                refreshLabels();
                modificationChanged.run();
            }
        }

        void applyFont() {
            area.configureIndentationWidth(indentation.width());
            area.setStyle(
                    "-fx-font-family: '"
                            + appearance.editorFamily()
                            + "'; -fx-font-size: "
                            + (.93 * editorState.fontScale())
                            + "em; -studio-code-tab-size: "
                            + indentation.width()
                            + ";");
            area.pseudoClassStateChanged(PROJECT_TABS, indentation.usesTabs());
        }

        void dispose() {
            navigation.invalidateOrigin(this);
            completion.dismiss(editorTarget);
            signatureHelp.dismiss(editorTarget);
            menu.hide();
            menu.setOnShowing(null);
            menu.getItems().clear();
            tab.setContextMenu(null);
            tab.setOnCloseRequest(null);
            edits.unsubscribe();
            stopObserving.run();
            stopTextChanges.run();
            installedGeneration++;
            if (installedObservation != null) {
                try {
                    installedObservation.close();
                } catch (Exception ignored) {
                }
                installedObservation = null;
            }
            if (languageEditor != null) {
                recognition.retire(languageEditor);
            }
            tooltip.hide();
            area.dispose();
            tab.setContent(null);
        }
    }
}
