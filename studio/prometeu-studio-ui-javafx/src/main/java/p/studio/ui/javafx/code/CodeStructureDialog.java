package p.studio.ui.javafx.code;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.event.ActionEvent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.stage.Modality;
import javafx.stage.Window;
import p.studio.api.session.ProjectLanguageService.CallDirection;
import p.studio.api.session.ProjectLanguageService.CallHierarchyItem;
import p.studio.api.session.ProjectLanguageService.CallHierarchyResult;
import p.studio.api.session.ProjectLanguageService.DefinitionTarget;
import p.studio.api.session.ProjectLanguageService.EditorDocumentLink;
import p.studio.api.session.ProjectLanguageService.StructureStatus;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeStructureDialog {
    @FunctionalInterface
    interface Calls {
        CompletionStage<CallHierarchyResult> query(
                CallHierarchyItem item, CallDirection direction, BooleanSupplier cancelled);
    }

    private record Row(String name, DefinitionTarget target, CallHierarchyItem call) {}

    private record Page(String heading, List<Row> rows) {}

    private final AppearanceContext appearance;
    private Window owner;
    private Supplier<AppearanceContext> dialogs;
    private Session active;

    CodeStructureDialog(AppearanceContext appearance) {
        this.appearance = appearance;
    }

    void configure(Window window, Supplier<AppearanceContext> child) {
        owner = window;
        dialogs = child;
    }

    void links(
            List<EditorDocumentLink> links,
            Function<EditorDocumentLink, String> label,
            BooleanSupplier current,
            Consumer<DefinitionTarget> picked) {
        close();
        var session = new Session(false, current, picked);
        active = session;
        session.show();
        session.display(
                links.stream()
                        .map(link -> new Row(label.apply(link), link.target(), null))
                        .toList());
    }

    void calls(
            Executor worker,
            Function<BooleanSupplier, CompletionStage<CallHierarchyResult>> prepare,
            Calls query,
            BooleanSupplier current,
            Consumer<DefinitionTarget> picked) {
        close();
        var session = new Session(true, current, picked);
        active = session;
        session.show();
        session.wire(session.incoming, worker, query, CallDirection.INCOMING);
        session.wire(session.outgoing, worker, query, CallDirection.OUTGOING);
        session.load(worker, prepare);
    }

    void invalidateChanged() {
        if (active != null && !active.current.getAsBoolean()) active.stale();
    }

    void close() {
        if (active != null) active.dialog.close();
    }

    private final class Session {
        final Dialog<Row> dialog = new Dialog<>();
        final ListView<Row> list = new ListView<>();
        final Label status = new Label();
        final boolean calls;
        final BooleanSupplier current;
        final Consumer<DefinitionTarget> picked;
        AtomicBoolean request;
        Button incoming;
        Button outgoing;
        Button sites;
        Button back;
        final ArrayDeque<Page> history = new ArrayDeque<>();
        boolean invalid;

        Session(boolean calls, BooleanSupplier current, Consumer<DefinitionTarget> picked) {
            this.calls = calls;
            this.current = current;
            this.picked = picked;
        }

        void show() {
            dialog.initOwner(owner);
            dialog.initModality(Modality.NONE);
            dialog.setResizable(true);
            dialog.setTitle(
                    appearance.text(calls ? "code.structure.calls" : "code.structure.links"));
            var pane = dialog.getDialogPane();
            pane.setId(calls ? "code-call-hierarchy-dialog" : "code-document-links-dialog");
            var child = dialogs.get();
            child.attach(pane);
            var open = new ButtonType(appearance.text("code.structure.open"), ButtonData.OK_DONE);
            pane.getButtonTypes().setAll(open, ButtonType.CANCEL);
            pane.lookupButton(open).setId("code-structure-open");
            pane.lookupButton(open)
                    .disableProperty()
                    .bind(list.getSelectionModel().selectedItemProperty().isNull());
            ((Button) pane.lookupButton(ButtonType.CANCEL))
                    .setText(appearance.text("settings.cancel"));
            pane.lookupButton(ButtonType.CANCEL).setId("code-structure-cancel");
            if (calls) {
                incoming = direction(pane, "incoming");
                outgoing = direction(pane, "outgoing");
                sites = tool(pane, "sites");
                sites.disableProperty()
                        .bind(
                                Bindings.createBooleanBinding(
                                        () -> {
                                            var row = list.getSelectionModel().getSelectedItem();
                                            return row == null
                                                    || row.call() == null
                                                    || row.call().sites().isEmpty();
                                        },
                                        list.getSelectionModel().selectedItemProperty()));
                sites.addEventFilter(
                        ActionEvent.ACTION,
                        event -> {
                            event.consume();
                            var row = list.getSelectionModel().getSelectedItem();
                            if (row == null || row.call() == null) return;
                            remember();
                            pane.setHeaderText(
                                    appearance.text("code.structure.sitesFor", row.name()));
                            display(
                                    row.call().sites().stream()
                                            .map(site -> new Row(row.name(), site, null))
                                            .toList());
                        });
                back = tool(pane, "back");
                back.setDisable(true);
                back.addEventFilter(
                        ActionEvent.ACTION,
                        event -> {
                            event.consume();
                            if (history.isEmpty() || invalid) return;
                            cancel();
                            var page = history.removeLast();
                            pane.setHeaderText(page.heading());
                            display(page.rows());
                            back.setDisable(history.isEmpty());
                        });
                pane.setHeaderText(appearance.text("code.structure.documentLocal"));
            }
            list.setId("code-structure-results");
            list.setPrefSize(530, 290);
            status.setId("code-structure-status");
            status.setWrapText(true);
            list.getStyleClass().add("code-picker-list");
            list.setPlaceholder(status);
            list.setCellFactory(view ->
                    new ListCell<>() {
                        @Override
                        protected void updateItem(Row row, boolean empty) {
                            super.updateItem(row, empty);
                            setText(
                                    empty || row == null
                                            ? null
                                            : appearance.text(
                                                    "code.structure.result",
                                                    row.name(),
                                                    row.target().path(),
                                                    row.target().start().line() + 1));
                        }
                    });
            pane.setContent(list);
            dialog.setResultConverter(
                    choice -> choice == open ? list.getSelectionModel().getSelectedItem() : null);
            dialog.setOnHidden(event -> {
                cancel();
                if (active == this) active = null;
                child.close();
                var result = dialog.getResult();
                if (!invalid && result != null && current.getAsBoolean())
                    picked.accept(result.target());
            });
            dialog.show();
        }

        private Button tool(DialogPane pane, String name) {
            var type = new ButtonType(appearance.text("code.structure." + name), ButtonData.OTHER);
            pane.getButtonTypes().add(type);
            var button = (Button) pane.lookupButton(type);
            button.setId("code-structure-" + name);
            return button;
        }

        private Button direction(DialogPane pane, String name) {
            var button = tool(pane, name);
            button.disableProperty()
                    .bind(
                            Bindings.createBooleanBinding(
                                    () -> {
                                        var row = list.getSelectionModel().getSelectedItem();
                                        return row == null || row.call() == null;
                                    },
                                    list.getSelectionModel().selectedItemProperty()));
            return button;
        }

        private void remember() {
            if (history.size() == 32) history.removeFirst();
            history.addLast(
                    new Page(dialog.getDialogPane().getHeaderText(), List.copyOf(list.getItems())));
            back.setDisable(false);
        }

        void load(
                Executor worker,
                Function<BooleanSupplier, CompletionStage<CallHierarchyResult>> operation) {
            if (invalid || !current.getAsBoolean()) {
                stale();
                return;
            }
            cancel();
            var token = new AtomicBoolean();
            request = token;
            list.getItems().clear();
            status.setText(appearance.text("code.structure.pending"));
            try {
                CompletableFuture.supplyAsync(() -> operation.apply(token::get), worker)
                        .thenCompose(stage -> stage)
                        .whenComplete((result, failure) ->
                                Platform.runLater(() -> {
                                    if (active != this || token.get() || request != token) return;
                                    request = null;
                                    if (!current.getAsBoolean()
                                            || result != null
                                                    && result.status() == StructureStatus.STALE)
                                        stale();
                                    else if (failure != null || result == null)
                                        feedback("unavailable");
                                    else
                                        switch (result.status()) {
                                            case READY ->
                                                    display(
                                                            result.items().stream()
                                                                    .map(item ->
                                                                            new Row(
                                                                                    item.name(),
                                                                                    item.target(),
                                                                                    item))
                                                                    .toList());
                                            case UNSUPPORTED -> feedback("unsupported");
                                            default -> feedback("unavailable");
                                        }
                                }));
            } catch (RuntimeException rejected) {
                cancel();
                feedback("unavailable");
            }
        }

        private void wire(Button button, Executor worker, Calls query, CallDirection direction) {
            button.addEventFilter(
                    ActionEvent.ACTION,
                    event -> {
                        event.consume();
                        var selected = list.getSelectionModel().getSelectedItem();
                        if (selected == null || selected.call() == null) return;
                        remember();
                        dialog.getDialogPane()
                                .setHeaderText(
                                        appearance.text(
                                                direction == CallDirection.INCOMING
                                                        ? "code.structure.incomingFor"
                                                        : "code.structure.outgoingFor",
                                                selected.name()));
                        load(worker, token -> query.query(selected.call(), direction, token));
                    });
        }

        void display(List<Row> rows) {
            list.getItems().setAll(rows);
            list.getSelectionModel().selectFirst();
            if (rows.isEmpty()) feedback("empty");
        }

        void stale() {
            invalid = true;
            history.clear();
            if (back != null) back.setDisable(true);
            cancel();
            feedback("stale");
        }

        private void feedback(String suffix) {
            list.getItems().clear();
            status.setText(appearance.text("code.structure." + suffix));
        }

        private void cancel() {
            if (request != null) {
                request.set(true);
                request = null;
            }
        }
    }
}
