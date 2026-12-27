package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import p.studio.api.execution.DebugInspection;
import p.studio.api.execution.ExecutionController;
import p.studio.api.execution.ExecutionDiagnostic.Excerpt;
import p.studio.api.execution.ExecutionState;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.StudioIconButton;

/** Paused-session inspection; no response is applied after its pause or selection changes. */
final class DebugInspectionView {
    private static final int PAGE = 16;

    private enum Domain {
        GLOBALS,
        LOCALS
    }

    private final AppearanceContext appearance;
    private final BorderPane stack = new BorderPane(), memory = new BorderPane();
    private final ListView<DebugInspection.Frame> frames = new ListView<>();
    private final ListView<String> values = new ListView<>();
    private final Label source = new Label();
    private final Tooltip sourceTooltip = new Tooltip();
    private final Label stackStatus = new Label(), memoryStatus = new Label();
    private final Button framePrevious = new Button(),
            frameNext = new Button(),
            memoryPrevious = new Button(),
            memoryNext = new Button();
    private final Button stepInto = new Button(), stepOver = new Button(), stepOut = new Button();
    private final Button compiledSources = new Button();
    private final ChoiceBox<Domain> domain = new ChoiceBox<>();
    private final Label memoryRange = new Label();
    private final TextField memoryJump = new TextField();
    private final List<DebugInspection.Value> memoryValues = new ArrayList<>();
    private final Consumer<Excerpt> locationChanged;
    private ExecutionController controller;
    private ExecutionState state;
    private Object identity;
    private int frameStart, memoryStart, memorySize;
    private long frameTotal, serial, memorySerial;
    private long writeGeneration;
    private boolean closed, updating, writing;
    private boolean writeFailed;
    private String stackStatusKey = "code.debug.unavailable",
            memoryStatusKey = "code.debug.unavailable";
    private Object[] stackStatusArgs = new Object[0], memoryStatusArgs = new Object[0];

    DebugInspectionView(AppearanceContext appearance) {
        this(appearance, ignored -> {});
    }

