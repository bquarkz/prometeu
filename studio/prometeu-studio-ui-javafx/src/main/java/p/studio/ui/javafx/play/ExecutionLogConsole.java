package p.studio.ui.javafx.play;

import static p.studio.ui.javafx.play.LogConsoleProjection.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Callback;
import p.studio.api.execution.*;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Virtualized projection of the execution service's bounded event store. */
public final class ExecutionLogConsole extends BorderPane {
    private static final List<String> ORIGINS =
            List.of(
                    "BUILD",
                    "PACK_VALIDATION",
                    "PACK",
                    "MANIFEST",
                    "RUNTIME",
                    "pos",
                    "hub",
                    "vm",
                    "fs",
                    "app");
    private final AppearanceContext context;
    private final ExecutionSession session;
    private final Executor executor;
    private final TableView<Row> table = new TableView<>();
    private final TextArea details = new TextArea();
    private final SplitPane body = new SplitPane();
    private final TextField search = new TextField(),
            name = new TextField(),
            property = new TextField(),
            value = new TextField();
    private final ComboBox<String> type = new ComboBox<>();
    private final MenuButton origin = new MenuButton(), severity = new MenuButton();
    private final List<CheckBox> originChoices = new ArrayList<>();
    private final List<CheckBox> severityChoices = new ArrayList<>();
    private Set<String> selectedOrigins = Set.of();
    private Set<ExecutionLogSeverity> selectedSeverities = Set.of();
    private final ToggleButton follow = new ToggleButton();
    private final CheckBox collapse = new CheckBox();
    private final Label health = new Label(), feedback = new Label();
    private long generation = Long.MIN_VALUE, cursor;
    private final RefreshCadence refreshCadence = new RefreshCadence(System.nanoTime());
    private boolean dirty = true, applying;
    private Consumer<List<Double>> columnWidthsChanged = ignored -> {};
    private final double[] preferredColumnWidths = {155, 75, 115, 255, 65};
    private List<Pattern> projectPathPrefixes = List.of();
    private final NavigableMap<Long, ExecutionLogEntry> originals = new TreeMap<>();

    public ExecutionLogConsole(
            AppearanceContext context, ExecutionSession session, Executor executor) {
        this(context, session, executor, "execution-");
    }

