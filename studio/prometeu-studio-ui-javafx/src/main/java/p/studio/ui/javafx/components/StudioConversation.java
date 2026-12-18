package p.studio.ui.javafx.components;

import java.util.*;
import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;
import p.studio.ui.javafx.appearance.AppearanceContext;

/**
 * Reusable UI2 conversation: its input contains no agent/transport implementation. FX-thread owned.
 */
public final class StudioConversation extends BorderPane implements AutoCloseable {
    private static final class ViewState {
        final Map<Long, Boolean> expanded = new HashMap<>();
        final Map<Long, String> toolStates = new HashMap<>();
        boolean following = true, unread;
        int anchor;
        long anchorId;
        double offset;
    }

    private final AppearanceContext context;
    private final ListView<Conversation.Item> list = new ListView<>();
    private final Label notice = new Label();
    private final Button latest = new Button();
    private final Map<Conversation, ViewState> states = new WeakHashMap<>();
    private final Set<Cell> cells = Collections.newSetFromMap(new WeakHashMap<>());
    private final PauseTransition updates = new PauseTransition(Duration.millis(40));
    private final ChangeListener<p.studio.ui.javafx.appearance.PresentationSettings> appearance;
    private Conversation source;
    private String assistantName;
    private ViewState view = new ViewState();
    private long rendered = -1;
    private boolean closed, applying;
    private int scrollPulses;
    private final AnimationTimer endPosition =
            new AnimationTimer() {
                @Override
                public void handle(long now) {
                    if (closed || !view.following || scrollPulses++ >= 8) {
                        stop();
                        return;
                    }
                    list.applyCss();
                    list.layout();
                    var flow = flow();
                    if (flow != null && !list.getItems().isEmpty()) {
                        flow.scrollTo(list.getItems().size() - 1);
                        flow.layout();
                        var last = flow.getVisibleCell(list.getItems().size() - 1);
                        if (last != null) flow.scrollToBottom(last);
                    }
                }
            };

