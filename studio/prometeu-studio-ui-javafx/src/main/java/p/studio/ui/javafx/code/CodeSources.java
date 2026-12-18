package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.event.EventTarget;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.InputMethodEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceReader;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeSources extends BorderPane {
    /** Branch identity stays distinct from the optional document identity. */
    record Item(
            String id,
            String label,
            String labelKey,
            String path,
            String origin,
            boolean readOnly,
            String error,
            CodeDocuments.Document document,
            List<Item> children,
            ProjectFiles.Kind fileKind,
            SolutionRow solution,
            boolean fileActionsAllowed) {
        Item(
                String id,
                String label,
                String labelKey,
                String path,
                String origin,
                boolean readOnly,
                String error,
                CodeDocuments.Document document,
                List<Item> children,
                ProjectFiles.Kind fileKind,
                SolutionRow solution) {
            this(
                    id, label, labelKey, path, origin, readOnly, error, document, children,
                    fileKind, solution, true);
        }

        Item(
                String id,
                String label,
                String labelKey,
                String path,
                String origin,
                boolean readOnly,
                String error,
                CodeDocuments.Document document,
                List<Item> children) {
            this(
                    id, label, labelKey, path, origin, readOnly, error, document, children, null,
                    null, false);
        }

        Item {
            // Document access drives both the row indicator and the opened editor.
            if (document != null) {
                readOnly = document.readOnly();
            }
            children = List.copyOf(children);
        }
    }

    record SolutionRow(
            ProjectSolution.GroupKind groupKind,
            List<String> groups,
            List<ProjectSolution.Participation> contexts,
            String sourceId) {
        SolutionRow(
                ProjectSolution.GroupKind groupKind,
                List<String> groups,
                List<ProjectSolution.Participation> contexts) {
            this(groupKind, groups, contexts, null);
        }

        SolutionRow {
            groups = List.copyOf(groups);
        }
    }

    record SelectionInfo(String text, String detail, List<CodeIcon> icons) {}

    private final AppearanceContext appearance;
    private final Predicate<String> modifiedDocument;
    private final CodeDocumentDiagnostics documentDiagnostics;
    private final TextField filter = new TextField();
    private final TreeView<Item> tree = new TreeView<>();
    private final Label status = new Label();
    private final Tooltip solutionStatusHint = new Tooltip();
    private final CodeTreeExpansion<Item> expansion;
    private final Map<String, String> openedBranches = new HashMap<>();
    private List<Item> items = List.of();
    private String selectedId;
    private boolean filtering;
    private boolean composing;
    private boolean fileBrowser;
    private final Map<String, CodeTreeCell.Issues> descendantIssues = new HashMap<>();
    private Map<String, CodeTreeCell.Issues> descendantDiagnostics = Map.of();
    private ProjectSolution.Snapshot solution;
    private boolean solutionRefreshing;
    private Consumer<ProjectSourceReader.Request> openSource;
    private Function<Item, ContextMenu> contextMenu;
    private ContextMenu openMenu;

    CodeSources(
            AppearanceContext appearance,
            Consumer<CodeDocuments.Document> open,
            Predicate<String> modifiedDocument,
            CodeDocumentDiagnostics documentDiagnostics,
            String navigator,
            List<String> initialExpansion,
            Consumer<List<String>> onExpansionChanged) {
        this.appearance = appearance;
        this.modifiedDocument = modifiedDocument;
        this.documentDiagnostics = documentDiagnostics;
        expansion =
                new CodeTreeExpansion<>(
                        appearance,
                        tree,
                        navigator,
                        Item::id,
                        initialExpansion,
                        onExpansionChanged);
        setId("code-sources");
        getStyleClass().add("code-navigation");
        setMinSize(0, 0);

        filter.setId("code-sources-filter");
        filter.addEventFilter(
                InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                event -> composing = !event.getComposed().isEmpty());
        filter.focusedProperty()
                .addListener((observable, before, focused) -> {
                    if (!focused) {
                        composing = false;
                    }
                });
        tree.setId("code-sources-tree");
        tree.setShowRoot(false);
        tree.setMinSize(0, 0);
        tree.setCellFactory(view -> new SourceCell(item -> open(item, open)));
        tree.setOnContextMenuRequested(event ->
                showContextMenu(
                        event,
                        tree,
                        event.isKeyboardTrigger()
                                        && tree.getSelectionModel().getSelectedItem() != null
                                ? tree.getSelectionModel().getSelectedItem().getValue()
                                : null));
        status.setOnContextMenuRequested(event -> showContextMenu(event, status, null));
        tree.setOnKeyPressed(event -> {
            var selected = tree.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER
                    && selected != null
                    && openable(selected.getValue())) {
                open(selected.getValue(), open);
                event.consume();
            }
        });
        status.setId("code-sources-status");
        status.setWrapText(true);
        solutionStatusHint.setWrapText(true);
        solutionStatusHint.setMaxWidth(420);
        var header = new VBox(expansion.header(filter), status);
        header.getStyleClass().add("code-navigation-header");
        setTop(header);
        setCenter(tree);
        ChangeListener<String> changeFilter =
                (observable, before, after) -> {
                    boolean nextFiltering = !after.isBlank();
                    if (!filtering && !nextFiltering) {
                        return;
                    }
                    if (!filtering) {
                        selectedId = selectedBranchId();
                    }
                    String selection = nextFiltering && filtering ? selectedBranchId() : selectedId;
                    filtering = nextFiltering;
                    rebuild(selection);
                };
        filter.textProperty().addListener(changeFilter);
        appearance.onClose(() -> {
            filter.textProperty().removeListener(changeFilter);
            tree.setOnKeyPressed(null);
            tree.setOnContextMenuRequested(null);
            status.setOnContextMenuRequested(null);
            if (openMenu != null) openMenu.hide();
            contextMenu = null;
            tree.setCellFactory(null);
            tree.setRoot(null);
            solutionStatusHint.hide();
            items = List.of();
            solution = null;
            openSource = null;
            openedBranches.clear();
            descendantIssues.clear();
            descendantDiagnostics = Map.of();
        });
        appearance.observe(() -> {
            filter.setPromptText(appearance.text("code.sources.filter.prompt"));
            filter.setAccessibleText(appearance.text("code.sources.filter"));
            tree.setAccessibleText(appearance.text("code.sources"));
            if (filtering) {
                rebuild(selectedBranchId());
            } else {
                tree.refresh();
                refreshStatus();
            }
        });
    }

    void refreshRows() {
        tree.refresh();
    }

    void refreshDiagnostics() {
        indexDiagnostics();
        refreshRows();
    }

    private void indexDiagnostics() {
        descendantDiagnostics =
                documentDiagnostics.descendants(items, Item::id, Item::children, this::diagnostics);
    }

    private CodeDocumentDiagnostics.Observation diagnostics(Item item) {
        return item.fileKind() == ProjectFiles.Kind.FILE
                        || item.solution() != null && item.solution().sourceId() != null
                ? documentDiagnostics.project(item.path())
                : null;
    }

    void showFiles(List<ProjectFiles.Entry> entries) {
        if (!fileBrowser) {
            tree.getStyleClass().add("code-files-tree");
        }
        fileBrowser = true;
        show(entries.stream().map(CodeSources::fileItem).toList());
    }

    void showSolution(ProjectSolution.Snapshot snapshot) {
        if (solution == null) {
            tree.getStyleClass().add("code-solution-tree");
            status.setWrapText(false);
            status.setMinWidth(0);
            status.setMaxWidth(Double.MAX_VALUE);
        }
        solution = snapshot;
        solutionRefreshing = false;
        final var groups = new HashMap<String, List<ProjectSolution.Group>>();
        for (final var group : snapshot.groups()) {
            groups.computeIfAbsent(group.parentId().orElse(""), ignored -> new ArrayList<>())
                    .add(group);
        }
        final var occurrences = new HashMap<String, List<ProjectSolution.Occurrence>>();
        for (final var occurrence : snapshot.occurrences()) {
            occurrences
                    .computeIfAbsent(occurrence.groupId().orElse(""), ignored -> new ArrayList<>())
                    .add(occurrence);
        }
        show(solutionChildren("", List.of(), groups, occurrences));
    }

    void setSolutionRefreshing(boolean refreshing) {
        solutionRefreshing = refreshing;
        if (solution != null) {
            refreshStatus();
        }
    }

    private static List<Item> solutionChildren(
            String parent,
            List<String> groupNames,
            Map<String, List<ProjectSolution.Group>> groups,
            Map<String, List<ProjectSolution.Occurrence>> occurrences) {
        final var children = new ArrayList<Item>();
        final var rootFiles = new ArrayList<Item>();
        for (final var group : groups.getOrDefault(parent, List.of())) {
            final var path = new ArrayList<>(groupNames);
            path.add(group.name());
            final var members = solutionChildren(group.id(), path, groups, occurrences);
            if (group.presentation() == ProjectSolution.GroupPresentation.ROOT_CONTENTS) {
                for (final var member : members) {
                    if (member.path() == null) {
                        children.add(member);
                    } else {
                        rootFiles.add(member);
                    }
                }
            } else {
                children.add(
                        new Item(
                                group.id(),
                                group.name(),
                                null,
                                null,
                                null,
                                false,
                                null,
                                null,
                                members,
                                null,
                                new SolutionRow(group.kind(), path, List.of())));
            }
        }
        if (parent.isEmpty()) {
            children.sort(
                    Comparator.comparing(Item::label, String.CASE_INSENSITIVE_ORDER)
                            .thenComparing(Item::id));
        }
        final var placed = occurrences.getOrDefault(parent, List.of());
        final var seenNames = new HashSet<String>();
        final var duplicateNames = new HashSet<String>();
        for (final var occurrence : placed) {
            final var name = occurrence.source().name();
            if (!seenNames.add(name)) {
                duplicateNames.add(name);
            }
        }
        final var sources =
                placed.stream()
                        .map(occurrence ->
                                solutionSource(
                                        parent,
                                        groupNames,
                                        occurrence,
                                        duplicateNames.contains(occurrence.source().name())))
                        .toList();
        if (parent.isEmpty()
                && (!children.isEmpty() || !rootFiles.isEmpty())
                && !sources.isEmpty()) {
            children.add(
                    new Item(
                            "solution-ungrouped",
                            null,
                            "code.solution.ungrouped",
                            null,
                            null,
                            false,
                            null,
                            null,
                            sources,
                            null,
                            new SolutionRow(null, List.of(), List.of())));
        } else {
            children.addAll(sources);
        }
        children.addAll(rootFiles);
        return children;
    }

    private static Item solutionSource(
            String parent,
            List<String> groupNames,
            ProjectSolution.Occurrence occurrence,
            boolean homonym) {
        final var source = occurrence.source();
        final var branch = "source:" + parent.length() + ":" + parent + source.id();
        final var label =
                occurrence.groupId().isEmpty() || homonym ? source.relativePath() : source.name();
        return new Item(
                branch,
                label,
                null,
                source.relativePath(),
                null,
                false,
                null,
                null,
                List.of(),
                null,
                new SolutionRow(null, groupNames, occurrence.participations(), source.id()));
    }

    private static Item fileItem(ProjectFiles.Entry entry) {
        return new Item(
                entry.relativePath(),
                entry.name(),
                null,
                entry.relativePath(),
                null,
                entry.studioManaged(),
                entry.unreadable() ? "code.files.unreadable" : null,
                null,
                entry.children().stream().map(CodeSources::fileItem).toList(),
                entry.kind(),
                null,
                entry.fileActionsAllowed());
    }

    void show(List<Item> items) {
        if (!filtering && !this.items.isEmpty()) {
            selectedId = selectedBranchId();
        }
        this.items = List.copyOf(items);
        descendantIssues.clear();
        this.items.forEach(this::indexIssues);
        indexDiagnostics();
        rebuild(filtering ? selectedBranchId() : selectedId);
    }

    private CodeTreeCell.Issues indexIssues(Item item) {
        var descendants = CodeTreeCell.Issues.NONE;
        for (final var child : item.children()) {
            descendants = descendants.add(indexIssues(child));
        }
        if (!descendants.equals(CodeTreeCell.Issues.NONE)) {
            descendantIssues.put(item.id(), descendants);
        }
        return item.error() == null ? descendants : descendants.add(new CodeTreeCell.Issues(1, 0));
    }

    boolean reveal(CodeDocuments.Document document, CodeDocumentRef reference) {
        Item target;
        if (document.sourceOrigin() == null) {
            var preferredBranch = openedBranches.get(document.id());
            target =
                    findSource(
                            items,
                            item ->
                                    previewOpenable(item)
                                            && item.document().id().equals(document.id())
                                            && (preferredBranch == null
                                                    || preferredBranch.equals(item.id())));
            if (target == null && preferredBranch != null) {
                target =
                        findSource(
                                items,
                                item ->
                                        previewOpenable(item)
                                                && item.document().id().equals(document.id()));
            }
        } else {
            var sourceId =
                    reference != null && reference.kind() == CodeDocumentRef.Kind.SOLUTION
                            ? reference.value()
                            : null;
            target =
                    sourceId == null
                            ? null
                            : findSource(
                                    items,
                                    item ->
                                            item.solution() != null
                                                    && sourceId.equals(item.solution().sourceId()));
            if (target == null) {
                target =
                        findSource(
                                items,
                                item ->
                                        (item.fileKind() == ProjectFiles.Kind.FILE
                                                        || item.solution() != null
                                                                && item.solution().sourceId()
                                                                        != null)
                                                && document.path().equals(item.path()));
            }
        }
        if (target == null) {
            return false;
        }
        filter.clear();
        var branch = findBranch(tree.getRoot(), target.id());
        if (branch == null) {
            return false;
        }
        for (var parent = branch.getParent(); parent != null; parent = parent.getParent()) {
            parent.setExpanded(true);
        }
        tree.getSelectionModel().select(branch);
        tree.scrollTo(tree.getRow(branch));
        focusNavigation();
        return true;
    }

    void onFilterChanged(Runnable action) {
        ChangeListener<String> changed = (observable, before, after) -> action.run();
        filter.textProperty().addListener(changed);
        appearance.onClose(() -> filter.textProperty().removeListener(changed));
    }

    boolean isFilterComposing(EventTarget target) {
        return composing && target == filter;
    }

    void focusNavigation() {
        if (tree.isVisible()) {
            tree.requestFocus();
        } else {
            status.requestFocus();
        }
    }

    private String selectedBranchId() {
        var selected = tree.getSelectionModel().getSelectedItem();
        return selected == null ? null : selected.getValue().id();
    }

    private void rebuild(String selection) {
        var root = new TreeItem<Item>();
        root.setExpanded(true);
        String query = filter.getText().strip().toLowerCase(Locale.ROOT);
        for (var item : items) {
            var branch = makeBranch(item, query);
            if (branch != null) {
                root.getChildren().add(branch);
            }
        }
        expansion.show(root, filtering);
        var selected = findBranch(root, selection);
        if (selected != null && tree.getRow(selected) >= 0) {
            tree.getSelectionModel().select(selected);
        }
        refreshStatus();
    }

    private TreeItem<Item> makeBranch(Item item, String query) {
        var branch = new TreeItem<>(item);
        boolean matches =
                query.isEmpty() || contains(label(item), query) || contains(item.path(), query);
        for (var child : item.children()) {
            var result = makeBranch(child, matches ? "" : query);
            if (result != null) {
                branch.getChildren().add(result);
            }
        }
        if (!matches && branch.getChildren().isEmpty()) {
            return null;
        }
        branch.setExpanded(!branch.isLeaf() && (filtering || expansion.isExpanded(item.id())));
        return branch;
    }

    private void refreshStatus() {
        boolean available = !items.isEmpty();
        boolean noMatches = available && filtering && tree.getRoot().getChildren().isEmpty();
        setShown(filter, available);
        setShown(tree, available);
        status.setFocusTraversable(!available);
        if (solution != null) {
            refreshSolutionStatus(available, noMatches);
            return;
        }
        setShown(status, !available || noMatches);
        if (!available) {
            status.setText(
                    appearance.text(
                            fileBrowser ? "code.files.empty" : "code.sources.unavailable.detail"));
        } else if (noMatches) {
            status.setText(
                    appearance.text(
                            fileBrowser ? "code.files.noMatches" : "code.sources.noMatches"));
        }
    }

    private void refreshSolutionStatus(boolean available, boolean noMatches) {
        final var summaries = new ArrayList<String>();
        final var details = new ArrayList<String>();
        if (solutionRefreshing) {
            final var message = appearance.text("code.solution.refreshing");
            summaries.add(message);
            details.add(message);
        }
        if (solution.state() == ProjectSolution.State.UNAVAILABLE) {
            final var message = appearance.text("code.solution.unavailable");
            summaries.add(message);
            details.add(message);
        } else if (solution.state() == ProjectSolution.State.PARTIAL) {
            summaries.add(appearance.text("code.solution.partial"));
            details.add(appearance.text("code.solution.partial.detail"));
        }
        solution.organizationFailure()
                .ifPresent(failure -> {
                    final var message = appearance.text("code.solution.fallback");
                    summaries.add(message);
                    details.add(message);
                    details.add(solutionIssue(failure));
                });
        if (summaries.isEmpty() && !available) {
            final var message = appearance.text("code.solution.empty");
            summaries.add(message);
            details.add(message);
        }
        if (noMatches) {
            final var message = appearance.text("code.sources.noMatches");
            summaries.add(message);
            details.add(message);
        }
        solution.diagnostics().forEach(diagnostic -> details.add(solutionIssue(diagnostic)));
        for (final var target : solution.targets()) {
            for (final var diagnostic : target.diagnostics()) {
                details.add(
                        appearance.text(
                                "code.solution.targetDetail",
                                targetName(target.id()),
                                solutionIssue(diagnostic)));
            }
        }
        final var description = String.join("\n", details);
        status.setText(String.join(" · ", summaries));
        status.setAccessibleText(description);
        solutionStatusHint.setText(description);
        status.setTooltip(summaries.isEmpty() ? null : solutionStatusHint);
        setShown(status, !summaries.isEmpty());
    }

    private static String solutionIssue(ProjectSolution.Diagnostic diagnostic) {
        return diagnostic
                .detail()
                .map(detail -> diagnostic.message() + "\n" + detail)
                .orElse(diagnostic.message());
    }

    private String targetName(String id) {
        return "production".equals(id)
                ? appearance.text("code.solution.production")
                : appearance.text("code.solution.testTarget", id);
    }

    private List<String> solutionContexts(SolutionRow row) {
        return row.contexts().stream()
                .map(context -> {
                    final var parts = new ArrayList<String>();
                    parts.add(targetName(context.targetId()));
                    if (context.rootRoles().contains(ProjectSolution.RootRole.SOURCE)) {
                        parts.add(appearance.text("code.solution.source"));
                    }
                    if (context.rootRoles().contains(ProjectSolution.RootRole.SUPPORT)) {
                        parts.add(appearance.text("code.solution.support"));
                    }
                    if (context.entrypoint()) {
                        parts.add(appearance.text("code.solution.entrypoint"));
                    }
                    if (context.role().orElse(null) == ProjectSolution.SourceRole.MODULE_SURFACE) {
                        parts.add(appearance.text("code.solution.surface"));
                    }
                    return String.join(" · ", parts);
                })
                .distinct()
                .toList();
    }

    ObservableValue<TreeItem<Item>> selectedItemProperty() {
        return tree.getSelectionModel().selectedItemProperty();
    }

    ProjectSolution.State solutionState() {
        return solution == null ? null : solution.state();
    }

    String projectName() {
        return solution == null ? "" : solution.projectName();
    }

    SelectionInfo selectionInfo() {
        final var selected = selectedItemProperty().getValue();
        if (selected == null || selected.getValue() == null) {
            return null;
        }
        final var item = selected.getValue();
        if (item.fileKind() != null) {
            return fileSelection(item);
        }
        if (item.solution() != null) {
            return solutionSelection(item);
        }
        return null;
    }

    private SelectionInfo fileSelection(Item item) {
        final var icons = new ArrayList<CodeIcon>();
        icons.add(fileIcon(item.fileKind()));
        String text =
                appearance.text("code.files.selected", item.path(), fileTypeName(item.fileKind()));
        if (item.readOnly()) {
            text =
                    appearance.text(
                            "code.sources.rowStatus",
                            text,
                            appearance.text("code.files.studioManaged"));
            icons.add(CodeIcon.LOCK_BADGE);
        }
        if (item.error() != null) {
            text = appearance.text("code.sources.rowStatus", text, errorStatus(item));
            icons.add(CodeIcon.ERROR_BADGE);
        }
        return new SelectionInfo(text, text, icons);
    }

    private SelectionInfo solutionSelection(Item item) {
        final var row = item.solution();
        final var parts = new ArrayList<String>();
        final var group = String.join(" › ", row.groups());
        if (item.path() != null) {
            parts.add(item.path());
            parts.add(
                    group.isEmpty()
                            ? appearance.text("code.solution.ungrouped")
                            : appearance.text("code.footer.group", group));
        } else {
            parts.add(group.isEmpty() ? label(item) : group);
            if (row.groupKind() != null) {
                parts.add(
                        appearance.text(
                                row.groupKind() == ProjectSolution.GroupKind.UNIT
                                        ? "code.footer.languageUnit"
                                        : "code.footer.container"));
            }
        }
        if (!parts.contains(projectName())) {
            parts.add(projectName());
        }
        parts.addAll(solutionContexts(row));
        final var icons = new ArrayList<CodeIcon>();
        icons.add(solutionIcon(item));
        if (isSurface(row)) {
            icons.add(CodeIcon.SURFACE_BADGE);
        }
        if (isSupport(row)) {
            icons.add(CodeIcon.SUPPORT_BADGE);
        }
        if (isEntrypoint(row)) {
            icons.add(CodeIcon.ENTRYPOINT_BADGE);
        }
        return new SelectionInfo(String.join(" · ", parts), String.join("\n", parts), icons);
    }

    private static CodeIcon fileIcon(ProjectFiles.Kind kind) {
        return switch (kind) {
            case DIRECTORY -> CodeIcon.FILES;
            case FILE -> CodeIcon.FILE;
            case UNKNOWN -> CodeIcon.ENTRY;
        };
    }

    private static CodeIcon solutionIcon(Item item) {
        return item.path() != null
                ? CodeIcon.FILE
                : item.solution().groupKind() == ProjectSolution.GroupKind.UNIT
                        ? CodeIcon.MODULE
                        : CodeIcon.FILES;
    }

    private static boolean isSurface(SolutionRow row) {
        return row.contexts().stream()
                .anyMatch(context ->
                        context.role().orElse(null) == ProjectSolution.SourceRole.MODULE_SURFACE);
    }

    private static boolean isSupport(SolutionRow row) {
        return row.contexts().stream()
                .anyMatch(
                        context -> context.rootRoles().contains(ProjectSolution.RootRole.SUPPORT));
    }

    private static boolean isEntrypoint(SolutionRow row) {
        return row.contexts().stream().anyMatch(ProjectSolution.Participation::entrypoint);
    }

    private static void setShown(Node node, boolean shown) {
        node.setManaged(shown);
        node.setVisible(shown);
    }

    private String label(Item item) {
        return item.labelKey() == null ? item.label() : appearance.text(item.labelKey());
    }

    private String fileTypeName(ProjectFiles.Kind kind) {
        return appearance.text(
                switch (kind) {
                    case DIRECTORY -> "code.files.folder";
                    case FILE -> "code.files.file";
                    case UNKNOWN -> "code.files.entry";
                });
    }

    private String errorStatus(Item item) {
        String cause = item.fileKind() == null ? item.error() : appearance.text(item.error());
        return appearance.text("code.sources.branchError", cause);
    }

    private static boolean contains(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query);
    }

    void configureOpening(Consumer<ProjectSourceReader.Request> callback) {
        openSource = callback;
    }

    void configureContextMenu(Function<Item, ContextMenu> menu) {
        contextMenu = menu;
    }

    private void showContextMenu(ContextMenuEvent event, Node anchor, Item item) {
        if (contextMenu == null) return;
        var menu = contextMenu.apply(item);
        if (!menu.getItems().isEmpty()) {
            if (openMenu != null) openMenu.hide();
            openMenu = menu;
            menu.setOnHidden(hidden -> {
                if (openMenu == menu) openMenu = null;
            });
            menu.show(anchor, event.getScreenX(), event.getScreenY());
        }
        // A protected row cannot fall back to a root action.
        event.consume();
    }

    List<String> solutionSourceIds(String path) {
        if (solution == null) return List.of();
        return solution.occurrences().stream()
                .map(ProjectSolution.Occurrence::source)
                .filter(source -> path.equals(source.relativePath()))
                .map(ProjectSolution.Source::id)
                .distinct()
                .toList();
    }

    List<String> solutionImpact(String path) {
        if (solution == null) return List.of();
        return solution.occurrences().stream()
                .filter(occurrence -> path.equals(occurrence.source().relativePath()))
                .flatMap(occurrence ->
                        solutionContexts(
                                new SolutionRow(null, List.of(), occurrence.participations()))
                                .stream())
                .distinct()
                .toList();
    }

    private static boolean previewOpenable(Item item) {
        return item != null && item.document() != null && item.error() == null;
    }

    private boolean openable(Item item) {
        return previewOpenable(item)
                || openSource != null
                        && item != null
                        && item.error() == null
                        && (item.fileKind() == ProjectFiles.Kind.FILE
                                || item.solution() != null && item.solution().sourceId() != null);
    }

    private void open(Item item, Consumer<CodeDocuments.Document> callback) {
        if (previewOpenable(item)) {
            openedBranches.put(item.document().id(), item.id());
            callback.accept(item.document());
        } else if (item.fileKind() == ProjectFiles.Kind.FILE) {
            openSource.accept(new ProjectSourceReader.FileEntry(item.path()));
        } else {
            openSource.accept(new ProjectSourceReader.SolutionSource(item.solution().sourceId()));
        }
    }

    private static Item findSource(List<Item> items, Predicate<Item> matches) {
        for (var item : items) {
            if (matches.test(item)) {
                return item;
            }
            var child = findSource(item.children(), matches);
            if (child != null) {
                return child;
            }
        }
        return null;
    }

    private static TreeItem<Item> findBranch(TreeItem<Item> branch, String id) {
        if (id == null) {
            return null;
        }
        if (branch.getValue() != null && id.equals(branch.getValue().id())) {
            return branch;
        }
        for (var child : branch.getChildren()) {
            var result = findBranch(child, id);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    private final class SourceCell extends CodeTreeCell<Item> {
        SourceCell(Consumer<Item> open) {
            super(appearance);
            setOnContextMenuRequested(event -> showContextMenu(event, this, getItem()));
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY
                        && event.getClickCount() == 2
                        && openable(getItem())) {
                    open.accept(getItem());
                    event.consume();
                }
            });
        }

        @Override
        protected Row describe(Item item) {
            final var details = new ArrayList<String>();
            final var statuses = EnumSet.noneOf(Status.class);
            final var name = label(item);
            if (item.path() != null) {
                details.add(item.path());
            }
            if (item.origin() != null) {
                details.add(item.origin());
            }
            final CodeIcon icon;
            if (item.solution() != null) {
                details.addAll(solutionContexts(item.solution()));
                icon = primarySolutionIcon(item.solution(), item.path() != null);
            } else if (item.fileKind() != null) {
                details.add(fileTypeName(item.fileKind()));
                icon = fileIcon(item.fileKind());
            } else {
                icon =
                        item.document() == null && item.path() == null
                                ? CodeIcon.FILES
                                : CodeIcon.FILE;
            }
            if (item.readOnly()) {
                statuses.add(Status.READ_ONLY);
                details.add(
                        appearance.text(
                                item.fileKind() == null
                                        ? "code.documents.readOnly"
                                        : "code.files.studioManaged"));
            } else if (item.document() != null) {
                details.add(appearance.text("code.sources.editable"));
                if (modifiedDocument.test(item.document().id())) {
                    statuses.add(Status.MODIFIED);
                    details.add(appearance.text("code.documents.modified"));
                }
            }
            if (item.error() != null) {
                statuses.add(Status.ERROR);
                details.add(appearance.text("code.tree.ownError", errorStatus(item)));
            }
            final var observation = diagnostics(item);
            if (observation != null) {
                observation.issues().describeAnalysis(appearance, statuses, details);
            }
            descendantIssues
                    .getOrDefault(item.id(), Issues.NONE)
                    .describe(appearance, statuses, details);
            descendantDiagnostics
                    .getOrDefault(item.id(), Issues.NONE)
                    .describeDescendantAnalysis(appearance, statuses, details);
            return new Row(name, icon, statuses, details);
        }
    }

    private static CodeIcon primarySolutionIcon(SolutionRow row, boolean source) {
        if (!source) {
            return row.groupKind() == ProjectSolution.GroupKind.UNIT
                    ? CodeIcon.MODULE
                    : CodeIcon.FILES;
        }
        if (isSurface(row)) {
            return CodeIcon.SURFACE_FILE;
        }
        if (isEntrypoint(row)) {
            return CodeIcon.ENTRYPOINT_FILE;
        }
        return isSupport(row) ? CodeIcon.SUPPORT_FILE : CodeIcon.FILE;
    }
}
