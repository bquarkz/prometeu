package p.studio.ui.javafx.code;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.layout.StackPane;
import javafx.stage.Modality;
import javafx.stage.Window;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** File actions shared by the two code navigators. UI state belongs to this project view. */
final class CodeFileActions {
    private final AppearanceContext appearance;
    private final Supplier<AppearanceContext> dialogs;
    private final Window owner;
    private final Executor executor;
    private final ProjectFiles files;
    private final ProjectDocuments documents;
    private final ProjectSourceCreation templates;
    private final String projectName;
    private final BooleanSupplier writable;
    private final Consumer<String> feedback;
    private final Consumer<ProjectDocuments.FileResult> changed;
    private final Function<String, List<String>> solutionImpact;
    private final Consumer<Boolean> relocationFence;
    private final BooleanSupplier canRelocate;
    private final ArrayDeque<UndoAction> undo = new ArrayDeque<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private boolean busy;
    private Dialog<?> activeDialog;

    CodeFileActions(
            AppearanceContext appearance,
            Supplier<AppearanceContext> dialogs,
            Window owner,
            Executor executor,
            ProjectFiles files,
            ProjectDocuments documents,
            ProjectSourceCreation templates,
            String projectName,
            BooleanSupplier writable,
            Consumer<String> feedback,
            Consumer<ProjectDocuments.FileResult> changed,
            Function<String, List<String>> solutionImpact,
            Consumer<Boolean> relocationFence,
            BooleanSupplier canRelocate) {
        this.appearance = appearance;
        this.dialogs = dialogs;
        this.owner = owner;
        this.executor = executor;
        this.files = files;
        this.documents = documents;
        this.templates = templates;
        this.projectName = projectName;
        this.writable = writable;
        this.feedback = feedback;
        this.changed = changed;
        this.solutionImpact = solutionImpact;
        this.relocationFence = relocationFence;
        this.canRelocate = canRelocate;
        Platform.runLater(this::reviewPendingFileIntent);
        appearance.onClose(() -> {
            closed.set(true);
            if (activeDialog != null) activeDialog.close();
            undo.clear();
        });
    }

    ContextMenu menu(CodeSources.Item item, boolean solution) {
        var menu = new ContextMenu();
        menu.setId("code-file-actions");
        menu.getStyleClass().add("code-document-context-menu");
        boolean enabled = available();
        boolean projectRow = item == null || item.fileActionsAllowed();
        if (templates != null
                && !templates.kinds().isEmpty()
                && projectRow
                && (solution
                        || item == null
                        || item.fileKind() != null
                                && item.fileKind() != ProjectFiles.Kind.UNKNOWN)) {
            var create = new Menu(appearance.text("code.fileActions.create"));
            create.setId("code-file-create");
            create.setDisable(!enabled || solution && files == null);
            for (var kind : templates.kinds()) {
                var choice = new MenuItem(kind.label());
                choice.setId("code-file-create-" + kind.id());
                choice.setOnAction(event -> create(kind, item, solution));
                create.getItems().add(choice);
            }
            menu.getItems().add(create);
        }
        var request = projectRow ? request(item) : null;
        if (request != null) {
            if (item.path() != null && !item.path().isBlank()) {
                menu.getItems()
                        .add(
                                action(
                                        "move",
                                        enabled && files != null,
                                        () -> move(request, item.path(), false)));
                menu.getItems()
                        .add(action("rename", enabled, () -> move(request, item.path(), true)));
            }
            menu.getItems().add(action("delete", enabled, () -> delete(request)));
        }
        if (undo.size() == 1) {
            var undoAction = undo.getFirst();
            menu.getItems().add(action("undo", enabled, () -> undo(undoAction)));
        } else if (!undo.isEmpty()) {
            var history = new Menu(appearance.text("code.fileActions.undo"));
            history.setId("code-file-undo");
            history.setDisable(!enabled);
            for (var undoAction : undo) {
                var choice = new MenuItem(undoLabel(undoAction));
                choice.setOnAction(event -> undo(undoAction));
                history.getItems().add(choice);
            }
            menu.getItems().add(history);
        }
        return menu;
    }

