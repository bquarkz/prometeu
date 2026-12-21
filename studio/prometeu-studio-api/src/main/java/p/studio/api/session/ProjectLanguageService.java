package p.studio.api.session;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import p.studio.api.localization.ModuleResources.Helper;
import p.studio.api.localization.ModuleResources.ResourceId;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.values.ValueMaps;

/** Project-owned editor view. MCP uses its independently admitted, saved-file view. */
public interface ProjectLanguageService {
    /** Resolves module-owned help independently of an editor symbol. */
    default CompletionStage<String> authoringResource(
            ResourceId resource, Locale locale, String original) {
        return CompletableFuture.completedFuture(original);
    }

    default CompletionStage<List<Helper>> authoringHelpers() {
        return CompletableFuture.completedFuture(List.of());
    }

    record Document(String uri, int version, String text) {
        public Document {
            Objects.requireNonNull(uri);
            Objects.requireNonNull(text);
            if (version < 0) throw new IllegalArgumentException("Negative document version");
        }
    }

    record Request(String operation, Document document, Map<String, Object> parameters) {
        public Request {
            Objects.requireNonNull(operation);
            parameters = ValueMaps.object(parameters);
        }
    }

    record Result(Map<String, Object> values) {
        public Result {
            values = ValueMaps.object(values);
        }
    }

    /** Zero-based line and UTF-16 column within the admitted viewer text. */
    record Position(int line, int character) {
        public Position {
            if (line < 0 || character < 0) {
                throw new IllegalArgumentException("Negative document position");
            }
        }
    }

    enum NavigationIntent {
        DEFINITION,
        USAGES
    }

    enum DefinitionStatus {
        FOUND,
        NO_RESULT,
        UNSUPPORTED,
        INVALID_POSITION,
        ALREADY_DECLARATION,
        PRIMITIVE,
        PARTIAL,
        FAILED,
        STALE,
        UNAVAILABLE
    }

    /** A location and the exact source text against which its range was computed. */
    record DefinitionTarget(
            String id,
            String path,
            ProjectSourceReader.Request request,
            String text,
            Position start,
            Position end) {
        public DefinitionTarget {
            Objects.requireNonNull(id);
            Objects.requireNonNull(path);
            Objects.requireNonNull(request);
            Objects.requireNonNull(text);
            Objects.requireNonNull(start);
            Objects.requireNonNull(end);
        }
    }

    record DefinitionResult(
            DefinitionStatus status, List<DefinitionTarget> targets, NavigationIntent intent) {
        public DefinitionResult {
            Objects.requireNonNull(status);
            Objects.requireNonNull(intent);
            targets = List.copyOf(targets);
            if ((status == DefinitionStatus.FOUND) != !targets.isEmpty()) {
                throw new IllegalArgumentException("Only a found result has targets");
            }
        }

        public DefinitionResult(DefinitionStatus status, List<DefinitionTarget> targets) {
            this(status, targets, NavigationIntent.DEFINITION);
        }

        public DefinitionResult(DefinitionStatus status) {
            this(status, List.of());
        }
    }

