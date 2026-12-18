package p.studio.ui.javafx.code;

import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Point2D;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.event.MouseOverTextEvent;
import org.fxmisc.richtext.model.PlainTextChange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.DefinitionResult;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;
import p.studio.api.session.ProjectLanguageService.EditorLayout;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.ReadOnlyView;
import p.studio.api.session.ProjectLanguageService.Severity;
import p.studio.api.session.ProjectLanguageService.ViewDiagnostic;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.components.MarkdownView;

/** One active document presentation and one coalesced hover for a Code workspace. */
final class CodeLanguagePresentation {
    private static final Logger LOG = LoggerFactory.getLogger(CodeLanguagePresentation.class);
    private static final int MAX_PRESENTATION_SPANS = 12_000;
    private static final int MAX_ISSUES = 512;
    private static final int MAX_TOOLTIP_LENGTH = 4_000;
    private static final PseudoClass DIAGNOSTICS_CURRENT =
            PseudoClass.getPseudoClass("diagnostics-current");
    private static final PseudoClass SEMANTIC_CURRENT =
            PseudoClass.getPseudoClass("semantic-current");

    private enum InitialPaint {
        PREPARING,
        DISPLAYED,
        BASIC
    }

    static final class Editor {
        final CodeArea area;
        final ProjectSourceReader.Request request;
        final ProjectSourceReader.Snapshot snapshot;
        final String markup;
        final Runnable initialPaintChanged;
        String displayed;
        final Supplier<ProjectDocuments.Document> currentEdit;
        ProjectDocuments.Document edited;
        private InitialPaint initialPaint;
        boolean lexicalNeeded = true;
        boolean retired;
        EditorLayout layout;
        int insertedOpeningEnd = -1;
        int insertedOpeningLevel;
        boolean formattingSupported;
        StyleWarnings styleWarnings;
        int[] lines;
        CodeTokenStyles styles;
        Theme styledTheme;
        String stylesheet;
        Paint lexical;
        Paint semantic;
        CodeTokenStyles retainedStyles;
        List<Foreground> retained = List.of();

        Editor(
                CodeArea area,
                ProjectSourceReader.Request request,
                ProjectSourceReader.Snapshot snapshot,
                ProjectDocuments.Document edited,
                Supplier<ProjectDocuments.Document> currentEdit,
                boolean exactPrepared,
                Runnable initialPaintChanged) {
            this.area = area;
            this.request = request;
            this.snapshot = snapshot;
            this.markup = snapshot == null ? null : CodeMarkup.language(snapshot.path());
            this.initialPaintChanged = initialPaintChanged;
            displayed = area.getText();
            this.edited = edited;
            this.currentEdit = currentEdit;
            initialPaint =
                    hasLanguageView() || (markup != null && !exactPrepared)
                            ? InitialPaint.PREPARING
                            : InitialPaint.DISPLAYED;
        }

        private boolean hasLanguageView() {
            return snapshot != null && markup == null && !"text".equals(snapshot.languageId());
        }

        String path() {
            return snapshot == null ? null : snapshot.path();
        }

        boolean preparing() {
            return initialPaint == InitialPaint.PREPARING;
        }

        boolean basicColors() {
            return initialPaint == InitialPaint.BASIC;
        }

        private void present(InitialPaint paint) {
            if (!retired && (preparing() || (basicColors() && paint == InitialPaint.DISPLAYED))) {
                initialPaint = paint;
                initialPaintChanged.run();
            }
        }

        boolean current(ProjectDocuments.Document expected) {
            if (expected == null) {
                return edited == null;
            }
            var latest = currentEdit.get();
            return sameRevision(latest, expected);
        }
    }

    private record Revision(Editor editor, ProjectDocuments.Document document, String text) {
        Revision(Editor editor) {
            this(editor, editor.edited, editor.displayed);
        }

        boolean current(Editor active) {
            return editor == active
                    && !editor.retired
                    && text.equals(editor.displayed)
                    && editor.current(document)
                    && text.equals(editor.area.getText());
        }
    }

    private static final class Open {
        final Revision revision;
        final CompletableFuture<ReadOnlyView> navigationReady;
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicReference<CompletableFuture<?>> request = new AtomicReference<>();

        Open(Revision revision, CompletableFuture<ReadOnlyView> navigationReady) {
            this.revision = revision;
            this.navigationReady = navigationReady;
        }

        void cancel() {
            cancelled.set(true);
            var pending = request.get();
            if (revision.document() != null && pending != null) {
                pending.cancel(true);
            }
        }
    }

    record Paint(CodeTokenStyles styles, List<CodeMarkup.Span> highlights) {}

    private record Foreground(CodeMarkup.Span semantic, String lexicalClass) {}

    private record Presentation(
            ReadOnlyView view, int[] lines, Paint paint, List<CodeMarkup.Span> diagnostics) {}

    private record StyleWarnings(
            EditorIndentationSetup indentation,
            int[] lines,
            ViewPresentation presentation,
            List<CodeMarkup.Span> spans) {}

    private record Lexical(
            Revision revision, EditorIndentationSetup indentation, AtomicBoolean cancelled) {}

    private record LexicalPaint(
            Paint paint,
            List<CodeMarkup.Span> markup,
            EditorLayout layout,
            StyleWarnings warnings) {}

    private record Pointer(Editor editor, ReadOnlyView view, Position position, Point2D screen) {}