    public StudioConversation(AppearanceContext context) {
        this.context = context;
        getStyleClass().add("studio-conversation");
        setMinSize(0, 90);
        setPrefSize(640, 400);
        list.getStyleClass().add("conversation-list");
        list.setMinSize(0, 0);
        list.setCellFactory(ignored -> {
            var cell = new Cell();
            cells.add(cell);
            return cell;
        });
        list.setPlaceholder(new Label(context.text("conversation.empty")));
        notice.setWrapText(true);
        notice.getStyleClass().add("conversation-notice");
        setTop(notice);
        latest.setOnAction(event -> followEnd());
        var footer = new HBox(latest);
        footer.setAlignment(Pos.CENTER);
        footer.getStyleClass().add("conversation-footer");
        setCenter(list);
        setBottom(footer);
        list.addEventFilter(
                ScrollEvent.SCROLL,
                event -> {
                    if (Math.abs(event.getDeltaY()) < .01) return;
                    suspendFollowing();
                    Platform.runLater(() -> {
                        if (!closed && event.getDeltaY() < 0 && atEnd()) {
                            view.following = true;
                            view.unread = false;
                            refreshFooter();
                        }
                    });
                });
        list.addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                event -> {
                    Node target = event.getTarget() instanceof Node node ? node : null;
                    for (Node node = target; node != null && node != list; node = node.getParent())
                        if (node instanceof ScrollBar) {
                            suspendFollowing();
                            break;
                        }
                });
        list.addEventFilter(
                MouseEvent.MOUSE_RELEASED,
                event -> {
                    if (atEnd()) {
                        view.following = true;
                        view.unread = false;
                        refreshFooter();
                    }
                });
        list.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (Set.of(
                                    KeyCode.UP,
                                    KeyCode.PAGE_UP,
                                    KeyCode.HOME,
                                    KeyCode.DOWN,
                                    KeyCode.PAGE_DOWN,
                                    KeyCode.END)
                            .contains(event.getCode())) {
                        suspendFollowing();
                        Platform.runLater(() -> {
                            if (atEnd()) {
                                view.following = true;
                                view.unread = false;
                                refreshFooter();
                            }
                        });
                    }
                });
        list.widthProperty()
                .addListener((o, b, a) -> {
                    if (view.following && !applying)
                        Platform.runLater(() -> {
                            if (!closed && view.following) followEnd();
                        });
                });
        updates.setOnFinished(event -> render());
        appearance =
                (o, b, a) -> {
                    refreshLabels();
                    cells.forEach(cell -> cell.shown = null);
                    list.refresh();
                };
        context.settingsProperty().addListener(appearance);
        context.onClose(this::close);
        refreshLabels();
    }

    public void show(Conversation conversation) {
        if (closed) return;
        if (source != conversation) {
            rememberAnchor();
            updates.stop();
            endPosition.stop();
            source = conversation;
            rendered = -1;
            view =
                    conversation == null
                            ? new ViewState()
                            : states.computeIfAbsent(conversation, ignored -> new ViewState());
            list.getItems().clear();
            render(false);
            restoreAnchor();
        } else if (source != null
                && rendered != source.revision()
                && updates.getStatus() != javafx.animation.Animation.Status.RUNNING)
            updates.playFromStart();
    }

    public void setAssistantName(String name) {
        assistantName = Objects.requireNonNull(name);
        cells.forEach(cell -> cell.shown = null);
        list.refresh();
    }

    public Conversation conversation() {
        return source;
    }

    public ListView<Conversation.Item> list() {
        return list;
    }

    public boolean following() {
        return view.following;
    }

    public void followEnd() {
        view.following = true;
        view.unread = false;
        refreshFooter();
        if (!list.getItems().isEmpty()) {
            list.scrollTo(list.getItems().size() - 1);
            scrollPulses = 0;
            endPosition.start();
        }
    }

    private void suspendFollowing() {
        if (applying) return;
        endPosition.stop();
        view.following = false;
        rememberAnchor();
    }

    @SuppressWarnings("unchecked")
    private VirtualFlow<ListCell<Conversation.Item>> flow() {
        return (VirtualFlow<ListCell<Conversation.Item>>) list.lookup(".virtual-flow");
    }

    private boolean atEnd() {
        var flow = flow();
        if (flow == null || list.getItems().isEmpty()) return true;
        var last = flow.getLastVisibleCell();
        return last != null
                && last.getIndex() >= list.getItems().size() - 1
                && last.getBoundsInParent().getMaxY() <= flow.getHeight() + 2;
    }

    private void rememberAnchor() {
        var flow = flow();
        if (flow != null && flow.getFirstVisibleCell() != null) {
            var first = flow.getFirstVisibleCell();
            view.anchor = first.getIndex();
            view.offset = first.getLayoutY();
            if (first.getItem() != null) view.anchorId = first.getItem().id();
        }
    }

    private void restoreAnchor() {
        if (view.following) {
            followEnd();
            return;
        }
        for (int i = 0; i < list.getItems().size(); i++)
            if (list.getItems().get(i).id() == view.anchorId) {
                view.anchor = i;
                break;
            }
        var expected = view;
        list.scrollTo(view.anchor);
        Platform.runLater(() -> {
            if (!closed && view == expected && !view.following) {
                list.layout();
                var flow = flow();
                if (flow != null) {
                    var cell = flow.getVisibleCell(view.anchor);
                    if (cell != null) flow.scrollPixels(cell.getLayoutY() - view.offset);
                }
            }
        });
    }

    private void render() {
        render(true);
    }

    private void render(boolean preserveAnchor) {
        if (closed) return;
        var next = source == null ? List.<Conversation.Item>of() : source.items();
        if (source != null && rendered == source.revision()) return;
        if (preserveAnchor) rememberAnchor();
        applying = true;
        try {
            // Remove retired items without rebuilding all retained cells or their selections.
            var ids = new HashSet<Long>();
            next.forEach(item -> ids.add(item.id()));
            boolean retired = list.getItems().removeIf(item -> !ids.contains(item.id()));
            boolean anchorAffected = retired;
            view.expanded.keySet().retainAll(ids);
            view.toolStates.keySet().retainAll(ids);
            for (int i = 0; i < next.size(); i++) {
                var item = next.get(i);
                if (item.role() == Conversation.Role.TOOL) {
                    String previous = view.toolStates.put(item.id(), item.state());
                    if (item.state().equals("failed") && !"failed".equals(previous))
                        view.expanded.put(item.id(), true);
                }
                if (i >= list.getItems().size()) list.getItems().add(item);
                else if (!list.getItems().get(i).equals(item)) {
                    if (i <= view.anchor) anchorAffected = true;
                    list.getItems().set(i, item);
                }
            }
            rendered = source == null ? -1 : source.revision();
            if (!view.following) view.unread = true;
            refreshLabels();
            if (preserveAnchor && !view.following && anchorAffected) restoreAnchor();
        } finally {
            applying = false;
        }
        if (view.following) followEnd();
    }

    private void refreshLabels() {
        latest.setText(context.text("conversation.latest"));
        list.setAccessibleText(context.text("conversation.title"));
        list.setPlaceholder(new Label(context.text("conversation.empty")));
        notice.setText(
                source != null && (source.discarded() > 0 || source.limited())
                        ? context.text("conversation.limited")
                        : "");
        notice.setVisible(!notice.getText().isEmpty());
        notice.setManaged(notice.isVisible());
        refreshFooter();
    }

    private void refreshFooter() {
        var footer = getBottom();
        boolean show = !view.following && view.unread;
        footer.setVisible(show);
        footer.setManaged(show);
    }

    private String state(String value) {
        return context.text(
                "conversation.state."
                        + switch (value) {
                            case "sending",
                                    "sent",
                                    "failed",
                                    "cancelled",
                                    "streaming",
                                    "pending",
                                    "in_progress",
                                    "completed",
                                    "interrupted",
                                    "done",
                                    "error",
                                    "limited",
                                    "refused" ->
                                    value;
                            default -> "unknown";
                        });
    }

    private final class Cell extends ListCell<Conversation.Item> {
        private Conversation.Item shown;
        private final List<ConversationText> texts = new ArrayList<>();
        private final List<PauseTransition> feedback = new ArrayList<>();
        private final HBox row = new HBox();
        private final VBox body = new VBox(8);

        Cell() {
            getStyleClass().add("conversation-cell");
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            setPrefWidth(0);
            body.setMinWidth(0);
            row.setMinWidth(0);
            row.prefWidthProperty().bind(widthProperty().subtract(24));
            body.maxWidthProperty()
                    .bind(
                            javafx.beans.binding.Bindings.min(
                                    760, list.widthProperty().subtract(56).multiply(.86)));
            body.prefWidthProperty().bind(body.maxWidthProperty());
        }

        private void clearContent() {
            texts.forEach(ConversationText::dispose);
            texts.clear();
            feedback.forEach(PauseTransition::stop);
            feedback.clear();
            body.getChildren().clear();
        }

        @Override
        protected void updateItem(Conversation.Item item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                shown = null;
                clearContent();
                setGraphic(null);
                return;
            }
            if (item.equals(shown)) {
                setGraphic(row);
                return;
            }
            shown = item;
            row.setId("conversation-item-" + item.id());
            clearContent();
            row.getChildren().clear();
            body.getStyleClass().setAll("conversation-body");
            row.setAlignment(
                    switch (item.role()) {
                        case USER -> Pos.TOP_RIGHT;
                        case ASSISTANT -> Pos.TOP_LEFT;
                        default -> Pos.TOP_CENTER;
                    });
            if (item.role() == Conversation.Role.TOOL) tool(item);
            else if (item.role() == Conversation.Role.RESULT) {
                body.getStyleClass().add("conversation-result");
                body.getChildren()
                        .add(
                                label(
                                        state(item.state())
                                                + (item.text().isBlank()
                                                        ? ""
                                                        : " · " + item.text())));
            } else message(item);
            if (item.truncated())
                body.getChildren().add(label(context.text("conversation.truncated")));
            if (item.role() == Conversation.Role.USER
                    || item.role() == Conversation.Role.ASSISTANT) {
                boolean user = item.role() == Conversation.Role.USER;
                var tail = new SVGPath();
                tail.setContent(user ? "M 0 0 L 10 14 L 0 9 Z" : "M 10 0 L 0 14 L 10 9 Z");
                tail.getStyleClass()
                        .add(user ? "conversation-tail-user" : "conversation-tail-assistant");
                var holder = new VBox(tail);
                holder.setAlignment(Pos.BOTTOM_CENTER);
                holder.setTranslateY(4);
                holder.setMouseTransparent(true);
                if (user) row.getChildren().addAll(body, holder);
                else row.getChildren().addAll(holder, body);
            } else row.getChildren().add(body);
            setGraphic(row);
        }

        private Label label(String text) {
            var label = new Label(text);
            label.setWrapText(true);
            return label;
        }

        private void message(Conversation.Item item) {
            boolean user = item.role() == Conversation.Role.USER;
            body.getStyleClass().add(user ? "conversation-user" : "conversation-assistant");
            var header = new HBox(8);
            var who =
                    label(
                            user
                                    ? context.text("conversation.user")
                                    : assistantName == null
                                            ? context.text("conversation.assistant")
                                            : assistantName);
            who.getStyleClass().add("conversation-author");
            var spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            header.getChildren().addAll(who, spacer, copy(item.text()));
            body.getChildren().add(header);
            var sections =
                    user
                            ? List.of(
                                    new ConversationMarkdown.Section(
                                            item.text(), false, "", List.of()))
                            : ConversationMarkdown.parse(item.text());
            for (var section : sections) {
                if (section.code()) {
                    var codeHeader = new HBox(8, label(section.language()), copy(section.text()));
                    codeHeader.setAlignment(Pos.CENTER_LEFT);
                    body.getChildren().add(codeHeader);
                }
                addText(section, item.streaming());
            }
            if (item.streaming() || user && !item.state().equals("sent"))
                body.getChildren().add(label(state(item.state())));
        }

        private void tool(Conversation.Item item) {
            body.getStyleClass().add("conversation-tool");
            var toggle = new ToggleButton();
            toggle.setWrapText(true);
            toggle.setMaxWidth(Double.MAX_VALUE);
            toggle.setText(
                    (Boolean.TRUE.equals(view.expanded.get(item.id())) ? "▾ " : "▸ ")
                            + (item.title().isBlank()
                                    ? context.text("conversation.tool")
                                    : item.title())
                            + " · "
                            + state(item.state()));
            toggle.setSelected(Boolean.TRUE.equals(view.expanded.get(item.id())));
            body.getChildren().add(toggle);
            if (toggle.isSelected()) {
                if (item.input().isBlank() && item.output().isBlank() && item.text().isBlank())
                    body.getChildren().add(label(context.text("conversation.noDetails")));
                else {
                    detail("conversation.input", item.input());
                    detail("conversation.output", item.output());
                    detail("conversation.details", item.text());
                }
            }
            toggle.setOnAction(event -> {
                rememberAnchor();
                view.expanded.put(item.id(), toggle.isSelected());
                shown = null;
                updateItem(item, false);
                if (view.following) followEnd();
            });
        }

        private void detail(String title, String content) {
            if (!content.isBlank()) {
                body.getChildren().add(label(context.text(title)));
                addText(new ConversationMarkdown.Section(content, true, "", List.of()), false);
            }
        }

        private void addText(ConversationMarkdown.Section section, boolean streaming) {
            var text =
                    new ConversationText(
                            section, streaming, context, body.prefWidthProperty().subtract(32));
            texts.add(text);
            body.getChildren().add(text);
        }

        private Button copy(String value) {
            var button = new Button(context.text("conversation.copy"));
            button.setMinWidth(105 * context.settings().scale());
            button.getStyleClass().add("conversation-copy");
            button.setOnAction(event -> {
                var content = new ClipboardContent();
                content.putString(value);
                Clipboard.getSystemClipboard().setContent(content);
                button.setText(context.text("conversation.copied"));
                var pause = new PauseTransition(Duration.seconds(1.2));
                feedback.add(pause);
                pause.setOnFinished(done -> {
                    button.setText(context.text("conversation.copy"));
                    feedback.remove(pause);
                });
                pause.play();
            });
            return button;
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        updates.stop();
        endPosition.stop();
        context.settingsProperty().removeListener(appearance);
        cells.forEach(Cell::clearContent);
        states.clear();
        list.getItems().clear();
    }
}
