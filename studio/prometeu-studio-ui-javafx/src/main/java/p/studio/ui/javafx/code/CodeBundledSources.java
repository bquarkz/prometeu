package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.event.EventTarget;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectBundledSources.Family;
import p.studio.api.project.ProjectSourceReader;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeBundledSources extends BorderPane {
    enum Status {
        LOADING,
        AVAILABLE,
        UNAVAILABLE
    }

    record Row(
            String id,
            String label,
            String path,
            Family family,
            CodeIcon icon,
            ProjectBundledSources.Role role,
            Status status,
            String diagnostic,
            List<Row> children) {}

    private static final class ModuleBranch {
        private final Map<String, ModuleBranch> children = new LinkedHashMap<>();
        private ProjectBundledSources.Module module;
    }

    private final AppearanceContext appearance;
    private final ProjectBundledSources.Selection selection;
    private final CodeDocumentDiagnostics documentDiagnostics;
    private final TreeView<Row> tree = new TreeView<>();
    private final TextField filter = new TextField();
    private final Label status = new Label();
    private final CodeTreeExpansion<Row> expansion;
    private String beforeFilterSelection;
    private boolean filtering;
    private boolean composing;
    private List<Row> roots = List.of();
    private Map<String, CodeTreeCell.Issues> descendantDiagnostics = Map.of();
    private Status loadStatus;
    private Consumer<ProjectSourceReader.Request> openSource;

    CodeBundledSources(AppearanceContext appearance, ProjectBundledSources.Selection selection) {
        this(appearance, selection, null, new CodeDocumentDiagnostics(), ignored -> {});
    }

    CodeBundledSources(
            AppearanceContext appearance,
            ProjectBundledSources.Selection selection,
            List<String> initialExpansion,
            CodeDocumentDiagnostics documentDiagnostics,
            Consumer<List<String>> onExpansionChanged) {
        this.appearance = appearance;
        this.selection = selection;
        this.documentDiagnostics = documentDiagnostics;
        expansion =
                new CodeTreeExpansion<>(
                        appearance,
                        tree,
                        "dependencies",
                        Row::id,
                        initialExpansion,
                        onExpansionChanged);
        setId("code-bundled-sources");
        setMinSize(0, 0);
        getStyleClass().add("code-navigation");
        filter.setId("code-bundled-sources-filter");
        filter.addEventFilter(
                InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                event -> composing = !event.getComposed().isEmpty());
        filter.focusedProperty()
                .addListener((observable, before, focused) -> {
                    if (!focused) {
                        composing = false;
                    }
                });
        tree.setId("code-bundled-sources-tree");
        tree.setShowRoot(false);
        tree.setMinSize(0, 0);
        tree.getStyleClass().add("code-bundled-sources-tree");
        tree.setCellFactory(view -> new SourceCell());
        tree.setOnKeyPressed(event -> {
            var selected = tree.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null && open(selected.getValue())) {
                event.consume();
            }
        });

        status.setId("code-bundled-sources-status");
        status.setMinWidth(0);
        status.setMaxWidth(Double.MAX_VALUE);
        status.setWrapText(false);
        final var heading = new VBox(expansion.header(filter), status);
        heading.getStyleClass().add("code-navigation-header");
        setTop(heading);
        setCenter(tree);

        final ChangeListener<String> filterChanged =
                (observable, before, after) -> {
                    final boolean nextFiltering = !after.isBlank();
                    if (!filtering && !nextFiltering) {
                        return;
                    }
                    if (!filtering) {
                        beforeFilterSelection = selectedId();
                    }
                    final var requestedSelection =
                            nextFiltering ? selectedId() : beforeFilterSelection;
                    filtering = nextFiltering;
                    rebuild(requestedSelection);
                };
        filter.textProperty().addListener(filterChanged);
        appearance.observe(() -> {
            filter.setPromptText(appearance.text("code.sources.filter.prompt"));
            filter.setAccessibleText(appearance.text("code.sources.filter"));
            tree.setAccessibleText(appearance.text("code.bundled.sources"));
            refreshStatus();
            tree.refresh();
        });
        appearance.onClose(() -> {
            filter.textProperty().removeListener(filterChanged);
            tree.setRoot(null);
            tree.setCellFactory(null);
            tree.setOnKeyPressed(null);
            openSource = null;
            roots = List.of();
            descendantDiagnostics = Map.of();
        });
    }

    void refreshDiagnostics() {
        indexDiagnostics();
        tree.refresh();
    }

    private void indexDiagnostics() {
        descendantDiagnostics =
                documentDiagnostics.descendants(roots, Row::id, Row::children, this::diagnostics);
    }

    private CodeDocumentDiagnostics.Observation diagnostics(Row row) {
        return row.role() == null ? null : documentDiagnostics.installed(row.id());
    }

    void configureOpening(Consumer<ProjectSourceReader.Request> callback) {
        openSource = callback;
    }

    void onFilterChanged(Runnable action) {
        ChangeListener<String> changed = (observable, before, after) -> action.run();
        filter.textProperty().addListener(changed);
        appearance.onClose(() -> filter.textProperty().removeListener(changed));
    }

    boolean isLoading() {
        return loadStatus == Status.LOADING;
    }

    boolean reveal(String sourceId) {
        if (!containsSource(roots, sourceId)) {
            return false;
        }
        filter.clear();
        var target = findSource(tree.getRoot(), sourceId);
        if (target == null) {
            return false;
        }
        for (var parent = target.getParent(); parent != null; parent = parent.getParent()) {
            parent.setExpanded(true);
        }
        tree.getSelectionModel().select(target);
        tree.scrollTo(tree.getRow(target));
        tree.requestFocus();
        return true;
    }

    private static boolean containsSource(List<Row> rows, String id) {
        return rows.stream()
                .anyMatch(row -> isSource(row, id) || containsSource(row.children(), id));
    }

    private static TreeItem<Row> findSource(TreeItem<Row> branch, String id) {
        if (branch == null) {
            return null;
        }
        if (branch.getValue() != null && isSource(branch.getValue(), id)) {
            return branch;
        }
        for (var child : branch.getChildren()) {
            var found = findSource(child, id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static boolean isSource(Row row, String id) {
        return row.role() != null && row.status() == Status.AVAILABLE && row.id().equals(id);
    }

    private boolean open(Row row) {
        if (openSource == null
                || row == null
                || row.role() == null
                || row.status() != Status.AVAILABLE) {
            return false;
        }
        openSource.accept(new ProjectSourceReader.InstalledSource(row.id()));
        return true;
    }

    void showLoading() {
        show(List.of(), Status.LOADING);
    }

    void showUnavailable() {
        show(List.of(), Status.UNAVAILABLE);
    }

    void show(ProjectBundledSources.Snapshot snapshot) {
        if (selection.equals(snapshot.selection())) {
            show(snapshot.roots(), Status.AVAILABLE);
        } else {
            showUnavailable();
        }
    }

    private void show(List<ProjectBundledSources.Root> installed, Status state) {
        loadStatus = state;
        final var selectedId = selectedId();
        final var byFamily = new EnumMap<Family, ProjectBundledSources.Root>(Family.class);
        installed.forEach(root -> byFamily.put(root.family(), root));
        final var rows = new ArrayList<Row>();
        for (final var family : Family.values()) {
            final var found = byFamily.get(family);
            final var name = family == Family.SDK ? "SDK" : "Core";
            final var available =
                    found != null && found.state() == ProjectBundledSources.State.AVAILABLE;
            final var children =
                    available ? familyChildren(family, found.modules()) : List.<Row>of();
            final var rowStatus =
                    available
                            ? Status.AVAILABLE
                            : state == Status.LOADING ? Status.LOADING : Status.UNAVAILABLE;
            rows.add(
                    new Row(
                            "family:" + family.name(),
                            name,
                            null,
                            family,
                            family == Family.SDK
                                    ? CodeIcon.DEPENDENCY_SDK
                                    : CodeIcon.DEPENDENCY_CORE,
                            null,
                            rowStatus,
                            found == null ? null : found.diagnostic().orElse(null),
                            children));
        }
        roots = List.copyOf(rows);
        indexDiagnostics();
        rebuild(selectedId);
        refreshStatus();
    }

    private static List<Row> familyChildren(
            Family family, List<ProjectBundledSources.Module> modules) {
        final var root = new ModuleBranch();
        for (final var module : modules) {
            var branch = root;
            for (final var segment : module.pathSegments()) {
                branch = branch.children.computeIfAbsent(segment, ignored -> new ModuleBranch());
            }
            branch.module = module;
        }
        return moduleChildren(root, family, List.of());
    }

    private static List<Row> moduleChildren(
            ModuleBranch branch, Family family, List<String> segments) {
        final var children = new ArrayList<Row>();
        for (final var entry : branch.children.entrySet()) {
            final var nested = new ArrayList<>(segments);
            nested.add(entry.getKey());
            final var node = entry.getValue();
            final var id = node.module == null ? groupId(family, nested) : node.module.id();
            children.add(
                    new Row(
                            id,
                            entry.getKey(),
                            logicalPath(family, nested),
                            family,
                            node.module == null ? CodeIcon.FILES : CodeIcon.MODULE,
                            null,
                            Status.AVAILABLE,
                            null,
                            moduleChildren(node, family, nested)));
        }
        if (branch.module != null) {
            for (final var source : branch.module.sources()) {
                children.add(
                        new Row(
                                source.id(),
                                source.name(),
                                logicalPath(family, segments) + "/" + source.name(),
                                family,
                                source.role() == ProjectBundledSources.Role.MODULE_SURFACE
                                        ? CodeIcon.SURFACE_FILE
                                        : CodeIcon.FILE,
                                source.role(),
                                Status.AVAILABLE,
                                null,
                                List.of()));
            }
        }
        return List.copyOf(children);
    }

    private static String logicalPath(Family family, List<String> segments) {
        final var root = family == Family.SDK ? "SDK" : "Core";
        return segments.isEmpty() ? root : root + "/" + String.join("/", segments);
    }

    private static String groupId(Family family, List<String> segments) {
        final var id = new StringBuilder("folder:").append(family.name());
        segments.forEach(
                segment -> id.append(':').append(segment.length()).append(':').append(segment));
        return id.toString();
    }

    private void rebuild(String selectedId) {
        final var root = new TreeItem<Row>();
        root.setExpanded(true);
        final var query = filter.getText().strip().toLowerCase(Locale.ROOT);
        for (final var item : roots) {
            root.getChildren().add(branch(item, query, true));
        }
        expansion.show(root, filtering);
        if (selectedId != null) {
            for (int i = 0; i < tree.getExpandedItemCount(); i++) {
                final var candidate = tree.getTreeItem(i);
                if (candidate.getValue().id().equals(selectedId)) {
                    tree.getSelectionModel().select(i);
                    break;
                }
            }
        }
    }

    private TreeItem<Row> branch(Row row, String query, boolean fixedRoot) {
        final boolean matches =
                query.isEmpty() || contains(row.label(), query) || contains(row.path(), query);
        final var item = new TreeItem<>(row);
        for (final var child : row.children()) {
            final var branch = branch(child, matches ? "" : query, false);
            if (branch != null) {
                item.getChildren().add(branch);
            }
        }
        if (!fixedRoot && !matches && item.getChildren().isEmpty()) {
            return null;
        }
        item.setExpanded(!item.isLeaf() && (filtering || expansion.isExpanded(row.id())));
        return item;
    }

    private static boolean contains(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query);
    }

    private void refreshStatus() {
        final boolean loading = loadStatus == Status.LOADING;
        status.setText(loading ? appearance.text("code.bundled.loading") : "");
        status.setVisible(loading);
        status.setManaged(loading);
    }

    ObservableValue<TreeItem<Row>> selectedItemProperty() {
        return tree.getSelectionModel().selectedItemProperty();
    }

    private String selectedId() {
        final var item = selectedItemProperty().getValue();
        return item == null || item.getValue() == null ? null : item.getValue().id();
    }

    boolean isFilterComposing(EventTarget target) {
        return composing && target == filter;
    }

    void focusNavigation() {
        tree.requestFocus();
    }

    CodeSources.SelectionInfo selectionInfo() {
        final var item = selectedItemProperty().getValue();
        final var row = item == null ? null : item.getValue();
        if (row == null) {
            final var label = appearance.text("code.dependencies");
            return new CodeSources.SelectionInfo(
                    label, label + "\n" + provenance(), List.of(CodeIcon.DEPENDENCIES));
        }
        final var parts = description(row);
        final var icons = new ArrayList<>(List.of(row.icon(), CodeIcon.LOCK_BADGE));
        if (row.status() == Status.UNAVAILABLE) {
            icons.add(CodeIcon.ERROR_BADGE);
        }
        if (row.diagnostic() != null) {
            final var detail = String.join("\n", parts) + "\n" + row.diagnostic();
            return new CodeSources.SelectionInfo(String.join(" · ", parts), detail, icons);
        }
        return new CodeSources.SelectionInfo(
                String.join(" · ", parts), String.join("\n", parts), icons);
    }

    private List<String> description(Row row) {
        final var parts = new ArrayList<String>();
        parts.add(row.path() == null ? row.label() : row.path());
        parts.add(appearance.text("code.bundled.readOnly"));
        if (row.role() != null) {
            parts.add(
                    appearance.text(
                            row.role() == ProjectBundledSources.Role.MODULE_SURFACE
                                    ? "code.solution.surface"
                                    : "code.solution.source"));
        }
        parts.add(provenance());
        if (row.status() == Status.LOADING) {
            parts.add(appearance.text("code.bundled.loading"));
        } else if (row.status() == Status.UNAVAILABLE) {
            parts.add(appearance.text("code.bundled.unavailable"));
        }
        return parts;
    }

    private String provenance() {
        return appearance.text(
                "code.bundled.provenance",
                selection.languageId(),
                Integer.toString(selection.stdlibVersion()),
                selection.target().name());
    }

    private final class SourceCell extends CodeTreeCell<CodeBundledSources.Row> {
        SourceCell() {
            super(appearance);
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == 2
                        && open(getItem())) {
                    event.consume();
                }
            });
        }

        @Override
        protected CodeTreeCell.Row describe(CodeBundledSources.Row row) {
            final var statuses = EnumSet.of(CodeTreeCell.Status.READ_ONLY);
            final var details = description(row);
            if (row.status() == CodeBundledSources.Status.UNAVAILABLE) {
                statuses.add(CodeTreeCell.Status.ERROR);
                final var message =
                        row.diagnostic() == null
                                ? appearance.text("code.bundled.unavailable")
                                : row.diagnostic();
                details.add(appearance.text("code.tree.ownError", message));
            }
            final var observation = diagnostics(row);
            if (observation != null) {
                observation.issues().describeAnalysis(appearance, statuses, details);
            }
            descendantDiagnostics
                    .getOrDefault(row.id(), CodeTreeCell.Issues.NONE)
                    .describeDescendantAnalysis(appearance, statuses, details);
            return new CodeTreeCell.Row(row.label(), row.icon(), statuses, details);
        }
    }
}
