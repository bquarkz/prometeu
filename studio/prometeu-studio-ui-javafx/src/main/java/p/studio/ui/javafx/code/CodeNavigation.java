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
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntPredicate;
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
import p.studio.api.session.Position;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.ReferenceLocation;
import p.studio.language.api.ReferenceStatus;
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

        Object navigationContext();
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
            if (document == null) return null;
            final var area = document.area();
            final var revision = document.navigationRevision();
            if (document.request() == null && revision == null) return null;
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

    interface ReferenceQuery extends DefinitionQuery {
        CompletionStage<Boolean> rebase(
                String sourceId,
                ProjectDocuments.Document opened,
                BooleanSupplier stillAllowed,
                BooleanSupplier cancelled);

        CompletionStage<ReferenceResponse> search(
                Position position, Optional<DeclarationTarget> selected, BooleanSupplier cancelled);

        @Override
        default CompletionStage<DefinitionResult> resolve(
                Position position, BooleanSupplier cancelled) {
            throw new UnsupportedOperationException();
        }
    }

    record ReferenceResponse(
            ReferenceStatus status,
            List<DeclarationTarget> choices,
            List<DefinitionTarget> declarations,
            List<DefinitionTarget> usages,
            Optional<ReferenceLocation> origin) {
        ReferenceResponse(
                ReferenceStatus status,
                List<DeclarationTarget> choices,
                List<DefinitionTarget> declarations,
                List<DefinitionTarget> usages) {
            this(status, choices, declarations, usages, Optional.empty());
        }

        static ReferenceResponse unavailable() {
            return new ReferenceResponse(
                    ReferenceStatus.UNAVAILABLE, List.of(), List.of(), List.of());
        }
    }

    private final class ReferenceRequest {
        final Document origin;
        final ReferenceQuery query;
        final Position position;
        final String originText;
        final int originOffset;
        final CodeReferenceLifecycle lifecycle = new CodeReferenceLifecycle();
        ReferenceResponse result;
        Optional<ReferenceLocation> originRange = Optional.empty();

        ReferenceRequest(Document origin, ReferenceQuery query, Position position) {
            this.origin = origin;
            this.query = query;
            this.position = position;
            this.originText = origin.area().getText();
            this.originOffset =
                    origin.area().getAbsolutePosition(position.line(), position.character());
        }

        boolean current() {
            return lifecycle.current(
                    referencesRequest == this,
                    visible,
                    allowed.getAsBoolean(),
                    !lifecycle.cancelled() && query.current());
        }
    }

    private CodeReferences referencesPanel;
    private ReferenceRequest referencesRequest;
    private Runnable referencesShown = () -> {};
    private BiConsumer<Document, Position> referencesRefresh = (document, position) -> {};
    private ContextMenu referenceChoices;

    CodeReferences referencesPanel() {
        if (referencesPanel == null)
            referencesPanel =
                    new CodeReferences(
                            this::visitReference, this::cancelReferences, this::repeatReferences);
        return referencesPanel;
    }

    void onReferencesShown(Runnable action) {
        referencesShown = action;
    }

    void onReferencesRefresh(BiConsumer<Document, Position> action) {
        referencesRefresh = action;
    }

    void findReferences(Document origin, ReferenceQuery query, Position position) {
        cancelReferences();
        referencesShown.run();
        if (query == null || !visible || !allowed.getAsBoolean() || executor == null) {
            referencesPanel()
                    .show(
                            appearance.text("code.references.unavailable"),
                            appearance.text("code.references.declaration"),
                            appearance.text("code.references.usages"),
                            List.of(),
                            List.of(),
                            false,
                            false,
                            appearance.text("code.references.cancel"),
                            appearance.text("code.references.refresh"));
            return;
        }
        var request = new ReferenceRequest(origin, query, position);
        referencesRequest = request;
        searchReferences(request, Optional.empty());
    }

    private void searchReferences(ReferenceRequest request, Optional<DeclarationTarget> selected) {
        referencesPanel()
                .show(
                        appearance.text("code.references.searching"),
                        appearance.text("code.references.declaration"),
                        appearance.text("code.references.usages"),
                        List.of(),
                        List.of(),
                        true,
                        false,
                        appearance.text("code.references.cancel"),
                        appearance.text("code.references.refresh"));
        try {
            CompletableFuture.supplyAsync(
                            () ->
                                    request.query.search(
                                            request.position,
                                            selected,
                                            () -> request.lifecycle.cancelled()),
                            executor)
                    .thenCompose(stage -> stage)
                    .whenComplete((result, failure) ->
                            Platform.runLater(() -> {
                                if (referencesRequest != request || request.lifecycle.cancelled())
                                    return;
                                if (!request.current()) {
                                    staleReferences();
                                    return;
                                }
                                if (failure != null || result == null)
                                    resultReferences(
                                            request,
                                            new ReferenceResponse(
                                                    ReferenceStatus.FAILED,
                                                    List.of(),
                                                    List.of(),
                                                    List.of()));
                                else {
                                    request.originRange = result.origin();
                                    if (result.status() == ReferenceStatus.CHOICE_REQUIRED)
                                        chooseReference(request, result);
                                    else resultReferences(request, result);
                                }
                            }));
        } catch (RuntimeException failure) {
            resultReferences(
                    request,
                    new ReferenceResponse(ReferenceStatus.FAILED, List.of(), List.of(), List.of()));
        }
    }

    private void chooseReference(ReferenceRequest request, ReferenceResponse result) {
        if (result.choices().isEmpty() || result.choices().size() != result.declarations().size()) {
            resultReferences(
                    request,
                    new ReferenceResponse(
                            ReferenceStatus.PARTIAL, List.of(), List.of(), List.of()));
            return;
        }
        var menu = new ContextMenu();
        referenceChoices = menu;
        menu.setOnHidden(event -> {
            if (referenceChoices == menu) {
                referenceChoices = null;
                if (referencesRequest == request
                        && !request.lifecycle.cancelled()
                        && request.result == null) cancelReferences();
            }
        });
        for (int i = 0; i < result.choices().size(); i++) {
            var choice = result.choices().get(i);
            var target = result.declarations().get(i);
            var item =
                    new MenuItem(
                            referenceChoiceLabel(target.path(), target.text(), target.start()));
            item.setOnAction(event -> {
                if (referencesRequest != request) return;
                referenceChoices = null;
                if (request.current()) searchReferences(request, Optional.of(choice));
                else staleReferences();
            });
            menu.getItems().add(item);
        }
        var bounds = referencesPanel().localToScreen(referencesPanel().getBoundsInLocal());
        if (bounds == null) {
            resultReferences(request, ReferenceResponse.unavailable());
            return;
        }
        menu.show(referencesPanel(), bounds.getMinX(), bounds.getMinY());
    }

    static String referenceChoiceLabel(String path, String source, Position position) {
        var text = normalized(source.startsWith("\ufeff") ? source.substring(1) : source);
        int start = offset(text, position);
        String excerpt = "";
        if (start >= 0) {
            int end = text.indexOf('\n', start);
            excerpt = text.substring(start, end < 0 ? text.length() : end).strip();
            if (excerpt.length() > 120) excerpt = excerpt.substring(0, 120) + "…";
        }
        return path
                + ":"
                + (position.line() + 1)
                + ":"
                + (position.character() + 1)
                + (excerpt.isEmpty() ? "" : " · " + excerpt);
    }

    private void resultReferences(ReferenceRequest request, ReferenceResponse result) {
        request.result = result;
        String message =
                switch (result.status()) {
                    case COMPLETE ->
                            result.usages().isEmpty()
                                    ? appearance.text("code.references.empty")
                                    : appearance.text(
                                            "code.references.count", result.usages().size());
                    case PARTIAL -> appearance.text("code.references.partial");
                    case PRIMITIVE -> appearance.text("code.references.primitive");
                    case NO_SYMBOL -> appearance.text("code.references.noSymbol");
                    case UNAVAILABLE -> appearance.text("code.references.unavailable");
                    case CANCELLED -> appearance.text("code.references.cancelled");
                    case FAILED -> appearance.text("code.references.failed");
                    case CHOICE_REQUIRED -> appearance.text("code.references.choose");
                };
        referencesPanel()
                .show(
                        message,
                        appearance.text("code.references.declaration"),
                        appearance.text("code.references.usages"),
                        result.declarations(),
                        result.usages(),
                        false,
                        false,
                        appearance.text("code.references.cancel"),
                        appearance.text("code.references.refresh"));
    }

    private void staleReferences() {
        var request = referencesRequest;
        if (request == null) return;
        request.lifecycle.cancel();
        closeReferenceChoices();
        var result = request.result;
        referencesPanel()
                .show(
                        appearance.text("code.references.stale"),
                        appearance.text("code.references.declaration"),
                        appearance.text("code.references.usages"),
                        result == null ? List.of() : result.declarations(),
                        result == null ? List.of() : result.usages(),
                        false,
                        true,
                        appearance.text("code.references.cancel"),
                        appearance.text("code.references.refresh"));
    }

    private void cancelReferences() {
        var request = referencesRequest;
        if (request == null) return;
        request.lifecycle.cancel();
        if (pending != null && pending.referenceOwner == request) cancel();
        closeReferenceChoices();
        referencesPanel()
                .show(
                        appearance.text("code.references.cancelled"),
                        appearance.text("code.references.declaration"),
                        appearance.text("code.references.usages"),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        appearance.text("code.references.cancel"),
                        appearance.text("code.references.refresh"));
    }

    private void closeReferenceChoices() {
        var menu = referenceChoices;
        referenceChoices = null;
        if (menu != null) menu.hide();
    }

    private void repeatReferences() {
        var request = referencesRequest;
        var text = request == null ? "" : request.origin.area().getText();
        var relocatedReference =
                request == null || lookup.apply(request.origin.id()) != request.origin
                        ? null
                        : relocateReference(
                                request.originText,
                                text,
                                request.originOffset,
                                request.originRange);
        if (relocatedReference == null) {
            referencesPanel()
                    .show(
                            appearance.text("code.references.refreshUnavailable"),
                            appearance.text("code.references.declaration"),
                            appearance.text("code.references.usages"),
                            List.of(),
                            List.of(),
                            false,
                            true,
                            appearance.text("code.references.cancel"),
                            appearance.text("code.references.refresh"));
            return;
        }
        var position =
                request.origin.area().offsetToPosition(relocatedReference.offset(), Bias.Forward);
        var relocated = new Position(position.getMajor(), position.getMinor());
        if (request.originText.equals(text)) {
            referencesRefresh.accept(request.origin, relocated);
            return;
        }
        var menu = new ContextMenu();
        referenceChoices = menu;
        var item =
                new MenuItem(
                        appearance.text("code.references.confirmRefresh")
                                + ": "
                                + text.substring(
                                        relocatedReference.start(), relocatedReference.end())
                                + " · "
                                + request.origin.id()
                                + ":"
                                + (relocated.line() + 1)
                                + ":"
                                + (relocated.character() + 1));
        item.setOnAction(event -> {
            referenceChoices = null;
            if (referencesRequest == request
                    && lookup.apply(request.origin.id()) == request.origin
                    && text.equals(request.origin.area().getText())
                    && allowed.getAsBoolean()) referencesRefresh.accept(request.origin, relocated);
        });
        menu.getItems().add(item);
        var bounds = referencesPanel().localToScreen(referencesPanel().getBoundsInLocal());
        if (bounds != null) menu.show(referencesPanel(), bounds.getMinX(), bounds.getMinY());
    }

    record RelocatedReference(int offset, int start, int end) {}

    static RelocatedReference relocateReference(
            String oldText, String newText, int offset, Optional<ReferenceLocation> origin) {
        if (!CodeEditorTarget.characterBoundary(oldText, offset)) return null;
        if (oldText.equals(newText)) return new RelocatedReference(offset, offset, offset);
        if (origin.isEmpty()) return null;
        int start = origin.orElseThrow().startUtf16();
        int end = origin.orElseThrow().endUtf16();
        if (end <= start
                || offset < start
                || offset > end
                || !CodeEditorTarget.characterBoundary(oldText, start)
                || !CodeEditorTarget.characterBoundary(oldText, end)) return null;
        int prefix = 0;
        while (prefix < oldText.length()
                && prefix < newText.length()
                && oldText.charAt(prefix) == newText.charAt(prefix)) prefix++;
        int suffix = 0;
        while (suffix < oldText.length() - prefix
                && suffix < newText.length() - prefix
                && oldText.charAt(oldText.length() - suffix - 1)
                        == newText.charAt(newText.length() - suffix - 1)) suffix++;
        int oldChangeEnd = oldText.length() - suffix;
        int shift;
        // An edit at either boundary can merge the name with surrounding syntax.
        if (oldChangeEnd < start) shift = newText.length() - oldText.length();
        else if (prefix > end) shift = 0;
        else return null;
        int newStart = start + shift;
        int newEnd = end + shift;
        if (!CodeEditorTarget.characterBoundary(newText, newStart)
                || !CodeEditorTarget.characterBoundary(newText, newEnd)
                || !newText.regionMatches(newStart, oldText, start, end - start)) return null;
        return new RelocatedReference(offset + shift, newStart, newEnd);
    }

    private void visitReference(DefinitionTarget target) {
        var request = referencesRequest;
        if (pending != null && pending.referenceOwner == request && pending.openingId != null)
            return;
        if (request == null || !request.current()) {
            staleReferences();
            return;
        }
        cancel();
        var next = new Pending(active.get(), null, null);
        next.operation = request.query;
        next.referenceOwner = request;
        pending = next;
        visit(next, target);
    }

    private final class Pending {
        final Document origin;
        final Location location;
        final ProjectDocuments.Document revision;
        final Object context;
        final Node owner;
        final Point2D screen;
        volatile boolean cancelled;
        volatile CompletableFuture<DefinitionResult> response;
        boolean choosing;
        boolean verifyConsultation;
        boolean capturedVisit;
        boolean projectVisit;
        boolean fromInspector;
        boolean rebased;
        ReferenceRequest referenceOwner;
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
    private BooleanSupplier readOnlyHistoryAllowed = () -> false;

    void allowed(BooleanSupplier allowed) {
        this.allowed = Objects.requireNonNull(allowed);
        refreshButtons();
    }

    void readOnlyHistoryAllowed(BooleanSupplier allowed) {
        readOnlyHistoryAllowed = Objects.requireNonNull(allowed);
        refreshButtons();
    }

    void accessChanged() {
        if (!allowed.getAsBoolean()) {
            cancel();
            staleReferences();
        }
        if (referencesPanel != null) referencesPanel.setDisable(!allowed.getAsBoolean());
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
        if (!visible) {
            cancel();
            staleReferences();
        }
        refreshButtons();
    }

    ReadOnlyBooleanProperty canBackProperty() {
        return canBack.getReadOnlyProperty();
    }

    ReadOnlyBooleanProperty canForwardProperty() {
        return canForward.getReadOnlyProperty();
    }

    void observe(Document document, Supplier<DefinitionQuery> query, IntPredicate documentLink) {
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
                            if (!(event.isShortcutDown() || event.isControlDown())
                                    || button != MouseButton.PRIMARY) {
                                if (event.getButton() != MouseButton.NONE) cancel();
                                return;
                            }
                            if (!visible || active.get() != document || executor == null) return;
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
                            boolean followedLink = documentLink.test(start);
                            if (!followedLink
                                    && (!allowed.getAsBoolean() || !event.isShortcutDown())) return;
                            gesture = button;
                            suppressMenu = true;
                            event.consume();
                            if (followedLink) return;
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

    boolean visitCurrentSymbol(Document expected, String text, int start, int end) {
        if (!visible
                || active.get() != expected
                || !expected.area().getText().equals(text)
                || !CodeEditorTarget.characterBoundary(text, start)
                || !CodeEditorTarget.characterBoundary(text, end)
                || start > end) return false;
        var origin = Location.capture(expected, versionLookup);
        if (origin == null) return false;
        cancel();
        notice.accept(null);
        show.accept(new Location(origin.id(), origin.request(), text, null, start, end, null));
        if (origin.anchor() != start || origin.caret() != end) remember(back, origin);
        forward.clear();
        refreshButtons();
        return true;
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

    void visitCapturedTarget(
            DefinitionTarget target,
            ProjectHighlightSource source,
            CodeHighlightContext bridge,
            HighlightSnapshot snapshot,
            ProjectHighlightView view,
            BooleanSupplier contextCurrent) {
        visitCaptured(
                target,
                capturedTargetQuery(target, source, bridge, snapshot, view, contextCurrent));
    }

    static DefinitionQuery capturedTargetQuery(
            DefinitionTarget target,
            ProjectHighlightSource source,
            CodeHighlightContext bridge,
            HighlightSnapshot snapshot,
            ProjectHighlightView view,
            BooleanSupplier contextCurrent) {
        return new DefinitionQuery() {
            @Override
            public boolean current() {
                return contextCurrent.getAsBoolean() && bridge.isCurrent(snapshot);
            }

            @Override
            public boolean currentAfterOpening(String sourceId, ProjectDocuments.Document opened) {
                return contextCurrent.getAsBoolean()
                        && target.id().equals(sourceId)
                        && bridge.currentAfterOpening(view, source, opened);
            }

            @Override
            public boolean accepts(String sourceId, ProjectSourceReader.Snapshot opened) {
                if (!target.id().equals(sourceId)) return false;
                var revision = source.revision();
                return revision.isPresent()
                        ? revision.equals(opened.revision())
                        : source.fileVersion().isPresent();
            }

            @Override
            public CompletionStage<DefinitionResult> resolve(
                    Position position, BooleanSupplier token) {
                return CompletableFuture.completedFuture(
                        verifyCapturedVisit(bridge, snapshot, target, token));
            }
        };
    }

    static DefinitionResult verifyCapturedVisit(
            CodeHighlightContext bridge,
            HighlightSnapshot snapshot,
            DefinitionTarget target,
            BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()
                || !bridge.isCurrentOnDisk(snapshot, cancelled)
                || cancelled.getAsBoolean()) return new DefinitionResult(DefinitionStatus.STALE);
        return new DefinitionResult(DefinitionStatus.FOUND, List.of(target));
    }

    void visitProjectSymbol(
            DefinitionTarget target,
            ProjectHighlightSource source,
            ProjectHighlightContext context,
            ProjectHighlightView view,
            BooleanSupplier contextCurrent) {
        visitCaptured(
                target,
                new DefinitionQuery() {
                    @Override
                    public boolean current() {
                        return contextCurrent.getAsBoolean() && context.isCurrent(view);
                    }

                    @Override
                    public boolean currentAfterOpening(
                            String sourceId, ProjectDocuments.Document opened) {
                        return contextCurrent.getAsBoolean()
                                && target.id().equals(sourceId)
                                && context.isCurrentAfterOpening(view, source, opened);
                    }

                    @Override
                    public boolean accepts(String sourceId, ProjectSourceReader.Snapshot opened) {
                        return target.id().equals(sourceId)
                                && acceptsProjectSymbolSource(source, opened);
                    }

                    @Override
                    public CompletionStage<DefinitionResult> resolve(
                            Position position, BooleanSupplier cancelled) {
                        return CompletableFuture.completedFuture(
                                !cancelled.getAsBoolean()
                                                && context.isCurrentOnDisk(view, cancelled)
                                                && !cancelled.getAsBoolean()
                                        ? new DefinitionResult(
                                                DefinitionStatus.FOUND, List.of(target))
                                        : new DefinitionResult(DefinitionStatus.STALE));
                    }
                },
                true);
    }

    static boolean acceptsProjectSymbolSource(
            ProjectHighlightSource source, ProjectSourceReader.Snapshot opened) {
        return source.sourceId().filter(opened.id()::equals).isPresent()
                && source.origin().equals(opened.origin().name())
                && (source.revision().isPresent()
                        ? source.revision().equals(opened.revision())
                        : source.fileVersion().isPresent());
    }

    private void visitCaptured(DefinitionTarget target, DefinitionQuery query) {
        visitCaptured(target, query, false);
    }

    private void visitCaptured(
            DefinitionTarget target, DefinitionQuery query, boolean projectVisit) {
        cancel();
        if (!visible
                || executor == null
                || (!projectVisit && !readOnlyHistoryAllowed.getAsBoolean())
                || !query.current()) return;
        var next = new Pending(active.get(), null, null);
        next.capturedVisit = true;
        next.projectVisit = projectVisit;
        next.verifyConsultation = true;
        next.operation = query;
        resolve(next, cancelled -> query.resolve(target.start(), cancelled));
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
        if (!visible || location == null) return;
        if (!allowed.getAsBoolean()) {
            visitReadOnlyHistory(from, to, location);
            return;
        }
        var existing = lookup.apply(location.id());
        var existingRevision = existing == null ? null : existing.navigationRevision();
        boolean sameBinding =
                location.revision() != null && location.revision().equals(existingRevision);
        var currentVersion =
                location.revision() == null || location.revision().path() == null
                        ? Optional.<SourceRevision>empty()
                        : versionLookup.lookup(
                                location.request(), location.id(), location.revision().path());
        boolean sameConsultation =
                location.revision() == null && currentOpenLocation(location, existing);
        if (!sameConsultation
                && !CodeNavigationHistory.accepts(
                        location.revision(),
                        existingRevision,
                        location.backingVersion(),
                        currentVersion)) {
            from.removeLast();
            refreshButtons();
            report(DefinitionStatus.STALE);
            return;
        }
        final var next = new Pending(active.get(), null, null);
        if (!sameBinding && !sameConsultation) next.expectedHistory = location;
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

    private boolean currentOpenLocation(Location location, Document existing) {
        if (existing == null
                || !Objects.equals(location.request(), existing.request())
                || !location.text().equals(existing.area().getText())) return false;
        var current = existing.navigationRevision();
        if (current == null) return location.revision() == null && location.request() != null;
        return current.available()
                && current.equals(location.revision())
                && (location.backingVersion().isEmpty()
                        || location.backingVersion()
                                .equals(
                                        versionLookup.lookup(
                                                location.request(),
                                                location.id(),
                                                current.path())));
    }

    private boolean canVisitHistory(Location location) {
        return visible
                && location != null
                && (allowed.getAsBoolean()
                        || readOnlyHistoryAllowed.getAsBoolean()
                                && currentOpenLocation(location, lookup.apply(location.id())));
    }

    private void visitReadOnlyHistory(
            ArrayDeque<Location> from, ArrayDeque<Location> to, Location location) {
        if (!canVisitHistory(location)) return;
        var origin = Location.capture(active.get(), versionLookup);
        notice.accept(null);
        show.accept(location);
        from.removeLast();
        remember(to, origin);
        refreshButtons();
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
        } else if (opener == null || destination.request() == null) {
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
        if (!next.rebased
                && next.openingId != null
                && next.operation instanceof ReferenceQuery query
                && destination != null
                && destination.navigationRevision() != null) {
            next.rebased = true;
            var request = next.referenceOwner;
            if (request == null || referencesRequest != request) {
                finish(next);
                return;
            }
            query.rebase(
                            location.id(),
                            destination.navigationRevision(),
                            () ->
                                    pending == next
                                            && referencesRequest == request
                                            && request != null
                                            && !request.lifecycle.cancelled()
                                            && visible
                                            && allowed.getAsBoolean(),
                            request.lifecycle::cancelled)
                    .whenComplete((ok, failure) ->
                            Platform.runLater(() -> {
                                if (pending != next || referencesRequest != request) return;
                                if (failure != null || !Boolean.TRUE.equals(ok) || !current(next)) {
                                    finish(next);
                                    staleReferences();
                                    failed.accept(DefinitionStatus.STALE);
                                    return;
                                }
                                arrived(next, location, completed, failed);
                            }));
            return;
        }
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
                && (request.referenceOwner == null
                        || request.referenceOwner == referencesRequest
                                && !request.referenceOwner.lifecycle.cancelled())
                && !request.cancelled
                && visible
                && (allowed.getAsBoolean()
                        || request.projectVisit
                        || request.capturedVisit && readOnlyHistoryAllowed.getAsBoolean())
                && validOperation
                && validHistory
                && (active.get() == request.origin
                        || request.projectVisit
                                && request.origin == null
                                && opened != null
                                && active.get() == opened)
                && (request.origin == null
                        || Objects.equals(request.revision, request.origin.navigationRevision())
                                && request.context == request.origin.navigationContext());
    }

    long generation() {
        return generation;
    }

    void focusLeftEditor(Node focusOwner) {
        if (pending != null
                && pending.referenceOwner != null
                && pending.referenceOwner == referencesRequest
                && pending.openingId != null
                && referencesPanel != null
                && referencesPanel.ownsResultFocus(focusOwner)) return;
        // Activating Code from the Inspector moves focus to the tab header during the lookup.
        if (pending == null || !pending.fromInspector) cancel();
    }

    void cancel() {
        generation++;
        if (pending != null) finish(pending);
    }

    void cancelStale() {
        // Admission can invalidate the baseline before the opener can validate it.
        boolean openingReference =
                pending != null
                        && pending.openingId != null
                        && referencesRequest != null
                        && pending.operation == referencesRequest.query;
        if (openingReference) return;
        if (referencesRequest != null
                && !referencesRequest.lifecycle.cancelled()
                && !referencesRequest.query.current()) staleReferences();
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
        if (referencesRequest != null
                && !referencesRequest.lifecycle.cancelled()
                && !referencesRequest.query.current()) staleReferences();
    }

    private void refreshButtons() {
        canBack.set(canVisitHistory(back.peekLast()));
        canForward.set(canVisitHistory(forward.peekLast()));
    }
}
