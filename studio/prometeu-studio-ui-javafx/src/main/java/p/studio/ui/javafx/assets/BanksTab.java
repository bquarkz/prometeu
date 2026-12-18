package p.studio.ui.javafx.assets;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import p.assets.AssetNamespace;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.BankIndex;
import p.studio.api.assets.BankRemoval;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.SoundBanks;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;
import p.studio.ui.javafx.components.StudioTabs;

/** A developer's in-memory atlas draft, separate from cartridge composition. */
public final class BanksTab extends Tab implements StudioTabs.NavigationGuard {
    private static final Logger LOG = LoggerFactory.getLogger(BanksTab.class);
    private static final int BASE_SIZE = 256;

    private record Node(String label, GlyphBanks.Bank bank, SoundBanks.Bank sound) {
        Node(String label, GlyphBanks.Bank bank) {
            this(label, bank, null);
        }

        AssetReference reference() {
            return sound != null ? AssetReference.forAssetUuid(sound.id()) : bank.reference();
        }

        boolean placeholder() {
            return bank == null && sound == null;
        }

        Path root(Path assets) {
            return sound != null
                    ? BankHierarchyPages.soundRoot(assets, sound)
                    : bank == null ? null : bank.root();
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private record AtlasState(
            List<GlyphBanks.Entry> entries,
            Map<String, Image> images,
            Map<String, GlyphBanks.Tile> pixels,
            Map<String, GlyphBanks.Point> positions,
            Map<String, String> copies) {}

    private record ClipTile(
            GlyphBanks.Entry entry,
            Image image,
            GlyphBanks.Tile pixels,
            String source,
            int dx,
            int dy) {}

    private record AtlasClip(
            AssetReference bank, int tileSize, List<ClipTile> tiles, boolean cut) {}

    private static final class GroupDraft {
        final GlyphBanks.Palette original;
        final Set<String> tiles = new LinkedHashSet<>();
        final Map<Integer, Integer> colors = new LinkedHashMap<>();

        GroupDraft(GlyphBanks.Palette original) {
            this.original = original;
        }
    }

    private static final class Draft {
        GlyphBanks.Bank bank;
        List<GlyphBanks.Entry> entries, baselineEntries;
        Map<String, Image> images, baselineImages;
        Map<String, GlyphBanks.Tile> pixels, baselinePixels;
        Map<String, String> copies = new LinkedHashMap<>();
        final Map<String, Set<Integer>> tileColors = new HashMap<>();
        final AtlasPalettePreview preview = new AtlasPalettePreview();
        String previewPalette;
        Map<String, GlyphBanks.Point> baseline;
        Map<String, GlyphBanks.Point> positions;
        GlyphBanks.Details details;
        GlyphBanks.PaletteInventory inventory;
        List<GlyphBanks.Palette> palettes;
        boolean locked;
        GroupDraft pendingGroup;
        String pendingGroupName;
        final Deque<AtlasState> undo = new ArrayDeque<>();

        Draft(
                GlyphBanks.Bank bank,
                List<GlyphBanks.Entry> entries,
                Map<String, Image> images,
                Map<String, GlyphBanks.Tile> pixels,
                Map<String, GlyphBanks.Point> positions,
                GlyphBanks.Details details,
                GlyphBanks.PaletteInventory inventory,
                boolean locked) {
            this.bank = bank;
            this.entries = new ArrayList<>(entries);
            this.baselineEntries = List.copyOf(entries);
            this.images = new HashMap<>(images);
            this.baselineImages = Map.copyOf(images);
            this.pixels = new HashMap<>(pixels);
            this.baselinePixels = Map.copyOf(pixels);
            this.baseline = Map.copyOf(positions);
            this.positions = new LinkedHashMap<>(positions);
            this.details = details;
            loadPalettes(inventory);
            this.locked = locked;
        }

        void loadPalettes(GlyphBanks.PaletteInventory value) {
            inventory = value;
            palettes = value.palettes();
        }

        boolean dirty() {
            return !positions.equals(baseline) || !entries.equals(baselineEntries);
        }

        AtlasState snapshot() {
            return new AtlasState(
                    List.copyOf(entries),
                    Map.copyOf(images),
                    Map.copyOf(pixels),
                    Map.copyOf(positions),
                    Map.copyOf(copies));
        }

        void restore(AtlasState state) {
            entries = new ArrayList<>(state.entries());
            images = new HashMap<>(state.images());
            pixels = new HashMap<>(state.pixels());
            positions = new LinkedHashMap<>(state.positions());
            copies = new LinkedHashMap<>(state.copies());
        }
    }

    private record GroupChange(
            Draft target,
            String name,
            List<String> expected,
            List<String> tiles,
            boolean remove,
            GlyphBanks.Palette variant,
            List<GlyphBanks.Palette> before) {}

    private final SoundBanks sounds;
    private final SoundBankWorkarea soundArea;
    private SoundBanks.Bank currentSound;
    private final GlyphBanks banks;
    private final Path assetsRoot;
    private final AppearanceContext context;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final TreeView<Node> tree = new TreeView<>();
    private final Canvas atlas = new Canvas(1024, 2048);
    private final Pane atlasSurface = new Pane();
    private final Label coordinates = new Label("X: —  Y: —");
    private final BorderPane pane = new BorderPane(), work = new BorderPane();
    private final BankDetailsSheet sheet;
    private final WorkspaceHost workspace = new WorkspaceHost("banks");
    private final Label selection = new Label(), tileSize = new Label();
    private final Tooltip atlasTip = new Tooltip(), capacityTip = new Tooltip();
    private final Label soundUsage = new Label();
    private final ProgressBar capacity = new ProgressBar(0);
    private final ToggleButton lock = new ToggleButton();
    private final PaletteCards paletteCards;
    private final BankColorsPane bankColors;
    private final ScrollPane atlasScroll;
    private final AtlasViewport atlasView;
    private final javafx.scene.Node lockOpen, lockClosed;
    private final Button save = new Button(), cancel = new Button();
    private final Map<AssetReference, Draft> drafts = new LinkedHashMap<>();
    private final TextField search = new TextField();
    private BankHierarchyPages hierarchy;
    private final ScrollPagination<Path, Path> pages;
    private TreeItem<Node> deferredSelection;
    private final Map<String, Button> commandButtons = new HashMap<>();
    private final List<Button> hierarchyControls = new ArrayList<>();
    private final ReadOnlyStringWrapper footerInformation = new ReadOnlyStringWrapper();
    private final String projectName;
    private Path selectAfterRefresh;
    private Draft current;
    private GroupDraft groupDraft;
    private GlyphBanks.Entry selectedEntry, pressedEntry;
    private final Set<String> selected = new LinkedHashSet<>();
    private boolean busy,
            loading,
            groupSyncPending,
            groupRecovering,
            filling,
            loaded,
            pendingInvalidation,
            dragging,
            marquee;
    private volatile long loadTicket;
    private Path pendingLoad;
    private double pressX, pressY, pointerX, pointerY;
    private String moveIssue;
    private Draft colorsDraft;
    private Map<String, Image> displayedImages = Map.of();
    private final Deque<GroupChange> groupQueue = new ArrayDeque<>();
    private Consumer<Boolean> closeAfterGroupSync;

    private boolean hovering;
    private double hoverX, hoverY;
    private final SimpleBooleanProperty hasBank = new SimpleBooleanProperty(false);
    private AtlasClip clipboard;
    private GlyphBanks.Point targetSlot;
    private boolean choosingMove;
    private Runnable assetsChanged = () -> {};

    public void onAssetsChanged(Runnable changed) {
        assetsChanged = changed;
    }

    public ReadOnlyStringProperty footerInformationProperty() {
        return footerInformation.getReadOnlyProperty();
    }

    private boolean diskRefreshPending, discardCleanOnRefresh;

    private void discardCleanDrafts() {
        drafts.values()
                .removeIf(draft ->
                        !draft.dirty()
                                && draft.pendingGroup == null
                                && !(draft == current && (groupDraft != null || groupSyncPending)));
    }

    public void invalidate() {
        discardCleanOnRefresh = true;
        loaded = false;
        if (busy || loading || groupSyncPending || groupDraft != null) pendingInvalidation = true;
        else if (isSelected()) refresh();
    }

    public BanksTab(
            AppearanceContext context,
            ProjectSession project,
            Executor worker,
            Consumer<Throwable> report) {
        this.context = context;
        this.worker = worker;
        this.report = report;
        banks = project.glyphBanks().orElse(null);
        assetsRoot = project.projectReference().rootPath().resolve("assets").normalize();
        projectName = project.projectReference().name();
        footerInformation.set(projectName);
        lockClosed = CodeIcon.LOCK.graphic(context);
        sheet = new BankDetailsSheet(context, this::editDetails);
        sounds = project.soundBanks().orElse(null);
        soundArea =
                sounds == null
                        ? null
                        : new SoundBankWorkarea(
                                context,
                                project.waves().orElse(null),
                                worker,
                                report,
                                this::toggleSample,
                                () -> saveSoundOrder(() -> {}),
                                this::cancel,
                                this::soundDraftChanged);
        pages = new ScrollPagination<>("banks-list-loading", worker, report);
        setId("banks-tab");
        setClosable(false);
        context.observe(() -> setText(context.text("banks.title")));
        tree.setId("banks-tree");
        tree.setShowRoot(false);
        tree.setMinWidth(80);
        tree.getStyleClass().addAll("studio-root", "bank-tree");
        tree.setCellFactory(view -> new BankCell());
        context.observe(() -> {
            if (tree.getRoot() != null) tree.refresh();
        });
        atlas.setId("banks-atlas");
        selection.setId("banks-selected-slot");
        save.setId("banks-save-atlas");
        cancel.setId("banks-cancel-atlas");
        tileSize.setId("banks-tile-size");
        capacity.setId("banks-capacity");
        tileSize.setStyle(
                "-fx-padding: 5 10 5 10; -fx-background-color: #494064; -fx-background-radius: 12; -fx-text-fill: white; -fx-font-weight: bold;");
        Tooltip.install(capacity, capacityTip);
        capacity.setPrefWidth(200);
        capacity.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(capacity, Priority.ALWAYS);
        sheet.setExtras(tileSize, capacity);
        tree.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, item) -> {
                    if (filling || busy || groupSyncPending) return;
                    deferredSelection = null;
                    if (item == null) {
                        updateActions();
                        return;
                    }
                    if (item.getValue().placeholder()) {
                        deferredSelection = item;
                        pages.request(tree.getRow(item));
                        filling = true;
                        try {
                            tree.getSelectionModel().select(old);
                        } finally {
                            filling = false;
                        }
                        return;
                    }
                    var target = item.getValue();
                    if (!hasDraft()) {
                        open(target);
                        return;
                    }
                    if ((currentSound != null && currentSound.equals(target.sound()))
                            || (current != null
                                    && current.bank.root().equals(target.root(assetsRoot)))) return;
                    filling = true;
                    try {
                        tree.getSelectionModel().select(old);
                    } finally {
                        filling = false;
                    }
                    beforeLeaving(() -> {
                        filling = true;
                        try {
                            tree.getSelectionModel().select(item);
                        } finally {
                            filling = false;
                        }
                        open(target);
                    });
                });
        tree.setOnMouseClicked(e -> {
            var item = tree.getSelectionModel().getSelectedItem();
            if (e.getButton() == MouseButton.PRIMARY
                    && !busy
                    && !loading
                    && !filling
                    && current == null
                    && currentSound == null
                    && item != null
                    && !item.getValue().placeholder()) open(item.getValue());
        });
        save.setOnAction(e -> save());
        cancel.setOnAction(e -> cancel());
        Tooltip.install(atlas, atlasTip);
        atlas.setOnMouseMoved(e -> {
            hovering = true;
            hoverX = e.getX();
            hoverY = e.getY();
            updateCoordinates();
            var entry = entryAt(e.getX(), e.getY());
            atlasTip.setText(
                    entry == null ? "" : current.positions.get(entry.id()) + " · " + entry.label());
        });
        atlas.setOnMouseExited(e -> {
            hovering = false;
            updateCoordinates();
        });
        atlas.setFocusTraversable(true);
        atlas.setOnMousePressed(e -> {
            if (busy || e.getButton() != MouseButton.PRIMARY || current == null) return;
            moveIssue = null;
            atlas.requestFocus();
            targetSlot = slotAt(e.getX(), e.getY());
            if (groupDraft != null) {
                pressedEntry = entryAt(e.getX(), e.getY());
                pressX = e.getX();
                pressY = e.getY();
                dragging = false;
                return;
            }
            if (choosingMove && !groupSyncPending) {
                choosingMove = false;
                moveGroup(selectionAnchor(), targetSlot);
                draw();
                e.consume();
                return;
            }
            pressedEntry = entryAt(e.getX(), e.getY());
            marquee =
                    groupSyncPending
                            || e.isShiftDown()
                            || pressedEntry == null
                            || !selected.contains(pressedEntry.id());
            pressX = pointerX = e.getX();
            pressY = pointerY = e.getY();
            dragging = false;
            draw();
        });
        atlas.setOnMouseDragged(e -> {
            hovering = true;
            hoverX = e.getX();
            hoverY = e.getY();
            updateCoordinates();
            if (!e.isPrimaryButtonDown()) return;
            pointerX = e.getX();
            pointerY = e.getY();
            if (Math.hypot(pointerX - pressX, pointerY - pressY) >= 4) dragging = true;
            if (groupDraft == null) draw();
        });
        atlas.setOnMouseReleased(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            if (groupDraft != null) {
                if (!busy
                        && !dragging
                        && pressedEntry != null
                        && pressedEntry.equals(entryAt(e.getX(), e.getY())))
                    toggleGroupTile(pressedEntry.id());
                pressedEntry = null;
                dragging = false;
                draw();
                return;
            }
            if (!busy) {
                if (dragging) {
                    if (marquee) selectArea(pressX, pressY, e.getX(), e.getY());
                    else moveGroup(slotAt(pressX, pressY), slotAt(e.getX(), e.getY()));
                } else {
                    selected.clear();
                    selectedEntry = entryAt(e.getX(), e.getY());
                    if (selectedEntry != null) selected.add(selectedEntry.id());
                }
            }
            pressedEntry = null;
            dragging = false;
            marquee = false;
            draw();
        });
        pane.addEventFilter(
                KeyEvent.KEY_PRESSED,
                e -> {
                    if (!isSelected()
                            || current == null
                            || busy
                            || e.getTarget() instanceof TextInputControl
                            || groupDraft != null
                            || groupSyncPending) return;
                    boolean shortcut = e.isControlDown() || e.isMetaDown();
                    if (shortcut && e.getCode() == KeyCode.Z && !e.isShiftDown()) {
                        undo();
                        e.consume();
                    } else if (shortcut && e.getCode() == KeyCode.C) {
                        copySelection(false);
                        e.consume();
                    } else if (shortcut && e.getCode() == KeyCode.X) {
                        copySelection(true);
                        e.consume();
                    } else if (shortcut && e.getCode() == KeyCode.V) {
                        paste();
                        e.consume();
                    } else if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE) {
                        deleteSelection();
                        e.consume();
                    }
                });
        lock.setId("banks-lock");
        StudioIconButton.configure(lock, CodeIcon.UNLOCK, context, "banks.lock");
        lockOpen = lock.getGraphic();
        lock.setOnAction(e -> toggleLock());
        paletteCards =
                new PaletteCards(
                        context,
                        this::selectPalette,
                        this::beginGroup,
                        this::deleteGroup,
                        this::deleteVariant,
                        this::saveVariant,
                        this::updateActions,
                        this::save,
                        this::cancel);
        bankColors = new BankColorsPane(context);
        atlasView = new AtlasViewport(context, atlas, atlasSurface, this::draw, this::resizeAtlas);
        atlasScroll = atlasView.scroll();
        coordinates.setId("banks-hover-coordinates");
        coordinates.setMinWidth(100);
        var atlasViewport = atlasView.viewport();
        StudioIconButton.configure(save, CodeIcon.SAVE, context, "banks.saveAtlas");
        StudioIconButton.configure(cancel, CodeIcon.CLOSE_TAB, context, "banks.cancelAtlas");
        var commitGroup = toolbarGroup(save, cancel);
        var editGroup =
                toolbarGroup(
                        lock,
                        commandButton(CodeIcon.UNDO, "undo", this::undo),
                        commandButton(CodeIcon.DELETE, "delete", this::deleteSelection),
                        commandButton(CodeIcon.COPY, "copy", () -> copySelection(false)),
                        commandButton(CodeIcon.CUT, "cut", () -> copySelection(true)),
                        commandButton(CodeIcon.PASTE, "paste", this::paste),
                        commandButton(CodeIcon.MOVE, "moveSelection", this::chooseMove));
        var leftTools = new HBox(6, commitGroup, editGroup);
        leftTools.setAlignment(Pos.CENTER_LEFT);
        var flexible = new HBox(selection);
        flexible.setMinWidth(0);
        selection.setMinWidth(0);
        selection.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(flexible, Priority.ALWAYS);
        var zoomTools = new HBox(6, coordinates, atlasView.controls());
        zoomTools.setAlignment(Pos.CENTER_RIGHT);
        var actions = new HBox(8, leftTools, flexible, zoomTools);
        actions.setId("banks-toolbar");
        actions.getStyleClass().addAll("code-toolbar", "bank-toolbar");
        actions.setAlignment(Pos.CENTER_LEFT);
        atlas.setOnContextMenuRequested(e -> {
            if (current == null || groupDraft != null || groupSyncPending) return;
            var slot = slotAt(e.getX(), e.getY());
            targetSlot = slot;
            var hit = entryAt(e.getX(), e.getY());
            if (hit != null && !selected.contains(hit.id())) {
                selected.clear();
                selected.add(hit.id());
                selectedEntry = hit;
                draw();
            }
            var menu = new ContextMenu();
            menu.getStyleClass().add("code-document-context-menu");
            menu.getItems()
                    .addAll(
                            commandItem("delete", this::deleteSelection),
                            commandItem("copy", () -> copySelection(false)),
                            commandItem("cut", () -> copySelection(true)),
                            commandItem("paste", this::paste),
                            commandItem("moveSelection", this::chooseMove));
            menu.show(atlas, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        var paletteScroll = new ScrollPane(paletteCards);
        paletteScroll.setId("bank-groups-scroll");
        paletteScroll.setFitToWidth(true);
        paletteScroll.setMinHeight(0);
        VBox.setVgrow(paletteScroll, Priority.ALWAYS);
        var paletteRegion = new VBox(8, bankColors, paletteScroll);
        paletteRegion.setId("palette-region");
        paletteRegion.setMinHeight(0);
        var editor = new HBox(18, atlasViewport, paletteRegion);
        editor.setAlignment(Pos.CENTER);
        HBox.setHgrow(atlasViewport, Priority.ALWAYS);
        work.setCenter(editor);
        work.setId("banks-workarea");
        work.setMinWidth(0);
        work.setBottom(actions);
        search.setId("banks-search");
        search.getStyleClass().add("studio-field");
        context.observe(() -> search.setPromptText(context.text("banks.search")));
        search.textProperty().addListener((o, a, b) -> renderTree(false));
        var add =
                hierarchyButton(
                        CodeIcon.ADD,
                        "banks-add",
                        "banks.add",
                        () -> beforeLeaving(this::createBank));
        var remove =
                hierarchyButton(CodeIcon.DELETE, "banks-delete", "banks.delete", this::deleteBank);
        var dependencies =
                hierarchyButton(
                        CodeIcon.DEPENDENCIES,
                        "banks-dependencies",
                        "banks.dependencies",
                        this::showDependencies);
        var reload =
                hierarchyButton(
                        CodeIcon.REFRESH,
                        "banks-reload",
                        "banks.refresh",
                        () -> {
                            if (soundDirty()) beforeLeaving(() -> refreshHierarchy(true));
                            else refreshHierarchy(true);
                        });
        hierarchyControls.addAll(List.of(add, remove, dependencies, reload));
        var tools = new HBox(4, add, remove, dependencies, reload, pages.indicator());
        var sidebar = new VBox(8, search, tools, tree);
        sidebar.setId("banks-sidebar");
        VBox.setVgrow(tree, Priority.ALWAYS);
        var sideWidth = Bindings.max(0, pane.widthProperty().subtract(24).multiply(.25));
        sidebar.minWidthProperty().bind(sideWidth);
        sidebar.prefWidthProperty().bind(sideWidth);
        sidebar.maxWidthProperty().bind(sideWidth);
        paletteRegion.minWidthProperty().bind(sideWidth);
        paletteRegion.prefWidthProperty().bind(sideWidth);
        paletteRegion.maxWidthProperty().bind(sideWidth);
        var layout = new HBox(sidebar, workspace);
        layout.setId("banks-layout");
        HBox.setHgrow(workspace, Priority.ALWAYS);
        pane.setPadding(new Insets(12));
        pane.setCenter(layout);
        setContent(pane);
        selectedProperty()
                .addListener((o, a, b) -> {
                    if (b) {
                        if (!loaded) refresh();
                    } else leaveWorkspace();
                });
        updateActions();
    }

    private boolean promptingLeave;
    private Runnable leaveAfterGroupSave;

    private boolean soundDirty() {
        return soundArea != null && soundArea.dirty();
    }

    private boolean hasDraft() {
        return soundDirty() || groupDraft != null || (current != null && current.dirty());
    }

    @Override
    public void beforeLeaving(Runnable navigate) {
        if (promptingLeave || leaveAfterGroupSave != null) return;
        if (!hasDraft()) {
            navigate.run();
            return;
        }
        if (busy || groupSyncPending) return;

        var commit = new ButtonType(context.text("banks.saveAtlas"), ButtonBar.ButtonData.YES);
        var discard = new ButtonType(context.text("banks.discardDrafts"), ButtonBar.ButtonData.NO);
        var dialog =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        context.text(
                                "banks.leaveDraft",
                                currentSound == null
                                        ? current.bank.name()
                                        : currentSound.address()),
                        commit,
                        discard,
                        ButtonType.CANCEL);
        dialog.setTitle(context.text("banks.title"));
        dialog.setHeaderText(null);
        dialog.initOwner(pane.getScene().getWindow());
        var content = dialog.getDialogPane();
        content.setId("banks-leave-confirm");
        content.lookupButton(commit).setDisable(groupDraft != null && !validGroup());
        ((Button) content.lookupButton(ButtonType.CANCEL))
                .setText(context.text("banks.keepEditing"));
        var child = context.child();
        child.attach(content);
        promptingLeave = true;
        Optional<ButtonType> answer;
        try {
            answer = dialog.showAndWait();
        } finally {
            promptingLeave = false;
            child.close();
        }
        if (answer.orElse(null) == discard) {
            if (soundDirty()) soundArea.cancel();
            else cancel();
            navigate.run();
        } else if (answer.orElse(null) == commit) {
            if (soundDirty()) saveSoundOrder(navigate);
            else if (groupDraft == null) saveAtlas(navigate);
            else {
                save();
                if (groupDraft == null && groupSyncPending) leaveAfterGroupSave = navigate;
            }
        }
    }

    public boolean confirmDiscardForClose() {
        if (busy || groupSyncPending) return false;
        if (!soundDirty()
                && groupDraft == null
                && drafts.values().stream()
                        .noneMatch(draft -> draft.dirty() || draft.pendingGroup != null))
            return true;
        var discard =
                new ButtonType(context.text("banks.discardDrafts"), ButtonBar.ButtonData.OK_DONE);
        var dialog =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        context.text("banks.closeDrafts"),
                        discard,
                        ButtonType.CANCEL);
        dialog.getDialogPane().setId("banks-close-drafts-confirm");
        var scene =
                pane.getScene() != null
                        ? pane.getScene()
                        : getTabPane() == null ? null : getTabPane().getScene();
        if (scene != null) dialog.initOwner(scene.getWindow());
        var child = context.child();
        child.attach(dialog.getDialogPane());
        ((Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL))
                .setText(child.text("settings.cancel"));
        try {
            return dialog.showAndWait().filter(discard::equals).isPresent();
        } finally {
            child.close();
        }
    }

    public boolean deferCloseUntilGroupSync(Consumer<Boolean> done) {
        if (!groupSyncPending) return false;
        closeAfterGroupSync = Objects.requireNonNull(done);
        return true;
    }

    private Button hierarchyButton(CodeIcon icon, String id, String key, Runnable action) {
        var button = new Button();
        button.setId(id);
        StudioIconButton.configure(button, icon, context, key);
        button.setOnAction(e -> {
            if (!busy && !loading && !groupSyncPending && groupDraft == null) action.run();
        });
        return button;
    }

    private HBox toolbarGroup(javafx.scene.Node... nodes) {
        var group = new HBox(nodes);
        group.setAlignment(Pos.CENTER_LEFT);
        group.getStyleClass().add("code-toolbar-group");
        return group;
    }

    private Button commandButton(CodeIcon icon, String key, Runnable action) {
        var button = hierarchyButton(icon, "atlas-" + key, "atlas." + key, action);
        commandButtons.put(key, button);
        return button;
    }

    private final class BankCell extends TreeCell<Node> {
        private final Label name = new Label(),
                type = new Label("GLYPH"),
                subtype = new Label(),
                preload = new Label(),
                build = new Label();
        private final Tooltip rowHint = new Tooltip(),
                typeHint = new Tooltip(),
                subtypeHint = new Tooltip(),
                preloadHint = new Tooltip(),
                buildHint = new Tooltip();
        private final HBox top = new HBox(5, type, name),
                statuses = new HBox(4, subtype, preload, build);
        private final VBox row = new VBox(3, top, statuses);

        BankCell() {
            setPrefWidth(0);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            row.getStyleClass().add("bank-tree-row");
            row.setAlignment(Pos.CENTER_LEFT);
            row.setMinWidth(0);
            row.prefWidthProperty().bind(Bindings.max(0, tree.widthProperty().subtract(32)));
            top.setAlignment(Pos.CENTER_LEFT);
            statuses.setAlignment(Pos.CENTER_RIGHT);
            name.getStyleClass().add("bank-tree-name");
            name.setMinWidth(0);
            name.setMaxWidth(Double.MAX_VALUE);
            name.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);
            HBox.setHgrow(name, Priority.ALWAYS);
            type.getStyleClass().addAll("bank-tree-chip", "bank-tree-type");
            subtype.getStyleClass()
                    .addAll("bank-tree-chip", "bank-tree-subtype", "bank-chip-subtype");
            preload.getStyleClass()
                    .addAll("bank-tree-chip", "bank-tree-preload", "bank-chip-preload");
            build.getStyleClass().addAll("bank-tree-chip", "bank-tree-build");
            for (var chip : List.of(type, subtype, preload, build)) chip.setAlignment(Pos.CENTER);
            type.setTooltip(typeHint);
            subtype.setTooltip(subtypeHint);
            preload.setTooltip(preloadHint);
            build.setTooltip(buildHint);
            rowHint.setWrapText(true);
            rowHint.setMaxWidth(480);
        }

        @Override
        protected void updateItem(Node item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null || item.placeholder()) {
                String label = empty || item == null ? null : item.label();
                setText(label);
                setContentDisplay(
                        label == null ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.TEXT_ONLY);
                setGraphic(null);
                setTooltip(null);
                setAccessibleText(label);
                if (label != null) pages.request(getIndex());
                return;
            }
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            var bank = item.bank();
            name.setText(item.label());
            var sound = item.sound();
            type.setText(sound != null ? "SFX" : "GLYPH");
            String family =
                    context.text(sound != null ? "banks.family.sound" : "banks.family.glyph");
            typeHint.setText(family);
            type.setAccessibleText(family);
            String sub =
                    bank == null
                                    || bank.specialization()
                                            == p.studio.api.assets.metadata
                                                    .AssetStudioGlyphSpecialization.NONE
                            ? ""
                            : context.text(
                                    "banks.specialization."
                                            + bank.specialization().manifestValue());
            subtype.setText(sub);
            subtype.setVisible(!sub.isEmpty());
            subtype.setManaged(!sub.isEmpty());
            subtypeHint.setText(sub);
            subtype.setAccessibleText(sub);
            boolean isPreloaded = sound != null ? sound.preload() : bank.preload();
            boolean isIncluded = sound != null ? sound.included() : bank.included();
            preload.setText(
                    context.text(isPreloaded ? "banks.preload.shortYes" : "banks.preload.shortNo"));
            String pre = context.text(isPreloaded ? "banks.preload.yes" : "banks.preload.no");
            preloadHint.setText(pre);
            preload.setAccessibleText(pre);
            preload.pseudoClassStateChanged(
                    javafx.css.PseudoClass.getPseudoClass("active"), isPreloaded);
            BuildParticipation.show(build, context, isIncluded);
            String participation =
                    context.text(isIncluded ? "banks.build.included" : "banks.build.excluded");
            if (bank != null && !bank.registered())
                participation += " · " + context.text("banks.build.unregistered");
            buildHint.setText(participation);
            build.setAccessibleText(participation);
            String description =
                    item.label()
                            + "\n"
                            + family
                            + (sub.isEmpty() ? "" : " · " + sub)
                            + "\n"
                            + pre
                            + " · "
                            + participation;
            rowHint.setText(description);
            setAccessibleText(description);
            setTooltip(rowHint);
            setText(null);
            setGraphic(row);
        }
    }

    private MenuItem commandItem(String key, Runnable action) {
        var item = new MenuItem(context.text("atlas." + key));
        item.setId("atlas-menu-" + key);
        item.setStyle(context.interfaceFontStyle());
        boolean unavailable = current == null || busy;
        if (!unavailable) {
            if (key.equals("copy")) unavailable = selected.isEmpty();
            else if (key.equals("paste"))
                unavailable =
                        current.locked
                                || clipboard == null
                                || !clipboard.bank().equals(current.bank.reference())
                                || targetSlot == null;
            else unavailable = current.locked || selected.isEmpty();
        }
        item.setDisable(unavailable);
        item.setOnAction(e -> action.run());
        return item;
    }

    public void reveal(GlyphBanks.Bank bank) {
        reveal(bank.root(), bank.address(assetsRoot));
    }

    public void reveal(SoundBanks.Bank bank) {
        if (!bank.music()) reveal(BankHierarchyPages.soundRoot(assetsRoot, bank), bank.address());
    }

    private void reveal(Path path, String address) {
        selectAfterRefresh = path;
        if (!address.toLowerCase(Locale.ROOT)
                .contains(search.getText().strip().toLowerCase(Locale.ROOT))) search.clear();
        getTabPane().getSelectionModel().select(this);
        if (isSelected() && loaded && !busy) renderTree(true);
    }

    public void refresh() {
        refreshHierarchy(false);
    }

    private void refreshHierarchy(boolean readFromDisk) {
        if ((banks == null && sounds == null) || busy) return;
        diskRefreshPending |= readFromDisk;
        if (loading || groupDraft != null || groupSyncPending || soundDirty()) {
            pendingInvalidation = true;
            return;
        }
        boolean force = diskRefreshPending;
        diskRefreshPending = false;
        if (force || discardCleanOnRefresh) discardCleanDrafts();
        discardCleanOnRefresh = false;
        run(
                () ->
                        new BankHierarchyPages(
                                assetsRoot,
                                banks == null
                                        ? BankIndex.of(List.of(), GlyphBanks.Bank::root)
                                        : banks.openHierarchy(force),
                                sounds == null ? List.of() : sounds.list()),
                snapshot -> {
                    hierarchy = snapshot;
                    loaded = true;
                    renderTree(true);
                    if (force) assetsChanged.run();
                });
    }

    private void renderTree(boolean reopen) {
        if (hierarchy == null) return;
        var selection = tree.getSelectionModel().getSelectedItem();
        var target =
                selectAfterRefresh != null
                        ? selectAfterRefresh
                        : current != null
                                ? current.bank.root()
                                : currentSound != null
                                        ? BankHierarchyPages.soundRoot(assetsRoot, currentSound)
                                        : selection == null
                                                ? null
                                                : selection.getValue().root(assetsRoot);
        if (reopen) selectAfterRefresh = null;
        long ticket = loadTicket;
        var root = new TreeItem<>(new Node("assets", null));
        root.setExpanded(true);
        deferredSelection = null;
        var snapshot = hierarchy;
        var paths = snapshot.search(search.getText());
        var leaves = new HashMap<Path, TreeItem<Node>>();
        for (var path : paths) {
            var leaf = new TreeItem<>(new Node(snapshot.address(path), null));
            leaves.put(path, leaf);
            root.getChildren().add(leaf);
        }
        pages.reset(
                paths,
                snapshot::read,
                banks -> {
                    if (snapshot.hasUnavailable(paths)) {
                        if (reopen && ticket == loadTicket) selectAfterRefresh = target;
                        renderTree(reopen);
                        return;
                    }
                    Node toOpen = null;
                    TreeItem<Node> requested = null;
                    filling = true;
                    try {
                        if (tree.getRoot() != root) tree.setRoot(root);
                        for (var path : banks) {
                            var leaf = leaves.get(path);
                            leaf.setValue(
                                    new Node(
                                            leaf.getValue().label(),
                                            snapshot.glyph(path),
                                            snapshot.sound(path)));
                            if (deferredSelection == leaf) requested = leaf;
                            var wanted =
                                    ticket == loadTicket && target != null
                                            ? target
                                            : current != null
                                                    ? current.bank.root()
                                                    : currentSound != null
                                                            ? BankHierarchyPages.soundRoot(
                                                                    assetsRoot, currentSound)
                                                            : pendingLoad;
                            if (path.equals(wanted) && isSelected()) {
                                tree.getSelectionModel().select(leaf);
                                if (reopen && ticket == loadTicket) {
                                    tree.scrollTo(tree.getRow(leaf));
                                    toOpen = leaf.getValue();
                                }
                            }
                        }
                    } finally {
                        filling = false;
                    }
                    if (requested != null && isSelected())
                        tree.getSelectionModel().select(requested);
                    else if (toOpen != null && !soundDirty()) open(toOpen);
                    updateActions();
                });
        if (paths.isEmpty() || !reopen) {
            filling = true;
            try {
                tree.setRoot(root);
            } finally {
                filling = false;
            }
        }
        updateActions();
        pages.request(0);
        if (target != null) pages.request(paths.indexOf(target));
    }

    private void createBank() {
        if (banks == null) return;
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(pane.getScene().getWindow());
        dialog.setTitle(context.text("banks.add"));
        var child = context.child();
        child.attach(dialog.getDialogPane());
        var ok = new ButtonType(context.text("banks.add"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);
        var name = new TextField();
        name.setId("banks-create-address");
        name.getStyleClass().add("studio-field");
        var size = new ComboBox<Integer>();
        size.getItems().addAll(p.studio.api.assets.ImageCropLayout.TILE_SIZES);
        size.setValue(16);
        var type = new ComboBox<AssetStudioGlyphSpecialization>();
        type.getItems()
                .addAll(
                        AssetStudioGlyphSpecialization.SPRITES,
                        AssetStudioGlyphSpecialization.UI,
                        AssetStudioGlyphSpecialization.TILESET);
        type.setId("banks-create-type");
        type.setConverter(
                new javafx.util.StringConverter<>() {
                    public String toString(AssetStudioGlyphSpecialization value) {
                        return value == null
                                ? ""
                                : context.text("banks.specialization." + value.manifestValue());
                    }

                    public AssetStudioGlyphSpecialization fromString(String value) {
                        return null;
                    }
                });
        dialog.getDialogPane()
                .lookupButton(ok)
                .disableProperty()
                .bind(type.valueProperty().isNull());
        dialog.getDialogPane()
                .setContent(
                        new VBox(
                                8,
                                new Label(context.text("banks.address")),
                                new HBox(
                                        4,
                                        new Label(AssetNamespace.GLYPH_BANK.addressPrefix()),
                                        name),
                                new Label(context.text("banks.properties.subtype")),
                                type,
                                new Label(context.text("banks.tileGeometry")),
                                size));
        boolean accepted;
        try {
            accepted = dialog.showAndWait().filter(ok::equals).isPresent();
        } finally {
            child.close();
        }
        if (!accepted) return;
        run(
                () -> banks.createEmpty(name.getText(), size.getValue(), type.getValue()),
                created -> {
                    assetsChanged.run();
                    current = null;
                    selectAfterRefresh = isSelected() ? created.root() : null;
                    loaded = false;
                    search.clear();
                    if (isSelected()) refresh();
                });
    }

    private Node selectedBank() {
        var item = tree.getSelectionModel().getSelectedItem();
        return item == null || item.getValue().placeholder() ? null : item.getValue();
    }

    private BankRemoval removal(Node row) {
        return row.sound() == null ? banks : sounds;
    }

    private void showDependencies() {
        var row = selectedBank();
        if (row == null) return;
        run(
                () -> removal(row).dependencies(row.reference()),
                uses -> {
                    var alert = new Alert(Alert.AlertType.INFORMATION);
                    alert.initOwner(pane.getScene().getWindow());
                    alert.setTitle(context.text("banks.dependencies"));
                    alert.setHeaderText(row.label());
                    alert.setContentText(
                            uses.isEmpty()
                                    ? context.text("banks.noDependencies")
                                    : String.join("\n", uses));
                    var child = context.child();
                    child.attach(alert.getDialogPane());
                    try {
                        alert.showAndWait();
                    } finally {
                        child.close();
                    }
                });
    }

    private void deleteBank() {
        var row = selectedBank();
        if (row == null || hasDraft()) return;
        var alert =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        context.text("banks.deleteConfirm", row.label()),
                        ButtonType.OK,
                        ButtonType.CANCEL);
        alert.initOwner(pane.getScene().getWindow());
        alert.getDialogPane().setId("banks-delete-confirm");
        var child = context.child();
        child.attach(alert.getDialogPane());
        try {
            if (alert.showAndWait().filter(ButtonType.OK::equals).isEmpty()) return;
        } finally {
            child.close();
        }

        var reference = row.reference();
        run(
                () -> {
                    removal(row).deleteBank(reference);
                    return true;
                },
                ignored -> {
                    drafts.remove(reference);
                    leaveWorkspace();
                    loaded = false;
                    assetsChanged.run();
                    if (isSelected()) refresh();
                });
    }

    private void leaveWorkspace() {
        clearSound();
        deferredSelection = null;
        loadTicket++;
        loading = false;
        pendingLoad = null;
        selectAfterRefresh = null;
        if (current != null && groupDraft != null) {
            current.pendingGroup = groupDraft;
            current.pendingGroupName = paletteCards.editingText();
            groupDraft = null;
            paletteCards.endEditing();
        }
        current = null;
        selected.clear();
        selectedEntry = null;
        pressedEntry = null;
        dragging = false;
        hovering = false;
        choosingMove = false;
        filling = true;
        try {
            tree.getSelectionModel().clearSelection();
        } finally {
            filling = false;
        }
        workspace.clear();
        draw();
    }

    private void clearSound() {
        currentSound = null;
        capacity.setAccessibleText(null);
        capacity.getStyleClass().remove("sound-capacity");
        capacity.pseudoClassStateChanged(
                javafx.css.PseudoClass.getPseudoClass("over-limit"), false);
        if (soundArea != null) soundArea.clear();
    }

    private void open(Node row) {
        clearSound();
        if (row.sound() == null) {
            sheet.setExtras(tileSize, capacity);
            open(row.bank());
            return;
        }
        var bank = row.sound();
        long ticket = ++loadTicket;
        current = null;
        loading = true;
        pendingLoad = row.root(assetsRoot);
        selected.clear();
        selectedEntry = null;
        workspace.loading();
        draw();
        CompletableFuture.supplyAsync(() -> sounds.contents(bank.id()), worker)
                .whenComplete((contents, failure) ->
                        Platform.runLater(() -> {
                            if (ticket != loadTicket || !isSelected()) return;
                            loading = false;
                            pendingLoad = null;
                            if (failure != null) {
                                workspace.clear();
                                report.accept(
                                        new IllegalStateException(
                                                "Failed to open " + bank.address(), failure));
                            } else {
                                currentSound = bank;
                                capacity.getStyleClass().add("sound-capacity");
                                sheet.setExtras(capacity, soundUsage);
                                showSoundSheet(bank);
                                footerInformation.set(projectName + " / " + bank.address());
                                showSoundContents(bank, contents);
                                workspace.show(sheet, soundArea);
                            }
                            updateActions();
                            if (pendingInvalidation && !busy) {
                                pendingInvalidation = false;
                                refresh();
                            }
                        }));
    }

    private void soundDraftChanged() {
        if (currentSound != null) showSoundSheet(currentSound);
        updateActions();
    }

    private void showSoundSheet(SoundBanks.Bank bank) {
        String label = bank.address().substring("assets.".length());
        sheet.show(
                new BankDetailsSheet.Content(
                        label,
                        label,
                        "",
                        null,
                        bank.preload(),
                        bank.included(),
                        soundDirty(),
                        false));
    }

    private void saveSoundOrder(Runnable onSaved) {
        if (!soundDirty() || busy) return;
        var bank = currentSound;
        var expected = soundArea.expectedOrder();
        var order = soundArea.order();
        run(
                () -> {
                    sounds.reorder(bank.id(), expected, order);
                    return true;
                },
                ignored -> {
                    soundArea.saved();
                    assetsChanged.run();
                    onSaved.run();
                });
    }

    private void toggleSample(SoundBanks.Layer layer) {
        var bank = currentSound;
        if (bank == null) return;
        run(
                () -> {
                    sounds.setIncluded(bank.id(), layer.id(), !layer.included());
                    return sounds.contents(bank.id());
                },
                contents -> {
                    if (bank.equals(currentSound)) showSoundContents(bank, contents);
                });
    }

    private void showSoundContents(SoundBanks.Bank bank, SoundBanks.Contents contents) {
        Long bytes = contents.decodedBytes();
        long limit = SoundBanks.MAX_DECODED_BYTES;
        capacity.setProgress(bytes == null ? 0 : Math.min(1, (double) bytes / limit));
        capacity.pseudoClassStateChanged(
                javafx.css.PseudoClass.getPseudoClass("over-limit"),
                bytes != null && bytes > limit);
        soundUsage.setText(
                bytes == null ? "— / 1 MiB" : context.text("banks.sound.capacity", bytes));
        capacityTip.setText(
                bytes == null
                        ? context.text("banks.sound.capacityUnknown")
                        : context.text("banks.sound.capacityBytes", bytes, limit));
        capacity.setAccessibleText(capacityTip.getText());
        soundArea.show(bank, contents.layers());
    }

    private void open(GlyphBanks.Bank bank) {
        long ticket = ++loadTicket;
        loading = true;
        pendingLoad = bank.root();
        selected.clear();
        current = null;
        selectedEntry = null;
        hovering = false;
        workspace.loading();
        draw();
        var draft = drafts.get(bank.reference());
        if (draft != null) {
            draft.bank = bank;
            finishOpen(ticket, bank, draft, null);
            return;
        }
        try {
            CompletableFuture.supplyAsync(() -> loadGlyphBank(bank, ticket), worker)
                    .whenComplete((value, failure) ->
                            Platform.runLater(() -> finishOpen(ticket, bank, value, failure)));
        } catch (RuntimeException failure) {
            finishOpen(ticket, bank, null, failure);
        }
    }

    private void checkLoad(long ticket) {
        if (ticket != loadTicket || Thread.currentThread().isInterrupted())
            throw new CancellationException("Bank selection changed");
    }

    private Draft loadGlyphBank(GlyphBanks.Bank bank, long ticket) {
        checkLoad(ticket);
        var entries = banks.entries(bank.reference());
        var pixels = banks.pixels(bank, entries, worker, () -> checkLoad(ticket));
        var images = new HashMap<String, Image>();
        for (var entry : pixels.entrySet()) {
            checkLoad(ticket);
            var tile = entry.getValue();
            var image = new WritableImage(tile.width(), tile.height());
            image.getPixelWriter()
                    .setPixels(
                            0,
                            0,
                            tile.width(),
                            tile.height(),
                            PixelFormat.getIntArgbInstance(),
                            tile.argb(),
                            0,
                            tile.width());
            images.put(entry.getKey(), image);
        }
        checkLoad(ticket);
        var positions = banks.positionsPixels(bank.reference(), entries);
        checkLoad(ticket);
        var details = banks.details(bank.reference());
        checkLoad(ticket);
        var palettes = banks.paletteInventory(bank.reference());
        checkLoad(ticket);
        var locked = banks.locked(bank.reference());
        checkLoad(ticket);
        var draft = new Draft(bank, entries, images, pixels, positions, details, palettes, locked);
        pixels.forEach((id, tile) -> draft.tileColors.put(id, colorsOf(tile)));
        return draft;
    }

    private void finishOpen(long ticket, GlyphBanks.Bank bank, Draft draft, Throwable failure) {
        if (ticket != loadTicket || !isSelected()) return;
        loading = false;
        pendingLoad = null;
        if (failure != null) {
            workspace.clear();
            draw();
            report.accept(
                    new IllegalStateException(
                            "Failed to open bank " + bank.reference().value(), failure));
        } else
            try {
                current = draft;
                resizeAtlas();
                if (draft.pendingGroup != null) {
                    groupDraft = draft.pendingGroup;
                    paletteCards.restoreEditing(groupDraft.original, draft.pendingGroupName);
                    draft.pendingGroup = null;
                    draft.pendingGroupName = null;
                    draw();
                }
                drafts.put(bank.reference(), draft);
                workspace.show(sheet, work);
                updateActions();
            } catch (RuntimeException problem) {
                current = null;
                workspace.clear();
                draw();
                report.accept(
                        new IllegalStateException(
                                "Failed to open bank " + bank.reference().value(), problem));
            }
        if (pendingInvalidation && !busy && !groupSyncPending && groupDraft == null) {
            pendingInvalidation = false;
            loaded = false;
            refresh();
        }
    }

    private void toggleLock() {
        if (current == null || busy) return;
        var target = current;
        boolean desired = lock.isSelected();
        if (target.dirty()) {
            lock.setSelected(target.locked);
            report.accept(new IllegalStateException(context.text("banks.lockPending")));
            return;
        }
        run(
                () -> {
                    banks.setLocked(target.bank.reference(), desired);
                    return desired;
                },
                value -> {
                    target.locked = value;
                    assetsChanged.run();
                    draw();
                });
    }

    private void editDetails() {
        if (current == null || busy) return;
        var target = current;
        var before = target.details;
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(pane.getScene().getWindow());
        dialog.setTitle(context.text("banks.editDetails"));
        dialog.getDialogPane().setId("banks-details-dialog");
        var child = context.child();
        child.attach(dialog.getDialogPane());
        var ok = new ButtonType(context.text("banks.saveAtlas"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);
        var name = new TextField(before.name());
        name.setId("banks-details-name");
        var text = new TextArea(before.description());
        text.setId("banks-details-description");
        text.setWrapText(true);
        text.setPrefRowCount(5);
        var previous = target.bank;
        var expectedSettings = GlyphBanks.Settings.from(previous);
        var kinds = new ToggleGroup();
        var subtypeChoices = new HBox(4);
        for (var value : AssetStudioGlyphSpecialization.values()) {
            var choice =
                    propertyToggle(
                            context.text("banks.specialization." + value.manifestValue()),
                            "banks-details-subtype-" + value.manifestValue(),
                            kinds);
            choice.setUserData(value);
            choice.setSelected(value == expectedSettings.specialization());
            choice.setDisable(
                    expectedSettings.specialization() != AssetStudioGlyphSpecialization.NONE
                            && value != expectedSettings.specialization());
            subtypeChoices.getChildren().add(choice);
        }
        requireChoice(kinds);
        var preloadChoices = new ToggleGroup();
        var preloadOff =
                propertyToggle(
                        context.text("banks.choice.no"),
                        "banks-details-preload-off",
                        preloadChoices);
        var preloadOn =
                propertyToggle(
                        context.text("banks.choice.yes"),
                        "banks-details-preload-on",
                        preloadChoices);
        preloadOff.setSelected(!expectedSettings.preload());
        preloadOn.setSelected(expectedSettings.preload());
        requireChoice(preloadChoices);
        var buildChoices = new ToggleGroup();
        var excluded =
                propertyToggle(
                        context.text("banks.build.shortExcluded"),
                        "banks-details-build-excluded",
                        buildChoices);
        var included =
                propertyToggle(
                        context.text("banks.build.shortIncluded"),
                        "banks-details-build-included",
                        buildChoices);
        BuildParticipation.style(excluded, false);
        BuildParticipation.style(included, true);
        excluded.setSelected(!expectedSettings.included());
        included.setSelected(expectedSettings.included());
        included.setDisable(!previous.registered());
        if (!previous.registered())
            included.setTooltip(new Tooltip(context.text("banks.build.unregistered")));
        requireChoice(buildChoices);
        name.getStyleClass().add("studio-field");
        var submit = (Button) dialog.getDialogPane().lookupButton(ok);
        submit.getStyleClass().addAll("studio-button", "primary");
        dialog.getDialogPane().lookupButton(ButtonType.CANCEL).getStyleClass().add("studio-button");
        submit.disableProperty()
                .bind(
                        Bindings.createBooleanBinding(
                                () -> name.getText().isBlank() || text.getLength() > 4096,
                                name.textProperty(),
                                text.textProperty()));
        var form =
                new VBox(
                        8,
                        new Label(context.text("banks.detailsName")),
                        name,
                        new Label(context.text("banks.properties.subtype")),
                        subtypeChoices,
                        new Label(context.text("banks.properties.confirmSubtype")),
                        new Label(context.text("banks.properties.preload")),
                        new HBox(4, preloadOff, preloadOn),
                        new Label(context.text("banks.properties.build")),
                        new HBox(4, excluded, included),
                        new Label(context.text("banks.detailsDescription")),
                        text);
        form.setPadding(new Insets(12));
        dialog.getDialogPane().setContent(form);
        ((Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL))
                .setText(child.text("settings.cancel"));
        boolean accepted;
        try {
            accepted = dialog.showAndWait().filter(ok::equals).isPresent();
        } finally {
            child.close();
        }
        if (!accepted) return;
        var next = new GlyphBanks.Details(name.getText().trim(), text.getText());
        var settings =
                new GlyphBanks.Settings(
                        (AssetStudioGlyphSpecialization) kinds.getSelectedToggle().getUserData(),
                        preloadOn.isSelected(),
                        included.isSelected(),
                        expectedSettings.registered());
        record Saved(
                GlyphBanks.Bank bank,
                GlyphBanks.Details details,
                BankIndex<GlyphBanks.Bank> index) {}
        workspace.loading();
        boolean renamed = !before.name().equals(next.name());
        boolean settingsChanged = !expectedSettings.equals(settings);
        run(
                () -> {
                    banks.saveProperties(
                            previous.reference(), before, next, expectedSettings, settings);
                    var refreshed = renamed ? banks.openHierarchy(true) : null;
                    var destination = previous.root().resolveSibling(next.name());
                    var bank =
                            renamed
                                    ? refreshed.reader().apply(List.of(destination)).getFirst()
                                    : new GlyphBanks.Bank(
                                            previous.reference(),
                                            previous.name(),
                                            previous.root(),
                                            previous.tileSize(),
                                            previous.used(),
                                            previous.capacity(),
                                            settings.included(),
                                            settings.preload(),
                                            settings.specialization(),
                                            settings.registered());
                    return new Saved(bank, banks.details(bank.reference()), refreshed);
                },
                saved -> {
                    drafts.remove(previous.reference());
                    target.bank = saved.bank();
                    target.details = saved.details();
                    drafts.put(saved.bank().reference(), target);
                    if (renamed) {
                        hierarchy = hierarchy.withGlyphIndex(saved.index());
                        hierarchy.update(saved.bank());
                        loaded = true;
                    } else if (settingsChanged) {
                        hierarchy.update(saved.bank());
                        for (var leaf : tree.getRoot().getChildren()) {
                            if (leaf.getValue().bank() != null
                                    && leaf.getValue()
                                            .bank()
                                            .reference()
                                            .equals(previous.reference())) {
                                leaf.setValue(new Node(leaf.getValue().label(), saved.bank()));
                                break;
                            }
                        }
                    }
                    if (renamed) renderTree(false);
                    if (isSelected() && current == target) {
                        updateDetailsSheet();
                        workspace.show(sheet, work);
                    }
                    if (renamed || settingsChanged) assetsChanged.run();
                },
                failure -> {
                    if (isSelected() && current == target) workspace.show(sheet, work);
                    return failure;
                });
    }

    private ToggleButton propertyToggle(String label, String id, ToggleGroup group) {
        var button = new ToggleButton(label);
        button.setId(id);
        button.setToggleGroup(group);
        button.getStyleClass().add("bank-property-toggle");
        return button;
    }

    private void requireChoice(ToggleGroup group) {
        group.selectedToggleProperty()
                .addListener((o, previous, current) -> {
                    if (current == null && previous != null) group.selectToggle(previous);
                });
    }

    // The logical surface grows with its contents; the backing canvas remains bounded.
    private double pixelScale = 1;
    private int surfaceWidth = 528, surfaceHeight = 528;

    private void resizeAtlas() {
        int width = 528, height = 528;
        if (current != null)
            for (var e : current.positions.entrySet()) {
                var tile = current.pixels.get(e.getKey());
                if (tile == null) continue;
                int right = e.getValue().x() + tile.width(),
                        bottom = e.getValue().y() + tile.height();
                if (right > 528)
                    width = Math.max(width, (int) Math.min(Integer.MAX_VALUE, (long) right + 64));
                if (bottom > 528)
                    height =
                            Math.max(height, (int) Math.min(Integer.MAX_VALUE, (long) bottom + 64));
            }
        surfaceWidth = width;
        surfaceHeight = height;
        pixelScale = atlasView.zoom();
        atlasView.setDimensions(width, height);
        updateCoordinates();
        draw();
    }

    private void updateCoordinates() {
        var point = hovering ? slotAt(hoverX, hoverY) : null;
        coordinates.setText(point == null ? "X: —  Y: —" : "X: " + point.x() + "  Y: " + point.y());
    }

    private GlyphBanks.Point slotAt(double x, double y) {
        if (current == null || x < 0 || y < 0 || x >= atlas.getWidth() || y >= atlas.getHeight())
            return null;
        return atlasView.pointAt(x, y);
    }

    private record Rect(int x, int y, int width, int height) {
        boolean contains(int px, int py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }

        boolean overlaps(Rect r) {
            return x < r.x + r.width && r.x < x + width && y < r.y + r.height && r.y < y + height;
        }

        boolean contains(Rect r) {
            return x <= r.x
                    && y <= r.y
                    && x + width >= r.x + r.width
                    && y + height >= r.y + r.height;
        }
    }

    private Rect rect(String id, GlyphBanks.Point p) {
        var tile = current.pixels.get(id);
        return tile == null || p == null
                ? null
                : new Rect(p.x(), p.y(), tile.width(), tile.height());
    }

    private GlyphBanks.Entry entryAt(double x, double y) {
        var p = slotAt(x, y);
        if (p == null) return null;
        return current.entries.stream()
                .filter(e -> {
                    var r = rect(e.id(), current.positions.get(e.id()));
                    return r != null && r.contains(p.x(), p.y());
                })
                .findFirst()
                .orElse(null);
    }

    private void selectArea(double x1, double y1, double x2, double y2) {
        double left = (Math.min(x1, x2) + atlas.getLayoutX()) / pixelScale,
                right = (Math.max(x1, x2) + atlas.getLayoutX()) / pixelScale,
                top = (Math.min(y1, y2) + atlas.getLayoutY()) / pixelScale,
                bottom = (Math.max(y1, y2) + atlas.getLayoutY()) / pixelScale;
        selected.clear();
        current.positions.forEach((id, p) -> {
            var r = rect(id, p);
            if (r != null
                    && r.x() < right
                    && r.x() + r.width() > left
                    && r.y() < bottom
                    && r.y() + r.height() > top) selected.add(id);
        });
        selectedEntry = null;
    }

    private void moveGroup(GlyphBanks.Point source, GlyphBanks.Point destination) {
        if (current == null
                || current.locked
                || selected.isEmpty()
                || source == null
                || destination == null
                || source.equals(destination)) return;
        int dx = destination.x() - source.x(), dy = destination.y() - source.y();
        var next = new LinkedHashMap<>(current.positions);
        var displaced = new LinkedHashMap<String, GlyphBanks.Point>();
        var predecessor = new HashMap<GlyphBanks.Point, GlyphBanks.Point>();
        for (String id : selected) {
            var p = current.positions.get(id);
            int x = p.x() + dx, y = p.y() + dy;
            if (x < 0 || y < 0) {
                moveIssue = context.text("banks.moveOutside");
                return;
            }
            var dest = new GlyphBanks.Point(x, y);
            var target = rect(id, dest);
            if (target == null) return;
            predecessor.put(dest, p);
            for (var other : current.positions.entrySet())
                if (!selected.contains(other.getKey())) {
                    var overlap = rect(other.getKey(), other.getValue());
                    if (overlap != null && target.overlaps(overlap)) {
                        if (!target.equals(overlap)
                                || displaced.putIfAbsent(other.getKey(), p) != null) {
                            moveIssue = context.text("banks.moveOutside");
                            return;
                        }
                    }
                }
            next.put(id, dest);
        }
        displaced.replaceAll((id, hole) -> {
            while (predecessor.containsKey(hole)) hole = predecessor.get(hole);
            return hole;
        });
        next.putAll(displaced);
        var ids = new ArrayList<>(next.keySet());
        for (int i = 0; i < ids.size(); i++)
            for (int j = i + 1; j < ids.size(); j++) {
                var a = rect(ids.get(i), next.get(ids.get(i)));
                var b = rect(ids.get(j), next.get(ids.get(j)));
                if (a != null && b != null && a.overlaps(b)) {
                    moveIssue = context.text("banks.moveOutside");
                    return;
                }
            }
        current.undo.push(current.snapshot());
        current.positions = next;
        resizeAtlas();
    }

    private GlyphBanks.Point selectionAnchor() {
        if (current == null || selected.isEmpty()) return null;
        int x = Integer.MAX_VALUE, y = Integer.MAX_VALUE;
        for (var id : selected) {
            var p = current.positions.get(id);
            if (p != null) {
                x = Math.min(x, p.x());
                y = Math.min(y, p.y());
            }
        }
        return x == Integer.MAX_VALUE ? null : new GlyphBanks.Point(x, y);
    }

    private void chooseMove() {
        if (current == null || current.locked || selected.isEmpty()) return;
        choosingMove = true;
        selection.setText(context.text("atlas.chooseDestination"));
    }

    private void deleteSelection() {
        if (current == null || current.locked || selected.isEmpty()) return;
        current.undo.push(current.snapshot());
        removeSelected();
        draw();
    }

    private void removeSelected() {
        current.entries.removeIf(e -> {
            if (!selected.contains(e.id())) return false;
            current.positions.remove(e.id());
            current.images.remove(e.id());
            current.pixels.remove(e.id());
            current.copies.remove(e.path());
            return true;
        });
        selected.clear();
        selectedEntry = null;
    }

    private void copySelection(boolean cut) {
        if (current == null || selected.isEmpty() || cut && current.locked) return;
        var anchor = selectionAnchor();
        var tiles = new ArrayList<ClipTile>();
        for (var entry : current.entries)
            if (selected.contains(entry.id())) {
                var p = current.positions.get(entry.id());
                tiles.add(
                        new ClipTile(
                                entry,
                                current.images.get(entry.id()),
                                current.pixels.get(entry.id()),
                                current.copies.getOrDefault(entry.path(), entry.path()),
                                p.x() - anchor.x(),
                                p.y() - anchor.y()));
            }
        clipboard =
                new AtlasClip(
                        current.bank.reference(), current.bank.tileSize(), List.copyOf(tiles), cut);
        if (cut) {
            current.undo.push(current.snapshot());
            removeSelected();
            draw();
        }
    }

    private void paste() {
        if (current == null || current.locked || clipboard == null || targetSlot == null) return;
        if (!clipboard.bank().equals(current.bank.reference())
                || clipboard.tileSize() != current.bank.tileSize()) {
            report.accept(new IllegalStateException(context.text("atlas.clipboardBank")));
            return;
        }
        var targets = new ArrayList<Rect>();
        for (var tile : clipboard.tiles()) {
            if (tile.pixels() == null) return;
            targets.add(
                    new Rect(
                            targetSlot.x() + tile.dx(),
                            targetSlot.y() + tile.dy(),
                            tile.pixels().width(),
                            tile.pixels().height()));
        }
        var removed = new HashSet<String>();
        for (var e : current.positions.entrySet()) {
            var r = rect(e.getKey(), e.getValue());
            if (r == null) continue;
            for (var t : targets)
                if (r.overlaps(t)) {
                    if (!t.contains(r)) {
                        report.accept(
                                new IllegalArgumentException(context.text("banks.moveOutside")));
                        return;
                    }
                    removed.add(e.getKey());
                }
        }
        current.undo.push(current.snapshot());
        selected.clear();
        selected.addAll(removed);
        removeSelected();
        for (var tile : clipboard.tiles()) {
            var entry = tile.entry();
            if (!clipboard.cut()) {
                String path = "copy-" + UUID.randomUUID() + ".png";
                String id =
                        "art-"
                                + UUID.nameUUIDFromBytes(
                                                path.getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))
                                        .toString()
                                        .replace("-", "");
                entry = new GlyphBanks.Entry(id, entry.index(), path, null, null, entry.label());
                current.copies.put(path, tile.source());
            } else if (!entry.path().equals(tile.source()))
                current.copies.put(entry.path(), tile.source());
            current.entries.add(entry);
            if (tile.image() != null) current.images.put(entry.id(), tile.image());
            if (tile.pixels() != null) {
                current.pixels.put(entry.id(), tile.pixels());
                current.tileColors.put(entry.id(), colorsOf(tile.pixels()));
            }
            current.positions.put(
                    entry.id(),
                    new GlyphBanks.Point(targetSlot.x() + tile.dx(), targetSlot.y() + tile.dy()));
            selected.add(entry.id());
        }
        selectedEntry = null;
        if (clipboard.cut()) clipboard = null;
        resizeAtlas();
    }

    private void undo() {
        if (current == null || current.locked || busy || current.undo.isEmpty()) return;
        current.restore(current.undo.pop());
        resizeAtlas();
        if (clipboard != null && clipboard.cut()) clipboard = null;
        selected.retainAll(current.positions.keySet());
        selectedEntry = null;
        draw();
    }

    private void selectPalette(GlyphBanks.Palette palette) {
        if (current == null) return;
        current.previewPalette = palette == null ? null : palette.id();
        draw();
    }

    private void beginGroup(GlyphBanks.Palette original) {
        if (current == null
                || current.locked
                || current.dirty()
                || busy
                || groupRecovering
                || groupDraft != null) return;
        current.previewPalette = original == null ? null : original.id();
        groupDraft = new GroupDraft(original);
        if (original != null) original.artifacts().forEach(this::toggleGroupTile);
        selected.clear();
        selectedEntry = null;
        choosingMove = false;
        paletteCards.beginEditing(original);
        draw();
    }

    private void deleteGroup(GlyphBanks.Palette original) {
        if (current == null
                || current.locked
                || current.dirty()
                || busy
                || groupRecovering
                || groupDraft != null
                || current.palettes.stream().noneMatch(p -> p.id().equals(original.id()))) return;
        var target = current;
        var before = target.palettes;
        target.palettes = before.stream().filter(p -> !p.id().equals(original.id())).toList();
        choosingMove = false;
        enqueueGroup(
                new GroupChange(
                        target,
                        original.scheme(),
                        original.artifacts(),
                        List.of(),
                        true,
                        null,
                        before));
        draw();
    }

    private void deleteVariant(GlyphBanks.Palette variant) {
        if (current == null
                || current.locked
                || current.dirty()
                || busy
                || groupRecovering
                || groupDraft != null
                || variant.original()
                || current.palettes.stream().noneMatch(p -> p.id().equals(variant.id()))) return;
        var target = current;
        var before = target.palettes;
        target.palettes = before.stream().filter(p -> !p.id().equals(variant.id())).toList();
        enqueueGroup(
                new GroupChange(
                        target, variant.scheme(), List.of(), List.of(), true, variant, before));
        draw();
    }

    private void saveVariant(GlyphBanks.Palette variant, boolean creating) {
        if (current == null
                || current.locked
                || current.dirty()
                || busy
                || groupRecovering
                || groupDraft != null
                || variant.original()
                || current.palettes.stream()
                        .noneMatch(p -> p.original() && p.scheme().equals(variant.scheme())))
            return;
        var target = current;
        var before = target.palettes;
        var updated = new ArrayList<>(before);
        int index = -1;
        for (int i = 0; i < updated.size(); i++)
            if (updated.get(i).id().equals(variant.id())) {
                index = i;
                break;
            }
        if (creating && index >= 0 || !creating && index < 0) return;
        if (creating) updated.add(variant);
        else updated.set(index, variant);
        target.palettes = List.copyOf(updated);
        target.previewPalette = variant.id();
        enqueueGroup(
                new GroupChange(
                        target, variant.scheme(), List.of(), List.of(), false, variant, before));
        draw();
    }

    private void enqueueGroup(GroupChange change) {
        groupQueue.addLast(change);
        if (!groupSyncPending) {
            groupSyncPending = true;
            paletteCards.setPending(true);
            syncNextGroup();
        }
    }

    private void syncNextGroup() {
        var change = groupQueue.peekFirst();
        if (change == null) return;
        try {
            CompletableFuture.runAsync(
                            () -> {
                                if (change.variant == null)
                                    banks.saveGroup(
                                            change.target.bank.reference(),
                                            change.name,
                                            change.expected,
                                            change.tiles,
                                            change.remove);
                                else if (change.remove)
                                    banks.deletePalette(
                                            change.target.bank.reference(), change.variant);
                                else
                                    banks.savePalette(
                                            change.target.bank.reference(),
                                            change.variant.id(),
                                            change.variant.name(),
                                            change.variant.colors(),
                                            change.variant.published(),
                                            change.variant.scheme());
                            },
                            worker)
                    .whenComplete((ignored, failure) ->
                            Platform.runLater(() -> {
                                if (failure != null) {
                                    failGroupQueue(change, failure);
                                    return;
                                }
                                groupQueue.removeFirst();
                                assetsChanged.run();
                                if (!groupQueue.isEmpty()) {
                                    syncNextGroup();
                                    return;
                                }
                                try {
                                    CompletableFuture.supplyAsync(
                                                    () ->
                                                            banks.paletteInventory(
                                                                    change.target.bank.reference()),
                                                    worker)
                                            .whenComplete((palettes, readFailure) ->
                                                    Platform.runLater(() -> {
                                                        if (!groupQueue.isEmpty()) {
                                                            syncNextGroup();
                                                            return;
                                                        }
                                                        if (readFailure == null)
                                                            change.target.loadPalettes(palettes);
                                                        else report.accept(readFailure);
                                                        groupSyncPending = false;
                                                        paletteCards.setPending(false);
                                                        draw();
                                                        finishGroupSync(readFailure == null);
                                                    }));
                                } catch (RuntimeException readFailure) {
                                    groupSyncPending = false;
                                    paletteCards.setPending(false);
                                    draw();
                                    report.accept(readFailure);
                                    finishGroupSync(false);
                                }
                            }));
        } catch (RuntimeException failure) {
            failGroupQueue(change, failure);
        }
    }

    private void failGroupQueue(GroupChange change, Throwable failure) {
        change.target.palettes = change.before;
        change.target.pendingGroup = null;
        change.target.pendingGroupName = null;
        groupQueue.clear();
        groupRecovering = true;
        if (groupDraft != null) {
            groupDraft = null;
            paletteCards.endEditing();
        }
        draw();
        report.accept(new IllegalStateException(context.text("banks.groupSyncFailed"), failure));
        try {
            CompletableFuture.supplyAsync(
                            () -> banks.paletteInventory(change.target.bank.reference()), worker)
                    .whenComplete((palettes, readFailure) ->
                            Platform.runLater(() -> {
                                if (readFailure == null) change.target.loadPalettes(palettes);
                                else report.accept(readFailure);
                                groupRecovering = false;
                                groupSyncPending = false;
                                paletteCards.setPending(false);
                                draw();
                                finishGroupSync(false);
                            }));
        } catch (RuntimeException readFailure) {
            groupRecovering = false;
            groupSyncPending = false;
            paletteCards.setPending(false);
            draw();
            report.accept(readFailure);
            finishGroupSync(false);
        }
    }

    private void finishGroupSync(boolean success) {
        var navigate = leaveAfterGroupSave;
        leaveAfterGroupSave = null;
        var close = closeAfterGroupSync;
        closeAfterGroupSync = null;
        if (close != null) {
            close.accept(success);
            if (!success) resumeInvalidation();
        } else {
            if (success && navigate != null && !hasDraft()) navigate.run();
            resumeInvalidation();
        }
    }

    private void resumeInvalidation() {
        if (pendingInvalidation) {
            pendingInvalidation = false;
            loaded = false;
            if (isSelected()) refresh();
        }
    }

    private static Set<Integer> colorsOf(GlyphBanks.Tile tile) {
        var colors = new LinkedHashSet<Integer>();
        if (tile != null) for (int color : tile.argb()) colors.add(color);
        return colors;
    }

    private Set<Integer> tileColors(String id) {
        return current.tileColors.computeIfAbsent(id, key -> colorsOf(current.pixels.get(key)));
    }

    private void updateBankColors() {
        if (current == null) {
            if (colorsDraft != null) {
                bankColors.show(Set.of());
                colorsDraft = null;
                displayedImages = Map.of();
            }
            return;
        }
        if (colorsDraft == current && displayedImages.equals(current.images)) return;
        var colors = new HashSet<Integer>();
        current.images.keySet().forEach(id -> colors.addAll(tileColors(id)));
        bankColors.show(colors);
        colorsDraft = current;
        displayedImages = Map.copyOf(current.images);
    }

    private void toggleGroupTile(String id) {
        boolean adding = groupDraft.tiles.add(id);
        if (!adding) groupDraft.tiles.remove(id);
        for (var color : tileColors(id)) {
            int count = groupDraft.colors.getOrDefault(color, 0) + (adding ? 1 : -1);
            if (count == 0) groupDraft.colors.remove(color);
            else groupDraft.colors.put(color, count);
        }
    }

    private List<GlyphBanks.Palette> projectGroup(Draft target, String name, List<String> tiles) {
        var originals = new LinkedHashMap<String, GlyphBanks.Palette>();
        var members = new LinkedHashMap<String, Set<String>>();
        for (var palette : target.palettes)
            if (palette.original()) {
                originals.put(palette.scheme(), palette);
                members.put(palette.scheme(), new LinkedHashSet<>(palette.artifacts()));
            }
        members.computeIfAbsent(name, ignored -> new LinkedHashSet<>());
        for (var entry : members.entrySet())
            if (!entry.getKey().equals(name)) entry.getValue().removeAll(tiles);
        members.put(name, new LinkedHashSet<>(tiles));
        var bases = new ArrayList<GlyphBanks.Palette>();
        var variations = new ArrayList<GlyphBanks.Palette>();
        for (var entry : members.entrySet()) {
            String scheme = entry.getKey();
            var ids = entry.getValue();
            var previous = originals.get(scheme);
            var variants =
                    target.palettes.stream()
                            .filter(p -> !p.original() && p.scheme().equals(scheme))
                            .toList();
            if (ids.isEmpty()) {
                if (!variants.isEmpty())
                    throw new IllegalStateException(context.text("banks.groupHasVariants"));
                continue;
            }
            var needed = new LinkedHashSet<Long>();
            for (var tile : target.entries)
                if (ids.contains(tile.id()))
                    for (int argb : tileColors(tile.id()))
                        needed.add(((long) (argb & 0xffffff) << 8) | ((argb >>> 24) & 255));
            if (needed.size() > 24)
                throw new IllegalStateException(
                        context.text("banks.groupColorCount", needed.size()));
            var old = previous == null ? List.<Long>of() : previous.colors();
            var ordered = new ArrayList<Long>();
            for (var color : old) if (needed.contains(color)) ordered.add(color);
            for (var color : needed) if (!ordered.contains(color)) ordered.add(color);
            var artifacts = ids.stream().sorted().toList();
            bases.add(
                    new GlyphBanks.Palette(
                            "original:" + scheme,
                            "Original · " + scheme,
                            ordered,
                            true,
                            true,
                            scheme,
                            artifacts));
            for (var variant : variants) {
                var mapped = new ArrayList<Long>();
                for (var color : ordered) {
                    int index = old.indexOf(color);
                    mapped.add(
                            index >= 0 && index < variant.colors().size()
                                    ? variant.colors().get(index)
                                    : color);
                }
                variations.add(
                        new GlyphBanks.Palette(
                                variant.id(),
                                variant.name(),
                                mapped,
                                false,
                                variant.published(),
                                scheme,
                                artifacts));
            }
        }
        bases.addAll(variations);
        return List.copyOf(bases);
    }

    private boolean validGroup() {
        if (groupDraft == null || current == null || groupDraft.tiles.isEmpty()) return false;
        String name = paletteCards.editingName();
        if (name.isEmpty()
                || groupDraft.original == null
                        && current.palettes.stream()
                                .anyMatch(p -> p.original() && p.scheme().equals(name)))
            return false;
        if (groupDraft.tiles.stream()
                .anyMatch(id ->
                        !current.images.containsKey(id)
                                || current.images.get(id).getPixelReader() == null)) return false;
        return groupDraft.colors.size() <= 24;
    }

    private void save() {
        if (current == null || busy) return;
        if (groupDraft != null) {
            if (!validGroup()) return;
            var target = current;
            var group = groupDraft;
            String name = paletteCards.editingName();
            var expected = group.original == null ? List.<String>of() : group.original.artifacts();
            var tiles = List.copyOf(group.tiles);
            var before = target.palettes;
            try {
                target.palettes = projectGroup(target, name, tiles);
            } catch (IllegalStateException failure) {
                report.accept(failure);
                return;
            }
            groupDraft = null;
            paletteCards.endEditing();
            enqueueGroup(new GroupChange(target, name, expected, tiles, false, null, before));
            draw();
            paletteCards.selectGroup(name);
            return;
        }
        saveAtlas(() -> {});
    }

    private void saveAtlas(Runnable onSaved) {
        if (!current.dirty()) return;
        var target = current;
        var before = Map.copyOf(target.baseline);
        var next = Map.copyOf(target.positions);
        boolean composition = !target.entries.equals(target.baselineEntries);
        var paths = target.entries.stream().map(GlyphBanks.Entry::path).toList();
        var copies = Map.copyOf(target.copies);
        var remaining = List.copyOf(target.entries);
        run(
                () -> {
                    if (composition) {
                        if (!banks.saveAtlasPixels(
                                target.bank.reference(),
                                paths,
                                copies,
                                before,
                                next,
                                uses ->
                                        AtlasReplacementDialog.choose(
                                                context, pane, remaining, next, uses))) return null;
                    } else if (!banks.saveAtlasPixels(
                            target.bank.reference(), paths, copies, before, next, uses -> Map.of()))
                        return null;
                    return composition
                            ? banks.paletteInventory(target.bank.reference())
                            : target.inventory;
                },
                palettes -> {
                    if (palettes == null) return;
                    target.baseline = next;
                    target.baselineEntries = List.copyOf(target.entries);
                    target.baselineImages = Map.copyOf(target.images);
                    target.baselinePixels = Map.copyOf(target.pixels);
                    target.copies.clear();
                    if (composition) target.loadPalettes(palettes);
                    if (composition) {
                        target.undo.clear();
                        clipboard = null;
                    }
                    assetsChanged.run();
                    draw();
                    onSaved.run();
                });
    }

    private void cancel() {
        if (busy) return;
        if (soundDirty()) {
            soundArea.cancel();
            resumeInvalidation();
            return;
        }
        if (current == null) return;
        if (groupDraft != null) {
            groupDraft = null;
            paletteCards.endEditing();
            draw();
            if (pendingInvalidation) {
                pendingInvalidation = false;
                refresh();
            }
            return;
        }
        current.entries = new ArrayList<>(current.baselineEntries);
        current.images = new HashMap<>(current.baselineImages);
        current.pixels = new HashMap<>(current.baselinePixels);
        current.positions = new LinkedHashMap<>(current.baseline);
        current.copies.clear();
        current.undo.clear();
        clipboard = null;
        selected.retainAll(current.positions.keySet());
        selectedEntry = null;
        draw();
    }

    private void updateActions() {
        if (soundArea != null) soundArea.setDisable(busy);
        boolean dirty = current != null && current.dirty();
        boolean grouping = groupDraft != null, blocked = busy || loading || groupSyncPending;
        save.setDisable(blocked || current == null || current.locked || grouping || !dirty);
        cancel.setDisable(blocked || grouping || !dirty);
        if (paletteCards != null && grouping) paletteCards.groupActions(validGroup(), busy);
        lock.setDisable(blocked || current == null || grouping);
        tree.setDisable(busy || groupSyncPending || grouping);
        search.setDisable(busy || groupSyncPending || grouping);
        var row = selectedBank();
        for (var button : hierarchyControls) {
            boolean unavailable =
                    switch (button.getId()) {
                        case "banks-delete" ->
                                row == null
                                        || soundDirty()
                                        || dirty
                                        || current != null && current.locked;
                        case "banks-dependencies" -> row == null;
                        default -> false;
                    };
            button.setDisable(blocked || grouping || unavailable);
        }
        commandButtons.forEach((key, button) -> {
            boolean unavailable = current == null || blocked || grouping;
            if (!unavailable) {
                if (key.equals("undo")) unavailable = current.locked || current.undo.isEmpty();
                else if (key.equals("copy")) unavailable = selected.isEmpty();
                else if (key.equals("paste"))
                    unavailable =
                            current.locked
                                    || clipboard == null
                                    || !clipboard.bank().equals(current.bank.reference())
                                    || targetSlot == null;
                else unavailable = current.locked || selected.isEmpty();
            }
            button.setDisable(unavailable);
        });
    }

    private void updateDetailsSheet() {
        String address = current.bank.address(assetsRoot).substring("assets.".length());
        footerInformation.set(projectName + " / assets." + address);
        sheet.show(
                new BankDetailsSheet.Content(
                        address,
                        current.details.name(),
                        current.details.description(),
                        "banks.specialization." + current.bank.specialization().manifestValue(),
                        current.bank.preload(),
                        current.bank.included(),
                        current.dirty() || groupDraft != null,
                        !current.locked && groupDraft == null && !groupSyncPending));
    }

    private void draw() {
        if (atlasScroll == null) return;
        atlasView.layoutCanvas();
        var g = atlas.getGraphicsContext2D();
        g.setImageSmoothing(false);
        g.setFill(Color.web("#20242a"));
        g.fillRect(0, 0, atlas.getWidth(), atlas.getHeight());
        updateActions();
        updateCoordinates();
        updateBankColors();
        hasBank.set(current != null);
        atlasView.setContent(current != null);
        if (currentSound != null) return;
        if (current == null) {
            footerInformation.set(projectName);
            atlasView.setImages(Map.of());
            selection.setText("");
            sheet.clear();
            tileSize.setText("");
            capacity.setProgress(0);
            paletteCards.show(null, List.of(), List.of(), null, false, null);
            return;
        }
        updateDetailsSheet();
        tileSize.setText(
                current.bank.specialization() == AssetStudioGlyphSpecialization.TILESET
                        ? current.bank.tileSize() + " × " + current.bank.tileSize()
                        : context.text(
                                "banks.specialization."
                                        + current.bank.specialization().manifestValue()));
        var usage = GlyphPixelUsage.measure(current.entries, current.pixels);
        capacity.setProgress(usage.isPresent() ? (double) usage.getAsLong() / 262144 : -1);
        capacityTip.setText(
                usage.isPresent()
                        ? usage.getAsLong() + " / 262144 pixels"
                        : context.text("banks.glyph.capacityUnknown"));
        capacity.setAccessibleText(capacityTip.getText());
        var chosen =
                current.palettes.stream()
                        .filter(p -> p.id().equals(current.previewPalette))
                        .findFirst()
                        .orElse(null);
        if (chosen == null) current.previewPalette = null;
        var master =
                chosen == null
                        ? null
                        : current.palettes.stream()
                                .filter(p -> p.original() && p.scheme().equals(chosen.scheme()))
                                .findFirst()
                                .orElse(null);
        var colored = master == null ? Set.<String>of() : new HashSet<>(master.artifacts());
        lock.setSelected(current.locked);
        lock.setGraphic(current.locked ? lockClosed : lockOpen);
        if (groupDraft == null)
            paletteCards.show(
                    current.bank,
                    current.palettes,
                    current.entries,
                    current.inventory,
                    current.locked || current.dirty() || groupRecovering,
                    current.previewPalette);
        var byPoint = new HashMap<GlyphBanks.Point, Image>();
        current.positions.forEach((id, p) -> {
            var image = displayImage(id, chosen, master, colored);
            if (image != null) byPoint.put(p, image);
        });
        atlasView.setImages(byPoint);
        g.setFill(Color.web("#303640"));
        g.fillRect(0, 0, atlas.getWidth(), atlas.getHeight());
        g.save();
        g.translate(-atlas.getLayoutX(), -atlas.getLayoutY());
        current.positions.forEach((id, p) -> {
            var image = displayImage(id, chosen, master, colored);
            var r = rect(id, p);
            if (image != null
                    && r != null
                    && r.x() * pixelScale < atlas.getLayoutX() + atlas.getWidth()
                    && (r.x() + r.width()) * pixelScale > atlas.getLayoutX()
                    && r.y() * pixelScale < atlas.getLayoutY() + atlas.getHeight()
                    && (r.y() + r.height()) * pixelScale > atlas.getLayoutY())
                g.drawImage(
                        image,
                        r.x() * pixelScale,
                        r.y() * pixelScale,
                        r.width() * pixelScale,
                        r.height() * pixelScale);
        });
        if (groupDraft != null) {
            paletteCards.previewGroup(groupDraft.tiles.size(), groupDraft.colors.keySet());
            for (String id : groupDraft.tiles) {
                var r = rect(id, current.positions.get(id));
                if (r == null) continue;
                double x = r.x() * pixelScale,
                        y = r.y() * pixelScale,
                        w = r.width() * pixelScale,
                        h = r.height() * pixelScale;
                g.setFill(Color.color(.2, .8, .4, .32));
                g.fillRect(x, y, w, h);
                g.setStroke(Color.LIMEGREEN);
                g.setLineWidth(2);
                g.strokeRect(x, y, w, h);
            }
        }
        for (String id : selected) {
            var r = rect(id, current.positions.get(id));
            if (r == null) continue;
            double x = r.x() * pixelScale,
                    y = r.y() * pixelScale,
                    w = r.width() * pixelScale,
                    h = r.height() * pixelScale;
            g.setFill(Color.color(1, 0, 0, .35));
            g.fillRect(x, y, w, h);
            g.setStroke(Color.RED);
            g.setLineWidth(1);
            g.strokeRect(x, y, w, h);
            if (dragging && !marquee) {
                var from = slotAt(pressX, pressY);
                var to = slotAt(pointerX, pointerY);
                if (from != null && to != null) {
                    double nx = x + (to.x() - from.x()) * pixelScale,
                            ny = y + (to.y() - from.y()) * pixelScale;
                    var image = displayImage(id, chosen, master, colored);
                    if (image != null) {
                        g.setGlobalAlpha(.75);
                        g.drawImage(image, nx, ny, w, h);
                        g.setGlobalAlpha(1);
                    }
                    g.setStroke(Color.RED);
                    g.strokeRect(nx, ny, w, h);
                }
            }
        }
        if (dragging && marquee) {
            g.setStroke(Color.RED);
            g.setLineWidth(1);
            g.strokeRect(
                    atlas.getLayoutX() + Math.min(pressX, pointerX),
                    atlas.getLayoutY() + Math.min(pressY, pointerY),
                    Math.abs(pointerX - pressX),
                    Math.abs(pointerY - pressY));
        }
        if (moveIssue != null) selection.setText(moveIssue);
        else if (selectedEntry != null && current.positions.containsKey(selectedEntry.id()))
            selection.setText(
                    context.text(
                            "banks.selectedSlot",
                            current.positions.get(selectedEntry.id()),
                            selectedEntry.label()));
        else selection.setText("");
        g.restore();
    }

    private Image displayImage(
            String id, GlyphBanks.Palette chosen, GlyphBanks.Palette master, Set<String> colored) {
        var original = current.images.get(id);
        if (original == null
                || chosen == null
                || chosen.original()
                || master == null
                || !colored.contains(id)) return original;
        var tile = current.pixels.get(id);
        return tile == null
                ? original
                : current.preview.render(tile, master.colors(), chosen.colors());
    }

    private <T> void run(Supplier<T> operation, Consumer<T> done) {
        run(operation, done, Function.identity());
    }

    private <T> void run(
            Supplier<T> operation, Consumer<T> done, Function<Throwable, Throwable> describe) {
        if (busy || groupSyncPending) return;
        busy = true;
        tree.setDisable(true);
        updateActions();
        try {
            CompletableFuture.supplyAsync(operation, worker)
                    .whenComplete((value, failure) ->
                            Platform.runLater(() -> {
                                busy = false;
                                tree.setDisable(false);
                                try {
                                    if (failure != null) report.accept(describe.apply(failure));
                                    else
                                        try {
                                            done.accept(value);
                                        } catch (RuntimeException problem) {
                                            report.accept(describe.apply(problem));
                                        }
                                } finally {
                                    updateActions();
                                    if (pendingInvalidation && !busy) {
                                        pendingInvalidation = false;
                                        loaded = false;
                                        if (isSelected()) refresh();
                                    }
                                }
                            }));
        } catch (RuntimeException failure) {
            busy = false;
            tree.setDisable(false);
            updateActions();
            report.accept(describe.apply(failure));
        }
    }
}
