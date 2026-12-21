package p.studio.ui.javafx.code;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.event.EventHandler;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService.DefinitionResult;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;
import p.studio.api.session.ProjectLanguageService.DefinitionTarget;
import p.studio.api.session.ProjectLanguageService.NavigationIntent;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.ReadOnlyView;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeNavigation {
    private static final int HISTORY_LIMIT = 32;
    private static final boolean MAC =
            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");

    interface Document {
        String id();

        ProjectSourceReader.Request request();

        CodeArea area();

        ProjectDocuments.Document navigationRevision();

        CompletionStage<ReadOnlyView> navigationContext();
    }

    record Location(
            String id,
            ProjectSourceReader.Request request,
            String text,
            String sourceText,
            int anchor,
            int caret,
            Point2D scroll,
            ProjectDocuments.Document revision,
            Optional<SourceRevision> backingVersion) {
        Location(
                String id,
                ProjectSourceReader.Request request,
                String text,
                String sourceText,
                int anchor,
                int caret,
                Point2D scroll) {
            this(id, request, text, sourceText, anchor, caret, scroll, null, Optional.empty());
        }

        static Location capture(Document document, CodeNavigationVersionLookup versions) {
            if (document == null || document.request() == null) return null;
            final var area = document.area();
            final var revision = document.navigationRevision();
            return new Location(
                    document.id(),
                    document.request(),
                    area.getText(),
                    null,
                    area.getAnchor(),
                    area.getCaretPosition(),
                    new Point2D(
                            area.estimatedScrollXProperty().getValue(),
                            area.estimatedScrollYProperty().getValue()),
                    revision,
                    revision == null || revision.path() == null
                            ? Optional.empty()
                            : versions.lookup(document.request(), document.id(), revision.path()));
        }
    }

    @FunctionalInterface
    interface DefinitionQuery {
        CompletionStage<DefinitionResult> resolve(Position position, BooleanSupplier cancelled);

        default boolean current() {
            return true;
        }

        default boolean currentAfterOpening(String sourceId, ProjectDocuments.Document opened) {
            return false;
        }

        default boolean accepts(String sourceId, ProjectSourceReader.Snapshot snapshot) {
            return true;
        }
    }

    private final class Pending {
        final Document origin;
        final Location location;
        final ProjectDocuments.Document revision;
        final CompletionStage<ReadOnlyView> context;
        final Node owner;
        final Point2D screen;
        volatile boolean cancelled;
        volatile CompletableFuture<DefinitionResult> response;
        boolean choosing;
        boolean verifyConsultation;
        boolean fromInspector;
        DefinitionQuery operation;
        String openingId;
        Location expectedHistory;

        Pending(Document origin, Node owner, Point2D screen) {
            this.origin = origin;
            this.location = Location.capture(origin, versionLookup);
            this.revision = origin == null ? null : origin.navigationRevision();
            this.context = origin == null ? null : origin.navigationContext();
            this.owner = owner;
            this.screen = screen;
        }
    }

    private final AppearanceContext appearance;
    private final Supplier<Document> active;
    private final Function<String, Document> lookup;
    private final Consumer<String> notice;
    private final Consumer<Location> show;
    private final ContextMenu chooser = new ContextMenu();
    private final ArrayDeque<Location> back = new ArrayDeque<>();
    private final ArrayDeque<Location> forward = new ArrayDeque<>();
    private final ReadOnlyBooleanWrapper canBack = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper canForward = new ReadOnlyBooleanWrapper();
    private CodeWorkspace.NavigationOpen opener;
    private Pending pending;
    private Executor executor;
    private long generation;
    private boolean visible;
    private CodeNavigationVersionLookup versionLookup = (request, id, path) -> Optional.empty();

    void versionLookup(CodeNavigationVersionLookup lookup) {
        versionLookup = Objects.requireNonNull(lookup);
    }

    private BooleanSupplier allowed = () -> true;

    void allowed(BooleanSupplier allowed) {
        this.allowed = Objects.requireNonNull(allowed);
        refreshButtons();
    }

    void accessChanged() {
        if (!allowed.getAsBoolean()) cancel();
        refreshButtons();
    }

    CodeNavigation(
            AppearanceContext appearance,
            Supplier<Document> active,
            Function<String, Document> lookup,
            Consumer<String> notice,
            Consumer<Location> show) {
        this.appearance = appearance;
        this.active = active;
        this.lookup = lookup;
        this.notice = notice;
        this.show = show;
        chooser.setId("code-definition-targets");
        chooser.getStyleClass().add("code-document-context-menu");
        chooser.setOnHidden(event -> {
            chooser.getItems().clear();
            final var dismissed = pending;
            if (dismissed != null && dismissed.choosing) {
                Platform.runLater(() -> {
                    if (pending == dismissed && dismissed.choosing) cancel();
                });
            }
        });
    }

    void configure(Executor executor) {
        this.executor = executor;
    }

    void opener(CodeWorkspace.NavigationOpen opener) {
        this.opener = opener;
    }

    void visible(boolean visible) {
        this.visible = visible;
        if (!visible) cancel();
        refreshButtons();
    }

    ReadOnlyBooleanProperty canBackProperty() {
        return canBack.getReadOnlyProperty();
    }

    ReadOnlyBooleanProperty canForwardProperty() {
        return canForward.getReadOnlyProperty();
    }

    void observe(Document document, Supplier<DefinitionQuery> query) {
        final var area = document.area();
        area.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (!event.isShortcutDown()
                            || event.getCode() != KeyCode.B
                            || event.isAltDown()
                            || event.isShiftDown()) return;
                    event.consume();
                    cancel();
                    if (!visible
                            || !allowed.getAsBoolean()
                            || active.get() != document
                            || executor == null) return;
                    var operation = query.get();
                    if (operation == null) {
                        report(DefinitionStatus.UNSUPPORTED);
                        return;
                    }
                    int caret = area.getCaretPosition();
                    var offset = area.offsetToPosition(caret, Bias.Forward);
                    var point =
                            area.getCaretBounds()
                                    .map(bounds -> new Point2D(bounds.getMinX(), bounds.getMaxY()))
                                    .orElseGet(() -> {
                                        var bounds = area.localToScreen(area.getBoundsInLocal());
                                        return bounds == null
                                                ? null
                                                : new Point2D(bounds.getMinX(), bounds.getMinY());
                                    });
                    resolve(
                            document,
                            operation,
                            new Position(offset.getMajor(), offset.getMinor()),
                            point);
                });
        area.addEventFilter(
                MouseEvent.ANY,
                new EventHandler<MouseEvent>() {
                    private MouseButton gesture;
                    private boolean suppressMenu;

                    @Override
                    public void handle(MouseEvent event) {
                        if (event.getEventType() == MouseEvent.MOUSE_PRESSED) {
                            gesture = null;
                            suppressMenu = false;
                            final var button = event.getButton();
                            if (!event.isShortcutDown() || button != MouseButton.PRIMARY) {
                                if (event.getButton() != MouseButton.NONE) cancel();
                                return;
                            }
                            if (!visible
                                    || !allowed.getAsBoolean()
                                    || active.get() != document
                                    || executor == null) return;
                            final var local =
                                    area.sceneToLocal(event.getSceneX(), event.getSceneY());
                            final var hit =
                                    area.hit(local.getX(), local.getY()).getCharacterIndex();
                            if (hit.isEmpty() || hit.getAsInt() >= area.getLength()) return;
                            // TextFlow can round an out-of-text or gutter hit onto a neighboring
                            // glyph.
                            final int index = hit.getAsInt();
                            final String text = area.getText();
                            final int start =
                                    index > 0
                                                    && Character.isSurrogatePair(
                                                            text.charAt(index - 1),
                                                            text.charAt(index))
                                            ? index - 1
                                            : index;
                            final int end = start + Character.charCount(text.codePointAt(start));
                            if (Character.isWhitespace(text.codePointAt(start))
                                    || area.getCharacterBoundsOnScreen(start, end)
                                            .filter(bounds ->
                                                    bounds.contains(
                                                            event.getScreenX(), event.getScreenY()))
                                            .isEmpty()) return;
                            gesture = button;
                            suppressMenu = true;
                            event.consume();
                            cancel();
                            final var offset = area.offsetToPosition(start, Bias.Forward);
                            final var position = new Position(offset.getMajor(), offset.getMinor());
                            final var operation = query.get();
                            if (operation == null) {
                                report(DefinitionStatus.UNSUPPORTED);
                                return;
                            }
                            resolve(
                                    document,
                                    operation,
                                    position,
                                    new Point2D(event.getScreenX(), event.getScreenY()));
                        } else if (gesture != null) {
                            if (event.getEventType() == MouseEvent.MOUSE_DRAGGED
                                    || event.getEventType() == MouseEvent.DRAG_DETECTED
                                    || event.getEventType() == MouseEvent.MOUSE_RELEASED
                                            && event.getButton() == gesture
                                    || event.getEventType() == MouseEvent.MOUSE_CLICKED
                                            && event.getButton() == gesture) {
                                event.consume();
                            }
                        }
                    }

                    private void menu(ContextMenuEvent event) {
                        if (suppressMenu && !event.isKeyboardTrigger()) event.consume();
                    }

                    {
                        area.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, this::menu);
                    }
                });
        area.caretPositionProperty()
                .addListener((observable, before, after) -> invalidateOrigin(document));
        area.anchorProperty()
                .addListener((observable, before, after) -> invalidateOrigin(document));
    }

    void invalidateOrigin(Document document) {
        if (pending != null && pending.origin == document) cancel();
    }

    private void resolve(
            Document source, DefinitionQuery operation, Position position, Point2D screen) {
        final var next = new Pending(source, source.area(), screen);
        next.operation = operation;
        if (next.location == null) {
            report(DefinitionStatus.UNSUPPORTED);
            return;
        }
        resolve(next, cancelled -> operation.resolve(position, cancelled));
    }

    void resolveDeclaration(Function<BooleanSupplier, CompletionStage<DefinitionResult>> query) {
        cancel();
        if (!visible || !allowed.getAsBoolean() || executor == null) {
            report(DefinitionStatus.UNSUPPORTED);
            return;
        }
        var next = new Pending(active.get(), null, null);
        next.verifyConsultation = true;
        next.fromInspector = true;
        resolve(next, query);
    }

    private void resolve(
            Pending next, Function<BooleanSupplier, CompletionStage<DefinitionResult>> query) {
        pending = next;
        notice.accept(null);
        try {
            CompletableFuture.supplyAsync(
                            () -> {
                                if (next.cancelled) throw new CancellationException();
                                return query.apply(() -> next.cancelled);
                            },
                            executor)
                    .thenCompose(stage -> {
                        next.response = stage.toCompletableFuture();
                        if (next.cancelled) next.response.cancel(true);
                        return next.response;
                    })
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (!current(next)) {
                                    if (pending == next) {
                                        boolean stale =
                                                next.operation != null && !next.operation.current();
                                        finish(next);
                                        if (stale) report(DefinitionStatus.STALE);
                                    }
                                    return;
                                }
                                if (failure != null || result == null) {
                                    finish(next);
                                    report(failureStatus(failure));
                                } else if (result.intent() == NavigationIntent.USAGES
                                        && (result.status() == DefinitionStatus.FOUND
                                                || result.status() == DefinitionStatus.NO_RESULT)) {
                                    choose(next, result.targets(), true);
                                } else if (result.status() != DefinitionStatus.FOUND) {
                                    finish(next);
                                    report(result.status());
                                } else if (result.targets().size() == 1) {
                                    visit(next, result.targets().getFirst());
                                } else {
                                    choose(next, result.targets(), false);
                                }
                            }));
        } catch (RuntimeException failure) {
            finish(next);
            report(failureStatus(failure));
        }
    }

    static DefinitionStatus failureStatus(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        if (failure instanceof CancellationException) return DefinitionStatus.STALE;
        return failure == null ? DefinitionStatus.UNAVAILABLE : DefinitionStatus.FAILED;
    }

    private void choose(Pending next, List<DefinitionTarget> targets, boolean usages) {
        if (next.owner == null || next.screen == null) {
            finish(next);
            report(DefinitionStatus.UNAVAILABLE);
            return;
        }
        next.choosing = true;
        chooser.setId(usages ? "code-usage-targets" : "code-definition-targets");
        if (usages) {
            chooser.getItems().add(usageLabel("code.navigation.usages"));
            if (targets.isEmpty()) chooser.getItems().add(usageLabel("code.navigation.no-usages"));
        }
        for (final var target : targets) {
            final var location =
                    appearance.text(
                            "code.navigation.target",
                            target.path(),
                            target.start().line() + 1,
                            target.start().character() + 1);
            final var item =
                    new MenuItem(
                            usages
                                    ? appearance.text(
                                            "code.navigation.usage-target",
                                            location,
                                            sourceLine(target))
                                    : location);
            item.setMnemonicParsing(false);
            item.getStyleClass().add("code-document-menu-item");
            item.setOnAction(event -> {
                // Keep the intent alive when clicking a choice closes the menu.
                if (current(next)) {
                    next.choosing = false;
                    visit(next, target);
                } else if (pending == next) {
                    boolean stale = next.operation != null && !next.operation.current();
                    finish(next);
                    if (stale) report(DefinitionStatus.STALE);
                }
            });
            chooser.getItems().add(item);
        }
        chooser.show(next.owner, next.screen.getX(), next.screen.getY());
    }

    private MenuItem usageLabel(String key) {
        final var label = new MenuItem(appearance.text(key));
        label.getStyleClass().add("code-document-menu-item");
        label.setDisable(true);
        return label;
    }

    private static String sourceLine(DefinitionTarget target) {
        final var text = normalized(target.text());
        final var start = offset(text, new Position(target.start().line(), 0));
        if (start < 0) return "";
        final var newline = text.indexOf('\n', start);
        final var line =
                text.substring(start, newline < 0 ? text.length() : newline)
                        .replace("\ufeff", "")
                        .strip();
        final int length = line.codePointCount(0, line.length());
        return length <= 120 ? line : line.substring(0, line.offsetByCodePoints(0, 119)) + "…";
    }

    void visitLine(int line) {
        cancel();
        if (!visible || !allowed.getAsBoolean()) return;
        var next = new Pending(active.get(), null, null);
        if (next.location == null || line < 0 || line >= next.origin.area().getParagraphs().size())
            return;
        pending = next;
        int start = next.origin.area().getAbsolutePosition(line, 0);
        var destination =
                new Location(
                        next.location.id(),
                        next.location.request(),
                        next.location.text(),
                        null,
                        start,
                        start,
                        null);
        notice.accept(null);
        open(
                next,
                destination,
                () -> {
                    if (next.location.anchor() != start || next.location.caret() != start)
                        remember(back, next.location);
                    forward.clear();
                },
                this::report);
    }

    void visitSymbol(DefinitionTarget target) {
        cancel();
        if (!visible || !allowed.getAsBoolean()) return;
        var next = new Pending(active.get(), null, null);
        next.verifyConsultation = true;
        pending = next;
        notice.accept(null);
        visit(next, target);
    }

    private void visit(Pending next, DefinitionTarget target) {
        final String sourceText = target.text();
        final String text =
                normalized(sourceText.startsWith("\ufeff") ? sourceText.substring(1) : sourceText);
        final int start = offset(text, target.start());
        final int end = offset(text, target.end());
        if (start < 0 || end < start) {
            finish(next);
            report(DefinitionStatus.INVALID_POSITION);
            return;
        }
        final var location =
                new Location(target.id(), target.request(), text, sourceText, start, start, null);
        open(
                next,
                location,
                () -> {
                    if (next.location != null
                            && (!next.location.id().equals(location.id())
                                    || next.location.anchor() != start
                                    || next.location.caret() != start))
                        remember(back, next.location);
                    forward.clear();
                },
                this::report);
    }

    void relocate(String previous, String next, ProjectSourceReader.Request request) {
        cancel();
        relocate(back, previous, next, request);
        relocate(forward, previous, next, request);
        refreshButtons();
    }

    private static void relocate(
            ArrayDeque<Location> history,
            String previous,
            String next,
            ProjectSourceReader.Request request) {
        var updated =
                history.stream()
                        .map(location ->
                                !location.id().equals(previous)
                                        ? location
                                        : new Location(
                                                next,
                                                request,
                                                location.text(),
                                                null,
                                                location.anchor(),
                                                location.caret(),
                                                location.scroll(),
                                                location.revision(),
                                                location.backingVersion()))
                        .toList();
        history.clear();
        history.addAll(updated);
    }

    void back() {
        history(back, forward);
    }

    void forward() {
        history(forward, back);
    }

    private void history(ArrayDeque<Location> from, ArrayDeque<Location> to) {
        cancel();
        final var location = from.peekLast();
        if (!visible || !allowed.getAsBoolean() || location == null) return;
        var existing = lookup.apply(location.id());
        var existingRevision = existing == null ? null : existing.navigationRevision();
        boolean sameBinding =
                location.revision() != null && location.revision().equals(existingRevision);
        var currentVersion =
                location.revision() == null || location.revision().path() == null
                        ? Optional.<SourceRevision>empty()
                        : versionLookup.lookup(
                                location.request(), location.id(), location.revision().path());
        if (!CodeNavigationHistory.accepts(
                location.revision(), existingRevision, location.backingVersion(), currentVersion)) {
            from.removeLast();
            refreshButtons();
            report(DefinitionStatus.STALE);
            return;
        }
        final var next = new Pending(active.get(), null, null);
        if (!sameBinding) next.expectedHistory = location;
        pending = next;
        notice.accept(null);
        open(
                next,
                location,
                () -> {
                    from.removeLast();
                    remember(to, next.location);
                },
                status -> {
                    if (status == DefinitionStatus.STALE) {
                        from.removeLast();
                        refreshButtons();
                    }
                    report(status);
                });
    }

    private void open(
            Pending next,
            Location destination,
            Runnable completed,
            Consumer<DefinitionStatus> failed) {
        if (!current(next)) return;
        final var existing = lookup.apply(destination.id());
        if (existing != null
                && (!next.verifyConsultation || existing.navigationRevision() != null)) {
            arrived(next, destination, completed, failed);
        } else if (opener == null) {
            finish(next);
            failed.accept(DefinitionStatus.UNAVAILABLE);
        } else {
            // The request is accepted only with the exact source identity and text used for
            // resolution.
            next.openingId = destination.id();
            opener.open(
                    destination.request(),
                    () -> current(next),
                    () -> next.cancelled,
                    snapshot ->
                            (next.operation == null
                                    ? accepts(destination, snapshot)
                                    : snapshot.id().equals(destination.id())
                                            && normalized(snapshot.text())
                                                    .equals(destination.text())
                                            && next.operation.accepts(destination.id(), snapshot)),
                    status -> {
                        if (pending != next || next.cancelled) return;
                        // Opening from empty history may have admitted and selected the first tab.
                        if (!current(next)) {
                            finish(next);
                            report(DefinitionStatus.STALE);
                            return;
                        }
                        if (status == DefinitionStatus.FOUND) {
                            arrived(next, destination, completed, failed);
                        } else {
                            finish(next);
                            failed.accept(status);
                        }
                    });
        }
    }

    private void arrived(
            Pending next,
            Location location,
            Runnable completed,
            Consumer<DefinitionStatus> failed) {
        final var destination = lookup.apply(location.id());
        finish(next);
        final var revision = destination == null ? null : destination.navigationRevision();
        if (destination == null
                || !destination.area().getText().equals(location.text())
                || revision != null
                        && (!revision.available() || !revision.text().equals(location.text()))) {
            failed.accept(DefinitionStatus.STALE);
            return;
        }
        show.accept(location);
        completed.run();
        refreshButtons();
    }

    private static boolean accepts(Location location, ProjectSourceReader.Snapshot snapshot) {
        if (!snapshot.id().equals(location.id())) return false;
        if (location.sourceText() == null)
            return normalized(snapshot.text()).equals(location.text());
        final String exact =
                snapshot.format().utf8Bom() ? "\ufeff" + snapshot.text() : snapshot.text();
        return exact.equals(location.sourceText());
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static int offset(String text, Position position) {
        int start = 0;
        for (int line = 0; line < position.line(); line++) {
            start = text.indexOf('\n', start) + 1;
            if (start == 0) return -1;
        }
        final int newline = text.indexOf('\n', start);
        final int end = newline < 0 ? text.length() : newline;
        if (position.character() > end - start) return -1;
        final int index = start + position.character();
        return index > start
                        && index < end
                        && Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index))
                ? -1
                : index;
    }

    private void report(DefinitionStatus status) {
        notice.accept("code.navigation." + status.name().toLowerCase(Locale.ROOT));
    }

    private static void remember(ArrayDeque<Location> history, Location location) {
        if (location == null) return;
        if (history.size() == HISTORY_LIMIT) history.removeFirst();
        history.addLast(location);
    }

    private boolean current(Pending request) {
        var opened = request.openingId == null ? null : lookup.apply(request.openingId);
        boolean validOperation =
                request.operation == null
                        || request.operation.current()
                        || opened != null
                                && request.operation.currentAfterOpening(
                                        request.openingId, opened.navigationRevision());
        boolean validHistory =
                request.expectedHistory == null
                        || request.expectedHistory
                                .backingVersion()
                                .equals(
                                        versionLookup.lookup(
                                                request.expectedHistory.request(),
                                                request.expectedHistory.id(),
                                                request.expectedHistory.revision().path()));
        return pending == request
                && !request.cancelled
                && visible
                && allowed.getAsBoolean()
                && validOperation
                && validHistory
                && active.get() == request.origin
                && (request.origin == null
                        || Objects.equals(request.revision, request.origin.navigationRevision())
                                && request.context == request.origin.navigationContext());
    }

    long generation() {
        return generation;
    }

    void focusLeftEditor() {
        // Activating Code from the Inspector moves focus to the tab header during the lookup.
        if (pending == null || !pending.fromInspector) cancel();
    }

    void cancel() {
        generation++;
        if (pending != null) finish(pending);
    }

    void cancelStale() {
        // Admission of a destination can itself publish document and VFS events. The
        // opening callback revalidates the captured context, including that admission.
        if (pending != null && pending.openingId != null) return;
        boolean hadPending = pending != null;
        cancel();
        if (hadPending) report(DefinitionStatus.STALE);
    }

    private void finish(Pending request) {
        pending = null;
        request.cancelled = true;
        if (request.response != null) request.response.cancel(true);
        chooser.hide();
    }

    private void refreshButtons() {
        canBack.set(visible && allowed.getAsBoolean() && !back.isEmpty());
        canForward.set(visible && allowed.getAsBoolean() && !forward.isEmpty());
    }
}