    DebugInspectionView(AppearanceContext appearance, Consumer<Excerpt> locationChanged) {
        this.appearance = appearance;
        this.locationChanged = locationChanged;
        stack.setId("code-stack-panel");
        memory.setId("code-memory-panel");
        stack.getStyleClass().add("code-debug-inspection");
        memory.getStyleClass().add("code-debug-inspection");
        stack.getStyleClass().add("code-dock-panel");
        memory.getStyleClass().add("code-dock-panel");
        stack.setTop(heading("code.dock.debug.stack"));
        memory.setTop(heading("code.dock.debug.memory"));
        icon(framePrevious, CodeIcon.BACK, "code.debug.previous", "debug-page");
        icon(frameNext, CodeIcon.FORWARD, "code.debug.next", "debug-page");
        icon(stepInto, CodeIcon.MOVE_DOWN, "code.debug.step_into", "debug-into");
        stepInto.setId("debug-step-into");
        icon(stepOver, CodeIcon.FORWARD, "code.debug.step_over", "debug-over");
        stepOver.setId("debug-step-over");
        icon(stepOut, CodeIcon.MOVE_UP, "code.debug.step_out", "debug-out");
        stepOut.setId("debug-step-out");
        icon(memoryPrevious, CodeIcon.BACK, "code.debug.previous", "debug-page");
        icon(memoryNext, CodeIcon.FORWARD, "code.debug.next", "debug-page");
        frames.setId("debug-frames");
        values.setId("debug-values");
        source.setId("debug-compiled-source");
        compiledSources.setId("debug-compiled-sources");
        compiledSources.setDisable(true);
        values.setEditable(true);
        values.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.F2 && values.getSelectionModel().getSelectedIndex() >= 0) {
                values.edit(values.getSelectionModel().getSelectedIndex());
                e.consume();
            }
        });
        values.setCellFactory(ignored ->
                new ListCell<>() {
                    private TextField field;

                    {
                        setOnMouseClicked(e -> {
                            if (e.getButton() == MouseButton.PRIMARY
                                    && e.getClickCount() == 2
                                    && !isEmpty()) values.edit(getIndex());
                        });
                    }

                    @Override
                    protected void updateItem(String item, boolean empty) {
                        super.updateItem(item, empty);
                        if (empty || item == null) {
                            setText(null);
                            setGraphic(null);
                            setTooltip(null);
                            return;
                        }
                        setText(item);
                        setGraphic(null);
                        setTooltip(
                                editableAt(getIndex())
                                        ? new Tooltip(appearance.text("code.debug.edit_hint"))
                                        : null);
                    }

                    @Override
                    public void startEdit() {
                        if (!editableAt(getIndex())) return;
                        super.startEdit();
                        if (!isEditing()) return;
                        var original = memoryValues.get(getIndex());
                        field = new TextField(original.value());
                        field.setOnAction(e -> {
                            String text = field.getText();
                            int slot = memoryStart + getIndex();
                            cancelEdit();
                            write(slot, original, text);
                        });
                        field.setOnKeyPressed(e -> {
                            if (e.getCode() == KeyCode.ESCAPE) {
                                cancelEdit();
                                e.consume();
                            }
                        });
                        setText(null);
                        setGraphic(field);
                        field.requestFocus();
                        field.selectAll();
                    }

                    @Override
                    public void cancelEdit() {
                        super.cancelEdit();
                        setGraphic(null);
                        setText(getItem());
                    }
                });
        source.setMinWidth(0);
        source.setMaxWidth(Double.MAX_VALUE);
        source.setTooltip(sourceTooltip);
        frames.setCellFactory(ignored ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(DebugInspection.Frame item, boolean empty) {
                        super.updateItem(item, empty);
                        if (empty || item == null) {
                            setText(null);
                            return;
                        }
                        String function =
                                item.name() == null
                                        ? "#" + item.function()
                                        : item.name() + (item.nameTruncated() ? "…" : "");
                        var excerpt = item.source();
                        String location =
                                excerpt != null && "available".equals(excerpt.availability())
                                        ? excerpt.logicalPath() + ":" + excerpt.line()
                                        : appearance.text("code.debug.unsymbolized");
                        setText(
                                "#"
                                        + item.index()
                                        + "  "
                                        + function
                                        + "  "
                                        + location
                                        + "  PC 0x"
                                        + Long.toHexString(item.pc()));
                    }
                });
        var frameControls =
                new FlowPane(
                        4,
                        4,
                        stepInto,
                        stepOver,
                        stepOut,
                        new Separator(),
                        framePrevious,
                        frameNext,
                        stackStatus);
        frameControls.setMinWidth(0);
        frameControls.setAlignment(Pos.CENTER_LEFT);
        var stackBody = new VBox(4, frameControls, compiledSources, frames, source);
        VBox.setVgrow(frames, Priority.ALWAYS);
        stackBody.setPadding(new Insets(5));
        stack.setCenter(stackBody);
        domain.getItems().setAll(Domain.GLOBALS, Domain.LOCALS);
        domain.setConverter(
                new StringConverter<>() {
                    public String toString(Domain value) {
                        return value == null
                                ? ""
                                : appearance.text(
                                        value == Domain.GLOBALS
                                                ? "code.debug.globals"
                                                : "code.debug.locals");
                    }

                    public Domain fromString(String value) {
                        throw new UnsupportedOperationException();
                    }
                });
        domain.setValue(Domain.LOCALS);
        domain.setId("debug-memory-domain");
        memoryRange.setId("debug-memory-range");
        memoryJump.setId("debug-memory-jump");
        memoryJump.setPrefColumnCount(4);
        memoryJump.setMaxWidth(65);
        appearance.observe(() -> {
            memoryJump.setPromptText(appearance.text("code.debug.jump"));
            memoryJump.setAccessibleText(appearance.text("code.debug.jump_hint"));
        });
        memoryJump.setOnAction(e -> {
            try {
                int slot = Integer.parseInt(memoryJump.getText().strip());
                var frame = frames.getSelectionModel().getSelectedItem();
                if (slot < 0
                        || (domain.getValue() == Domain.LOCALS
                                && (frame == null || slot >= frame.slots())))
                    throw new IllegalArgumentException();
                memoryStart = slot / PAGE * PAGE;
                loadMemory();
            } catch (IllegalArgumentException invalid) {
                memoryMessage("code.debug.invalid_range");
            }
        });
        var memoryControls =
                new FlowPane(4, 4, domain, memoryPrevious, memoryNext, memoryRange, memoryJump);
        memoryControls.setMinWidth(0);
        memoryControls.setAlignment(Pos.CENTER_LEFT);
        var memoryBody = new VBox(4, memoryControls, values, memoryStatus);
        VBox.setVgrow(values, Priority.ALWAYS);
        memoryStatus.visibleProperty().bind(memoryStatus.textProperty().isNotEmpty());
        memoryStatus.managedProperty().bind(memoryStatus.visibleProperty());
        memoryBody.setPadding(new Insets(5));
        memory.setCenter(memoryBody);
        framePrevious.setOnAction(e -> {
            frameStart = Math.max(0, frameStart - PAGE);
            loadFrames();
        });
        frameNext.setOnAction(e -> {
            frameStart += PAGE;
            loadFrames();
        });
        stepInto.setOnAction(e -> step(DebugInspection.Step.INTO));
        stepOver.setOnAction(e -> step(DebugInspection.Step.OVER));
        stepOut.setOnAction(e -> step(DebugInspection.Step.OUT));
        memoryPrevious.setOnAction(e -> {
            memoryStart = Math.max(0, memoryStart - PAGE);
            loadMemory();
        });
        memoryNext.setOnAction(e -> {
            memoryStart += PAGE;
            loadMemory();
        });
        domain.valueProperty()
                .addListener((o, b, a) -> {
                    if (!updating) {
                        memoryStart = 0;
                        loadMemory();
                    }
                });
        frames.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, b, a) -> {
                    if (!updating) select(a);
                });
        appearance.observe(() -> {
            compiledSources.setText(appearance.text("code.debug.compiledSources"));
            String fontStyle =
                    "-fx-font-family: '"
                            + appearance.family(appearance.settings().debuggerTypeface())
                            + "';";
            frames.setStyle(fontStyle);
            values.setStyle(fontStyle);
            source.setStyle(fontStyle);
            frames.refresh();
            var converter = domain.getConverter();
            domain.setConverter(null);
            domain.setConverter(converter);
            stackStatus.setText(appearance.text(stackStatusKey, stackStatusArgs));
            memoryStatus.setText(
                    memoryStatusKey.isEmpty()
                            ? ""
                            : appearance.text(memoryStatusKey, memoryStatusArgs));
            updateControls();
        });
        appearance.onClose(() -> {
            closed = true;
            serial++;
            memorySerial++;
        });
        clear();
    }

    void compiledSources(boolean available, Runnable open) {
        compiledSources.setDisable(!available);
        compiledSources.setOnAction(event -> open.run());
    }

    BorderPane stack() {
        return stack;
    }

    BorderPane memory() {
        return memory;
    }

    boolean shortcut(DebugInspection.Step kind) {
        var button =
                switch (kind) {
                    case INTO -> stepInto;
                    case OVER -> stepOver;
                    case OUT -> stepOut;
                };
        if (button.isDisabled()) return false;
        button.fire();
        return true;
    }

    private HBox heading(String key) {
        var title = new Label();
        appearance.bindText(title, key);
        title.getStyleClass().add("code-pane-title");
        var header = new HBox(title);
        header.getStyleClass().add("code-pane-heading");
        header.setAlignment(Pos.CENTER_LEFT);
        return header;
    }

    private void icon(Button button, CodeIcon glyph, String key, String style) {
        StudioIconButton.configure(button, glyph, appearance, key);
        button.getStyleClass().add(style);
        button.setFocusTraversable(true);
    }

    private void step(DebugInspection.Step step) {
        if (controller == null || identity == null) return;
        var owner = controller;
        try {
            var action = owner.stepSource(step);
            identity = null;
            serial++;
            memorySerial++;
            clear();
            action.completion()
                    .whenComplete((ignored, error) -> {
                        if (error != null)
                            Platform.runLater(() -> {
                                if (!closed && controller == owner)
                                    stackMessage(stepErrorKey(error));
                            });
                    });
        } catch (RuntimeException failure) {
            stackMessage(stepErrorKey(failure));
        }
    }

    void show(ExecutionController next, ExecutionState nextState) {
        Object nextIdentity =
                next != null && nextState == ExecutionState.PAUSED
                        ? next.debugObservationIdentity()
                        : null;
        if (controller == next && state == nextState && Objects.equals(identity, nextIdentity))
            return;
        writing = false;
        writeGeneration++;
        controller = next;
        state = nextState;
        identity = nextIdentity;
        serial++;
        memorySerial++;
        frameStart = 0;
        memoryStart = 0;
        clear();
        if (nextIdentity != null) loadFrames();
    }

    private boolean current(ExecutionController owner, Object token, long request) {
        return !closed
                && controller == owner
                && state == ExecutionState.PAUSED
                && serial == request
                && Objects.equals(token, identity)
                && Objects.equals(token, owner.debugObservationIdentity());
    }

    private void clear() {
        updating = true;
        frames.getItems().clear();
        values.getItems().clear();
        memoryValues.clear();
        source.setText("");
        sourceTooltip.setText("");
        updating = false;
        writeFailed = false;
        locationChanged.accept(null);
        frameTotal = 0;
        memorySize = 0;
        stackMessage("code.debug.unavailable");
        memoryMessage("code.debug.unavailable");
        updateControls();
    }

    private void loadFrames() {
        if (controller == null || identity == null) return;
        var owner = controller;
        var token = identity;
        long request = ++serial;
        memorySerial++;
        updating = true;
        frames.getItems().clear();
        values.getItems().clear();
        memoryValues.clear();
        source.setText("");
        sourceTooltip.setText("");
        updating = false;
        stackMessage("code.debug.loading");
        memoryMessage("code.debug.unavailable");
        updateControls();
        try {
            owner.debugFrames(frameStart, PAGE)
                    .whenComplete((page, error) ->
                            Platform.runLater(() -> {
                                if (!current(owner, token, request)) return;
                                if (error != null) {
                                    stackMessage(errorKey(error));
                                    updateControls();
                                    return;
                                }
                                frameTotal = page.total();
                                frames.getItems().setAll(page.values());
                                stackMessage("code.debug.frames.count", page.total());
                                if (!page.values().isEmpty())
                                    frames.getSelectionModel().selectFirst();
                                updateControls();
                            }));
        } catch (RuntimeException failure) {
            stackMessage("code.debug.unavailable");
        }
    }

    private void select(DebugInspection.Frame frame) {
        memorySerial++;
        memoryStart = 0;
        values.getItems().clear();
        memoryValues.clear();
        source.setText("");
        sourceTooltip.setText("");
        if (frame == null || controller == null) {
            updateControls();
            return;
        }
        try {
            controller.selectDebugFrame(frame.index());
            identity = controller.debugObservationIdentity();
        } catch (RuntimeException failure) {
            clear();
            return;
        }
        var excerpt = frame.source();
        locationChanged.accept(excerpt);
        source.setText(
                excerpt != null && "available".equals(excerpt.availability())
                        ? excerpt.logicalPath() + ":" + excerpt.line() + ":" + excerpt.column()
                        : appearance.text("code.debug.unsymbolized"));
        if (excerpt != null && "available".equals(excerpt.availability()))
            sourceTooltip.setText(excerpt.text());
        loadMemory();
    }

    private void loadMemory() {
        if (controller == null || identity == null) return;
        var frame = frames.getSelectionModel().getSelectedItem();
        if (domain.getValue() == Domain.LOCALS && frame == null) {
            values.getItems().clear();
            updateControls();
            return;
        }
        var owner = controller;
        var token = identity;
        long request = serial, selection = ++memorySerial;
        boolean globals = domain.getValue() == Domain.GLOBALS;
        values.getItems().clear();
        memoryValues.clear();
        memorySize = 0;
        memoryMessage("code.debug.loading");
        updateControls();
        try {
            owner.debugMemory(globals, memoryStart, PAGE)
                    .whenComplete((page, error) ->
                            Platform.runLater(() -> {
                                if (!current(owner, token, request) || selection != memorySerial)
                                    return;
                                if (error != null) {
                                    memoryMessage(errorKey(error));
                                    updateControls();
                                    return;
                                }
                                memoryValues.addAll(page.values());
                                int i = page.start();
                                for (var value : page.values())
                                    values.getItems()
                                            .add(
                                                    "["
                                                            + (i++)
                                                            + "] "
                                                            + (value.name() == null
                                                                    ? ""
                                                                    : value.name() + " · ")
                                                            + value.type()
                                                            + " = "
                                                            + value.value()
                                                            + (value.truncated() ? " …" : "")
                                                            + (value.editable()
                                                                            && owner
                                                                                    .supportsDebugWrite()
                                                                    ? "  ✎"
                                                                    : ""));
                                memorySize = page.values().size();
                                memoryMessage(writeFailed ? "code.debug.write_failed" : "");
                                writeFailed = false;
                                updateControls();
                            }));
        } catch (RuntimeException failure) {
            memoryMessage("code.debug.unavailable");
        }
    }

    private void stackMessage(String key, Object... args) {
        stackStatusKey = key;
        stackStatusArgs = args;
        stackStatus.setText(appearance.text(key, args));
    }

    private boolean editableAt(int index) {
        return !writing
                && controller != null
                && identity != null
                && controller.supportsDebugWrite()
                && index >= 0
                && index < memoryValues.size()
                && memoryValues.get(index).editable();
    }

    private void write(int slot, DebugInspection.Value original, String value) {
        if (controller == null || identity == null || writing) return;
        var owner = controller;
        boolean globals = domain.getValue() == Domain.GLOBALS;
        try {
            var pending = owner.writeDebugMemory(globals, slot, original.type(), value);
            identity = owner.debugObservationIdentity();
            serial++;
            memorySerial++;
            writing = true;
            long generation = ++writeGeneration;
            updateControls();
            var token = identity;
            pending.whenComplete((unused, error) ->
                    Platform.runLater(() -> {
                        if (closed || controller != owner || generation != writeGeneration) return;
                        writing = false;
                        updateControls();
                        if (!Objects.equals(token, identity)
                                || !Objects.equals(token, owner.debugObservationIdentity())) return;
                        writeFailed = error != null;
                        loadMemory();
                    }));
        } catch (RuntimeException failure) {
            memoryMessage("code.debug.write_failed");
        }
    }

    private void memoryMessage(String key, Object... args) {
        memoryStatusKey = key;
        memoryStatusArgs = args;
        memoryStatus.setText(key.isEmpty() ? "" : appearance.text(key, args));
    }

    private static String errorKey(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause() != null) error = error.getCause();
        return switch (Objects.toString(error.getMessage(), "")) {
            case "invalid_range" -> "code.debug.invalid_range";
            case "domain_unavailable" -> "code.debug.domain_unavailable";
            default -> "code.debug.unavailable";
        };
    }

    private static String stepErrorKey(Throwable error) {
        while ((error instanceof CompletionException || error instanceof ExecutionException)
                && error.getCause() != null) error = error.getCause();
        return switch (Objects.toString(error.getMessage(), "")) {
            case "no_caller" -> "code.debug.no_caller";
            case "source_mapping_unavailable" -> "code.debug.source_mapping_unavailable";
            default -> "code.debug.step_failed";
        };
    }

    private void updateControls() {
        boolean active = identity != null && state == ExecutionState.PAUSED && !writing;
        frames.setDisable(writing);
        values.setDisable(writing);
        framePrevious.setDisable(!active || frameStart == 0);
        frameNext.setDisable(!active || frameStart + PAGE >= frameTotal);
        boolean framePages = frameTotal > PAGE;
        framePrevious.setVisible(framePages);
        framePrevious.setManaged(framePages);
        frameNext.setVisible(framePages);
        frameNext.setManaged(framePages);
        var selected = frames.getSelectionModel().getSelectedItem();
        int total = domain.getValue() == Domain.LOCALS && selected != null ? selected.slots() : -1;
        memoryPrevious.setDisable(!active || memoryStart == 0);
        memoryNext.setDisable(
                !active || memorySize < PAGE || (total >= 0 && memoryStart + memorySize >= total));
        boolean memoryPages = memoryStart > 0 || memorySize == PAGE || (total > PAGE);
        memoryPrevious.setVisible(memoryPages);
        memoryPrevious.setManaged(memoryPages);
        memoryNext.setVisible(memoryPages);
        memoryNext.setManaged(memoryPages);
        memoryJump.setVisible(memoryPages);
        memoryJump.setManaged(memoryPages);
        memoryJump.setDisable(!active);
        memoryRange.setText(
                active && memorySize > 0
                        ? (memoryStart + 1)
                                + "–"
                                + (memoryStart + memorySize)
                                + (total >= 0 ? " / " + total : "")
                        : "");
        domain.setDisable(!active);
        stepInto.setDisable(!active);
        stepOver.setDisable(!active);
        stepOut.setDisable(!active);
    }
}
