package p.studio.ui.javafx.ai;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.shape.SVGPath;
import p.studio.api.ai.AgentConnection;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.*;

/** Project-owned transient chats, shared composer and asynchronous agent presentation. */
public final class AiWorkspace extends SplitPane implements AutoCloseable {
    private final AppearanceContext context;
    private final TabPane tabs;
    private final Tab ai;
    private final ScrollPane page;
    private final ScrollPane drawer = new ScrollPane();
    private final BorderPane conversation = new BorderPane();
    private final VBox composer = new VBox(8);
    private final TextArea prompt = new TextArea();
    private final ToggleButton access = new ToggleButton();
    private final LocalChats chats = new LocalChats();
    private final AiChatDialogs dialogs;
    private final ListView<LocalChats.Chat> list = new ListView<>();
    private final StudioSelect<LocalChats.Chat> selector;
    private final MenuButton actions = new MenuButton();
    private final MenuItem renameAction = new MenuItem();
    private final MenuItem deleteAction = new MenuItem();
    private final Button renameButton;
    private final Button deleteButton;
    private final Button createChatButton;
    private final Label promptLabel = new Label();
    private final Label chatTitle = new Label();
    private final Tooltip accessTip = new Tooltip();
    private final AgentConnection agent;
    private final AgentChats execution;
    private final StudioConversation transcript;
    private final Label activity = new Label();
    private final Label connectionStatus = new Label();
    private final Button send;
    private final Button cancel;
    private final Button recover;
    private final Map<Dialog<?>, CompletableFuture<String>> permissionDialogs = new HashMap<>();
    private final Supplier<AppearanceContext> dialogContexts;
    private boolean deleting;
    private boolean closed;
    private boolean synchronizing;
    private final ChangeListener<Tab> selection = (o, before, after) -> selectionChanged(after);

    private void selectionChanged(Tab after) {
        if (execution != null && (execution.busy() || agent.busy()) && after != ai) {
            tabs.getSelectionModel().select(ai);
            return;
        }
        placeComposer();
    }

    private final ChangeListener<LocalChats.Chat> chatSelection =
            (o, before, after) -> {
                if (!synchronizing && !closed) {
                    if (after != null) {
                        chats.select(after.id());
                        refreshSelection();
                    } else {
                        // Let native selection changes finish before restoring the project-owned
                        // selection.
                        Platform.runLater(() -> {
                            if (!closed) refreshSelection();
                        });
                    }
                }
            };
    private final ChangeListener<String> draftChanges =
            (o, before, after) -> {
                if (!synchronizing && !closed && chats.active() != null) {
                    chats.write(after);
                    refreshAgent();
                }
            };
    private Node previousFocus;
    private boolean drawerOpen;
    private double divider = .65;

    public AiWorkspace(
            AppearanceContext context, TabPane tabs, Supplier<AppearanceContext> dialogContexts) {
        this(context, tabs, dialogContexts, AgentConnection.unavailable());
    }