    private final AppearanceContext appearance;
    private final CodeProblems problems;
    private final Runnable requestTabLayout;
    private final Popup hover = new Popup();
    private final VBox hoverContent = new VBox();
    private final PauseTransition refresh = new PauseTransition(Duration.millis(160));
    private final ExecutorService lexicalWorker =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("studio-code-lexical").factory());
    private Executor executor;
    private Supplier<ProjectLanguageService> service;
    private Editor editor;
    private Editor attempted;
    private Open opening;
    private Lexical lexing;
    private ReadOnlyView view;
    // The activation keeps its identity while the presentation view is opening.
    private CompletableFuture<ReadOnlyView> navigationReady;
    private volatile Pointer pointer;
    private boolean hoverInFlight;
    private BiFunction<String, DocumentationRequest, Boolean> documentationPreview =
            (text, request) -> false;
    private Consumer<DocumentationRequest> updateDocumentationPreviewIdentity = request -> {};
    private Runnable dismissDocumentationPreview = () -> {};
    private Runnable cancelDocumentationPreview = () -> {};
    private Runnable invalidateDocumentation = () -> {};
    private Runnable discardDocumentationRequest = () -> {};

    record DocumentationRequest(
            ProjectSourceReader.Request source,
            String sourceId,
            ProjectSourceReader.Origin origin,
            String path,
            Position position,
            String qualifiedName,
            boolean fallbackEligible,
            List<ProjectLanguageService.DefinitionTarget> targets) {}

    private Consumer<DocumentationRequest> openDocumentation = request -> {};
    private Consumer<String> documentationLink = target -> {};
    private final PauseTransition hoverDismiss = new PauseTransition(Duration.millis(350));
    private long helpRequest;
    private Locale lastHoverLocale;
    private boolean restoringDocumentBindings;
    private boolean closed;
    private EditorIndentationSetup indentation = EditorIndentationSetup.defaults();
    private Runnable layoutChanged = () -> {};
    private BiConsumer<ProjectSourceReader.Snapshot, ViewPresentation> diagnosticsCompleted =
            (source, result) -> {};
    private Consumer<ProjectSourceReader.Snapshot> diagnosticsRetired = source -> {};

    CodeLanguagePresentation(AppearanceContext appearance, Runnable requestTabLayout) {
        this.requestTabLayout = requestTabLayout;
        this.appearance = appearance;
        problems = new CodeProblems(appearance, this::navigate);
        hoverContent.setId("code-language-hover");
        hoverContent.getStyleClass().add("code-language-tooltip");
        appearance.attach(hoverContent);
        hover.getContent().add(hoverContent);
        hover.setAutoFix(true);
        hoverDismiss.setOnFinished(event -> {
            if (!hoverContent.isHover()) {
                hover.hide();
                dismissDocumentationPreview.run();
            }
        });
        hoverContent.setOnMouseEntered(event -> hoverDismiss.stop());
        hoverContent.setOnMouseExited(event -> hoverDismiss.playFromStart());
        appearance.observe(this::styleActive);
        refresh.setOnFinished(event -> open());
    }

    CodeProblems problems() {
        return problems;
    }

    void onLayoutChanged(Runnable listener) {
        layoutChanged = listener;
    }

    void configureDocumentation(
            BiFunction<String, DocumentationRequest, Boolean> preview,
            Consumer<DocumentationRequest> updateIdentity,
            Runnable dismiss,
            Runnable cancel,
            Consumer<DocumentationRequest> open,
            Consumer<String> link,
            Runnable invalidate,
            Runnable discard) {
        documentationPreview = preview;
        updateDocumentationPreviewIdentity = updateIdentity;
        dismissDocumentationPreview = dismiss;
        cancelDocumentationPreview = cancel;
        openDocumentation = open;
        documentationLink = link;
        invalidateDocumentation = invalidate;
        discardDocumentationRequest = discard;
    }

    void configureIndentation(EditorIndentationSetup setup) {
        if (setup.equals(indentation)) return;
        indentation = setup;
        if (lexing != null) {
            lexing.revision().editor().lexicalNeeded = true;
            lexing.cancelled().set(true);
        }
        if (editor != null) {
            editor.lexicalNeeded = true;
            editor.styleWarnings = null;
            if (view == null) {
                hideCurrentPresentation(editor);
                problems.show(editor.path(), CodeProblems.State.PENDING, List.of());
            } else {
                var presentation = view.presentation();
                paint(
                        editor,
                        editor.semantic,
                        diagnosticSpans(presentation, editor.lines, editor.displayed));
                showProblems(presentation, editor);
            }
        }
        openLexical();
    }

    void onDiagnostics(
            BiConsumer<ProjectSourceReader.Snapshot, ViewPresentation> completed,
            Consumer<ProjectSourceReader.Snapshot> retired) {
        diagnosticsCompleted = completed;
        diagnosticsRetired = retired;
    }

    void retire(Editor target) {
        target.retired = true;
        if (target == editor) invalidate();
        if (target.snapshot != null) diagnosticsRetired.accept(target.snapshot);
    }

    void configure(Executor executor, Supplier<ProjectLanguageService> service) {
        invalidate();
        attempted = null;
        this.executor = executor;
        this.service = service;
        if (editor != null) {
            editor.layout = null;
            editor.styleWarnings = null;
            editor.insertedOpeningEnd = -1;
            editor.formattingSupported = false;
            editor.lexicalNeeded = true;
        }
        prepareNavigation();
        openLexical();
        open();
    }

    void setRestoringDocumentBindings(boolean restoring) {
        if (restoringDocumentBindings != restoring) {
            restoringDocumentBindings = restoring;
            if (!restoring) {
                if (editor != null && editor.edited != null) editor.lexicalNeeded = true;
                openLexical();
                open();
            }
        }
    }

    CompletionStage<ReadOnlyView> navigationContext(Editor target) {
        return target != null && editor == target && new Revision(target).current(target)
                ? navigationReady
                : null;
    }

    CodeNavigation.DefinitionQuery definition(Editor target) {
        final var ready = navigationContext(target);
        final var worker = executor;
        if (ready == null || worker == null) return null;
        clearHover();
        return (position, cancelled) ->
                ready.thenComposeAsync(
                        admitted -> {
                            if (cancelled.getAsBoolean()) throw new CancellationException();
                            return admitted == null
                                    ? CompletableFuture.completedFuture(
                                            new DefinitionResult(DefinitionStatus.UNAVAILABLE))
                                    : admitted.definition(position, cancelled);
                        },
                        worker);
    }

    private void prepareNavigation() {
        if (editor != null
                && !editor.retired
                && editor.edited == null
                && hasLanguageService(editor)) {
            navigationReady = new CompletableFuture<>();
        }
    }

    void observe(Editor target) {
        target.area.setMouseOverTextDelay(java.time.Duration.ofMillis(380));
        target.area.addEventHandler(
                MouseOverTextEvent.MOUSE_OVER_TEXT_BEGIN,
                event -> {
                    if (editor == target
                            && view != null
                            && target.current(target.edited)
                            && target.area.getScene() != null
                            && event.getScreenPosition() != null) {
                        var position =
                                position(target.lines, target.displayed, event.getCharacterIndex());
                        if (position != null) {
                            hoverDismiss.stop();
                            hover.hide();
                            pointer =
                                    new Pointer(target, view, position, event.getScreenPosition());
                            startHover();
                        }
                    }
                });
        target.area.addEventHandler(
                MouseOverTextEvent.MOUSE_OVER_TEXT_END,
                event -> {
                    if (editor == target) {
                        pointer = null;
                        hoverDismiss.playFromStart();
                    }
                });
        target.area.addEventFilter(
                MouseEvent.MOUSE_PRESSED,
                event -> {
                    if (editor != target
                            || view == null
                            || !event.isAltDown()
                            || event.getButton() != MouseButton.PRIMARY) return;
                    var local = target.area.screenToLocal(event.getScreenX(), event.getScreenY());
                    var offset = target.area.hit(local.getX(), local.getY()).getCharacterIndex();
                    if (offset.isPresent()
                            && symbolCharacter(target, offset.getAsInt())
                            && target.area
                                    .getCharacterBoundsOnScreen(
                                            offset.getAsInt(), offset.getAsInt() + 1)
                                    .filter(bounds ->
                                            bounds.contains(event.getScreenX(), event.getScreenY()))
                                    .isPresent()) {
                        requestDocumentation(target, offset.getAsInt());
                        event.consume();
                    }
                });
        target.area.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (editor == target && event.getCode() == KeyCode.ESCAPE) {
                        clearHover();
                        return;
                    }
                    if (editor == target
                            && view != null
                            && event.getCode() == KeyCode.F1
                            && symbolCharacter(target, target.area.getCaretPosition())) {
                        requestDocumentation(target, target.area.getCaretPosition());
                        event.consume();
                    }
                });
    }

    private boolean symbolCharacter(Editor target, int offset) {
        if (offset < 0
                || offset >= target.displayed.length()
                || !Character.isJavaIdentifierPart(target.displayed.charAt(offset))) return false;
        var point = position(target.lines, target.displayed, offset);
        if (point == null || view == null) return false;
        for (var span : view.presentation().spans()) {
            if (compare(point, span.start()) >= 0 && compare(point, span.end()) < 0) {
                var key = span.semanticKey().toLowerCase(Locale.ROOT);
                if (key.endsWith("comment")
                        || key.endsWith("string")
                        || key.endsWith("number")
                        || key.endsWith("literal")
                        || key.endsWith("keyword")
                        || key.endsWith("operator")) return false;
            }
        }
        return true;
    }

    private static int compare(Position a, Position b) {
        int line = Integer.compare(a.line(), b.line());
        return line == 0 ? Integer.compare(a.character(), b.character()) : line;
    }

    void cancelDocumentationRequests() {
        helpRequest++;
        clearHover();
    }

    private void requestDocumentation(Editor target, int offset) {
        var position = position(target.lines, target.displayed, offset);
        if (position == null || executor == null || view == null) return;
        var revision = new Revision(target);
        var admitted = view;
        long request = ++helpRequest;
        clearHover();
        var definition =
                CompletableFuture.supplyAsync(
                                () -> admitted.definition(position, () -> false), executor)
                        .thenCompose(stage -> stage);
        var locale = appearance.settings().language().locale();
        var hovering =
                CompletableFuture.supplyAsync(() -> admitted.hover(position, locale), executor)
                        .thenCompose(stage -> stage)
                        .exceptionally(failure -> Optional.empty());
        definition
                .thenCombine(hovering, (result, hover) -> new SimpleImmutableEntry<>(result, hover))
                .whenComplete((combined, failure) ->
                        Platform.runLater(() -> {
                            if (closed
                                    || request != helpRequest
                                    || view != admitted
                                    || !revision.current(editor)
                                    || !locale.equals(appearance.settings().language().locale()))
                                return;
                            if (failure == null) {
                                var result = combined.getKey();
                                if (!usableDocumentationResult(result)) return;
                                String name =
                                        combined.getValue().isPresent()
                                                ? qualifiedName(target.displayed, offset)
                                                : "";
                                openDocumentation.accept(
                                        new DocumentationRequest(
                                                target.request,
                                                target.snapshot == null
                                                        ? null
                                                        : target.snapshot.id(),
                                                target.snapshot == null
                                                        ? null
                                                        : target.snapshot.origin(),
                                                target.path(),
                                                position,
                                                name,
                                                fallbackEligible(result),
                                                result.status() == DefinitionStatus.FOUND
                                                                && result.intent()
                                                                        == ProjectLanguageService
                                                                                .NavigationIntent
                                                                                .DEFINITION
                                                        ? result.targets()
                                                        : List.of()));
                            }
                        }));
    }

    static boolean usableDocumentationResult(DefinitionResult result) {
        return result.status() == DefinitionStatus.FOUND
                || result.status() == DefinitionStatus.NO_RESULT;
    }

    static boolean fallbackEligible(DefinitionResult result) {
        return result.status() == DefinitionStatus.NO_RESULT
                && result.intent() == ProjectLanguageService.NavigationIntent.DEFINITION;
    }

    static String qualifiedName(String text, int offset) {
        int start = offset, end = offset;
        while (start > 0
                && (Character.isJavaIdentifierPart(text.charAt(start - 1))
                        || text.charAt(start - 1) == '.')) start--;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) end++;
        return text.substring(start, end);
    }

    void activate(Editor active) {
        if (closed || editor == active) {
            return;
        }
        discardDocumentationRequest.run();
        invalidate();
        if (editor != null) {
            editor.lines = null;
            hideCurrentPresentation(editor);
        }
        editor = active;
        attempted = null;
        prepareNavigation();
        problems.show(
                active == null ? null : active.path(),
                active == null
                        ? CodeProblems.State.NO_DOCUMENT
                        : hasLanguageService(active)
                                ? CodeProblems.State.PENDING
                                : CodeProblems.State.UNAVAILABLE,
                List.of());
        styleActive();
        if (active != null && active.styleWarnings != null) {
            if (!active.styleWarnings.indentation().equals(indentation)) {
                active.styleWarnings = null;
                active.lexicalNeeded = true;
            } else if (!active.lexicalNeeded) {
                publishStyleWarnings(active);
            }
        }
        openLexical();
        open();
    }

    void update(Editor target, ProjectDocuments.Document state, PlainTextChange change) {
        var before = target.edited;
        target.edited = state;
        if (before != null && sameRevision(before, state)) {
            return;
        }
        advanceLayout(target, before, state, change);
        retainAfterEdit(target, before, state, change);
        if (target.preparing() && !target.displayed.equals(state.text())) {
            CodeVisualSpans.apply(target.area, List.of());
        }
        target.displayed = state.text();
        invalidateDocumentation.run();
        target.lexicalNeeded = true;
        target.styleWarnings = null;
        target.lines = null;
        hideCurrentPresentation(target);
        if (editor == target) {
            releaseView();
            if (lexing != null) {
                lexing.cancelled().set(true);
            }
            if (opening != null && !state.available()) {
                opening.cancel();
            }
            attempted = null;
            problems.show(
                    target.path(),
                    hasLanguageService(target)
                            ? CodeProblems.State.PENDING
                            : CodeProblems.State.UNAVAILABLE,
                    List.of());
            openLexical();
            // An armed eligibility edge stays fixed while new edits replace the pending revision.
            if (hasLanguageService(target) && refresh.getStatus() != Animation.Status.RUNNING) {
                refresh.playFromStart();
            } else if (target.hasLanguageView() && !state.available()) {
                target.present(InitialPaint.BASIC);
            }
        }
    }

    private static void advanceLayout(
            Editor target,
            ProjectDocuments.Document before,
            ProjectDocuments.Document after,
            PlainTextChange change) {
        var layout = target.layout;
        target.layout = null;
        target.insertedOpeningEnd = -1;
        if (before == null || !before.binding().equals(after.binding()) || !after.available()) {
            target.formattingSupported = false;
            return;
        }
        // The text-change listener accepted this exact replacement through the editor binding.
        if (layout == null
                || change == null
                || after.revision() <= before.revision()
                || !change.getRemoved().isEmpty()
                || change.getInserted().length() != 1) return;
        var transition = layout.afterInsertingOpening(change.getPosition(), change.getInserted());
        if (transition.isPresent()) {
            target.insertedOpeningEnd = change.getPosition() + 1;
            target.insertedOpeningLevel = transition.getAsInt();
        }
    }

    private static void retainAfterEdit(
            Editor target,
            ProjectDocuments.Document before,
            ProjectDocuments.Document after,
            PlainTextChange change) {
        target.lexical = null;
        target.semantic = null;
        if (before == null
                || !before.available()
                || !after.available()
                || !before.binding().equals(after.binding())
                || !before.id().equals(after.id())
                || !Objects.equals(before.path(), after.path())
                || !before.languageId().equals(after.languageId())) {
            target.retained = List.of();
            return;
        }
        if (before.text().equals(after.text())) {
            return;
        }
        if (change == null || !matchesChange(before.text(), after.text(), change)) {
            target.retained = List.of();
            return;
        }
        int start = change.getPosition();
        int end = start + change.getRemoved().length();
        int delta = change.getInserted().length() - change.getRemoved().length();
        var updated = new ArrayList<Foreground>();
        for (var foreground : target.retained) {
            var span = foreground.semantic();
            if (span.end() <= start) {
                updated.add(foreground);
            } else if (span.start() >= end) {
                updated.add(
                        new Foreground(
                                new CodeMarkup.Span(
                                        span.start() + delta, span.end() + delta, span.style()),
                                foreground.lexicalClass()));
            }
        }
        target.retained = List.copyOf(updated);
    }

    private static boolean matchesChange(String before, String after, PlainTextChange change) {
        int start = change.getPosition();
        int removed = change.getRemoved().length();
        int inserted = change.getInserted().length();
        return start >= 0
                && removed <= before.length() - start
                && after.length() - inserted == before.length() - removed
                && before.startsWith(change.getRemoved(), start)
                && after.startsWith(change.getInserted(), start)
                && before.regionMatches(0, after, 0, start)
                && before.regionMatches(
                        start + removed,
                        after,
                        start + inserted,
                        before.length() - start - removed);
    }

    private static boolean sameRevision(
            ProjectDocuments.Document first, ProjectDocuments.Document second) {
        return first.available() == second.available()
                && first.revision() == second.revision()
                && first.binding().equals(second.binding())
                && first.id().equals(second.id())
                && Objects.equals(first.path(), second.path())
                && first.languageId().equals(second.languageId())
                && first.text().equals(second.text());
    }

    private void invalidate() {
        refresh.stop();
        if (opening != null) {
            opening.cancel();
        }
        if (lexing != null) {
            lexing.revision().editor().lexicalNeeded = true;
            lexing.cancelled().set(true);
        }
        releaseView();
    }

    private void open() {
        if (closed || editor == null || editor.retired) {
            return;
        }
        var target = editor;
        if (!hasLanguageService(target)) {
            if (target.hasLanguageView()) {
                target.present(InitialPaint.BASIC);
            }
            return;
        }
        if (opening != null
                || attempted == target
                || (restoringDocumentBindings && target.edited != null)
                || refresh.getStatus() == Animation.Status.RUNNING) {
            return;
        }
        if (executor == null || target.request == null || service == null) {
            unavailable(target);
            return;
        }
        attempted = target;
        var job = new Open(new Revision(target), navigationReady);
        opening = job;
        var provider = service;
        try {
            CompletableFuture.supplyAsync(() -> request(job, provider), executor)
                    .thenCompose(completion -> completion)
                    .whenComplete((result, failure) -> {
                        if (failure != null && !job.cancelled.get())
                            LOG.error(
                                    "Failed to analyze {}", job.revision.editor().path(), failure);
                        Platform.runLater(() -> complete(job, result));
                    });
        } catch (RuntimeException rejected) {
            opening = null;
            unavailable(target);
        }
    }

    private static CompletableFuture<Presentation> request(
            Open job, Supplier<ProjectLanguageService> provider) {
        if (job.cancelled.get()) {
            return CompletableFuture.completedFuture(null);
        }
        var revision = job.revision;
        var target = revision.editor();
        var language = provider.get();
        var pending =
                (revision.document() == null
                                ? language.openView(
                                        target.request, target.snapshot, job.cancelled::get)
                                : language.openEditorView(revision.document(), job.cancelled::get))
                        .toCompletableFuture();
        job.request.set(pending);
        if (revision.document() != null && job.cancelled.get()) {
            pending.cancel(true);
        }
        return pending.thenApply(value ->
                value.map(
                                view -> {
                                    boolean retained = false;
                                    try {
                                        if (job.cancelled.get()) {
                                            return null;
                                        }
                                        String text = revision.text();
                                        var lines = lines(text);
                                        var result = view.presentation();
                                        var presentation =
                                                new Presentation(
                                                        view,
                                                        lines,
                                                        preparePaint(result, text, lines),
                                                        diagnosticSpans(result, lines, text));
                                        retained = true;
                                        return presentation;
                                    } finally {
                                        if (!retained) {
                                            view.close();
                                        }
                                    }
                                })
                        .orElse(null));
    }

    private static boolean hasLanguageService(Editor editor) {
        return (editor.edited == null || editor.edited.available()) && editor.hasLanguageView();
    }

    private void unavailable(Editor target) {
        if (editor == target && navigationReady != null) navigationReady.complete(null);
        if (target.styleWarnings == null) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
        } else {
            publishStyleWarnings(target);
        }
        target.present(InitialPaint.BASIC);
    }

    private void complete(Open job, Presentation result) {
        if (opening == job) {
            opening = null;
        }
        var target = job.revision.editor();
        if (!closed && !job.cancelled.get() && job.revision.current(editor)) {
            if (result != null) {
                view = result.view();
                target.lines = result.lines();
                target.semantic = result.paint();
                rememberForeground(target);
                var presentation = view.presentation();
                var merged = mergeStyleWarnings(presentation, target.styleWarnings);
                paint(
                        target,
                        result.paint(),
                        merged == presentation
                                ? result.diagnostics()
                                : diagnosticSpans(merged, target.lines, target.displayed));
                target.area.pseudoClassStateChanged(SEMANTIC_CURRENT, true);
                target.area.pseudoClassStateChanged(DIAGNOSTICS_CURRENT, true);
                showProblems(merged, target);
                if (presentation.diagnosticsAvailable()) {
                    diagnosticsCompleted.accept(target.snapshot, presentation);
                }
                target.present(InitialPaint.DISPLAYED);
                if (job.navigationReady != null && job.navigationReady == navigationReady) {
                    job.navigationReady.complete(result.view());
                }
                requestTabLayout.run();
            } else {
                unavailable(target);
            }
        } else if (result != null) {
            result.view().close();
        }
        open();
    }

    private void openLexical() {
        if (closed || editor == null || lexing != null || !editor.lexicalNeeded) {
            return;
        }
        var target = editor;
        var markup = target.markup;
        if (markup == null
                && (target.edited == null || !target.edited.available() || service == null)) {
            return;
        }
        target.lexicalNeeded = false;
        var job = new Lexical(new Revision(target), indentation, new AtomicBoolean());
        lexing = job;
        var provider = service;
        CompletableFuture.supplyAsync(() -> scan(job, markup, provider), lexicalWorker)
                .whenComplete((result, failure) -> {
                    if (failure != null && !job.cancelled().get())
                        LOG.error("Failed to color {}", job.revision().editor().path(), failure);
                    Platform.runLater(() -> completeLexical(job, result));
                });
    }

    private static LexicalPaint scan(
            Lexical job, String markup, Supplier<ProjectLanguageService> provider) {
        if (job.cancelled().get() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        var revision = job.revision();
        String text = revision.text();
        if (markup != null) {
            return new LexicalPaint(null, CodeMarkup.scan(text, markup), null, null);
        }
        var language = provider.get();
        var presentation =
                language.editorLexicalPresentation(revision.document(), job.cancelled()::get);
        var layout = language.editorLayout(revision.document(), job.cancelled()::get);
        var warnings =
                layout.map(
                                value -> {
                                    var issues =
                                            value.warnings(
                                                    job.indentation(),
                                                    MAX_ISSUES,
                                                    job.cancelled()::get);
                                    var view = new ViewPresentation(List.of(), issues, true);
                                    int[] lineOffsets = issues.isEmpty() ? null : lines(text);
                                    return new StyleWarnings(
                                            job.indentation(),
                                            lineOffsets,
                                            view,
                                            issues.isEmpty()
                                                    ? List.of()
                                                    : diagnosticSpans(view, lineOffsets, text));
                                })
                        .orElse(null);
        if (job.cancelled().get()) return null;
        return new LexicalPaint(
                presentation.map(value -> prepareInitial(value, text)).orElse(null),
                List.of(),
                layout.orElse(null),
                warnings);
    }

    private void completeLexical(Lexical job, LexicalPaint result) {
        lexing = null;
        if (!closed && !job.cancelled().get() && job.revision().current(editor)) {
            var target = job.revision().editor();
            if (target.markup != null) {
                if (result != null) {
                    CodeVisualSpans.apply(target.area, result.markup());
                }
                target.present(result == null ? InitialPaint.BASIC : InitialPaint.DISPLAYED);
                requestTabLayout.run();
            } else if (result != null) {
                target.layout = result.layout();
                target.insertedOpeningEnd = -1;
                target.formattingSupported = target.layout != null;
                target.styleWarnings = result.warnings();
                if (result.paint() != null) target.lexical = result.paint();
                if (view != null && result.paint() != null) rememberForeground(target);
                boolean stylePublished =
                        target.styleWarnings != null && publishStyleWarnings(target);
                if (view == null && !stylePublished && result.paint() != null) {
                    paint(target, retainForeground(target), List.of());
                }
                if (result.paint() != null) requestTabLayout.run();
                layoutChanged.run();
            }
        }
        openLexical();
    }

    private static ViewPresentation mergeStyleWarnings(
            ViewPresentation semantic, StyleWarnings style) {
        if (style == null || style.presentation().diagnostics().isEmpty()) return semantic;
        var diagnostics = new ArrayList<>(semantic.diagnostics());
        diagnostics.addAll(style.presentation().diagnostics());
        return new ViewPresentation(
                semantic.spans(), diagnostics, true, semantic.themes(), semantic.defaultThemeId());
    }

    private boolean publishStyleWarnings(Editor target) {
        var style = target.styleWarnings;
        if (view != null) {
            var semantic = view.presentation();
            var merged = mergeStyleWarnings(semantic, style);
            paint(target, target.semantic, diagnosticSpans(merged, target.lines, target.displayed));
            showProblems(merged, target);
            return true;
        } else if (!style.presentation().diagnostics().isEmpty()
                || !hasLanguageService(target)
                || opening == null && attempted == target) {
            target.lines = style.lines();
            if (target.lexical == null) {
                CodeVisualSpans.apply(target.area, List.of(), style.spans());
            } else {
                paint(target, retainForeground(target), style.spans());
            }
            showProblems(style.presentation(), target);
            target.area.pseudoClassStateChanged(DIAGNOSTICS_CURRENT, true);
            return true;
        }
        return false;
    }

    private static void hideCurrentPresentation(Editor target) {
        target.area.pseudoClassStateChanged(SEMANTIC_CURRENT, false);
        target.area.pseudoClassStateChanged(DIAGNOSTICS_CURRENT, false);
    }

    static Paint prepareInitial(ViewPresentation result, String displayed) {
        return preparePaint(result, displayed, lines(displayed));
    }

    private static Paint preparePaint(ViewPresentation result, String displayed, int[] lines) {
        var styles = new CodeTokenStyles(result.themes(), result.defaultThemeId());
        var highlights = new ArrayList<CodeMarkup.Span>();
        for (var span : result.spans().stream().limit(MAX_PRESENTATION_SPANS).toList()) {
            int start = offset(lines, displayed, span.start());
            int end = offset(lines, displayed, span.end());
            var key = span.semanticKey();
            if (start >= 0
                    && end > start
                    && (span.style() != null || key != null && !key.isEmpty())) {
                var css = styles.register(key, span.style());
                if (css != null) {
                    highlights.add(new CodeMarkup.Span(start, end, css));
                }
            }
        }
        highlights.sort(Comparator.comparingInt(CodeMarkup.Span::start));
        return new Paint(styles, List.copyOf(highlights));
    }

    void paintInitial(Editor target, Paint paint, List<CodeMarkup.Span> markup) {
        target.lexicalNeeded = target.edited != null && target.markup == null;
        if (paint != null) {
            target.lexical = paint;
            paint(target, paint, List.of());
        } else if (!markup.isEmpty()) {
            CodeVisualSpans.apply(target.area, markup);
        }
    }

    private static void rememberForeground(Editor target) {
        target.retained = List.of();
        if (target.lexical == null
                || target.semantic == null
                || !target.lexical.styles().compatibleWith(target.semantic.styles())) {
            return;
        }
        var lexical = target.lexical.highlights();
        var retained = new ArrayList<Foreground>();
        int index = 0;
        for (var span : target.semantic.highlights()) {
            while (index < lexical.size() && lexical.get(index).start() < span.start()) {
                index++;
            }
            if (index < lexical.size()) {
                var token = lexical.get(index);
                if (sameRange(token, span) && !token.style().equals(span.style())) {
                    retained.add(new Foreground(span, token.style()));
                }
            }
        }
        target.retainedStyles = target.semantic.styles();
        target.retained = List.copyOf(retained);
    }

    private static Paint retainForeground(Editor target) {
        var lexical = target.lexical;
        if (target.retained.isEmpty()) {
            return lexical;
        }
        if (!lexical.styles().compatibleWith(target.retainedStyles)) {
            target.retained = List.of();
            return lexical;
        }
        var retained = new ArrayList<Foreground>();
        var highlights = new ArrayList<CodeMarkup.Span>();
        var styles = lexical.styles().copy();
        int index = 0;
        for (var span : lexical.highlights()) {
            while (index < target.retained.size()
                    && target.retained.get(index).semantic().start() < span.start()) {
                index++;
            }
            if (index < target.retained.size()) {
                var candidate = target.retained.get(index);
                if (sameRange(span, candidate.semantic())
                        && span.style().equals(candidate.lexicalClass())) {
                    retained.add(candidate);
                    highlights.add(candidate.semantic());
                    styles.retain(target.retainedStyles, candidate.semantic().style());
                    continue;
                }
            }
            highlights.add(span);
        }
        target.retained = List.copyOf(retained);
        return new Paint(styles, List.copyOf(highlights));
    }

    private static boolean sameRange(CodeMarkup.Span first, CodeMarkup.Span second) {
        return first.start() == second.start() && first.end() == second.end();
    }

    private void paint(Editor target, Paint paint, List<CodeMarkup.Span> diagnostics) {
        target.styles = paint.styles();
        target.styledTheme = null;
        CodeVisualSpans.apply(
                target.area, paint.highlights(), diagnostics, stylesheetUpdate(target));
    }

    private void styleActive() {
        var locale = appearance.settings().language().locale();
        if (!Objects.equals(lastHoverLocale, locale)) {
            lastHoverLocale = locale;
            hover.hide();
            if (pointer != null && !hoverInFlight) startHover();
        }
        if (editor != null) {
            var active = editor;
            var update = stylesheetUpdate(active);
            if (update != null) {
                CodeVisualSpans.preserveViewport(active.area, update);
            }
        }
    }

    private Runnable stylesheetUpdate(Editor target) {
        var theme = appearance.settings().theme();
        if (target.styles != null && theme != target.styledTheme) {
            var stylesheet = target.styles.stylesheet(theme);
            target.styledTheme = theme;
            if (!Objects.equals(target.stylesheet, stylesheet)) {
                return () -> {
                    if (target.stylesheet != null) {
                        target.area.getStylesheets().remove(target.stylesheet);
                    }
                    if (stylesheet != null) {
                        target.area.getStylesheets().add(stylesheet);
                    }
                    target.stylesheet = stylesheet;
                };
            }
        }
        return null;
    }

    private static List<CodeMarkup.Span> diagnosticSpans(
            ViewPresentation result, int[] lines, String text) {
        if (!result.diagnosticsAvailable()) {
            return List.of();
        }
        var boundaries = new TreeMap<Integer, int[]>();
        for (var diagnostic : result.diagnostics().stream().limit(MAX_ISSUES).toList()) {
            int start = offset(lines, text, diagnostic.start());
            int end = offset(lines, text, diagnostic.end());
            if (diagnostic.severity() != null && start >= 0 && end > start) {
                int severity = diagnostic.severity().ordinal();
                boundaries
                        .computeIfAbsent(start, ignored -> new int[Severity.values().length])[
                        severity]++;
                boundaries
                        .computeIfAbsent(end, ignored -> new int[Severity.values().length])[
                        severity]--;
            }
        }
        var ranges = new ArrayList<CodeMarkup.Span>();
        var active = new int[Severity.values().length];
        int start = 0;
        for (var entry : boundaries.entrySet()) {
            int end = entry.getKey();
            for (int i = 0; i < active.length && end > start; i++) {
                if (active[i] > 0) {
                    String severity =
                            switch (Severity.values()[i]) {
                                case ERROR -> "error";
                                case WARNING -> "warning";
                                case INFO, HINT -> "info";
                            };
                    ranges.add(new CodeMarkup.Span(start, end, "code-diagnostic-" + severity));
                    break;
                }
            }
            for (int i = 0; i < active.length; i++) {
                active[i] += entry.getValue()[i];
            }
            start = end;
        }
        return ranges;
    }

    private void showProblems(ViewPresentation result, Editor target) {
        if (!result.diagnosticsAvailable()) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
            return;
        }
        var entries = new ArrayList<CodeProblems.Problem>();
        for (ViewDiagnostic issue : result.diagnostics()) {
            if (issue.start() == null || issue.severity() == null || issue.message() == null) {
                continue;
            }
            int from = offset(target.lines, target.displayed, issue.start());
            int to = offset(target.lines, target.displayed, issue.end());
            entries.add(new CodeProblems.Problem(issue, from, to, target.edited));
        }
        entries.sort(
                Comparator.comparing(
                                (CodeProblems.Problem problem) -> problem.diagnostic().severity())
                        .thenComparingInt(problem -> problem.diagnostic().start().line())
                        .thenComparingInt(problem -> problem.diagnostic().start().character())
                        .thenComparing(
                                problem -> problem.diagnostic().code(),
                                Comparator.nullsFirst(Comparator.naturalOrder())));
        problems.show(target.path(), CodeProblems.State.AVAILABLE, entries);
    }

    private void navigate(CodeProblems.Problem problem) {
        if (closed
                || editor == null
                || !editor.current(editor.edited)
                || editor.area.getScene() == null
                || !problems.contains(problem)
                || problem.start() < 0
                || problem.end() < problem.start()
                || problem.end() > editor.area.getLength()) {
            return;
        }
        clearHover();
        if (editor.area instanceof CodeAuthoringArea area)
            area.revealFold(problem.start(), problem.end());
        editor.area.selectRange(problem.start(), problem.end());
        editor.area.requestFollowCaret();
        editor.area.requestFocus();
    }

    private void startHover() {
        if (pointer == null || hoverInFlight || executor == null) {
            return;
        }
        var current = pointer;
        var locale = appearance.settings().language().locale();
        hoverInFlight = true;
        try {
            var hoverResult =
                    CompletableFuture.supplyAsync(
                                    () -> current.view().hover(current.position(), locale),
                                    executor)
                            .thenCompose(completion -> completion);
            var definitionResult =
                    CompletableFuture.supplyAsync(
                                    () ->
                                            current.view()
                                                    .definition(
                                                            current.position(),
                                                            () -> pointer != current),
                                    executor)
                            .thenCompose(completion -> completion)
                            .exceptionally(
                                    failure -> new DefinitionResult(DefinitionStatus.UNAVAILABLE));
            hoverResult.whenComplete((result, failure) ->
                    Platform.runLater(() -> {
                        hoverInFlight = false;
                        if (!closed
                                && pointer == current
                                && !locale.equals(appearance.settings().language().locale())) {
                            startHover();
                        } else if (hoverCurrent(current, locale)) {
                            if (failure == null
                                    && result.isPresent()
                                    && !result.orElseThrow().isBlank()
                                    && editor.area.getScene() != null) {
                                String text = result.orElseThrow();
                                var unknown =
                                        new DocumentationRequest(
                                                null,
                                                null,
                                                null,
                                                null,
                                                current.position(),
                                                "",
                                                false,
                                                List.of());
                                if (!documentationPreview.apply(text, unknown)) {
                                    var viewport =
                                            new ScrollPane(
                                                    MarkdownView.createInteractive(
                                                                    boundedText(text),
                                                                    documentationLink)
                                                            .node());
                                    viewport.setFitToWidth(true);
                                    viewport.setPrefViewportWidth(400);
                                    viewport.setMaxWidth(440);
                                    viewport.setPrefViewportHeight(240);
                                    viewport.setMaxHeight(300);
                                    hoverContent.getChildren().setAll(viewport);
                                    hover.show(
                                            editor.area,
                                            current.screen().getX() + 12,
                                            current.screen().getY() + 18);
                                }
                            }
                        } else if (pointer != current) {
                            startHover();
                        }
                    }));
            hoverResult
                    .thenCombine(
                            definitionResult,
                            (text, resolved) -> new SimpleImmutableEntry<>(text, resolved))
                    .whenComplete((combined, failure) ->
                            Platform.runLater(() -> {
                                if (failure != null
                                        || !hoverCurrent(current, locale)
                                        || combined.getKey().isEmpty()
                                        || combined.getKey().orElseThrow().isBlank()) return;
                                var resolved = combined.getValue();
                                if (!usableDocumentationResult(resolved)) return;
                                var request =
                                        new DocumentationRequest(
                                                current.editor().request,
                                                current.editor().snapshot == null
                                                        ? null
                                                        : current.editor().snapshot.id(),
                                                current.editor().snapshot == null
                                                        ? null
                                                        : current.editor().snapshot.origin(),
                                                current.editor().path(),
                                                current.position(),
                                                qualifiedName(
                                                        current.editor().displayed,
                                                        offset(
                                                                current.editor().lines,
                                                                current.editor().displayed,
                                                                current.position())),
                                                fallbackEligible(resolved),
                                                resolved.status() == DefinitionStatus.FOUND
                                                                && resolved.intent()
                                                                        == ProjectLanguageService
                                                                                .NavigationIntent
                                                                                .DEFINITION
                                                        ? resolved.targets()
                                                        : List.of());
                                updateDocumentationPreviewIdentity.accept(request);
                            }));
        } catch (RuntimeException rejected) {
            hoverInFlight = false;
        }
    }

    private boolean hoverCurrent(Pointer current, Locale locale) {
        return !closed
                && pointer == current
                && locale.equals(appearance.settings().language().locale())
                && editor == current.editor()
                && view == current.view()
                && editor.current(editor.edited);
    }

    private void clearHover() {
        pointer = null;
        hoverDismiss.stop();
        hover.hide();
        cancelDocumentationPreview.run();
    }

    private void releaseView() {
        clearHover();
        final var ready = navigationReady;
        navigationReady = null;
        if (ready != null) ready.complete(null);
        if (view != null) {
            view.close();
            view = null;
        }
    }

    void close() {
        activate(null);
        closed = true;
        lexicalWorker.shutdownNow();
    }

    static String boundedText(String text) {
        int end = Math.min(text.length(), MAX_TOOLTIP_LENGTH);
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static int[] lines(String text) {
        return IntStream.concat(
                        IntStream.of(0),
                        IntStream.range(0, text.length())
                                .filter(i -> text.charAt(i) == '\n')
                                .map(i -> i + 1))
                .toArray();
    }

    private static int offset(int[] lines, String text, Position position) {
        if (position == null) {
            return -1;
        }
        int line = position.line();
        if (line < 0 || line >= lines.length || position.character() < 0) {
            return -1;
        }
        int start = lines[line];
        int end = line + 1 < lines.length ? lines[line + 1] - 1 : text.length();
        if (position.character() > end - start) {
            return -1;
        }
        int index = start + position.character();
        return index > start
                        && index < end
                        && Character.isLowSurrogate(text.charAt(index))
                        && Character.isHighSurrogate(text.charAt(index - 1))
                ? -1
                : index;
    }

    private static Position position(int[] lines, String text, int index) {
        if (lines == null || index < 0 || index >= text.length()) {
            return null;
        }
        int line = Arrays.binarySearch(lines, index);
        if (line < 0) {
            line = -line - 2;
        }
        if (index > lines[line]
                && Character.isLowSurrogate(text.charAt(index))
                && Character.isHighSurrogate(text.charAt(index - 1))) {
            index--;
        }
        return new Position(line, index - lines[line]);
    }
}
