package p.studio.ui.javafx.code;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.CallHierarchyLanguage;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeCallHierarchy implements AutoCloseable {
    private record Row(CodeCallHierarchyGraph.Key key, String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    record Result(
            HighlightSnapshot snapshot,
            ProjectHighlightView view,
            DeclarationStatus status,
            List<CodeCallHierarchyGraph.Key> roots,
            CodeCallHierarchyGraph graph) {}

    private final Supplier<CodeConsultationInput> source;
    private final CodeNavigation navigation;
    private final AppearanceContext appearance;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());
    private Executor executor;
    private CodeHighlightContext context;
    private CodeConsultationInput input;
    private AtomicBoolean cancelled = new AtomicBoolean(true);
    private int caret;
    private long captureGeneration;
    private Result published;
    private final CodeSourceObservation sourceObservation =
            new CodeSourceObservation(Platform::runLater);
    private Dialog<Void> dialog;
    private ComboBox<Row> roots;
    private Label status;
    private TreeView<Row> incoming;
    private TreeView<Row> outgoing;

    CodeCallHierarchy(
            Supplier<CodeConsultationInput> source,
            CodeNavigation navigation,
            AppearanceContext appearance) {
        this.source = source;
        this.navigation = navigation;
        this.appearance = appearance;
    }

    void configure(Executor next) {
        executor = next;
        invalidate();
    }

    void catalog(LanguageCatalog next) {
        catalog = next;
        invalidate();
    }

    void context(ProjectHighlightContext next) {
        closeContext();
        if (next != null) {
            var bridge =
                    CodeHighlightContext.consultation(next, () -> Platform.runLater(this::refresh));
            context = bridge;
        }
        invalidate();
    }

    void refresh() {
        if (input != null
                && (!input.equals(source.get())
                        || !context.isGenerationCurrent(captureGeneration)
                        || (published == null && caret != input.area().getCaretPosition())
                        || (published != null && !context.isCurrent(published.snapshot())))) {
            invalidate();
        }
    }

    void invalidate() {
        sourceObservation.close();
        cancelled.set(true);
        input = null;
        published = null;
        if (dialog != null) {
            roots.getItems().clear();
            roots.setDisable(true);
            incoming.setRoot(null);
            outgoing.setRoot(null);
            showStatus("stale");
        }
    }

    void open(Window owner) {
        if (owner == null) return;
        var current = source.get();
        if (current == null) return;
        if (dialog != null) dialog.close();
        var popup = new Dialog<Void>();
        var child = appearance.child();
        popup.initOwner(owner);
        popup.initModality(Modality.NONE);
        popup.setTitle(child.text("code.structure.callHierarchy"));
        var pane = popup.getDialogPane();
        child.attach(pane);
        pane.setId("code-call-hierarchy-dialog");
        pane.getButtonTypes().add(ButtonType.CLOSE);
        roots = new ComboBox<>();
        roots.setId("code-call-hierarchy-roots");
        roots.setAccessibleText(child.text("code.callHierarchy.target"));
        roots.setMaxWidth(Double.MAX_VALUE);
        roots.setDisable(true);
        roots.valueProperty().addListener((observable, before, after) -> selectRoot(after));
        status = new Label();
        status.setWrapText(true);
        incoming = tree("incoming");
        outgoing = tree("outgoing");
        var callers = new Tab(child.text("code.callHierarchy.incoming"), incoming);
        var callees = new Tab(child.text("code.callHierarchy.outgoing"), outgoing);
        var directions = new TabPane(callers, callees);
        directions.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(directions, Priority.ALWAYS);
        var content = new VBox(8, roots, status, directions);
        content.setPrefSize(650, 400);
        pane.setContent(content);
        popup.setResizable(true);
        dialog = popup;
        popup.setOnHidden(event -> {
            if (dialog == popup) {
                dialog = null;
                invalidate();
            }
            child.close();
        });
        popup.show();
        start(current);
    }

    private TreeView<Row> tree(String key) {
        var tree = new TreeView<Row>();
        tree.setId("code-call-hierarchy-" + key);
        tree.setAccessibleText(appearance.text("code.callHierarchy." + key));
        tree.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER
                    && visit(tree.getSelectionModel().getSelectedItem())) event.consume();
        });
        tree.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY
                    && event.getClickCount() == 2
                    && event.getTarget() instanceof javafx.scene.Node node
                    && insideTreeCell(node)
                    && visit(tree.getSelectionModel().getSelectedItem())) event.consume();
        });
        return tree;
    }

    private static boolean insideTreeCell(javafx.scene.Node node) {
        for (var current = node; current != null; current = current.getParent()) {
            if (current instanceof javafx.scene.control.TreeCell<?> cell) return !cell.isEmpty();
        }
        return false;
    }

    private void start(CodeConsultationInput current) {
        var language = catalog.find(current.language()).flatMap(LanguageProvider::callHierarchy);
        var bridge = context;
        if (bridge == null || executor == null || language.isEmpty()) {
            showStatus("unavailable");
            return;
        }
        input = current;
        caret = current.area().getCaretPosition();
        captureGeneration = bridge.generation();
        int offset = caret;
        var token = new AtomicBoolean();
        cancelled = token;
        showStatus("pending");
        try {
            CompletableFuture.supplyAsync(
                            () -> resolve(current, offset, bridge, language.orElseThrow(), token),
                            executor)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (token.get()
                                        || cancelled != token
                                        || input != current
                                        || dialog == null
                                        || bridge != context) return;
                                if (!current.equals(source.get())
                                        || current.area().getCaretPosition() != offset
                                        || (result != null
                                                && !bridge.isCurrent(result.snapshot()))) {
                                    invalidate();
                                } else if (failure != null) {
                                    showStatus("failed");
                                } else if (result == null) {
                                    showStatus("unavailable");
                                } else {
                                    publish(result);
                                }
                            }));
        } catch (RejectedExecutionException stopped) {
            showStatus("unavailable");
        }
    }

    static Result resolve(
            CodeConsultationInput input,
            int offset,
            CodeHighlightContext bridge,
            CallHierarchyLanguage language,
            AtomicBoolean token) {
        var snapshot = input.capture(bridge, token::get).orElse(null);
        if (token.get() || snapshot == null) return null;
        var view = bridge.view(snapshot).orElse(null);
        var raw = snapshot.document().text();
        if (view == null || !input.text().equals(CodeConsultationInput.normalize(raw))) return null;
        int position = CodeConsultationInput.rawOffset(raw, offset);
        if (position < 0) return null;
        var unconfirmedSurfaces = new HashSet<Path>();
        for (var item : view.sources()) {
            if (token.get()) return null;
            if (item.role() == ProjectHighlightSourceRole.MODULE_SURFACE
                    && !view.moduleSurfaceConfirmed(item)) unconfirmedSurfaces.add(item.path());
        }
        var semanticSources =
                unconfirmedSurfaces.isEmpty()
                        ? snapshot
                        : new HighlightSnapshot(
                                snapshot.document(),
                                snapshot.sources().stream()
                                        .filter(item -> !unconfirmedSurfaces.contains(item.path()))
                                        .toList(),
                                snapshot.contextIdentity());
        boolean complete = bridge.isComplete(snapshot) && unconfirmedSurfaces.isEmpty();
        var result =
                language.resolve(
                        new DeclarationSnapshot(
                                semanticSources,
                                position,
                                view.availability().sourceInventoryComplete()),
                        token::get);
        var state = result.status();
        var targets =
                new LinkedHashMap<CodeCallHierarchyGraph.Key, CodeCallHierarchyGraph.Destination>();
        var confirmedRoots = new LinkedHashSet<CodeCallHierarchyGraph.Key>();
        var edges = new ArrayList<CodeCallHierarchyGraph.Edge>();
        if (state == DeclarationStatus.FOUND
                || state == DeclarationStatus.PARTIAL
                || state == DeclarationStatus.NO_RESULT
                || state == DeclarationStatus.ALREADY_DECLARATION) {
            var sources = new HashMap<Path, ProjectHighlightSource>();
            var duplicated = new HashSet<Path>();
            for (var item : view.sources()) {
                if (token.get()) return null;
                if (sources.putIfAbsent(item.path(), item) != null) duplicated.add(item.path());
            }
            duplicated.forEach(sources::remove);
            var rejected = new HashSet<CodeCallHierarchyGraph.Key>();
            var positions = new CodeNavigationTargets();
            for (var root : result.roots()) {
                if (token.get()) return null;
                var key = add(root, targets, rejected, sources, view, positions);
                if (key == null) complete = false;
                else confirmedRoots.add(key);
            }
            for (var edge : result.edges()) {
                if (token.get()) return null;
                var caller = add(edge.caller(), targets, rejected, sources, view, positions);
                var callee = add(edge.callee(), targets, rejected, sources, view, positions);
                var site = add(edge.site(), targets, rejected, sources, view, positions);
                if (caller == null || callee == null || site == null) complete = false;
                else edges.add(new CodeCallHierarchyGraph.Edge(caller, callee, site));
            }
            if (!complete) state = DeclarationStatus.PARTIAL;
        }
        if (token.get() || !bridge.isCurrentOnDisk(snapshot, token::get) || token.get())
            return null;
        return new Result(
                snapshot,
                view,
                state,
                List.copyOf(confirmedRoots),
                new CodeCallHierarchyGraph(targets, edges));
    }

    private static CodeCallHierarchyGraph.Key add(
            DeclarationTarget target,
            Map<CodeCallHierarchyGraph.Key, CodeCallHierarchyGraph.Destination> destinations,
            Set<CodeCallHierarchyGraph.Key> rejected,
            Map<Path, ProjectHighlightSource> sources,
            ProjectHighlightView view,
            CodeNavigationTargets positions) {
        var key = CodeCallHierarchyGraph.Key.of(target);
        if (destinations.containsKey(key)) return key;
        if (rejected.contains(key)) return null;
        var source = sources.get(key.source());
        var definition =
                source == null
                                || source.role() == ProjectHighlightSourceRole.MODULE_SURFACE
                                        && !view.moduleSurfaceConfirmed(source)
                        ? null
                        : positions.target(source, key.start(), key.end(), "");
        if (definition == null) {
            rejected.add(key);
            return null;
        }
        destinations.put(
                key, new CodeCallHierarchyGraph.Destination(definition, source, target.label()));
        return key;
    }

    private void publish(Result result) {
        published = result;
        var bridge = context;
        sourceObservation.watch(
                changed -> bridge.observeDependencySources(result.snapshot(), changed),
                this::invalidate);
        showStatus(
                switch (result.status()) {
                    case FAILED -> "failed";
                    case PARTIAL -> "partial";
                    case NO_RESULT, FOUND, ALREADY_DECLARATION ->
                            result.roots().isEmpty() ? "empty" : "";
                    default -> "unavailable";
                });
        roots.getItems()
                .setAll(result.roots().stream().map(key -> declarationRow(result, key)).toList());
        if (!roots.getItems().isEmpty()) {
            roots.setDisable(false);
            roots.getSelectionModel().selectFirst();
            if (roots.getItems().size() > 1) roots.requestFocus();
            else incoming.requestFocus();
        }
    }

    private static Row declarationRow(Result result, CodeCallHierarchyGraph.Key key) {
        var destination = result.graph().destination(key);
        return new Row(
                key, destination.label() + " · " + CodeSourceLabel.location(destination.source()));
    }

    private void selectRoot(Row selected) {
        var result = published;
        if (selected == null || result == null) return;
        incoming.setRoot(
                branch(
                        result,
                        selected.key(),
                        List.of(),
                        CodeCallHierarchyGraph.Direction.INCOMING,
                        Set.of()));
        outgoing.setRoot(
                branch(
                        result,
                        selected.key(),
                        List.of(),
                        CodeCallHierarchyGraph.Direction.OUTGOING,
                        Set.of()));
        incoming.getRoot().setExpanded(true);
        outgoing.getRoot().setExpanded(true);
    }

    private TreeItem<Row> branch(
            Result result,
            CodeCallHierarchyGraph.Key key,
            List<CodeCallHierarchyGraph.Key> sites,
            CodeCallHierarchyGraph.Direction direction,
            Set<CodeCallHierarchyGraph.Key> parents) {
        var row = declarationRow(result, key);
        boolean recursive = parents.contains(key);
        var item =
                new TreeItem<>(
                        recursive
                                ? new Row(
                                        key,
                                        row.text()
                                                + " · "
                                                + appearance.text("code.callHierarchy.recursive"))
                                : row);
        var children =
                recursive
                        ? List.<CodeCallHierarchyGraph.Branch>of()
                        : result.graph().branches(key, direction);
        if (sites.isEmpty() && children.isEmpty()) return item;
        item.getChildren().add(new TreeItem<>());
        item.expandedProperty()
                .addListener((observable, before, expanded) -> {
                    if (!expanded
                            || item.getChildren().getFirst().getValue() != null
                            || published != result) return;
                    item.getChildren().clear();
                    for (var site : sites) {
                        var destination = result.graph().destination(site);
                        var target = destination.target();
                        var position = target.start();
                        item.getChildren()
                                .add(
                                        new TreeItem<>(
                                                new Row(
                                                        site,
                                                        appearance.text("code.callHierarchy.site")
                                                                + " · "
                                                                + CodeSourceLabel.location(
                                                                        destination.source())
                                                                + ":"
                                                                + (position.line() + 1)
                                                                + ":"
                                                                + (position.character() + 1))));
                    }
                    var ancestors = new HashSet<>(parents);
                    ancestors.add(key);
                    for (var child : children)
                        item.getChildren()
                                .add(
                                        branch(
                                                result,
                                                child.target(),
                                                child.sites(),
                                                direction,
                                                ancestors));
                });
        return item;
    }

    private boolean visit(TreeItem<Row> selected) {
        var result = published;
        var current = input;
        var bridge = context;
        if (selected == null
                || selected.getValue() == null
                || result == null
                || current == null
                || bridge == null
                || !current.equals(source.get())
                || !bridge.isCurrent(result.snapshot())) return false;
        var destination = result.graph().destination(selected.getValue().key());
        if (destination == null) return false;
        var owner = dialog;
        // Admitting the destination can clear the rendered tree before navigation finishes.
        // The captured view, dialog lifetime, and navigation intent govern the visit itself.
        navigation.visitCapturedTarget(
                destination.target(),
                destination.source(),
                bridge,
                result.snapshot(),
                result.view(),
                () -> bridge == context && owner == dialog && current.equals(source.get()));
        return true;
    }

    private void showStatus(String key) {
        status.setText(key.isEmpty() ? "" : appearance.text("code.callHierarchy." + key));
        status.setVisible(!key.isEmpty());
        status.setManaged(!key.isEmpty());
    }

    private void closeContext() {
        var previous = context;
        context = null;
        if (previous != null) {
            try {
                previous.close();
            } catch (Exception ignored) {
                // The bridge invalidates its captures before detaching its observer.
            }
        }
    }

    @Override
    public void close() {
        invalidate();
        if (dialog != null) dialog.close();
        closeContext();
    }
}