    public AiWorkspace(
            AppearanceContext context,
            TabPane tabs,
            Supplier<AppearanceContext> dialogContexts,
            AgentConnection agent) {
        this.context = context;
        this.tabs = tabs;
        this.agent = agent;
        this.dialogContexts = dialogContexts;
        dialogs = new AiChatDialogs(dialogContexts);
        setId("ai-workspace-host");
        getStyleClass().addAll("studio-workspace-split", "studio-ai-dock");
        setOrientation(Orientation.VERTICAL);
        setMinWidth(0);

        prompt.setId("ai-prompt");
        prompt.setWrapText(true);
        prompt.setPrefRowCount(3);
        prompt.setMinHeight(70);
        promptLabel.setLabelFor(prompt);
        promptLabel.setWrapText(true);
        selector = new StudioSelect<>(context, "ai.chat", LocalChats.Chat::title);
        // With no selection, the native skin owns the display cell's prompt text.
        selector.setButtonCell(chatCell());
        selector.setId("ai-chat-select");
        selector.setMinWidth(90);
        createChatButton = actionButton("ai.newChat", "ai-compact-new-chat", this::newChat);
        actions.setId("ai-chat-actions");
        actions.getStyleClass().add("studio-compact-action");
        context.bindText(actions, "ai.actions");
        var loadAction = new MenuItem();
        loadAction.setDisable(true);
        renameAction.setId("ai-compact-rename-chat");
        deleteAction.setId("ai-compact-delete-chat");
        renameAction.setOnAction(e -> renameChat());
        deleteAction.setOnAction(e -> deleteChat());
        context.observe(() -> {
            loadAction.setText(context.text("ai.load"));
            renameAction.setText(context.text("ai.rename"));
            deleteAction.setText(context.text("ai.delete"));
        });
        actions.getItems().addAll(loadAction, renameAction, deleteAction);
        selector.setPrefWidth(180);
        var compactManager = new FlowPane(8, 8, selector, createChatButton, actions);
        compactManager.setAlignment(Pos.CENTER_LEFT);
        compactManager.setId("ai-compact-manager");

        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        send = actionButton("ai.send", "ai-send", this::send);
        send.getStyleClass().add("primary");
        var sendShortcut = new KeyCodeCombination(KeyCode.ENTER, KeyCombination.ALT_DOWN);
        prompt.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (sendShortcut.match(event)) {
                        event.consume();
                        send.fire();
                    }
                });
        var sendTip = new Tooltip();
        send.setTooltip(sendTip);
        context.observe(() -> {
            String hint = context.text("ai.send.hint");
            sendTip.setText(hint);
            send.setAccessibleHelp(hint);
            prompt.setAccessibleHelp(hint);
        });
        cancel = actionButton("ai.cancel", "ai-cancel", this::cancelTurn);
        recover = actionButton("ai.recover", "ai-recover", this::recover);
        // refreshAgent owns this localized label as the recovery action changes.
        recover.textProperty().unbind();
        var commands =
                new HBox(
                        8,
                        unavailableButton("ai.attach", "ai-attach"),
                        recover,
                        spacer,
                        cancel,
                        send);
        commands.setAlignment(Pos.CENTER_LEFT);
        composer.setId("ai-composer");
        composer.getStyleClass().add("studio-ai-composer");
        composer.setMinWidth(300);
        composer.setMinHeight(Region.USE_PREF_SIZE);
        composer.getChildren()
                .addAll(
                        compactManager,
                        promptLabel,
                        prompt,
                        commands,
                        new StudioText(context, "ai.local.temporary"));
        VBox.setVgrow(prompt, Priority.ALWAYS);
        list.setId("ai-chats");
        list.setCellFactory(view -> chatCell());
        list.setPlaceholder(new StudioText(context, "ai.chats.empty"));
        list.setMinHeight(80);
        context.observe(() -> list.setAccessibleText(context.text("ai.chats")));
        renameButton = actionButton("ai.rename", "ai-rename-chat", this::renameChat);
        deleteButton = actionButton("ai.delete", "ai-delete-chat", this::deleteChat);
        var chatActions =
                new FlowPane(
                        8,
                        8,
                        actionButton("ai.newChat", "ai-new-chat", this::newChat),
                        unavailableButton("ai.load", "ai-load-chat"),
                        renameButton,
                        deleteButton);
        var sidebar = new VBox(12, new StudioText(context, "ai.chats").title(), list, chatActions);
        sidebar.setId("ai-chat-manager");
        sidebar.getStyleClass().add("studio-ai-sidebar");
        sidebar.setMinWidth(150);
        sidebar.setPrefWidth(220);
        VBox.setVgrow(list, Priority.ALWAYS);

        transcript = new StudioConversation(context);
        transcript.setAssistantName("Codex");
        transcript.setId("ai-conversation");
        transcript.setMinHeight(90);
        transcript.setPrefHeight(200);
        activity.setId("ai-activity");
        activity.setWrapText(true);
        connectionStatus.setId("ai-connection-status");
        connectionStatus.setWrapText(true);
        var history = new VBox(8, transcript, activity);
        VBox.setVgrow(transcript, Priority.ALWAYS);
        conversation.setCenter(history);
        chatTitle.setId("ai-chat-title");
        chatTitle.setWrapText(true);
        chatTitle.getStyleClass().add("studio-ai-chat-title");
        conversation.setTop(new VBox(8, chatTitle, connectionStatus));
        var content = new BorderPane(conversation, null, null, null, sidebar);
        content.setId("ai-workspace");
        content.setMinWidth(480);
        content.setMinHeight(Region.USE_PREF_SIZE);
        ai = new Tab(context.text("ai.title"), content);
        ai.setId("ai-tab");
        ai.setClosable(false);
        context.observe(() -> ai.setText(context.text("ai.title")));
        tabs.getTabs().add(ai);

        page = new ScrollPane(tabs);
        page.setId("ai-tab-page");
        page.setFitToWidth(true);
        page.setFitToHeight(true);
        page.setMinSize(0, 90);
        drawer.setId("ai-prompt-drawer");
        drawer.setFitToWidth(true);
        drawer.setFitToHeight(true);
        drawer.setMinSize(0, 100);
        getItems().add(page);
        tabs.getSelectionModel().selectedItemProperty().addListener(selection);
        list.getSelectionModel().selectedItemProperty().addListener(chatSelection);
        selector.valueProperty().addListener(chatSelection);
        prompt.textProperty().addListener(draftChanges);

        var icon = new SVGPath();
        icon.setContent("M 8 0 L 10 6 L 16 8 L 10 10 L 8 16 L 6 10 L 0 8 L 6 6 Z");
        icon.getStyleClass().add("studio-ai-icon");
        icon.setMouseTransparent(true);
        access.setGraphic(icon);
        access.setId("ai-prompt-toggle");
        access.getStyleClass().add("studio-ai-access");
        access.setMaxHeight(Double.MAX_VALUE);
        access.setTooltip(accessTip);
        access.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> rememberFocus());
        access.setOnAction(e -> {
            if (isAiSelected()) focusPrompt();
            else if (drawerOpen) closeDrawer();
            else {
                rememberFocus();
                drawerOpen = true;
                placeComposer();
                focusPrompt();
            }
            refreshAccess();
        });
        execution =
                new AgentChats(
                        chats,
                        agent,
                        Platform::runLater,
                        this::refreshExecution,
                        id -> {
                            chats.select(id);
                            drawerOpen = false;
                            tabs.getSelectionModel().select(ai);
                            refreshSelection();
                        },
                        context::text);
        agent.permissions(this::permission);
        placeComposer();
        context.observe(() -> {
            refreshLocalText();
            refreshAccess();
            refreshAgent();
        });
        refreshItems();
        context.onClose(this::close);
    }

    private static ListCell<LocalChats.Chat> chatCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(LocalChats.Chat item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.title());
            }
        };
    }

    private Button actionButton(String key, String id, Runnable action) {
        var button = new StudioButton(context, key, false);
        button.setId(id);
        button.getStyleClass().add("studio-compact-action");
        button.setOnAction(e -> action.run());
        context.onClose(() -> button.setOnAction(null));
        return button;
    }

    private void newChat() {
        chats.create();
        refreshItems();
        focusPrompt();
    }

    private void renameChat() {
        var chat = chats.active();
        if (chat == null) return;
        dialogs.rename(
                getScene().getWindow(),
                chat.title(),
                title -> {
                    chats.rename(chat.id(), title);
                    refreshItems();
                    focusPrompt();
                });
    }

    private void deleteChat() {
        var chat = chats.active();
        if (chat == null) return;
        dialogs.delete(
                getScene().getWindow(),
                chat.title(),
                () -> {
                    deleting = true;
                    if (execution.running(chat.id())) cancelPermissions();
                    refreshSelection();
                    execution
                            .delete(chat.id())
                            .whenComplete((v, f) ->
                                    Platform.runLater(() -> {
                                        if (closed) return;
                                        deleting = false;
                                        refreshItems();
                                        if (f != null)
                                            activity.setText(
                                                    context.text("ai.error")
                                                            + ": "
                                                            + AgentChats.failureMessage(f));
                                        if (chats.active() != null) focusPrompt();
                                        else access.requestFocus();
                                    }));
                });
    }

    private void refreshItems() {
        if (closed) return;
        synchronizing = true;
        try {
            var items = chats.chats();
            list.getItems().setAll(items);
            selector.getItems().setAll(items);
            updateSelection();
        } finally {
            synchronizing = false;
        }
    }

    private void refreshSelection() {
        synchronizing = true;
        try {
            updateSelection();
        } finally {
            synchronizing = false;
        }
    }

    private void updateSelection() {
        var active = chats.active();
        list.getSelectionModel().select(active);
        selector.setValue(active);
        selector.setDisable(active == null);
        list.setFocusTraversable(active != null);
        prompt.setDisable(active == null);
        if (!prompt.getText().equals(chats.draft())) prompt.setText(chats.draft());
        renameButton.setDisable(active == null || deleting);
        deleteButton.setDisable(active == null || deleting);
        renameAction.setDisable(active == null || deleting);
        deleteAction.setDisable(active == null || deleting);
        actions.setDisable(active == null || deleting);
        refreshLocalText();
        refreshAgent();
    }

    private void send() {
        var chat = chats.active();
        if (chat != null) execution.send(chat.id());
    }

    private void cancelTurn() {
        cancelPermissions();
        execution.cancel();
    }

    private void recover() {
        if ((agent.busy() || !agent.servicesReady()) && !execution.busy()) {
            agent.recoverActivity()
                    .whenComplete((v, f) ->
                            Platform.runLater(() -> {
                                if (!closed) {
                                    refreshAgent();
                                    if (f != null) activity.setText(AgentChats.failureMessage(f));
                                }
                            }));
            return;
        }
        var chat = chats.active();
        if (chat != null && chats.draft().isBlank()) chats.write(execution.lastRequest(chat.id()));
        refreshSelection();
        focusPrompt();
    }

    private void refreshExecution() {
        if (closed) return;
        if (!list.getItems().equals(chats.chats())) {
            refreshItems();
            return;
        }
        synchronizing = true;
        try {
            if (!prompt.getText().equals(chats.draft())) prompt.setText(chats.draft());
        } finally {
            synchronizing = false;
        }
        refreshAgent();
    }

    private void refreshAgent() {
        if (execution == null || closed) return;
        if (!execution.busy()) cancelPermissions();
        var chat = chats.active();
        send.setDisable(chat == null || deleting || !execution.canSend(chat.id()));
        cancel.setDisable(!execution.busy());
        boolean cleanup = (agent.busy() || !agent.servicesReady()) && !execution.busy();
        recover.setText(
                context.text(
                        cleanup ? (agent.busy() ? "ai.cleanup" : "ai.tools.retry") : "ai.recover"));
        recover.setDisable(
                !cleanup
                        && (chat == null
                                || !chats.draft().isBlank()
                                || execution.lastRequest(chat.id()).isBlank()));
        boolean protectedActivity = execution.busy() || agent.busy();
        for (var tab : tabs.getTabs()) if (tab != ai) tab.setDisable(protectedActivity);
        if (protectedActivity) tabs.getSelectionModel().select(ai);
        transcript.show(chat == null ? null : execution.conversation(chat.id()));
        activity.setText(chat == null ? "" : execution.activity(chat.id()));
        var status = agent.status();
        connectionStatus.setText(
                context.text("ai.connection." + status.state().name())
                        + (status.detail().isBlank() ? "" : " · " + status.detail())
                        + (execution.busy()
                                ? " · " + context.text("ai.running.for", execution.runningTitle())
                                : ""));
    }

    private CompletionStage<String> permission(AgentConnection.Permission request) {
        var result = new CompletableFuture<String>();
        Platform.runLater(() -> {
            if (closed || !execution.permissionFor(request.sessionId())) {
                result.complete(null);
                return;
            }
            var child = dialogContexts.get();
            var dialog = new Alert(Alert.AlertType.NONE);
            dialog.initOwner(getScene().getWindow());
            dialog.setResizable(true);
            dialog.setTitle(child.text("ai.permission"));
            dialog.setHeaderText(
                    child.text("ai.permission")
                            + " · "
                            + execution.permissionTitle(request.sessionId()));
            if (request.details().isBlank()) dialog.setContentText(request.title());
            else {
                var detail = new TextArea(request.details());
                detail.setEditable(false);
                detail.setWrapText(true);
                detail.setPrefRowCount(8);
                dialog.getDialogPane().setContent(new VBox(8, new Label(request.title()), detail));
            }
            dialog.getDialogPane().setId("ai-permission-dialog");
            child.attach(dialog.getDialogPane());
            var options = new LinkedHashMap<ButtonType, String>();
            for (var choice : request.choices()) {
                var button = new ButtonType(choice.name(), ButtonBar.ButtonData.OTHER);
                options.put(button, choice.id());
                dialog.getButtonTypes().add(button);
            }
            dialog.getButtonTypes().add(ButtonType.CANCEL);
            permissionDialogs.put(dialog, result);
            dialog.setOnHidden(e -> {
                permissionDialogs.remove(dialog);
                child.close();
                result.complete(options.get(dialog.getResult()));
            });
            dialog.show();
            dialog.getDialogPane().lookupButton(ButtonType.CANCEL).requestFocus();
        });
        return result;
    }

    private void cancelPermissions() {
        for (var dialog : List.copyOf(permissionDialogs.keySet())) {
            permissionDialogs.get(dialog).complete(null);
            dialog.close();
        }
    }

    public CompletionStage<Void> closeAgent() {
        cancelPermissions();
        return execution.closeAgent();
    }

    public Label connectionStatus() {
        return connectionStatus;
    }

    private void refreshLocalText() {
        var active = chats.active();
        String destination = active == null ? context.text("ai.noChat") : active.title();
        chatTitle.setText(destination);
        promptLabel.setText(
                active == null
                        ? context.text("ai.prompt")
                        : context.text("ai.prompt.for", destination));
        prompt.setAccessibleText(promptLabel.getText());
        prompt.setPromptText(
                context.text(active == null ? "ai.createFirst" : "ai.prompt.placeholder"));
        selector.setPromptText(context.text("ai.noChat"));
    }

    private Button unavailableButton(String key, String id) {
        var button = new StudioButton(context, key, key.equals("ai.send"));
        button.setId(id);
        button.getStyleClass().add("studio-compact-action");
        button.setDisable(true);
        return button;
    }

    private boolean isAiSelected() {
        return tabs.getSelectionModel().getSelectedItem() == ai;
    }

    private void rememberFocus() {
        if (getScene() != null && getScene().getFocusOwner() != access)
            previousFocus = getScene().getFocusOwner();
    }

    private void focusPrompt() {
        // ScrollPane skins attach newly moved content during CSS/layout, before it can take focus.
        applyCss();
        layout();
        if (chats.active() == null) createChatButton.requestFocus();
        else prompt.requestFocus();
    }

    private void closeDrawer() {
        drawerOpen = false;
        placeComposer();
        if (canRestoreFocus(previousFocus)) previousFocus.requestFocus();
        else access.requestFocus();
        previousFocus = null;
    }

    private boolean canRestoreFocus(Node node) {
        if (node == null || node.getScene() != getScene() || node.isDisabled()) return false;
        for (Node current = node; current != null; current = current.getParent())
            if (!current.isVisible()) return false;
        return true;
    }

    private void placeComposer() {
        if (closed) return;
        if (getItems().contains(drawer)) divider = getDividerPositions()[0];
        conversation.setBottom(null);
        drawer.setContent(null);
        boolean docked = !isAiSelected() && drawerOpen;
        if (isAiSelected()) conversation.setBottom(composer);
        else if (docked) drawer.setContent(composer);
        if (docked && !getItems().contains(drawer)) {
            getItems().add(drawer);
            setDividerPositions(divider);
        } else if (!docked) getItems().remove(drawer);
        refreshAccess();
    }

    private void refreshAccess() {
        String key = isAiSelected() ? "ai.focus" : drawerOpen ? "ai.collapse" : "ai.open";
        access.setAccessibleText(context.text(key));
        accessTip.setText(context.text(key));
        access.setSelected(isAiSelected() || drawerOpen);
    }

    /**
     * Starting Play closes the external drawer without changing the draft or restoring old focus.
     */
    public void collapseForPlayback() {
        drawerOpen = false;
        previousFocus = null;
        placeComposer();
    }

    public void requestTabPageLayout() {
        tabs.requestLayout();
        var contentHost = tabs.getParent();
        if (contentHost != null) {
            contentHost.requestLayout();
        }
        page.requestLayout();
    }

    public ToggleButton accessButton() {
        return access;
    }

    public Tab tab() {
        return ai;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        cancelPermissions();
        execution.close();
        agent.permissions(p -> CompletableFuture.completedFuture(null));
        dialogs.close();
        tabs.getSelectionModel().selectedItemProperty().removeListener(selection);
        list.getSelectionModel().selectedItemProperty().removeListener(chatSelection);
        selector.valueProperty().removeListener(chatSelection);
        prompt.textProperty().removeListener(draftChanges);
        chats.close();
        list.getItems().clear();
        selector.getItems().clear();
        selector.setValue(null);
        prompt.clear();
        prompt.setDisable(true);
        renameAction.setOnAction(null);
        deleteAction.setOnAction(null);
        previousFocus = null;
        accessTip.hide();
        access.setOnAction(null);
        conversation.setBottom(null);
        drawer.setContent(null);
    }
}