    private record UndoAction(
            ProjectDocuments.FileUndo receipt, ProjectDocuments.FileEffect effect, String path) {}

    private String undoLabel(UndoAction action) {
        return appearance.text(
                switch (action.effect()) {
                    case DELETED -> "code.fileActions.undoDelete";
                    case MOVED -> "code.fileActions.undoMove";
                    default -> "code.fileActions.undoCreate";
                },
                action.path());
    }

    private MenuItem action(String action, boolean enabled, Runnable run) {
        var item = new MenuItem(appearance.text("code.fileActions." + action));
        item.setId("code-file-" + action);
        item.setDisable(!enabled);
        item.setOnAction(event -> run.run());
        return item;
    }

    private static ProjectSourceReader.Request request(CodeSources.Item item) {
        if (item == null) return null;
        if (item.fileKind() == ProjectFiles.Kind.FILE) {
            return new ProjectSourceReader.FileEntry(item.path());
        }
        if (item.solution() != null && item.solution().sourceId() != null) {
            return new ProjectSourceReader.SolutionSource(item.solution().sourceId());
        }
        return null;
    }

    boolean busy() {
        return busy;
    }

    private boolean available() {
        return !closed.get() && !busy && writable.getAsBoolean() && owner.isShowing();
    }

    private void create(ProjectSourceCreation.Kind kind, CodeSources.Item item, boolean solution) {
        if (!available()) return;
        busy = true;
        if (solution) {
            background(
                    () -> {
                        try {
                            return files.scan(closed::get);
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    },
                    entries -> {
                        if (entries == null) {
                            busy = false;
                            feedback.accept(appearance.text("code.fileActions.folderFailed"));
                        } else {
                            finishCreate(kind, chooseFolder(entries));
                        }
                    });
        } else {
            var directory =
                    item == null
                            ? ""
                            : item.fileKind() == ProjectFiles.Kind.DIRECTORY
                                    ? item.path()
                                    : parent(item.path());
            finishCreate(kind, Optional.of(directory));
        }
    }

    private static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private void finishCreate(ProjectSourceCreation.Kind kind, Optional<String> directory) {
        var name =
                directory
                        .filter(ignored -> writable.getAsBoolean())
                        .flatMap(path -> chooseName(kind, path));
        if (name.isEmpty() || !writable.getAsBoolean() || closed.get()) {
            busy = false;
            return;
        }
        var basename = name.orElseThrow();
        var filename = basename + "." + kind.extension();
        var folder = directory.orElseThrow();
        var path = folder.isEmpty() ? filename : folder + "/" + filename;
        background(
                () -> documents.create(path, templates.render(kind.id(), basename), closed::get),
                result -> finishMutation(result, null));
    }

    private record Folder(String name, String path) {}

    private Optional<String> chooseFolder(List<ProjectFiles.Entry> entries) {
        if (closed.get() || !writable.getAsBoolean()) return Optional.empty();
        var dialog = new Dialog<String>();
        var root = new TreeItem<>(new Folder(projectName, ""));
        entries.stream()
                .filter(CodeFileActions::writableFolder)
                .map(CodeFileActions::folder)
                .forEach(root.getChildren()::add);
        root.setExpanded(true);
        var tree = new TreeView<>(root);
        tree.setId("code-file-destination-tree");
        tree.setPrefSize(400, 290);
        tree.setCellFactory(view ->
                new TreeCell<>() {
                    @Override
                    protected void updateItem(Folder entry, boolean empty) {
                        super.updateItem(entry, empty);
                        setText(empty || entry == null ? null : entry.name());
                    }
                });
        tree.getSelectionModel().select(root);
        var navigation = new StackPane(tree);
        navigation.getStyleClass().add("code-navigation");
        dialog.getDialogPane().setContent(navigation);
        dialog.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        var selected = tree.getSelectionModel().selectedItemProperty();
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(selected.isNull());
        dialog.setResultConverter(button ->
                button == ButtonType.OK && selected.get() != null
                        ? selected.get().getValue().path()
                        : null);
        return show(
                dialog,
                "folder",
                "folderConfirm",
                appearance.text("code.fileActions.folderPrompt"));
    }

    private static boolean writableFolder(ProjectFiles.Entry entry) {
        return entry.kind() == ProjectFiles.Kind.DIRECTORY && entry.fileActionsAllowed();
    }

    private static TreeItem<Folder> folder(ProjectFiles.Entry directory) {
        var result = new TreeItem<>(new Folder(directory.name(), directory.relativePath()));
        directory.children().stream()
                .filter(CodeFileActions::writableFolder)
                .map(CodeFileActions::folder)
                .forEach(result.getChildren()::add);
        return result;
    }

    private Optional<String> chooseName(ProjectSourceCreation.Kind kind, String directory) {
        var dialog = new TextInputDialog(kind.suggestedBasename());
        dialog.setContentText(
                appearance.text("code.fileActions.namePrompt", "." + kind.extension()));
        dialog.getEditor().setEditable(!kind.fixedBasename());
        dialog.getEditor().getStyleClass().add("studio-field");
        var confirm = dialog.getDialogPane().lookupButton(ButtonType.OK);
        confirm.disableProperty()
                .bind(
                        Bindings.createBooleanBinding(
                                () -> !validBasename(dialog.getEditor().getText()),
                                dialog.getEditor().textProperty()));
        return show(
                dialog,
                "name",
                "create",
                appearance.text(
                        "code.fileActions.nameLocation",
                        kind.label(),
                        directory.isEmpty() ? projectName : directory));
    }

    private static boolean validBasename(String name) {
        return !name.isBlank()
                && name.equals(name.strip())
                && !name.endsWith(".")
                && name.chars()
                        .noneMatch(character ->
                                Character.isISOControl(character)
                                        || "/\\:*?\"<>|".indexOf(character) >= 0);
    }

    private List<ProjectFiles.Entry> scanFolders() {
        try {
            return files.scan(closed::get);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void move(ProjectSourceReader.Request request, String source, boolean rename) {
        if (!available()) return;
        busy = true;
        if (rename) {
            int slash = source.lastIndexOf('/');
            String parent = slash < 0 ? "" : source.substring(0, slash);
            var name = chooseFilename(filename(source), parent);
            if (name.isEmpty()) busy = false;
            else previewMove(request, joined(parent, name.orElseThrow()));
            return;
        }
        background(
                this::scanFolders,
                entries -> {
                    var directory =
                            entries == null ? Optional.<String>empty() : chooseFolder(entries);
                    if (directory.isEmpty()) busy = false;
                    else previewMove(request, joined(directory.orElseThrow(), filename(source)));
                });
    }

    private Optional<String> chooseFilename(String previous, String directory) {
        var dialog = new TextInputDialog(previous);
        dialog.getEditor().getStyleClass().add("studio-field");
        dialog.getDialogPane()
                .lookupButton(ButtonType.OK)
                .disableProperty()
                .bind(
                        Bindings.createBooleanBinding(
                                () -> !validBasename(dialog.getEditor().getText()),
                                dialog.getEditor().textProperty()));
        return show(
                dialog,
                "filename",
                "filenameConfirm",
                appearance.text(
                        "code.fileActions.filenamePrompt",
                        directory.isEmpty() ? projectName : directory));
    }

    private void previewMove(ProjectSourceReader.Request request, String destination) {
        if (closed.get() || !writable.getAsBoolean()) {
            busy = false;
            return;
        }
        background(
                () -> documents.prepareMove(request, destination, closed::get),
                prepared -> {
                    if (!(prepared instanceof ProjectDocuments.MovePreview preview)) {
                        busy = false;
                        feedback.accept(
                                prepared instanceof ProjectDocuments.MoveProblem problem
                                        ? appearance.text(
                                                "code.fileActions.rejected", problem.message())
                                        : appearance.text("code.fileActions.failed"));
                        return;
                    }
                    var alert = new Alert(Alert.AlertType.CONFIRMATION);
                    alert.initModality(Modality.NONE);
                    String impact =
                            appearance.text(
                                    "code.fileActions.moveImpact",
                                    preview.path(),
                                    preview.destinationPath());
                    if (preview.dirty())
                        impact += "\n\n" + appearance.text("code.fileActions.moveDirty");
                    alert.setContentText(impact);
                    alert.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
                    if (show(
                                            alert,
                                            "move",
                                            "move",
                                            appearance.text(
                                                    "code.fileActions.destination",
                                                    preview.destinationPath()))
                                    .filter(ButtonType.OK::equals)
                                    .isEmpty()
                            || !writable.getAsBoolean()
                            || closed.get()) {
                        busy = false;
                        return;
                    }
                    relocate(() -> documents.move(preview, closed::get), null);
                });
    }

    private static String filename(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    private static String joined(String directory, String filename) {
        return directory.isEmpty() ? filename : directory + "/" + filename;
    }

    private void relocate(Supplier<ProjectDocuments.FileResult> operation, UndoAction attempted) {
        if (!canRelocate.getAsBoolean()) {
            busy = false;
            feedback.accept(appearance.text("code.fileActions.busy"));
            return;
        }
        relocationFence.accept(true);
        background(
                operation,
                result -> {
                    try {
                        finishMutation(result, attempted);
                    } finally {
                        relocationFence.accept(false);
                    }
                });
    }

    private void delete(ProjectSourceReader.Request request) {
        if (!available()) return;
        busy = true;
        background(
                () -> documents.prepareDelete(request, closed::get),
                prepared -> {
                    if (!(prepared instanceof ProjectDocuments.DeletePreview preview)) {
                        busy = false;
                        feedback.accept(
                                prepared instanceof ProjectDocuments.DeleteProblem problem
                                        ? appearance.text(
                                                "code.fileActions.rejected", problem.message())
                                        : appearance.text("code.fileActions.failed"));
                        return;
                    }
                    if (preview.dirty()) {
                        busy = false;
                        feedback.accept(appearance.text("code.fileActions.dirty", preview.path()));
                        return;
                    }
                    if (!writable.getAsBoolean()) {
                        busy = false;
                        return;
                    }
                    var alert = new Alert(Alert.AlertType.CONFIRMATION);
                    var impact =
                            new StringBuilder(appearance.text("code.fileActions.deleteImpact"));
                    var known = solutionImpact.apply(preview.path());
                    if (!known.isEmpty()) {
                        impact.append("\n\n")
                                .append(
                                        appearance.text(
                                                "code.fileActions.deleteTargets",
                                                String.join(", ", known)));
                    }
                    if (preview.openRevision().isPresent()) {
                        impact.append("\n\n")
                                .append(appearance.text("code.fileActions.deleteOpen"));
                    }
                    alert.setContentText(impact.toString());
                    alert.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
                    if (show(
                                            alert,
                                            "delete",
                                            "delete",
                                            appearance.text(
                                                    "code.fileActions.deletePath", preview.path()))
                                    .filter(ButtonType.OK::equals)
                                    .isEmpty()
                            || closed.get()
                            || !writable.getAsBoolean()) {
                        busy = false;
                        return;
                    }
                    background(
                            () -> documents.delete(preview, closed::get),
                            result -> finishMutation(result, null));
                });
    }

    private void undo(UndoAction action) {
        if (!available() || !undo.contains(action)) return;
        busy = true;
        if (action.effect() == ProjectDocuments.FileEffect.MOVED) {
            relocate(() -> documents.undo(action.receipt(), closed::get), action);
        } else {
            background(
                    () -> documents.undo(action.receipt(), closed::get),
                    result -> finishMutation(result, action));
        }
    }

    private void finishMutation(ProjectDocuments.FileResult result, UndoAction attempted) {
        busy = false;
        if (result == null) {
            feedback.accept(appearance.text("code.fileActions.failed"));
            return;
        }
        if (attempted != null
                && (result.effect() != ProjectDocuments.FileEffect.NONE
                        || result.undo().isPresent())) {
            undo.remove(attempted);
        }
        result.undo()
                .ifPresent(receipt -> {
                    var effect = attempted == null ? result.effect() : attempted.effect();
                    var path = attempted == null ? result.path() : attempted.path();
                    undo.addFirst(new UndoAction(receipt, effect, path));
                });
        if (result.effect() != ProjectDocuments.FileEffect.NONE) changed.accept(result);
        if (result.status() == ProjectDocuments.SaveStatus.UNCERTAIN) reviewPendingFileIntent();
        if (result.status() != ProjectDocuments.SaveStatus.SAVED) {
            feedback.accept(appearance.text("code.fileActions.rejected", result.message()));
        } else {
            var action = result.effect().name().toLowerCase(Locale.ROOT);
            feedback.accept(appearance.text("code.fileActions.result." + action, result.path()));
        }
    }

    private void reviewPendingFileIntent() {
        if (documents == null || closed.get()) return;
        background(
                () -> {
                    try {
                        return documents.reviewFileIntents(closed::get);
                    } catch (IOException failure) {
                        return null;
                    }
                },
                reviews -> {
                    if (reviews == null) {
                        feedback.accept(appearance.text("code.fileActions.reviewFailed"));
                        return;
                    }
                    if (reviews.isEmpty() || closed.get()) return;
                    var review = reviews.getFirst();
                    if (review.operation().startsWith("resource-")) {
                        reviewResourceIntent(review);
                        return;
                    }
                    var details =
                            new StringBuilder()
                                    .append(review.operation())
                                    .append(": ")
                                    .append(review.path())
                                    .append("\n\n");
                    if (review.current().isPresent()) {
                        details.append(appearance.text("code.fileActions.reviewCurrent"))
                                .append("\n")
                                .append(review.current().orElseThrow().text());
                    } else details.append(appearance.text("code.fileActions.reviewMissing"));
                    review.destinationPath()
                            .ifPresent(path -> {
                                details.append("\n\n")
                                        .append(
                                                appearance.text(
                                                        "code.fileActions.reviewDestination"))
                                        .append(" ")
                                        .append(path)
                                        .append("\n");
                                if (review.destinationCurrent().isPresent())
                                    details.append(
                                                    appearance.text(
                                                            "code.fileActions.reviewCurrent"))
                                            .append("\n")
                                            .append(
                                                    review.destinationCurrent()
                                                            .orElseThrow()
                                                            .text());
                                else
                                    details.append(
                                            appearance.text("code.fileActions.reviewMissing"));
                            });
                    var text = new TextArea(details.toString());
                    text.setEditable(false);
                    text.setPrefRowCount(20);
                    var dialog = new Dialog<ButtonType>();
                    dialog.getDialogPane()
                            .getButtonTypes()
                            .setAll(ButtonType.OK, ButtonType.CANCEL);
                    dialog.getDialogPane().setContent(text);
                    if (show(
                                            dialog,
                                            "review",
                                            "reviewAccept",
                                            appearance.text("code.fileActions.reviewPrompt"))
                                    .orElse(ButtonType.CANCEL)
                            != ButtonType.OK) return;
                    if (review.operation().equals("adopt-move")
                            || review.operation().equals("resolve-no-move")
                            || review.operation().equals("move")) {
                        background(
                                () ->
                                        !review.operation().equals("move")
                                                ? documents.retryFileRelocation(
                                                        review.path(), closed::get)
                                                : documents.resolveFileRelocation(
                                                        review, closed::get),
                                adopted -> {
                                    if (adopted != null && adopted.success()) {
                                        changed.accept(adopted);
                                        changed.accept(
                                                new ProjectDocuments.FileResult(
                                                        ProjectDocuments.SaveStatus.SAVED,
                                                        "",
                                                        ProjectDocuments.FileEffect.NONE,
                                                        review.path(),
                                                        "",
                                                        Optional.empty()));
                                        reviewPendingFileIntent();
                                    } else
                                        feedback.accept(
                                                appearance.text("code.fileActions.reviewStale"));
                                });
                    } else {
                        background(
                                () -> documents.resolveFileIntent(review, closed::get),
                                accepted -> {
                                    if (Boolean.TRUE.equals(accepted)) {
                                        changed.accept(
                                                new ProjectDocuments.FileResult(
                                                        ProjectDocuments.SaveStatus.SAVED,
                                                        "",
                                                        ProjectDocuments.FileEffect.NONE,
                                                        review.path(),
                                                        "",
                                                        Optional.empty()));
                                        reviewPendingFileIntent();
                                    } else
                                        feedback.accept(
                                                appearance.text("code.fileActions.reviewStale"));
                                });
                    }
                });
    }

    private void reviewResourceIntent(ProjectDocuments.FileIntentReview review) {
        var details = new StringBuilder(review.resourceLabel().orElse(""));
        details.append("\n\n")
                .append(appearance.text("code.fileActions.resourcePaths"))
                .append("\n");
        review.resourcePaths().forEach(path -> details.append(path).append("\n"));
        details.append("\n").append(appearance.text("code.fileActions.sourcePaths")).append("\n");
        review.sourcePaths().forEach(path -> details.append(path).append("\n"));
        details.append("\n").append(appearance.text("code.fileActions.observedPaths")).append("\n");
        review.resourceObservedEntries().forEach(entry -> details.append(entry).append("\n"));
        var text = new TextArea(details.toString());
        text.setEditable(false);
        text.setPrefRowCount(20);
        var dialog = new Dialog<ButtonType>();
        dialog.getDialogPane().getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().setContent(text);
        if (show(
                                dialog,
                                "resourceReview",
                                "resourceAccept",
                                appearance.text("code.fileActions.resourceReviewPrompt"))
                        .orElse(ButtonType.CANCEL)
                != ButtonType.OK) return;
        background(
                () -> documents.resolveFileIntent(review, closed::get),
                accepted -> {
                    if (Boolean.TRUE.equals(accepted)) {
                        changed.accept(
                                new ProjectDocuments.FileResult(
                                        ProjectDocuments.SaveStatus.SAVED,
                                        "",
                                        ProjectDocuments.FileEffect.NONE,
                                        "",
                                        "",
                                        Optional.empty()));
                        reviewPendingFileIntent();
                    } else feedback.accept(appearance.text("code.fileActions.reviewStale"));
                });
    }

    private <T> Optional<T> show(Dialog<T> dialog, String purpose, String confirm, String header) {
        if (closed.get() || !owner.isShowing()) return Optional.empty();
        var pane = dialog.getDialogPane();
        pane.setId("code-file-" + purpose + "-dialog");
        dialog.initOwner(owner);
        dialog.setTitle(appearance.text("code.fileActions." + purpose + "Title"));
        dialog.setHeaderText(header);
        var okay = (Button) pane.lookupButton(ButtonType.OK);
        okay.setId("code-file-" + purpose + "-confirm");
        okay.setText(appearance.text("code.fileActions." + confirm));
        var cancel = (Button) pane.lookupButton(ButtonType.CANCEL);
        cancel.setId("code-file-" + purpose + "-cancel");
        cancel.setText(appearance.text("settings.cancel"));
        var child = dialogs.get();
        child.attach(pane);
        activeDialog = dialog;
        try {
            return dialog.showAndWait();
        } finally {
            activeDialog = null;
            child.close();
        }
    }

    private <T> void background(Supplier<T> work, Consumer<T> complete) {
        try {
            CompletableFuture.supplyAsync(work, executor)
                    .whenComplete((value, failure) ->
                            Platform.runLater(() -> {
                                if (!closed.get()) complete.accept(value);
                            }));
        } catch (RuntimeException rejected) {
            complete.accept(null);
        }
    }
}