    public ExecutionLogConsole(
            AppearanceContext context,
            ExecutionSession session,
            Executor executor,
            String idPrefix) {
        this.context = context;
        this.session = session;
        this.executor = executor;
        setId(idPrefix + "logs");
        getStyleClass().add("execution-log-console");
        table.setId(idPrefix + "log-table");
        table.setColumnResizePolicy(new LogColumnResize());
        table.setMinHeight(112);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        column(
                "logs.time",
                r ->
                        java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
                                .withZone(java.time.ZoneId.systemDefault())
                                .format(r.entry().timestamp()),
                155);
        column("logs.level", r -> r.entry().severity().name(), 75);
        column("logs.origin", r -> source(r.entry()), 115);
        column("logs.name", r -> r.entry().event().name(), 255);
        column("logs.count", r -> r.count() > 1 ? Integer.toString(r.count()) : "", 65);
        column("logs.message", r -> relativeProjectPaths(r.entry().message()), 320);
        table.setItems(FXCollections.observableArrayList());
        table.setPlaceholder(new Label(context.text("logs.empty")));
        table.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, a, b) -> {
                    if (!applying) {
                        if (b != null) follow.setSelected(false);
                        showDetails(b, false);
                    }
                });
        table.setOnScroll(e -> {
            if (e.getDeltaY() > 0) follow.setSelected(false);
        });
        table.addEventFilter(
                javafx.scene.input.MouseEvent.MOUSE_PRESSED,
                event -> {
                    if (event.getTarget() instanceof javafx.scene.Node target) {
                        for (var node = target;
                                node != null && node != table;
                                node = node.getParent()) {
                            if (node instanceof ScrollBar bar
                                    && bar.getOrientation()
                                            == javafx.geometry.Orientation.VERTICAL) {
                                follow.setSelected(false);
                                break;
                            }
                        }
                    }
                });
        context.observe(() -> {
            String style =
                    "-fx-font-family: '"
                            + context.family(context.settings().terminalTypeface())
                            + "';";
            table.setStyle(style);
            details.setStyle(style);
        });
        details.setId(idPrefix + "log-details");
        details.setEditable(false);
        details.setWrapText(false);
        details.setPrefRowCount(5);
        body.getItems().add(table);
        body.setOrientation(javafx.geometry.Orientation.VERTICAL);
        setCenter(body);
        configureSeverityMenu(idPrefix);
        configureOriginMenu(idPrefix);
        type.getItems().setAll("string", "int32", "int64", "uint64", "float64", "boolean", "null");
        type.setValue("string");
        follow.setSelected(true);
        follow.setId(idPrefix + "log-follow");
        StudioIconButton.configure(follow, CodeIcon.MOVE_DOWN, context, "logs.follow");
        context.bindText(collapse, "logs.collapse");
        var copy = new Button();
        context.bindText(copy, "logs.copy");
        copy.setId(idPrefix + "log-copy");
        copy.setOnAction(e -> copy());
        var export = new Button();
        context.bindText(export, "logs.export");
        export.setId(idPrefix + "log-export");
        export.setOnAction(e -> export());
        var advanced =
                new FlowPane(
                        8,
                        6,
                        origin,
                        name,
                        labeled(property, "logs.property"),
                        labeled(type, "logs.type"),
                        labeled(value, "logs.value"),
                        collapse,
                        copy,
                        export);
        advanced.setPadding(new Insets(0, 6, 6, 6));
        advanced.setVisible(false);
        advanced.setManaged(false);
        var more = new ToggleButton();
        more.setId(idPrefix + "log-advanced");
        StudioIconButton.configure(more, CodeIcon.FILTER, context, "logs.filters");
        advanced.visibleProperty().bind(more.selectedProperty());
        advanced.managedProperty().bind(more.selectedProperty());
        var primary = new HBox(6, search, severity, more, follow);
        primary.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        primary.setPadding(new Insets(6));
        search.setMinWidth(45);
        HBox.setHgrow(search, Priority.ALWAYS);
        severity.setMinWidth(145);
        severity.setPrefWidth(170);
        var filters = new VBox(primary, advanced);
        search.setPrefColumnCount(14);
        name.setPrefColumnCount(12);
        property.setPrefColumnCount(9);
        value.setPrefColumnCount(9);
        for (var field : List.of(search, name, property, value))
            field.getStyleClass().add("log-filter-field");
        search.setAccessibleText(context.text("logs.search"));
        name.setAccessibleText(context.text("logs.name"));
        property.setAccessibleText(context.text("logs.property"));
        value.setAccessibleText(context.text("logs.value"));
        search.setId(idPrefix + "log-search");
        name.setId(idPrefix + "log-name");
        property.setId(idPrefix + "log-property");
        value.setId(idPrefix + "log-value");
        context.observe(() -> {
            search.setPromptText(context.text("logs.search"));
            name.setPromptText(context.text("logs.name"));
            property.setPromptText(context.text("logs.property"));
            value.setPromptText(context.text("logs.value"));
        });
        for (var field : List.of(search, name, property, value))
            field.textProperty().addListener((o, a, b) -> dirty = true);
        type.valueProperty().addListener((o, a, b) -> dirty = true);
        collapse.selectedProperty().addListener((o, a, b) -> dirty = true);
        follow.selectedProperty()
                .addListener((o, a, b) -> {
                    if (b && !table.getItems().isEmpty())
                        table.scrollTo(table.getItems().size() - 1);
                });
        health.setId(idPrefix + "log-health");
        health.setWrapText(true);
        health.setMinWidth(0);
        feedback.setWrapText(true);
        health.setVisible(false);
        health.setManaged(false);
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        var status = new VBox(2, health, feedback);
        status.setPadding(new Insets(3, 6, 3, 6));
        status.visibleProperty().bind(feedback.visibleProperty());
        status.managedProperty().bind(status.visibleProperty());
        setTop(filters);
        setBottom(status);
    }

    @Override
    protected double computeMinHeight(double width) {
        double controlsHeight =
                getTop().prefHeight(width)
                        + (getBottom().isManaged() ? getBottom().prefHeight(width) : 0);
        return Math.max(
                160,
                controlsHeight + table.minHeight(width) + snappedTopInset() + snappedBottomInset());
    }

    private HBox labeled(javafx.scene.Node control, String key) {
        var label = new Label();
        context.bindText(label, key);
        label.setLabelFor(control);
        var box = new HBox(4, label, control);
        box.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        return box;
    }

    private void configureSeverityMenu(String idPrefix) {
        severity.setId(idPrefix + "log-level");
        severity.getStyleClass().add("studio-compact-action");
        var all = new MenuItem();
        all.setOnAction(event -> {
            severityChoices.forEach(choice -> choice.setSelected(true));
            applySeverityChoices();
        });
        severity.getItems().addAll(all, new SeparatorMenuItem());
        for (var level : ExecutionLogSeverity.values()) {
            var choice = new CheckBox(level.name());
            choice.setId(idPrefix + "log-level-" + level.name());
            choice.setSelected(true);
            choice.setMouseTransparent(true);
            choice.setFocusTraversable(false);
            choice.setOnAction(event -> {
                event.consume();
                applySeverityChoices();
            });
            var row = new HBox(choice);
            row.setPickOnBounds(true);
            row.setAccessibleText(level.name());
            var item = new CustomMenuItem(row, false);
            item.disableProperty().bind(choice.disableProperty());
            item.setOnAction(event -> choice.fire());
            severityChoices.add(choice);
            severity.getItems().add(item);
        }
        context.observe(() -> {
            all.setText(context.text("logs.all.levels"));
            severity.setAccessibleHelp(context.text("logs.level.selection.help"));
            updateSeveritySummary();
        });
    }

    private void applySeverityChoices() {
        var checked = severityChoices.stream().filter(CheckBox::isSelected).toList();
        for (var choice : severityChoices)
            choice.setDisable(checked.size() == 1 && choice.isSelected());
        selectedSeverities =
                checked.size() == severityChoices.size()
                        ? Set.of()
                        : checked.stream()
                                .map(choice -> ExecutionLogSeverity.valueOf(choice.getText()))
                                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        updateSeveritySummary();
        dirty = true;
    }

    private void updateSeveritySummary() {
        String summary =
                selectedSeverities.isEmpty()
                        ? context.text("logs.all.levels")
                        : selectedSeverities.size() <= 2
                                ? Arrays.stream(ExecutionLogSeverity.values())
                                        .filter(selectedSeverities::contains)
                                        .map(Enum::name)
                                        .collect(java.util.stream.Collectors.joining(", "))
                                : context.text("logs.selected.levels", selectedSeverities.size());
        severity.setText(summary);
        severity.setAccessibleText(context.text("logs.level.selection", summary));
    }

    private void configureOriginMenu(String idPrefix) {
        origin.setId(idPrefix + "log-origin");
        origin.getStyleClass().add("studio-compact-action");
        var all = new MenuItem();
        all.setOnAction(event -> {
            originChoices.forEach(choice -> choice.setSelected(true));
            applyOriginChoices();
        });
        origin.getItems().addAll(all, new SeparatorMenuItem());
        for (String source : ORIGINS) {
            var choice = new CheckBox(source);
            choice.setSelected(true);
            // Let the menu row own pointer and keyboard activation.
            choice.setMouseTransparent(true);
            choice.setFocusTraversable(false);
            choice.setOnAction(event -> {
                // The menu container also listens for bubbled actions and would fire this item
                // again.
                event.consume();
                applyOriginChoices();
            });
            var row = new HBox(choice);
            row.setPickOnBounds(true);
            row.setAccessibleText(source);
            var item = new CustomMenuItem(row, false);
            item.disableProperty().bind(choice.disableProperty());
            item.setOnAction(event -> choice.fire());
            originChoices.add(choice);
            origin.getItems().add(item);
        }
        context.observe(() -> {
            all.setText(context.text("logs.all.origins"));
            origin.setAccessibleHelp(context.text("logs.origin.selection.help"));
            updateOriginSummary();
        });
    }

    private void applyOriginChoices() {
        var checked = originChoices.stream().filter(CheckBox::isSelected).toList();
        for (var choice : originChoices) {
            choice.setDisable(checked.size() == 1 && choice.isSelected());
        }
        selectedOrigins =
                checked.size() == originChoices.size()
                        ? Set.of()
                        : Set.copyOf(checked.stream().map(CheckBox::getText).toList());
        updateOriginSummary();
        dirty = true;
    }

    private void updateOriginSummary() {
        String summary =
                switch (selectedOrigins.size()) {
                    case 0 -> context.text("logs.all.origins");
                    case 1 -> selectedOrigins.iterator().next();
                    default -> context.text("logs.selected.origins", selectedOrigins.size());
                };
        origin.setText(summary);
        origin.setAccessibleText(context.text("logs.origin.selection", summary));
    }

    private void column(String key, Function<Row, String> text, double width) {
        var column = new TableColumn<Row, String>();
        context.observe(() -> column.setText(context.text(key)));
        if ("logs.message".equals(key)) column.setMinWidth(120);
        column.setCellFactory(ignored ->
                new TableCell<>() {
                    @Override
                    protected void updateItem(String item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(empty ? null : item);
                        setTooltip(empty || item == null ? null : new Tooltip(item));
                    }
                });
        column.setCellValueFactory(v -> new ReadOnlyStringWrapper(text.apply(v.getValue())));
        column.setPrefWidth(width);
        column.setSortable(false);
        table.getColumns().add(column);
    }

    public void configureColumnWidths(List<Double> widths, Consumer<List<Double>> changed) {
        columnWidthsChanged = Objects.requireNonNull(changed);
        if (widths == null || widths.size() != 5) return;
        for (int i = 0; i < 5; i++) preferredColumnWidths[i] = widths.get(i);
        table.requestLayout();
    }

    public void configureProjectRoot(Path projectRoot) {
        var roots = new LinkedHashSet<Path>();
        roots.add(projectRoot.toAbsolutePath().normalize());
        try {
            roots.add(projectRoot.toRealPath());
        } catch (IOException ignored) {
        }
        projectPathPrefixes =
                roots.stream()
                        .filter(root -> root.getParent() != null)
                        .map(root ->
                                Pattern.compile(
                                        "(?<![A-Za-z0-9_./\\\\-])"
                                                + Pattern.quote(root.toString())
                                                + "(?=$|[/\\\\\\s\\]\\),:])"))
                        .toList();
        table.refresh();
    }

    private String relativeProjectPaths(String text) {
        String result = text;
        for (var prefix : projectPathPrefixes) result = prefix.matcher(result).replaceAll(".");
        return result;
    }

    private final class LogColumnResize extends ConstrainedColumnResizeBase
            implements Callback<TableView.ResizeFeatures, Boolean> {
        @Override
        public Boolean call(TableView.ResizeFeatures features) {
            var columns = table.getColumns();
            double available = features.getContentWidth();
            if (columns.size() != 6 || !Double.isFinite(available) || available <= 0) return false;
            int requested = columns.indexOf(features.getColumn());
            if (requested >= 0) {
                double delta = features.getDelta();
                int index = requested == 5 ? 4 : requested;
                var column = columns.get(index);
                double desired = column.getWidth() + (requested == 5 ? -delta : delta);
                preferredColumnWidths[index] =
                        Math.max(column.getMinWidth(), Math.min(column.getMaxWidth(), desired));
            }
            double[] widths = preferredColumnWidths.clone();
            double used = Arrays.stream(widths).sum();
            double minimumMessage = columns.getLast().getMinWidth();
            double deficit = Math.max(0, used + minimumMessage - available);
            for (int i = 4; i >= 0 && deficit > 0; i--) {
                double reduction =
                        Math.min(deficit, Math.max(0, widths[i] - columns.get(i).getMinWidth()));
                widths[i] -= reduction;
                used -= reduction;
                deficit -= reduction;
            }
            for (int i = 0; i < 5; i++) features.setColumnWidth(columns.get(i), widths[i]);
            features.setColumnWidth(columns.getLast(), Math.max(minimumMessage, available - used));
            if (requested >= 0) {
                var saved = Arrays.stream(preferredColumnWidths).boxed().toList();
                Platform.runLater(() -> {
                    if (!context.isClosed()) columnWidthsChanged.accept(saved);
                });
            }
            return true;
        }
    }

    private ExecutionLogQuery query(long after, int limit) {
        var levels = selectedSeverities;
        Map<String, LogValue> properties = Map.of();
        if (!property.getText().isBlank())
            properties =
                    Map.of(
                            property.getText().strip(),
                            parseValue(type.getValue(), value.getText()));
        return new ExecutionLogQuery(
                after,
                limit,
                levels,
                selectedOrigins,
                search.getText(),
                properties,
                name.getText().strip());
    }

    /** Called on the FX pulse; queries and updates are bounded and throttled. */
    public void refresh() {
        if (!refreshCadence.shouldRefresh(System.nanoTime(), dirty)) return;
        try {
            var query = query(dirty ? 0 : cursor, 128);
            var page = session.queryLogs(query);
            if (page.generation() != generation && query.afterSequence() != 0)
                page = session.queryLogs(query(0, 128));

            boolean changedGeneration = page.generation() != generation;
            boolean reset = dirty || changedGeneration;
            applying = true;
            var selection = table.getSelectionModel();
            var selected =
                    changedGeneration
                            ? Set.<Long>of()
                            : selection.getSelectedItems().stream()
                                    .map(row -> row.entry().sequence())
                                    .collect(java.util.stream.Collectors.toSet());
            Row anchor = reset ? null : visibleAnchor();
            var rows = table.getItems();
            if (reset) {
                selection.clearSelection();
                rows.clear();
                originals.clear();
                cursor = 0;
                generation = page.generation();
            }

            long oldest = page.oldestSequence();
            originals.headMap(oldest, false).clear();
            boolean evicted = rows.removeIf(row -> row.lastSequence() < oldest);
            if (!rows.isEmpty() && rows.getFirst().entry().sequence() < oldest) {
                selection.clearSelection(0);
                rows.set(0, rows.getFirst().retainedFrom(oldest, originals::get));
                evicted = true;
            }
            for (var entry : page.entries()) {
                if (entry.sequence() <= cursor) continue;
                originals.put(entry.sequence(), entry);
                if (collapse.isSelected() && !rows.isEmpty() && rows.getLast().canAppend(entry)) {
                    var previous = rows.getLast();
                    rows.set(
                            rows.size() - 1,
                            new Row(previous.entry(), entry.sequence(), previous.count() + 1));
                } else rows.add(new Row(entry, entry.sequence(), 1));
                cursor = entry.sequence();
            }
            cursor = Math.max(cursor, page.nextAfterSequence());
            dirty = false;
            if (evicted) {
                for (int index : List.copyOf(selection.getSelectedIndices())) {
                    if (index >= rows.size()
                            || !selected.contains(rows.get(index).entry().sequence()))
                        selection.clearSelection(index);
                }
            }
            if (!selected.isEmpty()) {
                // Replacing a collapsed row can move or clear JavaFX's selected index.
                for (int index = 0; index < rows.size(); index++) {
                    if (selected.contains(rows.get(index).entry().sequence())
                            && !selection.isSelected(index)) selection.select(index);
                }
            }
            if (evicted && anchor != null && !follow.isSelected()) {
                for (int index = 0; index < rows.size(); index++) {
                    if (rows.get(index).lastSequence() >= anchor.entry().sequence()) {
                        table.scrollTo(index);
                        break;
                    }
                }
            }
            if (follow.isSelected() && !rows.isEmpty()) table.scrollTo(rows.size() - 1);
            int selectedIndex = selection.getSelectedIndex();
            showDetails(
                    selectedIndex >= 0 && selectedIndex < rows.size()
                            ? rows.get(selectedIndex)
                            : null,
                    !changedGeneration);
            health.setText(
                    context.text(
                            "logs.health",
                            page.health().tail(),
                            page.health().filtered(),
                            page.health().rejectedPayload(),
                            page.health().quota(),
                            page.health().eviction(),
                            page.health().transport(),
                            page.health().localEviction(),
                            page.health().gap(),
                            page.health().overflow()));
            feedback.setText("");
        } catch (IllegalArgumentException ex) {
            feedback.setText(context.text("logs.invalid.filter"));
        } finally {
            applying = false;
        }
    }

    private void showDetails(Row row, boolean preservePosition) {
        if (row == null) {
            body.getItems().remove(details);
            details.clear();
            return;
        }
        if (!body.getItems().contains(details)) {
            body.getItems().add(details);
            body.setDividerPosition(0, .7);
        }
        String description = relativeProjectPaths(describe(row));
        if (description.equals(details.getText())) return;
        if (!preservePosition) {
            details.setText(description);
            return;
        }
        double scrollTop = details.getScrollTop();
        double scrollLeft = details.getScrollLeft();
        int anchor = details.getAnchor();
        int caret = details.getCaretPosition();
        details.setText(description);
        details.selectRange(
                Math.min(anchor, description.length()), Math.min(caret, description.length()));
        details.setScrollTop(scrollTop);
        details.setScrollLeft(scrollLeft);
    }

    private Row visibleAnchor() {
        if (follow.isSelected()
                || !(table.lookup(".virtual-flow")
                        instanceof javafx.scene.control.skin.VirtualFlow<?> flow)) return null;
        var cell = flow.getFirstVisibleCell();
        return cell != null && cell.getIndex() >= 0 && cell.getIndex() < table.getItems().size()
                ? table.getItems().get(cell.getIndex())
                : null;
    }

    private void copy() {
        if (table.getSelectionModel().isEmpty()) return;
        var data = new ClipboardContent();
        var rows = table.getItems();
        data.putString(
                table.getSelectionModel().getSelectedIndices().stream()
                        .map(rows::get)
                        .map(LogConsoleProjection::describe)
                        .map(this::relativeProjectPaths)
                        .collect(java.util.stream.Collectors.joining("\n\n")));
        Clipboard.getSystemClipboard().setContent(data);
    }

    private void export() {
        final ExecutionLogQuery query;
        try {
            query = query(0, 2048);
        } catch (IllegalArgumentException failure) {
            feedback.setText(context.text("logs.invalid.filter"));
            return;
        }
        var chooser = new FileChooser();
        chooser.setTitle(context.text("logs.export"));
        chooser.setInitialFileName("execution-logs.json");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON", "*.json"));
        var target = chooser.showSaveDialog(getScene().getWindow());
        if (target == null) return;
        executor.execute(() -> {
            try {
                session.exportLogsTo(query, target.toPath());
                javafx.application.Platform.runLater(
                        () -> feedback.setText(context.text("logs.exported", target.getName())));
            } catch (Exception failure) {
                javafx.application.Platform.runLater(() ->
                        feedback.setText(context.text("logs.export.failed", failure.getMessage())));
            }
        });
    }

    public List<ExecutionLogEntry> displayedEntries() {
        return table.getItems().stream().map(Row::entry).toList();
    }

    public String text() {
        return table.getItems().stream()
                .map(r -> describe(r))
                .collect(java.util.stream.Collectors.joining("\n"));
    }
}
