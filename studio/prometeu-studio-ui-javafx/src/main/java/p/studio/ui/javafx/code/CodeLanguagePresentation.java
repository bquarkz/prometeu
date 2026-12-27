package p.studio.ui.javafx.code;

import java.nio.file.Path;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.PlainTextChange;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.SourceRevision;
import p.studio.api.session.EditorPalette;
import p.studio.api.session.Position;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightView;
import p.studio.api.session.ProjectTextChange;
import p.studio.api.session.Severity;
import p.studio.api.session.ThemeTone;
import p.studio.api.session.TokenStyle;
import p.studio.api.session.ViewDiagnostic;
import p.studio.api.session.ViewPresentation;
import p.studio.api.session.ViewTheme;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.DeclarationStatus;
import p.studio.language.api.DeclarationTarget;
import p.studio.language.api.DiagnosticResult;
import p.studio.language.api.DiagnosticSnapshot;
import p.studio.language.api.DiagnosticStatus;
import p.studio.language.api.HighlightResult;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.HighlightStyle;
import p.studio.language.api.IndentationLanguage;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalDocument;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.LexicalSegment;
import p.studio.language.api.QuickFixLanguage;
import p.studio.language.api.ReferenceStatus;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.Theme;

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
        private final String capturedPath;
        private final String capturedLanguage;
        final Runnable initialPaintChanged;
        String displayed;
        final Supplier<ProjectDocuments.Document> currentEdit;
        ProjectDocuments.Document edited;
        private InitialPaint initialPaint;
        boolean lexicalNeeded = true;
        LexicalDocument localLexer;
        String localText;
        long localRevision = -1;
        String localLanguage;
        Object localIdentity;
        long localCatalogVersion;
        final AtomicReference<ProjectTextChange> textChange = new AtomicReference<>();
        boolean retired;
        IndentationLanguage.Snapshot layout;
        CodeIndentation.Checkpoint indentationCheckpoint;
        long layoutCatalogVersion;
        int insertedOpeningEnd = -1;
        int insertedOpeningLevel;
        StyleWarnings styleWarnings;
        int[] lines;
        CodeTokenStyles styles;
        Theme styledTheme;
        String stylesheet;
        List<CodeMarkup.Span> provisionalPaint = List.of();
        List<CodeMarkup.Span> provisionalStructural = List.of();
        long provisionalStructuralCatalogVersion = -1;
        HighlightResult confirmedHighlights;
        List<CodeProblems.Problem> modernProblems = List.of();
        boolean hasDiagnosticPaint;
        List<CodeMarkup.Span> diagnosticPaint = List.of();
        HighlightSnapshot modernSnapshot;
        boolean modernCapabilityRemoved;
        List<String> modernLimitations = List.of();
        CodeProblems.State modernState = CodeProblems.State.PENDING;
        String visualText;
        int visualValidEnd;
        List<LexicalSegment> visualSegments = List.of();
        LexicalLanguage visualProvider;
        long visualCatalogVersion;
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
            this.capturedPath = null;
            this.capturedLanguage = null;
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

        Editor(CodeArea area, String path, String language, Runnable initialPaintChanged) {
            this.area = area;
            this.request = null;
            this.snapshot = null;
            this.capturedPath = path;
            this.capturedLanguage = language;
            this.markup = CodeMarkup.language(path);
            this.initialPaintChanged = initialPaintChanged;
            this.displayed = area.getText();
            this.currentEdit = null;
            this.initialPaint = InitialPaint.DISPLAYED;
        }

        private boolean hasLanguageView() {
            return snapshot != null && markup == null && !"text".equals(snapshot.languageId());
        }

        String path() {
            return snapshot == null ? capturedPath : snapshot.path();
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

    record Paint(CodeTokenStyles styles, List<CodeMarkup.Span> highlights) {}

    private record Foreground(CodeMarkup.Span semantic, String lexicalClass) {}

    private record StyleWarnings(
            EditorIndentationSetup indentation,
            int[] lines,
            ViewPresentation presentation,
            List<CodeMarkup.Span> spans) {}

    private record Lexical(
            Revision revision,
            EditorIndentationSetup indentation,
            AtomicBoolean cancelled,
            String language,
            Object identity,
            LexicalLanguage localProvider,
            IndentationLanguage indentationProvider,
            long catalogVersion) {}

    record LexicalPaint(
            Paint paint,
            List<CodeMarkup.Span> markup,
            IndentationLanguage.Snapshot layout,
            StyleWarnings warnings,
            List<LexicalSegment> segments) {}

    private Function<Editor, Function<BooleanSupplier, Optional<HighlightSnapshot>>>
            highlightSnapshot = ignored -> cancelled -> Optional.empty();
    private Predicate<HighlightSnapshot> highlightCurrent = ignored -> false;
    private final ExecutorService highlightWorker =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("studio-code-highlight").factory());
    private AtomicBoolean highlightCancellation;
    private AtomicBoolean diagnosticCancellation;
    private long diagnosticGeneration;
    private final ExecutorService diagnosticWorker =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("studio-code-diagnostics").factory());
    private long highlightGeneration;

    void configureHighlight(
            Function<Editor, Function<BooleanSupplier, Optional<HighlightSnapshot>>> snapshot,
            Predicate<HighlightSnapshot> current) {
        highlightSnapshot = Objects.requireNonNull(snapshot);
        highlightCurrent = Objects.requireNonNull(current);
        invalidateHighlights();
    }

    private CodeHighlightContext highlightContext;
    private Function<Editor, Function<BooleanSupplier, Optional<HighlightSnapshot>>>
            localHighlightSnapshot;
    private Predicate<HighlightSnapshot> localHighlightCurrent;
    private long highlightContextGeneration;
    private Runnable referenceInvalidation = () -> {};

    void onReferenceInvalidation(Runnable callback) {
        referenceInvalidation = callback;
    }

    void configureHighlightContext(ProjectHighlightContext context) {
        if (localHighlightSnapshot == null) {
            localHighlightSnapshot = highlightSnapshot;
            localHighlightCurrent = highlightCurrent;
        }
        long generation = ++highlightContextGeneration;
        closeHighlightContext();
        var bridge =
                new CodeHighlightContext(
                        context,
                        () ->
                                Platform.runLater(() -> {
                                    if (!closed && generation == highlightContextGeneration) {
                                        invalidateHighlights();
                                        referenceInvalidation.run();
                                    }
                                }));
        highlightContext = bridge;
        var fallbackCapture = localHighlightSnapshot;
        var fallbackCurrent = localHighlightCurrent;
        configureHighlight(
                target -> {
                    var fallback = fallbackCapture.apply(target);
                    var document = target.currentEdit == null ? null : target.currentEdit.get();
                    if (usesLocalHighlight(document)) return fallback;
                    return cancelled -> bridge.capture(document, cancelled);
                },
                snapshot -> fallbackCurrent.test(snapshot) || bridge.isCurrent(snapshot));
    }

    static boolean usesLocalHighlight(ProjectDocuments.Document document) {
        return document == null || !document.bound();
    }

    private void closeHighlightContext() {
        if (highlightContext != null) {
            try {
                highlightContext.close();
            } catch (Exception failure) {
                LOG.warn("Could not close highlight observation", failure);
            }
            highlightContext = null;
        }
    }

    void invalidateHighlights() {
        highlightGeneration++;
        if (highlightCancellation != null) highlightCancellation.set(true);
        if (editor != null) {
            editor.confirmedHighlights = null;
        }
        openHighlights();
        openDiagnostics();
    }

    private boolean hasModernDiagnostics(Editor target) {
        var id = languageId(target);
        return id != null && catalog.find(id).flatMap(LanguageProvider::diagnostics).isPresent();
    }

    private void mapModernProblems(Editor target, String text, PlainTextChange change) {
        var edit =
                new CodeTextSplice(
                        change.getPosition(),
                        change.getPosition() + change.getRemoved().length(),
                        change.getInserted());
        var offsets = lines(text);
        var mapped = new ArrayList<CodeProblems.Problem>();
        for (var problem : target.modernProblems) {
            var range =
                    CodeDiagnosticEdits.map(
                            new CodeDiagnosticRange(problem.start(), problem.end()), edit);
            if (range == null) continue;
            var issue = problem.diagnostic();
            var start = diagnosticPosition(offsets, text, range.start());
            var end = diagnosticPosition(offsets, text, range.end());
            mapped.add(
                    new CodeProblems.Problem(
                            new ViewDiagnostic(
                                    start,
                                    end,
                                    issue.severity(),
                                    issue.code(),
                                    issue.message(),
                                    issue.language(),
                                    issue.template(),
                                    issue.parameters()),
                            range.start(),
                            range.end(),
                            null,
                            problem.metadata()));
        }
        target.modernProblems = List.copyOf(mapped);
        target.modernState = CodeProblems.State.PENDING;
    }

    private static Position diagnosticPosition(int[] offsets, String text, int offset) {
        if (offset < 0 || offset > text.length()) return null;
        int line = Arrays.binarySearch(offsets, offset);
        if (line < 0) line = -line - 2;
        return new Position(line, offset - offsets[line]);
    }

    private void openDiagnostics() {
        if (diagnosticCancellation != null) diagnosticCancellation.set(true);
        long generation = ++diagnosticGeneration;
        if (closed || editor == null || !hasModernDiagnostics(editor)) return;
        var target = editor;
        if (target.edited != null && !target.edited.available()) {
            target.modernProblems = List.of();
            target.modernSnapshot = null;
            target.modernState = CodeProblems.State.UNAVAILABLE;
            publishModern(target);
            return;
        }
        target.modernState = CodeProblems.State.PENDING;
        publishModern(target);
        var provider =
                catalog.find(languageId(target))
                        .flatMap(LanguageProvider::diagnostics)
                        .orElseThrow();
        var capture = highlightSnapshot.apply(target);
        var revision = new Revision(target);
        var cancelled = new AtomicBoolean();
        diagnosticCancellation = cancelled;
        var bridge = highlightContext;
        long contextGeneration = bridge == null ? 0 : bridge.generation();
        var capturedSnapshot = new AtomicReference<HighlightSnapshot>();
        var version = catalogVersion;
        CompletableFuture.supplyAsync(
                        () -> {
                            var snapshot = capture.apply(cancelled::get);
                            if (cancelled.get()
                                    || snapshot.isEmpty()
                                    || !snapshot.get().document().text().equals(revision.text()))
                                return null;
                            var value = snapshot.get();
                            capturedSnapshot.set(value);
                            if (!diagnosticRoleKnown(value.document().role()))
                                return new SimpleImmutableEntry<>(
                                        value,
                                        new DiagnosticResult(
                                                DiagnosticStatus.UNAVAILABLE,
                                                List.of(),
                                                List.of()));
                            boolean complete = bridge != null && bridge.isComplete(value);
                            var request =
                                    new DiagnosticSnapshot(
                                            value.document(),
                                            value.sources(),
                                            value.contextIdentity(),
                                            complete,
                                            bridge == null
                                                    ? Optional.empty()
                                                    : bridge.projectInputs(value));
                            return new SimpleImmutableEntry<>(
                                    value, provider.analyze(request, cancelled::get));
                        },
                        diagnosticWorker)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (closed
                                    || cancelled.get()
                                    || generation != diagnosticGeneration
                                    || version != catalogVersion
                                    || !revision.current(editor)) return;
                            var captured = capturedSnapshot.get();
                            if (!acceptDiagnosticPublication(
                                    bridge == null || bridge.isGenerationCurrent(contextGeneration),
                                    captured != null,
                                    captured == null || highlightCurrent.test(captured))) return;
                            if (failure != null || result == null || result.getValue() == null) {
                                target.modernState =
                                        failure != null || result != null
                                                ? CodeProblems.State.FAILED
                                                : CodeProblems.State.UNAVAILABLE;
                                publishModern(target);
                                return;
                            }
                            if (!highlightCurrent.test(result.getKey())) return;
                            var response = result.getValue();
                            if (response.status() == DiagnosticStatus.CANCELLED) {
                                target.modernState = CodeProblems.State.CANCELLED;
                                publishModern(target);
                                return;
                            }
                            if (response.status() == DiagnosticStatus.FAILED
                                    || response.status() == DiagnosticStatus.UNAVAILABLE) {
                                target.modernState =
                                        response.status() == DiagnosticStatus.FAILED
                                                ? CodeProblems.State.FAILED
                                                : CodeProblems.State.UNAVAILABLE;
                                publishModern(target);
                                return;
                            }
                            var rows = new ArrayList<CodeProblems.Problem>();
                            int[] diagnosticLines = lines(revision.text());
                            for (var item : response.diagnostics()) {
                                if (!item.origin().equals(result.getKey().document().origin())
                                        || !item.sourcePath()
                                                .toAbsolutePath()
                                                .normalize()
                                                .equals(result.getKey().document().path()))
                                    continue;
                                int from = -1, to = -1;
                                if (item.location().isPresent()) {
                                    var location = item.location().get();
                                    if (!location.path()
                                            .normalize()
                                            .equals(result.getKey().document().path().normalize()))
                                        continue;
                                    from = location.startOffset();
                                    to = location.endOffset();
                                    if (from < 0 || to < from || to > revision.text().length())
                                        continue;
                                }
                                Severity severity;
                                try {
                                    severity =
                                            Severity.valueOf(
                                                    item.severity().toUpperCase(Locale.ROOT));
                                } catch (IllegalArgumentException ex) {
                                    continue;
                                }
                                var issue =
                                        new ViewDiagnostic(
                                                diagnosticPosition(
                                                        diagnosticLines, revision.text(), from),
                                                diagnosticPosition(
                                                        diagnosticLines, revision.text(), to),
                                                severity,
                                                item.code(),
                                                item.message(),
                                                languageId(target),
                                                item.messageTemplate(),
                                                item.parameters());
                                rows.add(
                                        new CodeProblems.Problem(
                                                issue, from, to, target.edited, item));
                            }
                            target.modernProblems = List.copyOf(rows);
                            target.modernSnapshot = result.getKey();
                            var limitations = new ArrayList<>(response.limitations());
                            if ((bridge == null || !bridge.isComplete(result.getKey()))
                                    && !limitations.contains("source-context-incomplete"))
                                limitations.add("source-context-incomplete");
                            target.modernLimitations = List.copyOf(limitations);
                            target.modernState =
                                    response.status() == DiagnosticStatus.COMPLETE
                                                    && response.limitations().isEmpty()
                                                    && bridge != null
                                                    && bridge.isComplete(result.getKey())
                                            ? CodeProblems.State.AVAILABLE
                                            : CodeProblems.State.PARTIAL;
                            publishModern(target);
                        }));
    }

    private List<CodeMarkup.Span> modernSpans(Editor target) {
        var issues = new ArrayList<ViewDiagnostic>();
        int[] diagnosticLines = lines(target.displayed);
        for (var problem : target.modernProblems) {
            var issue = problem.diagnostic();
            if (problem.start() >= 0
                    && problem.start() == problem.end()
                    && !target.displayed.isEmpty()) {
                int from = Math.min(problem.start(), target.displayed.length() - 1);
                if (from > 0
                        && Character.isLowSurrogate(target.displayed.charAt(from))
                        && Character.isHighSurrogate(target.displayed.charAt(from - 1))) from--;
                int end = from + Character.charCount(target.displayed.codePointAt(from));
                issue =
                        new ViewDiagnostic(
                                diagnosticPosition(diagnosticLines, target.displayed, from),
                                diagnosticPosition(diagnosticLines, target.displayed, end),
                                issue.severity(),
                                issue.code(),
                                issue.message(),
                                issue.language(),
                                issue.template(),
                                issue.parameters());
            }
            issues.add(issue);
        }
        if (target.styleWarnings != null)
            issues.addAll(target.styleWarnings.presentation().diagnostics());
        return diagnosticSpans(
                new ViewPresentation(List.of(), issues, true), diagnosticLines, target.displayed);
    }

    static boolean diagnosticRoleKnown(HighlightSourceRole role) {
        return role == HighlightSourceRole.SOURCE || role == HighlightSourceRole.MODULE_SURFACE;
    }

    static boolean acceptDiagnosticPublication(
            boolean generationCurrent, boolean hasCapture, boolean captureCurrent) {
        return generationCurrent && (!hasCapture || captureCurrent);
    }

    record QuickFixPublication(
            HighlightSnapshot snapshot,
            CodeHighlightContext bridge,
            QuickFixLanguage language,
            long catalogVersion) {
        boolean isCurrentOnDisk(BooleanSupplier cancelled) {
            return bridge.isCurrentOnDisk(snapshot, cancelled);
        }
    }

    QuickFixPublication quickFixPublication(Editor target) {
        if (target == null
                || target != editor
                || closed
                || highlightContext == null
                || target.modernSnapshot == null
                || !problems.hasCurrentDiagnostics()
                || !highlightContext.isCurrent(target.modernSnapshot)) return null;
        return catalog.find(languageId(target))
                .flatMap(LanguageProvider::quickFixes)
                .map(language ->
                        new QuickFixPublication(
                                target.modernSnapshot, highlightContext, language, catalogVersion))
                .orElse(null);
    }

    private boolean revalidateModern(Editor target) {
        var previous = target.modernState;
        target.modernState =
                CodeProblems.revalidate(
                        previous,
                        target.modernSnapshot != null
                                && highlightCurrent.test(target.modernSnapshot));
        return previous != target.modernState;
    }

    private void publishModern(Editor target) {
        if (editor != target || closed) return;
        revalidateModern(target);
        var rows = new ArrayList<>(target.modernProblems);
        if (target.styleWarnings != null)
            for (var issue : target.styleWarnings.presentation().diagnostics()) {
                int[] offsets = lines(target.displayed);
                rows.add(
                        new CodeProblems.Problem(
                                issue,
                                offset(offsets, target.displayed, issue.start()),
                                offset(offsets, target.displayed, issue.end()),
                                target.edited));
            }
        problems.limitations(target.modernLimitations);
        problems.show(target.path(), target.modernState, rows);
        var spans = modernSpans(target);
        if (target.hasDiagnosticPaint || !spans.isEmpty()) {
            CodeVisualSpans.applyDiagnostics(target.area, spans, target.diagnosticPaint);
            target.hasDiagnosticPaint = !spans.isEmpty();
            target.diagnosticPaint = spans;
        }
        target.area.pseudoClassStateChanged(
                DIAGNOSTICS_CURRENT, CodeProblems.hasCurrentDiagnostics(target.modernState));
    }

    private void openHighlights() {
        if (closed || editor == null) return;
        var target = editor;
        var id = languageId(target);
        var provider =
                id == null
                        ? null
                        : catalog.find(id).flatMap(LanguageProvider::highlight).orElse(null);
        if (provider == null) return;
        var capture = highlightSnapshot.apply(target);
        var text = target.displayed;
        var revision = new Revision(target);
        var cancelled = new AtomicBoolean();
        highlightCancellation = cancelled;
        long generation = highlightGeneration;
        long version = catalogVersion;
        CompletableFuture.supplyAsync(
                        () -> {
                            var captured = capture.apply(cancelled::get);
                            if (cancelled.get()
                                    || captured.isEmpty()
                                    || !captured.get().document().text().equals(text)) return null;
                            var result = provider.analyze(captured.get(), cancelled::get);
                            return result != null && captured.get().equals(result.snapshot())
                                    ? result
                                    : null;
                        },
                        highlightWorker)
                .whenComplete((result, failure) ->
                        Platform.runLater(() -> {
                            if (failure != null
                                    || result == null
                                    || cancelled.get()
                                    || closed
                                    || generation != highlightGeneration
                                    || version != catalogVersion
                                    || !revision.current(editor)
                                    || !highlightCurrent.test(result.snapshot())) return;
                            target.confirmedHighlights = result;
                            paintHighlights(target);
                        }));
    }

    private void paintHighlights(Editor target) {
        var result = target.confirmedHighlights;
        if (result == null
                || !highlightCurrent.test(result.snapshot())
                || target.visualText == null
                || !target.visualText.equals(target.displayed)
                || target.visualValidEnd != target.displayed.length()
                || !result.snapshot().document().text().equals(target.displayed)) return;
        var styles = target.styles;
        if (styles == null) return;
        var provider = catalog.find(languageId(target)).orElse(null);
        if (provider == null || provider.highlightThemes().isEmpty()) return;
        var available = provider.highlightThemes().getFirst().styles();
        target.provisionalStructural =
                CodeHighlightLayers.resolve(
                        target.displayed,
                        result.spans(),
                        kind -> available.containsKey(kind) ? styles.register(kind, null) : null);
        target.provisionalStructuralCatalogVersion = catalogVersion;
        var composed =
                CodeHighlightLayers.composeResolved(
                        target.provisionalPaint, target.provisionalStructural);
        target.styledTheme = null;
        var update = stylesheetUpdate(target);
        if (update != null) CodeVisualSpans.preserveViewport(target.area, update);
        CodeVisualSpans.apply(target.area, composed);
    }

    private CodeTokenStyles localStyles(Editor target) {
        var provider = catalog.find(languageId(target)).orElse(null);
        var themes =
                provider == null
                        ? List.<ViewTheme>of()
                        : provider.highlightThemes().stream()
                                .map(theme -> {
                                    var styles = new HashMap<String, TokenStyle>();
                                    theme.styles()
                                            .forEach((key, style) ->
                                                    styles.put(
                                                            key,
                                                            new TokenStyle(
                                                                    style.foreground(),
                                                                    style.italic(),
                                                                    style.bold(),
                                                                    style.underline())));
                                    var palette = theme.editorPalette();
                                    return new ViewTheme(
                                            theme.id(),
                                            theme.dark() ? ThemeTone.DARK : ThemeTone.LIGHT,
                                            palette == null
                                                    ? null
                                                    : new EditorPalette(
                                                            palette.baseForeground(),
                                                            palette.selectionBackground(),
                                                            palette.lineNumberForeground()),
                                            styles);
                                })
                                .toList();
        return new CodeTokenStyles(themes, themes.isEmpty() ? "" : themes.getFirst().id());
    }

    private List<CodeMarkup.Span> localSpans(
            Editor target, List<LexicalSegment> segments, CodeTokenStyles styles) {
        var provider = catalog.find(languageId(target)).orElse(null);
        var available =
                provider == null || provider.highlightThemes().isEmpty()
                        ? Map.<String, HighlightStyle>of()
                        : provider.highlightThemes().getFirst().styles();
        return localSpans(segments, styles, available);
    }

    static List<CodeMarkup.Span> localSpans(
            List<LexicalSegment> segments,
            CodeTokenStyles styles,
            Map<String, HighlightStyle> available) {
        var spans = new ArrayList<CodeMarkup.Span>();
        for (var segment : segments) {
            var category = segment.category();
            if (category.equals("plain")) continue;
            var key = segment.styleKey();
            if (key == null || !available.containsKey(key)) key = category;
            var css =
                    available.containsKey(key)
                            ? styles.register(key, null)
                            : "code-token-" + category;
            if (css != null) spans.add(new CodeMarkup.Span(segment.start(), segment.end(), css));
        }
        return List.copyOf(spans);
    }

    private long catalogVersion;
    private LanguageCatalog catalog = new LanguageCatalog(List.of());

    void setLanguageCatalog(LanguageCatalog catalog) {
        boolean hadModern = editor != null && hasModernDiagnostics(editor);
        this.catalog = Objects.requireNonNull(catalog);
        catalogVersion++;
        invalidateHighlights();
        if (editor != null && hasModernDiagnostics(editor)) editor.modernCapabilityRemoved = false;
        if (hadModern && editor != null && !hasModernDiagnostics(editor)) {
            editor.modernCapabilityRemoved = true;
            editor.modernProblems = List.of();
            editor.modernSnapshot = null;
            editor.modernState = CodeProblems.State.UNAVAILABLE;
            editor.modernLimitations = List.of();
            problems.show(editor.path(), CodeProblems.State.UNAVAILABLE, List.of());
            CodeVisualSpans.applyDiagnostics(editor.area, List.of());
        }
        if (editor != null && editor.visualProvider != null) {
            editor.styles = localStyles(editor);
            editor.styledTheme = null;
            var update = stylesheetUpdate(editor);
            if (update != null) CodeVisualSpans.preserveViewport(editor.area, update);
        }
        if (lexing != null) lexing.cancelled().set(true);
        if (editor != null) {
            editor.layout = null;
            editor.indentationCheckpoint = null;
            editor.insertedOpeningEnd = -1;
            editor.lexicalNeeded = true;
        }
        openLexical();
    }

    private final AppearanceContext appearance;
    private final CodeProblems problems;
    private final Runnable requestTabLayout;
    private final PauseTransition refresh = new PauseTransition(Duration.millis(160));
    private final ExecutorService lexicalWorker =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("studio-code-lexical").factory());
    private Executor executor;
    private Editor editor;
    private Editor attempted;
    private Lexical lexing;
    // The activation keeps its identity while the presentation view is opening.
    private Object navigationReady;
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
            List<DefinitionTarget> targets) {}

    private boolean restoringDocumentBindings;
    private boolean closed;
    private EditorIndentationSetup indentation = EditorIndentationSetup.defaults();
    private Runnable layoutChanged = () -> {};
    private BiConsumer<ProjectSourceReader.Snapshot, ViewPresentation> diagnosticsCompleted =
            (source, result) -> {};
    private Consumer<ProjectSourceReader.Snapshot> diagnosticsRetired = source -> {};

    CodeLanguagePresentation(AppearanceContext appearance, Runnable requestTabLayout) {
        this.requestTabLayout = requestTabLayout;
        highlightSnapshot =
                target -> {
                    if (target.snapshot == null || target.displayed == null)
                        return cancelled -> Optional.empty();
                    var source =
                            new HighlightSource(
                                    Path.of("/", "__studio_local__", "source"),
                                    target.displayed,
                                    target.snapshot.origin().name(),
                                    "source",
                                    languageId(target),
                                    target.snapshot.origin() == ProjectSourceReader.Origin.SDK);
                    var snapshot = new HighlightSnapshot(source, List.of(), "local-only");
                    return cancelled -> Optional.of(snapshot);
                };
        highlightCurrent = snapshot -> snapshot.contextIdentity().equals("local-only");
        this.appearance = appearance;
        problems = new CodeProblems(appearance, this::navigate);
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
        cancelDocumentationPreview = cancel;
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
            hideCurrentPresentation(editor);
            if (hasModernDiagnostics(editor)) publishModern(editor);
            else problems.show(editor.path(), CodeProblems.State.PENDING, List.of());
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
        if (target == editor) {
            highlightGeneration++;
            if (highlightCancellation != null) highlightCancellation.set(true);
        }
        if (target == editor) invalidate();
        if (!lexicalWorker.isShutdown()) {
            lexicalWorker.execute(() -> {
                if (target.localLexer != null) target.localLexer.close();
                target.localLexer = null;
                target.localText = null;
            });
        }
        if (target.snapshot != null) diagnosticsRetired.accept(target.snapshot);
    }

    void configure(Executor executor) {
        invalidate();
        attempted = null;
        this.executor = executor;
        if (editor != null) {
            editor.layout = null;
            editor.indentationCheckpoint = null;
            editor.styleWarnings = null;
            editor.insertedOpeningEnd = -1;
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

    Object navigationContext(Editor target) {
        return target != null && editor == target && new Revision(target).current(target)
                ? navigationReady
                : null;
    }

    Optional<SourceRevision> navigationBackingVersion(ProjectSourceReader.Request request) {
        var bridge = highlightContext;
        return bridge == null ? Optional.empty() : bridge.backingVersion(request);
    }

    CodeNavigation.DefinitionQuery definition(Editor target) {
        final var worker = executor;
        final var bridge = highlightContext;
        final var provider =
                catalog.find(languageId(target))
                        .flatMap(LanguageProvider::declaration)
                        .orElse(null);
        if (worker == null || bridge == null || provider == null || target.edited == null)
            return null;
        final var revision = new Revision(target);
        final var captured = new AtomicReference<HighlightSnapshot>();
        final var capturedView = new AtomicReference<ProjectHighlightView>();
        final long version = catalogVersion;
        clearHover();
        return new CodeNavigation.DefinitionQuery() {
            @Override
            public boolean current() {
                var snapshot = captured.get();
                return version == catalogVersion
                        && highlightContext == bridge
                        && revision.current(editor)
                        && (snapshot == null || bridge.isCurrent(snapshot));
            }

            @Override
            public boolean currentAfterOpening(String sourceId, ProjectDocuments.Document opened) {
                var view = capturedView.get();
                if (view == null
                        || version != catalogVersion
                        || highlightContext != bridge
                        || !revision.current(editor)) return false;
                return view.sources().stream()
                        .filter(source -> source.sourceId().filter(sourceId::equals).isPresent())
                        .anyMatch(source -> bridge.currentAfterOpening(view, source, opened));
            }

            @Override
            public boolean accepts(String sourceId, ProjectSourceReader.Snapshot opened) {
                var view = capturedView.get();
                if (view == null) return false;
                var source =
                        view.sources().stream()
                                .filter(item ->
                                        item.sourceId().filter(sourceId::equals).isPresent())
                                .findFirst();
                if (source.isEmpty()) return false;
                var expected = source.orElseThrow();
                if (expected.revision().isPresent())
                    return expected.revision().equals(opened.revision());
                return expected.fileVersion().isPresent();
            }

            @Override
            public CompletionStage<DefinitionResult> resolve(
                    Position position, BooleanSupplier cancelled) {
                return CompletableFuture.supplyAsync(
                        () -> {
                            int from = offset(lines(revision.text()), revision.text(), position);
                            if (from < 0)
                                return new DefinitionResult(DefinitionStatus.INVALID_POSITION);
                            var snapshot = bridge.capture(revision.document(), cancelled);
                            if (snapshot.isEmpty()
                                    || cancelled.getAsBoolean()
                                    || !snapshot.get().document().text().equals(revision.text()))
                                return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                            var view = snapshot.orElseThrow();
                            captured.set(view);
                            capturedView.set(bridge.view(view).orElse(null));
                            var result =
                                    provider.resolve(
                                            new DeclarationSnapshot(
                                                    view, from, bridge.isComplete(view)),
                                            cancelled);
                            if (!bridge.isCurrent(view))
                                return new DefinitionResult(DefinitionStatus.STALE);
                            if (result.status() != DeclarationStatus.FOUND) {
                                return new DefinitionResult(
                                        switch (result.status()) {
                                            case ALREADY_DECLARATION ->
                                                    DefinitionStatus.ALREADY_DECLARATION;
                                            case PRIMITIVE -> DefinitionStatus.PRIMITIVE;
                                            case NO_RESULT -> DefinitionStatus.NO_RESULT;
                                            case PARTIAL -> DefinitionStatus.PARTIAL;
                                            case FAILED -> DefinitionStatus.FAILED;
                                            case CANCELLED -> DefinitionStatus.STALE;
                                            default -> DefinitionStatus.UNAVAILABLE;
                                        });
                            }
                            var targets = new ArrayList<DefinitionTarget>();
                            for (var destination : result.targets()) {
                                var source = bridge.source(view, destination.sourceKey());
                                if (source.isEmpty()
                                        || source.get().request().isEmpty()
                                        || source.get().sourceId().isEmpty())
                                    return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                                var item = source.orElseThrow();
                                var text = item.text();
                                if (destination.endUtf16() > text.length())
                                    return new DefinitionResult(DefinitionStatus.INVALID_POSITION);
                                int startOffset = navigationOffset(text, destination.startUtf16());
                                int endOffset = navigationOffset(text, destination.endUtf16());
                                if (startOffset < 0 || endOffset < startOffset)
                                    return new DefinitionResult(DefinitionStatus.INVALID_POSITION);
                                var normalized =
                                        text.startsWith("\ufeff") ? text.substring(1) : text;
                                normalized = normalized.replace("\r\n", "\n").replace('\r', '\n');
                                var offsets = lines(normalized);
                                var start = diagnosticPosition(offsets, normalized, startOffset);
                                var end = diagnosticPosition(offsets, normalized, endOffset);
                                String presentation =
                                        appearance.text(
                                                        "code.navigation.kind."
                                                                + destination
                                                                        .kind()
                                                                        .name()
                                                                        .toLowerCase(Locale.ROOT))
                                                + " · "
                                                + destination.label()
                                                + " · "
                                                + item.origin()
                                                + " · "
                                                + item.sourceId().orElseThrow();
                                targets.add(
                                        new DefinitionTarget(
                                                item.sourceId().orElseThrow(),
                                                presentation,
                                                item.request().orElseThrow(),
                                                text,
                                                start,
                                                end));
                            }
                            return targets.isEmpty()
                                    ? new DefinitionResult(DefinitionStatus.UNAVAILABLE)
                                    : new DefinitionResult(DefinitionStatus.FOUND, targets);
                        },
                        worker);
            }
        };
    }

    CodeNavigation.ReferenceQuery references(Editor target) {
        if (target == null) return null;
        final var worker = executor;
        final var bridge = highlightContext;
        final var provider =
                catalog.find(languageId(target)).flatMap(LanguageProvider::references).orElse(null);
        if (worker == null || bridge == null || provider == null || target.edited == null)
            return null;
        final var revision = new Revision(target);
        final var captured = new AtomicReference<HighlightSnapshot>();
        final var capturedView = new AtomicReference<ProjectHighlightView>();
        final long version = catalogVersion;
        final var generation = new AtomicLong(bridge.generation());
        return new CodeNavigation.ReferenceQuery() {
            @Override
            public boolean current() {
                var snapshot = captured.get();
                return version == catalogVersion
                        && highlightContext == bridge
                        && bridge.isGenerationCurrent(generation.get())
                        && revision.current(target)
                        && (snapshot == null || bridge.isCurrent(snapshot));
            }

            @Override
            public boolean currentAfterOpening(String sourceId, ProjectDocuments.Document opened) {
                var view = capturedView.get();
                boolean valid =
                        view != null
                                && version == catalogVersion
                                && highlightContext == bridge
                                && revision.current(target)
                                && view.sources().stream()
                                        .filter(source ->
                                                source.sourceId()
                                                        .filter(sourceId::equals)
                                                        .isPresent())
                                        .anyMatch(source ->
                                                bridge.currentAfterOpening(view, source, opened));
                return valid;
            }

            @Override
            public CompletionStage<Boolean> rebase(
                    String sourceId,
                    ProjectDocuments.Document opened,
                    BooleanSupplier stillAllowed,
                    BooleanSupplier cancelled) {
                var before = capturedView.get();
                if (before == null) return CompletableFuture.completedFuture(false);
                var source =
                        before.sources().stream()
                                .filter(item ->
                                        item.sourceId().filter(sourceId::equals).isPresent())
                                .findFirst()
                                .orElse(null);
                if (source == null || !bridge.currentAfterOpening(before, source, opened))
                    return CompletableFuture.completedFuture(false);
                var answer = new CompletableFuture<Boolean>();
                CompletableFuture.supplyAsync(
                                () -> {
                                    var replacement =
                                            bridge.capture(revision.document(), cancelled);
                                    if (replacement.isEmpty()) return null;
                                    var snapshot = replacement.orElseThrow();
                                    var view = bridge.view(snapshot).orElse(null);
                                    if (view == null
                                            || !CodeReferenceRebase.equivalent(
                                                    before, view, source, opened)
                                            || !bridge.currentAfterOpening(before, source, opened)
                                            || !bridge.isCurrent(snapshot)) return null;
                                    return snapshot;
                                },
                                worker)
                        .whenComplete((snapshot, failure) ->
                                Platform.runLater(() -> {
                                    if (failure != null
                                            || snapshot == null
                                            || !stillAllowed.getAsBoolean()
                                            || capturedView.get() != before
                                            || !revision.current(target)
                                            || version != catalogVersion
                                            || highlightContext != bridge
                                            || !bridge.currentAfterOpening(before, source, opened)
                                            || !bridge.isCurrent(snapshot)) {
                                        answer.complete(false);
                                        return;
                                    }
                                    var view = bridge.view(snapshot).orElse(null);
                                    if (view == null) {
                                        answer.complete(false);
                                        return;
                                    }
                                    capturedView.set(view);
                                    captured.set(snapshot);
                                    generation.set(bridge.generation());
                                    answer.complete(true);
                                }));
                return answer;
            }

            @Override
            public boolean accepts(String sourceId, ProjectSourceReader.Snapshot opened) {
                var view = capturedView.get();
                if (view == null) return false;
                return view.sources().stream()
                        .filter(source -> source.sourceId().filter(sourceId::equals).isPresent())
                        .anyMatch(source ->
                                source.revision().isPresent()
                                        ? source.revision().equals(opened.revision())
                                        : source.fileVersion().isPresent());
            }

            @Override
            public CompletionStage<CodeNavigation.ReferenceResponse> search(
                    Position position,
                    Optional<DeclarationTarget> selected,
                    BooleanSupplier cancelled) {
                return CompletableFuture.supplyAsync(
                        () -> {
                            var view = captured.get();
                            if (view == null) {
                                var snapshot = bridge.capture(revision.document(), cancelled);
                                if (snapshot.isEmpty()
                                        || cancelled.getAsBoolean()
                                        || !snapshot.get()
                                                .document()
                                                .text()
                                                .equals(revision.text()))
                                    return CodeNavigation.ReferenceResponse.unavailable();
                                view = snapshot.orElseThrow();
                                captured.set(view);
                                capturedView.set(bridge.view(view).orElse(null));
                            }
                            int from = offset(lines(revision.text()), revision.text(), position);
                            if (from < 0 || !bridge.isCurrent(view))
                                return CodeNavigation.ReferenceResponse.unavailable();
                            var result =
                                    provider.search(
                                            new DeclarationSnapshot(
                                                    view, from, bridge.isComplete(view)),
                                            selected,
                                            cancelled);
                            if (!bridge.isCurrent(view))
                                return CodeNavigation.ReferenceResponse.unavailable();
                            var targets = new CodeNavigationTargets();
                            var declarations = new ArrayList<DefinitionTarget>();
                            var usages = new ArrayList<DefinitionTarget>();
                            boolean incomplete = false;
                            for (var destination : result.declarations()) {
                                var converted =
                                        referenceTarget(
                                                targets,
                                                bridge,
                                                view,
                                                destination.sourceKey(),
                                                destination.startUtf16(),
                                                destination.endUtf16(),
                                                destination.label());
                                if (converted == null) incomplete = true;
                                else declarations.add(converted);
                            }
                            for (var destination : result.usages()) {
                                var converted =
                                        referenceTarget(
                                                targets,
                                                bridge,
                                                view,
                                                destination.sourceKey(),
                                                destination.startUtf16(),
                                                destination.endUtf16(),
                                                "");
                                if (converted == null) incomplete = true;
                                else usages.add(converted);
                            }
                            var documentPath = view.document().path();
                            var origin =
                                    result.origin()
                                            .filter(location ->
                                                    location.sourceKey().equals(documentPath));
                            if (incomplete && result.status() == ReferenceStatus.CHOICE_REQUIRED)
                                return new CodeNavigation.ReferenceResponse(
                                        ReferenceStatus.PARTIAL,
                                        List.of(),
                                        List.of(),
                                        usages,
                                        origin);
                            return new CodeNavigation.ReferenceResponse(
                                    incomplete ? ReferenceStatus.PARTIAL : result.status(),
                                    result.declarations(),
                                    declarations,
                                    usages,
                                    origin);
                        },
                        worker);
            }
        };
    }

    private static DefinitionTarget referenceTarget(
            CodeNavigationTargets targets,
            CodeHighlightContext bridge,
            HighlightSnapshot view,
            Path key,
            int from,
            int to,
            String label) {
        return bridge.source(view, key)
                .map(item -> targets.target(item, from, to, label))
                .orElse(null);
    }

    static int navigationOffset(String text, int offset) {
        if (offset < 0 || offset > text.length()) return -1;
        if (offset > 0
                && offset < text.length()
                && (Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset))
                        || text.charAt(offset - 1) == '\r' && text.charAt(offset) == '\n'))
            return -1;
        int first = text.startsWith("\ufeff") ? 1 : 0;
        if (offset < first) return -1;
        return text.substring(first, offset).replace("\r\n", "\n").replace('\r', '\n').length();
    }

    private void prepareNavigation() {
        if (editor != null
                && !editor.retired
                && editor.edited == null
                && hasLanguageService(editor)) {
            navigationReady = new Object();
        }
    }

    void cancelDocumentationRequests() {
        clearHover();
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
        if (active != null && active.layoutCatalogVersion != catalogVersion) {
            active.layout = null;
            active.indentationCheckpoint = null;
            active.insertedOpeningEnd = -1;
            active.lexicalNeeded = true;
        }
        if (active != null && active.modernSnapshot != null && !hasModernDiagnostics(active)) {
            active.modernCapabilityRemoved = true;
            active.modernSnapshot = null;
            active.modernProblems = List.of();
            active.modernState = CodeProblems.State.UNAVAILABLE;
            CodeVisualSpans.applyDiagnostics(active.area, List.of());
        }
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
        if (active != null && active.modernCapabilityRemoved)
            problems.show(active.path(), CodeProblems.State.UNAVAILABLE, List.of());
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
        invalidateHighlights();
    }

    void update(Editor target, ProjectDocuments.Document state, PlainTextChange change) {
        var before = target.edited;
        target.edited = state;
        if (before != null && sameRevision(before, state)) {
            return;
        }
        boolean sameSource =
                before != null
                        && before.binding().equals(state.binding())
                        && before.id().equals(state.id())
                        && Objects.equals(before.path(), state.path())
                        && before.languageId().equals(state.languageId())
                        && state.available();
        if (!sameSource) {
            target.modernProblems = List.of();
            target.modernSnapshot = null;
        } else if (!target.displayed.equals(state.text())) {
            if (change != null
                    && state.revision() > before.revision()
                    && matchesChange(target.displayed, state.text(), change))
                mapModernProblems(target, state.text(), change);
            else {
                target.modernProblems = List.of();
                target.modernSnapshot = null;
            }
        }
        advanceLayout(target, before, state, change);
        retainAfterEdit(target, before, state, change);
        if (!target.displayed.equals(state.text())) {
            var language = languageId(target);
            var provider =
                    language == null
                            ? null
                            : catalog.find(language)
                                    .flatMap(LanguageProvider::lexical)
                                    .orElse(null);
            boolean exactChange =
                    change != null && matchesChange(target.displayed, state.text(), change);
            var splice =
                    exactChange
                            ? CodeTextSplice.fromChange(change)
                            : CodeTextSplice.between(target.displayed, state.text());
            if (target.hasDiagnosticPaint) {
                if (!exactChange) {
                    CodeVisualSpans.applyDiagnostics(target.area, List.of());
                    target.diagnosticPaint = List.of();
                    target.hasDiagnosticPaint = false;
                } else {
                    var previous =
                            new ArrayList<>(
                                    CodeProvisionalPaint.after(target.diagnosticPaint, splice));
                    int start = splice.start();
                    int end = Math.min(state.text().length(), start + splice.inserted().length());
                    if (start < end) previous.add(new CodeMarkup.Span(start, end, ""));
                    target.diagnosticPaint = List.copyOf(previous);
                }
            }
            if (target.visualText != null
                    && target.visualText.equals(target.displayed)
                    && target.visualCatalogVersion == catalogVersion
                    && target.visualProvider != null
                    && provider != null
                    && before != null
                    && before.binding().equals(state.binding())
                    && before.id().equals(state.id())
                    && before.languageId().equals(state.languageId())) {
                int restart =
                        Math.min(
                                target.visualValidEnd,
                                target.visualProvider.safeRestart(
                                        target.visualText, target.visualSegments, splice.start()));
                target.visualValidEnd = restart;
                target.provisionalPaint =
                        CodeProvisionalPaint.after(target.provisionalPaint, splice);
                target.provisionalStructural =
                        exactChange
                                ? CodeProvisionalPaint.after(target.provisionalStructural, splice)
                                : List.of();
                target.visualSegments =
                        target.visualSegments.stream()
                                .filter(segment -> segment.end() <= restart)
                                .toList();
                target.visualText = state.text();
            } else {
                target.visualText = null;
                target.visualSegments = List.of();
                target.provisionalPaint = List.of();
                target.provisionalStructural = List.of();
            }
        }
        target.displayed = state.text();
        target.confirmedHighlights = null;
        if (target == editor) invalidateHighlights();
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
            attempted = null;
            if (target.modernCapabilityRemoved) {
                problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
                CodeVisualSpans.applyDiagnostics(target.area, List.of());
            } else if (hasModernDiagnostics(target)) {
                target.modernState = CodeProblems.pendingForDocument(state.available());
                publishModern(target);
            } else {
                problems.show(
                        target.path(),
                        hasLanguageService(target)
                                ? CodeProblems.State.PENDING
                                : CodeProblems.State.UNAVAILABLE,
                        List.of());
            }
            openLexical();
            // An armed eligibility edge stays fixed while new edits replace the pending revision.
            if (hasLanguageService(target) && refresh.getStatus() != Animation.Status.RUNNING) {
                refresh.playFromStart();
            } else if (target.hasLanguageView() && !state.available()) {
                target.present(InitialPaint.BASIC);
            }
        }
    }

    private void advanceLayout(
            Editor target,
            ProjectDocuments.Document before,
            ProjectDocuments.Document after,
            PlainTextChange change) {
        var layout = target.layoutCatalogVersion == catalogVersion ? target.layout : null;
        var checkpoint =
                target.layoutCatalogVersion == catalogVersion ? target.indentationCheckpoint : null;
        target.layout = null;
        target.indentationCheckpoint = null;
        target.insertedOpeningEnd = -1;
        if ((layout == null && checkpoint == null)
                || before == null
                || !before.binding().equals(after.binding())
                || !before.languageId().equals(after.languageId())
                || !after.available()
                || change == null
                || after.revision() <= before.revision()
                || !matchesChange(before.text(), after.text(), change)
                || change.getPosition() > target.area.getLength()) {
            return;
        }
        var point = target.area.offsetToPosition(change.getPosition(), Bias.Forward);
        target.indentationCheckpoint =
                CodeIndentation.advance(
                        layout,
                        checkpoint,
                        change.getPosition() - point.getMinor(),
                        change.getRemoved(),
                        change.getInserted());
        if (layout == null || !change.getRemoved().isEmpty() || change.getInserted().length() != 1)
            return;
        var transition =
                CodeIndentation.resolve(() ->
                        layout.afterInsertingOpening(change.getPosition(), change.getInserted()));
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

    static boolean matchesChange(String before, String after, PlainTextChange change) {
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
        if (lexing != null) {
            lexing.revision().editor().lexicalNeeded = true;
            lexing.cancelled().set(true);
        }
        releaseView();
    }

    private void open() {
        if (!closed && editor != null && !editor.retired) unavailable(editor);
    }

    private static boolean hasLanguageService(Editor editor) {
        return (editor.edited == null || editor.edited.available()) && editor.hasLanguageView();
    }

    private void unavailable(Editor target) {
        if (hasModernDiagnostics(target)) {
            publishModern(target);
        } else if (target.styleWarnings == null) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
        } else {
            publishStyleWarnings(target);
        }
        target.present(InitialPaint.BASIC);
    }

    private void openLexical() {
        if (closed || editor == null || lexing != null || !editor.lexicalNeeded) {
            return;
        }
        var target = editor;
        var markup = target.markup;
        var id = languageId(target);
        var localProvider =
                id == null
                        ? null
                        : catalog.find(id).flatMap(LanguageProvider::lexical).orElse(null);
        var indentationProvider = indentationProvider(target);
        if (markup == null && localProvider == null && indentationProvider == null) return;
        target.lexicalNeeded = false;
        Object identity =
                target.edited != null
                        ? target.edited.binding()
                        : target.snapshot == null
                                ? null
                                : target.snapshot.origin() + ":" + target.snapshot.id();
        var job =
                new Lexical(
                        new Revision(target),
                        indentation,
                        new AtomicBoolean(),
                        id,
                        identity,
                        localProvider,
                        indentationProvider,
                        catalogVersion);
        lexing = job;
        CompletableFuture.supplyAsync(() -> scan(job, markup), lexicalWorker)
                .whenComplete((result, failure) -> {
                    if (failure != null && !job.cancelled().get())
                        LOG.error("Failed to color {}", job.revision().editor().path(), failure);
                    Platform.runLater(() -> completeLexical(job, result));
                });
    }

    private static LexicalPaint scan(Lexical job, String markup) {
        if (job.cancelled().get() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        var revision = job.revision();
        String text = revision.text();
        if (markup != null && job.localProvider() == null) {
            return scanMarkup(
                    text,
                    markup,
                    job.indentationProvider(),
                    () -> job.cancelled().get() || Thread.currentThread().isInterrupted());
        }
        if (job.localProvider() != null) {
            var target = revision.editor();
            Runnable check =
                    () -> {
                        if (job.cancelled().get() || Thread.currentThread().isInterrupted())
                            throw new CancellationException();
                    };
            if (target.localLexer != null
                    && (!Objects.equals(target.localLanguage, job.language())
                            || !Objects.equals(target.localIdentity, job.identity())
                            || target.localCatalogVersion != job.catalogVersion())) {
                target.localLexer.close();
                target.localLexer = null;
                target.localText = null;
            }
            if (target.localLexer == null) {
                target.localLexer = job.localProvider().create();
                target.localLanguage = job.language();
                target.localIdentity = job.identity();
                target.localCatalogVersion = job.catalogVersion();
            }
            List<LexicalSegment> segments;
            try {
                var change = target.textChange.getAndSet(null);
                var document = revision.document();
                boolean contiguous =
                        target.localText != null
                                && document != null
                                && change != null
                                && change.binding().equals(document.binding())
                                && change.previousRevision() == target.localRevision
                                && change.revision() == document.revision()
                                && !change.reset()
                                && change.offset() >= 0
                                && change.offset() + change.removedText().length()
                                        <= target.localText.length()
                                && target.localText
                                        .substring(
                                                change.offset(),
                                                change.offset() + change.removedText().length())
                                        .equals(change.removedText())
                                && (target.localText.substring(0, change.offset())
                                                + change.insertedText()
                                                + target.localText.substring(
                                                        change.offset()
                                                                + change.removedText().length()))
                                        .equals(text);
                if (contiguous)
                    segments =
                            target.localLexer
                                    .updateResult(
                                            text,
                                            change.offset(),
                                            change.removedText().length(),
                                            change.insertedText().length(),
                                            check)
                                    .segments();
                else segments = target.localLexer.analyzeResult(text, check).segments();
                target.localRevision = document == null ? -1 : document.revision();
                target.localText = text;
            } catch (RuntimeException failure) {
                target.localLexer.close();
                target.localLexer = null;
                target.localText = null;
                throw failure;
            }
            return new LexicalPaint(null, List.of(), prepareIndentation(job, text), null, segments);
        }
        return new LexicalPaint(null, List.of(), prepareIndentation(job, text), null, List.of());
    }

    private static IndentationLanguage.Snapshot prepareIndentation(Lexical job, String text) {
        return prepareIndentation(
                job.indentationProvider(),
                text,
                () -> job.cancelled().get() || Thread.currentThread().isInterrupted());
    }

    static LexicalPaint scanMarkup(
            String text, String markup, IndentationLanguage provider, BooleanSupplier cancelled) {
        return new LexicalPaint(
                null,
                CodeMarkup.scan(text, markup),
                prepareIndentation(provider, text, cancelled),
                null,
                List.of());
    }

    static IndentationLanguage.Snapshot prepareIndentation(
            IndentationLanguage provider, String text, BooleanSupplier cancelled) {
        if (provider == null) return null;
        try {
            return provider.prepare(text, cancelled);
        } catch (CancellationException cancelledAnalysis) {
            if (cancelled.getAsBoolean()) throw cancelledAnalysis;
            LOG.warn(
                    "Editor indentation provider cancelled without a cancelled request",
                    cancelledAnalysis);
        } catch (RuntimeException failure) {
            LOG.warn("Failed to prepare editor indentation", failure);
        }
        return null;
    }

    IndentationLanguage indentationProvider(Editor target) {
        var id = languageId(target);
        return id == null
                ? null
                : catalog.find(id).flatMap(LanguageProvider::indentation).orElse(null);
    }

    private static String languageId(Editor target) {
        return target.capturedLanguage == null
                ? languageId(target.edited, target.snapshot)
                : target.capturedLanguage;
    }

    static String languageId(
            ProjectDocuments.Document document, ProjectSourceReader.Snapshot snapshot) {
        return document != null
                ? document.languageId()
                : snapshot == null ? null : snapshot.languageId();
    }

    static boolean hasLocalLanguage(LanguageCatalog catalog, String id) {
        return id != null && catalog.find(id).flatMap(LanguageProvider::lexical).isPresent();
    }

    private boolean hasLocalLanguage(Editor target) {
        return hasLocalLanguage(catalog, languageId(target));
    }

    private void completeLexical(Lexical job, LexicalPaint result) {
        lexing = null;
        if (!closed
                && !job.cancelled().get()
                && job.catalogVersion() == catalogVersion
                && job.revision().current(editor)) {
            var target = job.revision().editor();
            if (result != null && result.layout() != null) {
                target.layout = result.layout();
                target.indentationCheckpoint = null;
                target.layoutCatalogVersion = catalogVersion;
                target.insertedOpeningEnd = -1;
            }
            if (target.markup != null || hasLocalLanguage(target)) {
                if (result != null) {
                    var markup = result.markup();
                    if (target.provisionalStructuralCatalogVersion != catalogVersion)
                        target.provisionalStructural = List.of();
                    if (job.localProvider() != null) {
                        if (target.styles == null) target.styles = localStyles(target);
                        markup = localSpans(target, result.segments(), target.styles);
                        var update = stylesheetUpdate(target);
                        if (update != null) CodeVisualSpans.preserveViewport(target.area, update);
                    }
                    CodeVisualSpans.apply(
                            target.area,
                            CodeHighlightLayers.composeResolved(
                                    markup, target.provisionalStructural));
                    target.provisionalPaint = markup;
                    target.visualText = job.revision().text();
                    target.visualValidEnd = target.visualText.length();
                    target.visualSegments = List.copyOf(result.segments());
                    target.visualProvider = job.localProvider();
                    target.visualCatalogVersion = job.catalogVersion();
                    paintHighlights(target);
                }
                target.present(result == null ? InitialPaint.BASIC : InitialPaint.DISPLAYED);
                requestTabLayout.run();
            } else if (result != null) {
                target.layout = result.layout();
                target.insertedOpeningEnd = -1;
                target.styleWarnings = result.warnings();
                if (result.paint() != null) target.lexical = result.paint();
                boolean stylePublished =
                        target.styleWarnings != null && publishStyleWarnings(target);
                if (!stylePublished && result.paint() != null) {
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
        if (target.modernCapabilityRemoved) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
            CodeVisualSpans.applyDiagnostics(target.area, List.of());
            return true;
        }
        if (hasModernDiagnostics(target)) {
            publishModern(target);
            return true;
        }
        var style = target.styleWarnings;
        if (!style.presentation().diagnostics().isEmpty()
                || !hasLanguageService(target)
                || attempted == target) {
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
        target.lexicalNeeded =
                hasLocalLanguage(target)
                        || indentationProvider(target) != null
                        || target.edited != null && target.markup == null;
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
        if (target.modernCapabilityRemoved) diagnostics = List.of();
        else if (hasModernDiagnostics(target)) {
            if (revalidateModern(target)) publishModern(target);
            diagnostics = modernSpans(target);
        }
        target.styles = paint.styles();
        target.styledTheme = null;
        CodeVisualSpans.apply(
                target.area, paint.highlights(), diagnostics, stylesheetUpdate(target));
    }

    private void styleActive() {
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
        if (target.modernCapabilityRemoved) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
            return;
        }
        if (hasModernDiagnostics(target)) {
            publishModern(target);
            return;
        }
        if (!result.diagnosticsAvailable()) {
            problems.show(target.path(), CodeProblems.State.UNAVAILABLE, List.of());
            return;
        }
        var entries = new ArrayList<CodeProblems.Problem>();
        for (ViewDiagnostic issue : result.diagnostics()) {
            if (issue.severity() == null || issue.message() == null) {
                continue;
            }
            int from = offset(target.lines, target.displayed, issue.start());
            int to = offset(target.lines, target.displayed, issue.end());
            entries.add(new CodeProblems.Problem(issue, from, to, target.edited));
        }
        entries.sort(
                Comparator.comparing(
                                (CodeProblems.Problem problem) -> problem.diagnostic().severity())
                        .thenComparingInt(problem ->
                                problem.start() < 0 ? Integer.MAX_VALUE : problem.start())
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
        if (editor.area instanceof StudioEditorArea area)
            area.revealFold(problem.start(), problem.end());
        editor.area.selectRange(problem.start(), problem.end());
        editor.area.requestFollowCaret();
        editor.area.requestFocus();
    }

    private void clearHover() {
        cancelDocumentationPreview.run();
    }

    private void releaseView() {
        clearHover();
        navigationReady = null;
    }

    void close() {
        highlightGeneration++;
        if (highlightCancellation != null) highlightCancellation.set(true);
        activate(null);
        closed = true;
        lexicalWorker.shutdown();
        highlightWorker.shutdown();
        diagnosticGeneration++;
        if (diagnosticCancellation != null) diagnosticCancellation.set(true);
        diagnosticWorker.shutdown();
        highlightContextGeneration++;
        closeHighlightContext();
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