    /** Resolves the clicked symbol against the exact editor revision and current overlays. */
    default CompletionStage<DefinitionResult> definitionEditor(
            ProjectDocuments.Document document, Position position, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new DefinitionResult(DefinitionStatus.UNSUPPORTED));
    }

    /** Resolves a behaviour implementation within its declared module. */
    default CompletionStage<DefinitionResult> behaviourDefinition(
            String module, String name, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new DefinitionResult(DefinitionStatus.UNSUPPORTED));
    }

    enum StructureStatus {
        READY,
        UNSUPPORTED,
        STALE,
        UNAVAILABLE
    }

    record SourceRange(Position start, Position end) {
        public SourceRange {
            Objects.requireNonNull(start);
            Objects.requireNonNull(end);
        }
    }

    record EditorDocumentLink(SourceRange range, DefinitionTarget target) {}

    /** Exact-revision folding ranges and admitted source links. */
    record StructureResult(
            StructureStatus status,
            List<SourceRange> folds,
            List<EditorDocumentLink> links,
            boolean foldingSupported,
            boolean linksSupported) {
        public StructureResult {
            Objects.requireNonNull(status);
            folds = List.copyOf(folds);
            links = List.copyOf(links);
        }

        public StructureResult(
                StructureStatus status, List<SourceRange> folds, List<EditorDocumentLink> links) {
            this(
                    status,
                    folds,
                    links,
                    status == StructureStatus.READY,
                    status == StructureStatus.READY);
        }

        public StructureResult(StructureStatus status) {
            this(status, List.of(), List.of());
        }
    }

    /** Containing ranges in order from the smallest outward. */
    record SelectionResult(StructureStatus status, List<SourceRange> ranges) {
        public SelectionResult {
            Objects.requireNonNull(status);
            ranges = List.copyOf(ranges);
        }

        public SelectionResult(StructureStatus status) {
            this(status, List.of());
        }
    }

    interface CallHierarchyHandle {}

    enum CallDirection {
        INCOMING,
        OUTGOING
    }

    record CallHierarchyItem(
            String name,
            boolean method,
            DefinitionTarget target,
            CallHierarchyHandle handle,
            List<DefinitionTarget> sites) {
        public CallHierarchyItem {
            sites = List.copyOf(sites);
        }
    }

    record CallHierarchyResult(StructureStatus status, List<CallHierarchyItem> items) {
        public CallHierarchyResult {
            Objects.requireNonNull(status);
            items = List.copyOf(items);
        }

        public CallHierarchyResult(StructureStatus status) {
            this(status, List.of());
        }
    }

    default CompletionStage<StructureResult> structureEditor(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(new StructureResult(StructureStatus.UNSUPPORTED));
    }

    default CompletionStage<SelectionResult> selectionRangesEditor(
            ProjectDocuments.Document document, Position position, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(new SelectionResult(StructureStatus.UNSUPPORTED));
    }

    default CompletionStage<CallHierarchyResult> prepareCallHierarchyEditor(
            ProjectDocuments.Document document, Position position, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new CallHierarchyResult(StructureStatus.UNSUPPORTED));
    }

    default CompletionStage<CallHierarchyResult> callHierarchy(
            CallHierarchyItem item, CallDirection direction, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new CallHierarchyResult(StructureStatus.UNSUPPORTED));
    }

    enum SymbolStatus {
        READY,
        UNSUPPORTED,
        STALE,
        UNAVAILABLE
    }

    enum SymbolKind {
        KEYWORD,
        LOCAL,
        PARAMETER,
        FIELD,
        FUNCTION,
        METHOD,
        CONSTRUCTOR,
        STRUCT,
        BUILTIN_TYPE,
        SERVICE,
        HOST,
        CONTRACT,
        CALLBACK,
        ENUM,
        ERROR,
        GLOBAL,
        CONST,
        MODULE
    }

    /** A declaration with its exact source destination and optional child declarations. */
    record EditorSymbol(
            String name,
            SymbolKind kind,
            String detail,
            String containerName,
            DefinitionTarget target,
            List<EditorSymbol> children) {
        public EditorSymbol {
            Objects.requireNonNull(name);
            Objects.requireNonNull(kind);
            Objects.requireNonNull(detail);
            Objects.requireNonNull(containerName);
            Objects.requireNonNull(target);
            children = List.copyOf(children);
        }
    }

    record SymbolResult(SymbolStatus status, List<EditorSymbol> symbols) {
        public SymbolResult {
            Objects.requireNonNull(status);
            symbols = List.copyOf(symbols);
        }

        public SymbolResult(SymbolStatus status) {
            this(status, List.of());
        }
    }

    /** Lists declarations for the exact current editor revision. */
    default CompletionStage<SymbolResult> documentSymbolsEditor(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(new SymbolResult(SymbolStatus.UNSUPPORTED));
    }

    /** Searches the current project's declarations, including its named editor overlays. */
    default CompletionStage<SymbolResult> workspaceSymbolsEditor(
            String query, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(new SymbolResult(SymbolStatus.UNSUPPORTED));
    }

    /** A documentation reference tied to the exact declaration and source revision. */
    record DocumentationSymbol(
            String name,
            String qualifiedName,
            String detail,
            String origin,
            String markdown,
            DefinitionTarget target,
            boolean publicApi) {
        public DocumentationSymbol(
                String name,
                String qualifiedName,
                String detail,
                String origin,
                String markdown,
                DefinitionTarget target) {
            this(name, qualifiedName, detail, origin, markdown, target, false);
        }
    }

    record DocumentationSymbols(
            SymbolStatus status, List<DocumentationSymbol> symbols, boolean partial) {
        public DocumentationSymbols {
            symbols = List.copyOf(symbols);
        }

        public DocumentationSymbols(SymbolStatus status, List<DocumentationSymbol> symbols) {
            this(status, symbols, false);
        }

        public DocumentationSymbols(SymbolStatus status) {
            this(status, List.of(), false);
        }
    }

    default CompletionStage<DocumentationSymbols> documentationSymbols(
            Locale locale, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new DocumentationSymbols(SymbolStatus.UNSUPPORTED));
    }

    enum RenameStatus {
        READY,
        REFUSED,
        UNSUPPORTED,
        STALE,
        UNAVAILABLE
    }

    record RenamePreparation(
            RenameStatus status,
            String message,
            Position start,
            Position end,
            String placeholder) {}

    record RenameResult(RenameStatus status, String message, ProjectDocuments.WorkspaceEdit edit) {}

    /** Finds the renameable occurrence at the exact named editor revision. */
    default CompletionStage<RenamePreparation> prepareRenameEditor(
            ProjectDocuments.Document document, Position position, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new RenamePreparation(
                        RenameStatus.UNSUPPORTED,
                        "Rename is unavailable for this language",
                        null,
                        null,
                        ""));
    }

    /** Computes the complete semantic rename across the exact current editor overlays. */
    default CompletionStage<RenameResult> renameEditor(
            ProjectDocuments.Document document,
            Position position,
            String newName,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new RenameResult(
                        RenameStatus.UNSUPPORTED, "Rename is unavailable for this language", null));
    }

    enum CodeActionStatus {
        AVAILABLE,
        UNSUPPORTED,
        STALE,
        UNAVAILABLE
    }

    record AssetRelocation(
            RenameStatus status,
            String message,
            ProjectDocuments.WorkspaceEdit editors,
            List<ProjectDocuments.WorkspaceFileEdit> savedFiles) {
        public AssetRelocation {
            savedFiles = List.copyOf(savedFiles);
        }
    }

    default CompletionStage<AssetRelocation> relocateAsset(
            int assetId, String newAddress, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new AssetRelocation(
                        RenameStatus.UNSUPPORTED,
                        "Asset relocation is unavailable",
                        null,
                        List.of()));
    }

    record EditorCodeAction(String id, String title, ProjectDocuments.WorkspaceEdit edit) {
        public EditorCodeAction {
            Objects.requireNonNull(id);
            Objects.requireNonNull(title);
            Objects.requireNonNull(edit);
        }
    }

    record EditorCodeActions(CodeActionStatus status, List<EditorCodeAction> actions) {
        public EditorCodeActions {
            Objects.requireNonNull(status);
            actions = List.copyOf(actions);
        }

        public EditorCodeActions(CodeActionStatus status) {
            this(status, List.of());
        }
    }

    /** Resolves safe text fixes for a published diagnostic in the exact bound editor revision. */
    default CompletionStage<EditorCodeActions> codeActionsEditor(
            ProjectDocuments.Document document,
            ViewDiagnostic diagnostic,
            EditorIndentationSetup indentation,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(
                new EditorCodeActions(CodeActionStatus.UNSUPPORTED));
    }

    /** One candidate with a plain-text replacement in the admitted editor revision. */
    record CompletionSuggestion(
            String label, String detail, Position start, Position end, String text) {
        public CompletionSuggestion {
            Objects.requireNonNull(label);
            Objects.requireNonNull(detail);
            Objects.requireNonNull(start);
            Objects.requireNonNull(end);
            Objects.requireNonNull(text);
        }
    }

    record Signature(String label, List<String> parameters) {
        public Signature {
            Objects.requireNonNull(label);
            parameters = List.copyOf(parameters);
        }
    }

    /** Callable signatures and the zero-based current call-site parameter. */
    record SignatureHelp(List<Signature> signatures, int activeSignature, int activeParameter) {
        public SignatureHelp {
            signatures = List.copyOf(signatures);
            Objects.checkIndex(activeSignature, signatures.size());
            if (activeParameter < 0) {
                throw new IllegalArgumentException("Negative active parameter");
            }
        }
    }

    enum Severity {
        ERROR,
        WARNING,
        INFO,
        HINT
    }

    enum ThemeTone {
        DARK,
        LIGHT,
        UNSPECIFIED
    }

    record TokenStyle(String foreground, boolean italic, boolean bold, boolean underline) {}

    record StyledSpan(Position start, Position end, TokenStyle style, String semanticKey) {
        public StyledSpan(Position start, Position end, TokenStyle style) {
            this(start, end, style, "");
        }

        public StyledSpan {
            Objects.requireNonNull(semanticKey, "semanticKey");
        }
    }

    record ViewDiagnostic(
            Position start,
            Position end,
            Severity severity,
            String code,
            String message,
            String language,
            String template,
            Map<String, String> parameters) {
        public ViewDiagnostic(
                Position start, Position end, Severity severity, String code, String message) {
            this(start, end, severity, code, message, "", "", Map.of());
        }

        public ViewDiagnostic {
            language = language == null ? "" : language;
            template = template == null ? "" : template;
            parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        }
    }

    record EditorPalette(
            String baseForeground, String selectionBackground, String lineNumberForeground) {}

    record ViewTheme(
            String id,
            ThemeTone tone,
            EditorPalette palette,
            Map<String, TokenStyle> stylesBySemanticKey) {
        public ViewTheme {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(tone, "tone");
            Objects.requireNonNull(palette, "palette");
            stylesBySemanticKey = Map.copyOf(stylesBySemanticKey);
        }
    }

    record ViewPresentation(
            List<StyledSpan> spans,
            List<ViewDiagnostic> diagnostics,
            boolean diagnosticsAvailable,
            List<ViewTheme> themes,
            String defaultThemeId) {
        public ViewPresentation(
                List<StyledSpan> spans,
                List<ViewDiagnostic> diagnostics,
                boolean diagnosticsAvailable) {
            this(spans, diagnostics, diagnosticsAvailable, List.of(), "");
        }

        public ViewPresentation {
            spans = List.copyOf(spans);
            diagnostics = List.copyOf(diagnostics);
            themes = List.copyOf(themes);
            Objects.requireNonNull(defaultThemeId, "defaultThemeId");
        }
    }

    interface ReadOnlyView extends AutoCloseable {
        ViewPresentation presentation();

        CompletionStage<Optional<String>> hover(Position position);

        default CompletionStage<Optional<String>> hover(
                Position position, java.util.Locale locale) {
            return hover(position);
        }

        default CompletionStage<DefinitionResult> definition(
                Position position, BooleanSupplier cancelled) {
            return CompletableFuture.completedFuture(
                    new DefinitionResult(DefinitionStatus.UNSUPPORTED));
        }

        default CompletionStage<SymbolResult> documentSymbols(BooleanSupplier cancelled) {
            return CompletableFuture.completedFuture(new SymbolResult(SymbolStatus.UNSUPPORTED));
        }

        default CompletionStage<StructureResult> structure(BooleanSupplier cancelled) {
            return CompletableFuture.completedFuture(
                    new StructureResult(StructureStatus.UNSUPPORTED));
        }

        default CompletionStage<SelectionResult> selectionRanges(
                Position position, BooleanSupplier cancelled) {
            return CompletableFuture.completedFuture(
                    new SelectionResult(StructureStatus.UNSUPPORTED));
        }

        default CompletionStage<CallHierarchyResult> prepareCallHierarchy(
                Position position, BooleanSupplier cancelled) {
            return CompletableFuture.completedFuture(
                    new CallHierarchyResult(StructureStatus.UNSUPPORTED));
        }

        @Override
        void close();
    }

    /** Presents an already observed source through the session's read-only language view. */
    default CompletionStage<Optional<ReadOnlyView>> openView(
            ProjectSourceReader.Request request,
            ProjectSourceReader.Snapshot snapshot,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    /** Presents the exact current revision of a session-owned editable file. */
    default CompletionStage<Optional<ReadOnlyView>> openEditorView(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    /**
     * Immutable frontend decisions for an exact editor revision, expressed as indentation levels.
     */
    interface EditorLayout {
        OptionalInt afterOpening(int offset);

        OptionalInt beforeClosing(int offset, String character);

        OptionalInt afterInsertingOpening(int offset, String character);

        default List<ViewDiagnostic> warnings(
                EditorIndentationSetup indentation, int limit, BooleanSupplier cancelled) {
            return List.of();
        }
    }

    /** Prepares exact-revision layout decisions on a worker, without admitting project analysis. */
    default Optional<EditorLayout> editorLayout(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        return Optional.empty();
    }

    /** Returns the replacement text for the exact writable revision without saving it. */
    default CompletionStage<Optional<String>> formatEditor(
            ProjectDocuments.Document document,
            EditorIndentationSetup indentation,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    /**
     * Requests completion for the exact writable editor revision without mutating it. A nonempty
     * trigger must be supported by the current language. An empty trigger requests completion at
     * the caret without a language-specific trigger character.
     */
    default CompletionStage<List<CompletionSuggestion>> completeEditor(
            ProjectDocuments.Document document,
            Position caret,
            String trigger,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(List.of());
    }

    /**
     * Requests call signatures for the exact writable editor revision without mutating it. An
     * automatic request carries the characters committed since the editor queued help. At least one
     * must be a trigger supported by the current language. An empty set requests help explicitly or
     * refreshes help already requested for the editor.
     */
    default CompletionStage<Optional<SignatureHelp>> signatureHelpEditor(
            ProjectDocuments.Document document,
            Position caret,
            Set<String> triggers,
            BooleanSupplier cancelled) {
        return CompletableFuture.completedFuture(Optional.empty());
    }

    /**
     * Presents the exact current editor revision using document-only frontend tokens. Call on a
     * worker. This operation does not admit a project analysis or retain hover context.
     */
    default Optional<ViewPresentation> editorLexicalPresentation(
            ProjectDocuments.Document document, BooleanSupplier cancelled) {
        return Optional.empty();
    }

    CompletionStage<Result> query(Request request);

    /** Discards an editor overlay only on an explicit editor close/discard action. */
    default void closeDocument(String uri) {}

    static ProjectLanguageService unavailable() {
        return request ->
                CompletableFuture.failedFuture(
                        new IllegalStateException("Project language service is unavailable"));
    }
}
