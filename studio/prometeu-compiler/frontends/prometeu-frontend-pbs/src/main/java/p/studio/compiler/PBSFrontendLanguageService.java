package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsCallHierarchy;
import p.studio.compiler.pbs.PbsDocumentFormatter;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.PbsSemanticTokenOverlay;
import p.studio.compiler.pbs.PbsStructureRanges;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator.ModuleCoordinates;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialDocumentSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialLocation;
import p.studio.compiler.pbs.semantics.PbsEditorialRename;
import p.studio.compiler.pbs.semantics.PbsEditorialResolvedSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSignatureHelp;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.EditorialDocument;
import p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind;
import p.studio.compiler.pbs.semantics.PbsEditorialWorkspaceSymbol;
import p.studio.compiler.pbs.semantics.PbsQuickFix;
import p.studio.compiler.pbs.semantics.PbsQuickFixCollector;
import p.studio.compiler.pbs.stdlib.InterfaceModuleLoader;
import p.studio.compiler.services.FrontendCallHierarchyItem;
import p.studio.compiler.services.FrontendCallSite;
import p.studio.compiler.services.FrontendCodeAction;
import p.studio.compiler.services.FrontendCompletionCandidate;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentLink;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendDocumentation;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendHover;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendRenameEdit;
import p.studio.compiler.services.FrontendRenameResult;
import p.studio.compiler.services.FrontendSelectionRange;
import p.studio.compiler.services.FrontendSignature;
import p.studio.compiler.services.FrontendSignatureHelp;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.services.FrontendWorkspaceRequest;
import p.studio.compiler.services.FrontendWorkspaceSymbol;
import p.studio.compiler.services.PBSFrontendPhaseService;
import p.studio.compiler.services.PBSFrontendPhaseService.BarrelDocument;
import p.studio.compiler.services.PBSFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.utilities.structures.ReadOnlyList;

public final class PBSFrontendLanguageService implements FrontendLanguageService {
    @Override
    public boolean supportsExternalSources() {
        return true;
    }

    @Override
    public Optional<BundledDocument> bundledDocument(
            final FrontendPhaseContext phaseContext,
            final FrontendBundledSources.Family family,
            final List<String> module,
            final String member,
            final DiagnosticSink diagnostics) {
        final var namespace =
                switch (family) {
                    case SDK -> "sdk";
                    case CORE -> "core";
                };
        final var compilerPath = InterfaceModuleLoader.canonicalPath(namespace, module, member);
        final var surface =
                PBSFrontendPhaseService.semanticReadSurface(
                        phaseContext,
                        diagnostics,
                        BuildingIssueSink.empty(),
                        Optional.of(new ModuleCoordinates(namespace, ReadOnlyList.wrap(module))));
        // A module already present in the project graph reuses its canonical file id.
        for (int index = 0; index < phaseContext.fileTable.size(); index++) {
            final var file = new FileId(index);
            final var handle = phaseContext.fileTable.get(file);
            if (!handle.getCanonPath().equals(compilerPath)
                    || (surface.sourceKindByFile().get(file) != SourceKind.SDK_INTERFACE
                            && !surface.barrelsByFile().containsKey(file))) {
                continue;
            }
            final var editorial =
                    new FrontendEditorialContext(
                            editorialSyntax(surface, file),
                            surface.supplementalTopDeclsByFile()
                                    .getOrDefault(file, ReadOnlyList.empty()),
                            phaseContext.feSurfaceContext(),
                            phaseContext.fileTable,
                            surface);
            return handle.readUtf8()
                    .map(text ->
                            new BundledDocument(
                                    new FrontendSourceDocument(
                                            compilerPath,
                                            text,
                                            "bundled",
                                            handle.getRelativePath().toString(),
                                            "pbs",
                                            true,
                                            editorial),
                                    file));
        }
        return Optional.empty();
    }

    @Override
    public Optional<FrontendSourceDocument> sourceDocument(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext context,
            final Path path) {
        if (!(context.projectSurface() instanceof PbsSemanticReadSurface surface)
                || !(context.sourceFiles() instanceof FileTableReader files))
            return Optional.empty();
        FrontendSourceDocument projectSource = null;
        for (final var file : files.identifiers()) {
            final var syntax = editorialSyntax(surface, file);
            if (syntax == null) continue;
            final var handle = files.get(file);
            if (handle == null
                    || !handle.getCanonPath()
                            .toAbsolutePath()
                            .normalize()
                            .equals(path.toAbsolutePath().normalize())) continue;
            final var text = handle.readUtf8();
            if (text.isEmpty()) return Optional.empty();
            final boolean bundled =
                    surface.sourceKindByFile().get(file) == SourceKind.SDK_INTERFACE;
            final Path owner = surface.ownerRootByFile().get(file);
            final boolean generated =
                    path.toAbsolutePath()
                            .normalize()
                            .startsWith(Path.of("/virtual/generated/animations"));
            final boolean external =
                    generated
                            || bundled
                            || owner == null
                            || !owner.toAbsolutePath()
                                    .normalize()
                                    .equals(request.projectRoot().toAbsolutePath().normalize());
            final var source =
                    new FrontendSourceDocument(
                            path,
                            text.orElseThrow(),
                            generated
                                    ? "generated"
                                    : bundled ? "bundled" : external ? "dependency" : "project",
                            handle.getRelativePath().toString(),
                            "pbs",
                            external,
                            new FrontendEditorialContext(
                                    syntax,
                                    surface.supplementalTopDeclsByFile()
                                            .getOrDefault(file, ReadOnlyList.empty()),
                                    context.semanticContext(),
                                    files,
                                    surface),
                            generated
                                            && context.semanticContext()
                                                    instanceof FESurfaceContext animationContext
                                    ? animationContext.animations().stream()
                                            .map(
                                                    p.studio.compiler.services
                                                                    .PbsAnimationProjection
                                                            ::generate)
                                            .filter(g -> g.path().equals(path))
                                            .flatMap(g -> g.origins().stream())
                                            .toList()
                                    : List.of(),
                            generated
                                            && context.semanticContext()
                                                    instanceof FESurfaceContext animationContext
                                    ? animationContext.animations().stream()
                                            .map(
                                                    p.studio.compiler.services
                                                                    .PbsAnimationProjection
                                                            ::generate)
                                            .filter(g -> g.path().equals(path))
                                            .map(
                                                    p.studio.compiler.services
                                                                    .PbsAnimationProjection
                                                                    .Generated
                                                            ::revision)
                                            .findFirst()
                                            .orElse("")
                                    : "");
            // A dependency may physically overlap a project source root. External
            // ownership wins even if another file-table entry treats it as local.
            if (external) return Optional.of(source);
            projectSource = source;
        }
        return Optional.ofNullable(projectSource);
    }

    private final PbsEditorialSupportService editorialSupportService;
    private final PBSSemanticTokenProvider semanticTokenProvider;

    public PBSFrontendLanguageService() {
        this(new PbsEditorialSupportService(), new PBSSemanticTokenProvider());
    }

    PBSFrontendLanguageService(
            final PbsEditorialSupportService editorialSupportService,
            final PBSSemanticTokenProvider semanticTokenProvider) {
        this.editorialSupportService =
                Objects.requireNonNull(editorialSupportService, "editorialSupportService");
        this.semanticTokenProvider =
                Objects.requireNonNull(semanticTokenProvider, "semanticTokenProvider");
    }

    @Override
    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext) {
        if (phaseContext == null) {
            return Optional.empty();
        }
        final var semanticReadSurface =
                PBSFrontendPhaseService.semanticReadSurface(
                        phaseContext, DiagnosticSink.empty(), BuildingIssueSink.empty());
        return Optional.of(
                new FrontendEditorialContext(
                        null,
                        ReadOnlyList.empty(),
                        phaseContext.feSurfaceContext(),
                        phaseContext.fileTable,
                        semanticReadSurface));
    }

    @Override
    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext, final FileId fileId) {
        if (phaseContext == null || fileId == null) {
            return Optional.empty();
        }
        final var semanticReadSurface =
                PBSFrontendPhaseService.semanticReadSurface(
                        phaseContext, DiagnosticSink.empty(), BuildingIssueSink.empty());
        final var ast = editorialSyntax(semanticReadSurface, fileId);
        if (ast == null) {
            return Optional.empty();
        }
        return Optional.of(
                new FrontendEditorialContext(
                        ast,
                        semanticReadSurface
                                .supplementalTopDeclsByFile()
                                .getOrDefault(fileId, ReadOnlyList.empty()),
                        phaseContext.feSurfaceContext(),
                        phaseContext.fileTable,
                        semanticReadSurface));
    }

    private static Object editorialSyntax(PbsSemanticReadSurface surface, FileId file) {
        final var ast = surface.astByFile().get(file);
        return ast == null ? surface.barrelsByFile().get(file) : ast;
    }

    public List<PbsEditorialCompletionCandidate> completion(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return editorialSupportService.completion(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public boolean completionSupported() {
        return true;
    }

    @Override
    public List<String> completionTriggerCharacters() {
        return List.of(".", "@", "/", ":", "-");
    }

    @Override
    public List<FrontendCompletionCandidate> completion(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)) {
            return List.of();
        }

        final var reference = moduleRefAt(ast, offset);
        if (reference != null
                && editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface) {
            return moduleCompletions(
                    surface.moduleCompletionLabels(), request.documentText(), reference, offset);
        }
        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final var completion =
                editorialSupportService.completionWithRange(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset);
        return completion.candidates().stream()
                .filter(candidate -> candidate.label().startsWith(completion.prefix()))
                .map(candidate ->
                        new FrontendCompletionCandidate(
                                candidate.label(),
                                toFrontendSymbolKind(candidate.kind()),
                                candidate.detail(),
                                candidate.documentation(),
                                candidate.origin(),
                                Optional.of(
                                        new FrontendCompletionCandidate.Replacement(
                                                completion.start(),
                                                completion.end(),
                                                candidate.label()))))
                .toList();
    }

    public Optional<PbsEditorialResolvedSymbol> hover(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return editorialSupportService.hover(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public Optional<FrontendHover> hover(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request != null
                && editorialContext != null
                && editorialContext.syntaxTree() instanceof BarrelDocument barrel) {
            return barrelHover(request.documentText(), barrel, offset);
        }
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)) {
            return Optional.empty();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        return hover(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset)
                .map(symbol -> toFrontendHover(symbol, editorialContext));
    }

    private static Optional<FrontendHover> barrelHover(
            String source, BarrelDocument barrel, int offset) {
        for (final var item : barrel.ast().items()) {
            final var name = barrel.ast().nameSpans().get(item);
            if (name == null || !name.contains(offset) || !barrel.boundSymbols().contains(item))
                continue;
            final var bytes = source.getBytes(StandardCharsets.UTF_8);
            final var span = item.span();
            final var signature =
                    new String(
                            bytes,
                            Math.toIntExact(span.getStart()),
                            Math.toIntExact(span.length()),
                            StandardCharsets.UTF_8);
            final var kind = FrontendSymbolKind.valueOf(barrelKind(item).name());
            final var visibility =
                    item.visibility() == PbsAst.Visibility.PUB
                            ? "Public module interface."
                            : "Module-local interface.";
            return Optional.of(
                    new FrontendHover(
                            item.name(),
                            kind,
                            "",
                            barrel.module(),
                            List.of(new FrontendSignature(signature, List.of(), "")),
                            FrontendDocumentation.markdown(visibility)));
        }
        return Optional.empty();
    }

    private static PbsSemanticKind barrelKind(PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelFunctionItem ignored -> PbsSemanticKind.FUNCTION;
            case PbsAst.BarrelRomItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelStructItem ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> PbsSemanticKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> PbsSemanticKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> PbsSemanticKind.ERROR;
            case PbsAst.BarrelEnumItem ignored -> PbsSemanticKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> PbsSemanticKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> PbsSemanticKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> PbsSemanticKind.CONST;
        };
    }

    @Override
    public boolean signatureHelpSupported() {
        return true;
    }

    @Override
    public List<String> signatureHelpTriggerCharacters() {
        return List.of("(", ",");
    }

    @Override
    public List<String> signatureHelpRetriggerCharacters() {
        return List.of(",");
    }

    public Optional<PbsEditorialSignatureHelp> signatureHelp(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return editorialSupportService.signatureHelp(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public FrontendSignatureHelp signatureHelp(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)) {
            return FrontendSignatureHelp.empty();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        return signatureHelp(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset)
                .map(this::toFrontendSignatureHelp)
                .orElseGet(FrontendSignatureHelp::empty);
    }

    public List<PbsEditorialLocation> definition(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final int offset) {
        return editorialSupportService.definition(
                sourceText, ast, supplementalTopDecls, feSurfaceContext, offset);
    }

    @Override
    public List<FrontendDefinitionLocation> definition(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return List.of();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final ArrayList<FrontendDefinitionLocation> locations = new ArrayList<>();
        for (final PbsEditorialLocation location :
                definition(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset)) {
            final var handle = fileTable.get(location.span().getFileId());
            if (handle != null) {
                sourceDocument(request, editorialContext, handle.getCanonPath())
                        .ifPresent(source ->
                                locations.add(
                                        new FrontendDefinitionLocation(
                                                source.path(),
                                                toOffset(location.span().getStart()),
                                                toOffset(location.span().getEnd()),
                                                source)));
            }
        }
        return List.copyOf(locations);
    }

    @Override
    public List<FrontendDefinitionLocation> references(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return List.of();
        }

        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final List<PbsEditorialLocation> editorialIdentity =
                definition(
                        request.documentText(),
                        ast,
                        typedSupplementalTopDecls,
                        feSurfaceContext,
                        offset);
        final ArrayList<PbsEditorialLocation> physicalIdentity = new ArrayList<>();
        for (final PbsEditorialLocation location : editorialIdentity) {
            if (toFrontendLocation(location, fileTable).isPresent()) {
                physicalIdentity.add(location);
            }
        }
        if (physicalIdentity.isEmpty()) {
            return List.of();
        }

        final EditorialDocument cursorDocument =
                new EditorialDocument(
                        request.documentText(), ast, typedSupplementalTopDecls, feSurfaceContext);
        final List<PbsEditorialLocation> usages =
                editorialSupportService.references(
                        cursorDocument,
                        offset,
                        projectDocuments(request, editorialContext, cursorDocument, fileTable));
        final LinkedHashMap<String, FrontendDefinitionLocation> mapped = new LinkedHashMap<>();
        for (final PbsEditorialLocation usage : usages) {
            toFrontendLocation(usage, fileTable)
                    .ifPresent(location ->
                            mapped.putIfAbsent(frontendLocationKey(location), location));
        }
        return List.copyOf(mapped.values());
    }

    @Override
    public Optional<List<FrontendDefinitionLocation>> usagesAtDeclaration(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> declarations)
                || !(editorialContext.semanticContext() instanceof FESurfaceContext surfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return Optional.empty();
        }
        @SuppressWarnings("unchecked")
        final var supplemental = (ReadOnlyList<PbsAst.TopDecl>) declarations;
        final var cursor =
                new EditorialDocument(request.documentText(), ast, supplemental, surfaceContext);
        // The declaration itself may be backed by an installed source. Include
        // its exact text along with the project files from the same semantic view.
        return editorialSupportService
                .usagesAtDeclaration(
                        cursor,
                        offset,
                        () -> {
                            final var documents =
                                    new ArrayList<>(
                                            projectDocuments(
                                                    request, editorialContext, cursor, fileTable));
                            if (documents.stream().noneMatch(document -> document.ast() == ast))
                                documents.add(cursor);
                            return documents;
                        })
                .map(usages -> {
                    final var sources = new HashMap<Path, Optional<FrontendSourceDocument>>();
                    final var mapped = new LinkedHashMap<String, FrontendDefinitionLocation>();
                    for (final var usage : usages) {
                        final var span = usage.span();
                        final var handle = fileTable.get(span.getFileId());
                        if (handle == null || handle.getCanonPath() == null) {
                            throw new IllegalStateException("Usage source is unavailable");
                        }
                        final var path = handle.getCanonPath().toAbsolutePath().normalize();
                        final var source =
                                sources.computeIfAbsent(
                                        path,
                                        key -> sourceDocument(request, editorialContext, key));
                        final var location =
                                new FrontendDefinitionLocation(
                                        path,
                                        toOffset(span.getStart()),
                                        toOffset(span.getEnd()),
                                        source.orElse(null));
                        mapped.putIfAbsent(frontendLocationKey(location), location);
                    }
                    return List.copyOf(mapped.values());
                });
    }

    @Override
    public List<FrontendDocumentSymbol> documentSymbols(final FrontendDocumentRequest request) {
        final var file = new FileId(0);
        final var diagnostics = DiagnosticSink.empty();
        final var syntax =
                PbsParser.parse(
                        PbsLexer.lex(request.documentText(), file, diagnostics), file, diagnostics);
        return documentSymbols(request, new FrontendEditorialContext(syntax, null, null));
    }

    @Override
    public List<FrontendDocumentSymbol> documentSymbols(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        if (editorialContext != null
                && editorialContext.syntaxTree() instanceof BarrelDocument barrel) {
            return barrel.ast().items().stream()
                    .flatMap(item ->
                            Optional.ofNullable(barrel.ast().nameSpans().get(item)).stream()
                                    .map(name ->
                                            new FrontendDocumentSymbol(
                                                    item.name(),
                                                    barrelSymbolKind(item),
                                                    "",
                                                    toOffset(item.span().getStart()),
                                                    toOffset(item.span().getEnd()),
                                                    toOffset(name.getStart()),
                                                    toOffset(name.getEnd()),
                                                    List.of())))
                    .toList();
        }
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)) {
            return List.of();
        }
        final var tokens =
                declarationTokens(
                        request == null ? "" : request.documentText(), ast.span().getFileId());
        return editorialSupportService.documentSymbols(ast).stream()
                .map(symbol -> toFrontendDocumentSymbol(symbol, tokens))
                .toList();
    }

    @Override
    public java.util.Set<Integer> publicDocumentationOffsets(
            final FrontendDocumentRequest request, final FrontendEditorialContext context) {
        if (context == null
                || !(context.projectSurface() instanceof PbsSemanticReadSurface surface)) {
            return java.util.Set.of();
        }
        if (!(context.syntaxTree() instanceof PbsAst.File ast)) return java.util.Set.of();
        var exported = new java.util.HashSet<RenameSourceSpan>();
        for (var barrel : surface.barrelsByFile().values()) {
            for (var binding : barrel.declarations().entrySet()) {
                if (binding.getKey().visibility() == PbsAst.Visibility.PUB) {
                    exported.add(new RenameSourceSpan(binding.getValue()));
                }
            }
        }
        var offsets = new java.util.HashSet<Integer>();
        var symbols =
                documentSymbols(request, context).stream()
                        .collect(
                                java.util.stream.Collectors.groupingBy(
                                        FrontendDocumentSymbol::rangeStart));
        for (var declaration : ast.topDecls()) {
            if (!exported.contains(new RenameSourceSpan(declaration.span()))) continue;
            for (var symbol :
                    symbols.getOrDefault(toOffset(declaration.span().getStart()), List.of())) {
                if (symbol.rangeEnd() != declaration.span().getEnd()) continue;
                offsets.add(symbol.selectionStart());
                for (var child : symbol.children()) {
                    if (publicDocumentationMember(declaration, child))
                        offsets.add(child.selectionStart());
                }
            }
        }
        return java.util.Set.copyOf(offsets);
    }

    private static boolean publicDocumentationMember(
            PbsAst.TopDecl declaration, FrontendDocumentSymbol child) {
        if (declaration instanceof PbsAst.StructDecl struct) {
            if (child.kind() == FrontendSymbolKind.CONSTRUCTOR
                    && p.studio.compiler.pbs.PbsStdlibConstruction.factoryOnly(struct))
                return false;
            for (var field : struct.fields()) {
                if (field.span().getStart() == child.rangeStart()
                        && field.span().getEnd() == child.rangeEnd()) return field.isPublic();
            }
            if (child.kind() == FrontendSymbolKind.METHOD) {
                return struct.methods().stream()
                        .noneMatch(method ->
                                method.name().equals(child.name())
                                        && (p.studio.compiler.pbs.PbsMixins.privateMethod(method)
                                                || p.studio.compiler.pbs.PbsSdkCollections
                                                                .attribute(
                                                                        method.attributes(),
                                                                        "SdkPrivate")
                                                        != null));
            }
            return child.kind() == FrontendSymbolKind.CONSTRUCTOR;
        }
        if (declaration instanceof PbsAst.BuiltinTypeDecl builtin) {
            for (var field : builtin.fields()) {
                if (field.span().getStart() == child.rangeStart()
                        && field.span().getEnd() == child.rangeEnd()) return field.isPublic();
            }
            return child.kind() == FrontendSymbolKind.METHOD;
        }
        if (declaration instanceof PbsAst.ContractDecl || declaration instanceof PbsAst.HostDecl) {
            return child.kind() == FrontendSymbolKind.METHOD;
        }
        if (declaration instanceof PbsAst.ServiceDecl) {
            return child.kind() == FrontendSymbolKind.METHOD
                    || child.kind() == FrontendSymbolKind.CONST;
        }
        if (declaration instanceof PbsAst.EnumDecl) return child.kind() == FrontendSymbolKind.ENUM;
        if (declaration instanceof PbsAst.ErrorDecl)
            return child.kind() == FrontendSymbolKind.ERROR;
        return false;
    }

    private static FrontendSymbolKind barrelSymbolKind(PbsAst.BarrelItem item) {
        return switch (item) {
            case PbsAst.BarrelFunctionItem ignored -> FrontendSymbolKind.FUNCTION;
            case PbsAst.BarrelStructItem ignored -> FrontendSymbolKind.STRUCT;
            case PbsAst.BarrelContractItem ignored -> FrontendSymbolKind.CONTRACT;
            case PbsAst.BarrelHostItem ignored -> FrontendSymbolKind.HOST;
            case PbsAst.BarrelErrorItem ignored -> FrontendSymbolKind.ERROR;
            case PbsAst.BarrelEnumItem ignored -> FrontendSymbolKind.ENUM;
            case PbsAst.BarrelServiceItem ignored -> FrontendSymbolKind.SERVICE;
            case PbsAst.BarrelGlobalItem ignored -> FrontendSymbolKind.GLOBAL;
            case PbsAst.BarrelConstItem ignored -> FrontendSymbolKind.CONST;
            case PbsAst.BarrelRomItem ignored -> FrontendSymbolKind.GLOBAL;
        };
    }

    @Override
    public List<FrontendWorkspaceSymbol> workspaceSymbols(
            final FrontendWorkspaceRequest request,
            final FrontendEditorialContext editorialContext) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)
                || !(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.astByFile() == null
                || surface.astByFile().isEmpty()) {
            return List.of();
        }
        final ArrayList<FrontendWorkspaceSymbol> symbols = new ArrayList<>();
        for (final var entry : surface.astByFile().entrySet()) {
            final Path path = pathForRegularSource(entry.getKey(), fileTable);
            if (path == null) {
                continue;
            }
            final PbsAst.File fileAst = entry.getValue();
            if (fileAst == null) {
                continue;
            }
            final var matches = editorialSupportService.workspaceSymbols(fileAst, request.query());
            if (matches.isEmpty()) continue;
            final var text = fileTable.get(entry.getKey()).observedText();
            if (text.isEmpty()) continue;
            final var tokens = declarationTokens(text.orElseThrow(), entry.getKey());
            for (final var symbol : matches) {
                toFrontendWorkspaceSymbol(symbol, path, tokens).ifPresent(symbols::add);
            }
        }
        symbols.sort(
                Comparator.comparing(FrontendWorkspaceSymbol::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(symbol -> symbol.path().toString())
                        .thenComparingInt(FrontendWorkspaceSymbol::startOffset));
        return List.copyOf(symbols);
    }

    @Override
    public Optional<FrontendDefinitionLocation> prepareRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        final PbsEditorialRename planned = editorialRename(request, editorialContext, offset, null);
        if (planned == null || !planned.allowed()) {
            return Optional.empty();
        }
        if (!(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return Optional.empty();
        }
        if (physicalIdentity(planned, fileTable).isEmpty()) {
            return Optional.empty();
        }
        return toFrontendLocation(planned.placeholder(), fileTable);
    }

    @Override
    public FrontendRenameResult rename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        if (newName == null) {
            return FrontendRenameResult.refused("invalid identifier");
        }
        final PbsEditorialRename planned =
                editorialRename(request, editorialContext, offset, newName);
        if (planned == null) {
            return FrontendRenameResult.refused("not renameable");
        }
        if (!planned.allowed()) {
            return FrontendRenameResult.refused(planned.refusal());
        }
        if (!(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return FrontendRenameResult.refused("not renameable");
        }
        if (physicalIdentity(planned, fileTable).isEmpty()) {
            return FrontendRenameResult.refused("not renameable");
        }
        final LinkedHashMap<String, FrontendRenameEdit> edits = new LinkedHashMap<>();
        final var sites = new ArrayList<>(planned.sites());
        if (editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface) {
            final var unsafe = collectRenameExports(surface, planned, newName, sites);
            if (unsafe.isPresent()) return FrontendRenameResult.refused(unsafe.orElseThrow());
        }
        for (final PbsEditorialLocation site : sites) {
            final var mapped = toFrontendLocation(site, fileTable);
            if (mapped.isEmpty())
                return FrontendRenameResult.refused("rename requires a non-editable source");
            final var location = mapped.orElseThrow();
            edits.putIfAbsent(
                    frontendLocationKey(location),
                    new FrontendRenameEdit(
                            location.path(),
                            location.startOffset(),
                            location.endOffset(),
                            newName));
        }
        if (edits.isEmpty()) {
            return FrontendRenameResult.refused("not renameable");
        }
        return FrontendRenameResult.applied(List.copyOf(edits.values()));
    }

    private record RenameSourceSpan(FileId file, long start, long end) {
        RenameSourceSpan(Span span) {
            this(span.getFileId(), span.getStart(), span.getEnd());
        }
    }

    private static Optional<String> collectRenameExports(
            PbsSemanticReadSurface surface,
            PbsEditorialRename planned,
            String newName,
            List<PbsEditorialLocation> sites) {
        final var identities =
                planned.identity().stream()
                        .map(location -> new RenameSourceSpan(location.span()))
                        .collect(java.util.stream.Collectors.toSet());
        final var editedSpans =
                planned.sites().stream()
                        .map(PbsEditorialLocation::span)
                        .collect(java.util.stream.Collectors.groupingBy(Span::getFileId));
        for (final var barrel : surface.barrelsByFile().values()) {
            for (final var binding : barrel.declarations().entrySet()) {
                final var declaration = binding.getValue();
                final var declarationSpan = new RenameSourceSpan(declaration);
                final var source = surface.astByFile().get(declarationSpan.file());
                final var edits = editedSpans.getOrDefault(declarationSpan.file(), List.of());
                if (source != null
                        && !edits.isEmpty()
                        && source.topDecls().stream()
                                .filter(candidate ->
                                        declarationSpan.equals(
                                                new RenameSourceSpan(candidate.span())))
                                .anyMatch(candidate -> touchesExportSignature(candidate, edits))) {
                    return Optional.of("Rename requires editing a type in an exported signature");
                }
                if (!identities.contains(declarationSpan)
                        || !planned.originalName().equals(binding.getKey().name())) continue;
                if (!newName.equals(planned.originalName())
                        && barrel.ast().items().stream()
                                .anyMatch(item -> item.name().equals(newName))) {
                    return Optional.of("Name collision in an export");
                }
                final var name = barrel.ast().nameSpans().get(binding.getKey());
                if (name == null) return Optional.of("An export name is unavailable");
                sites.add(new PbsEditorialLocation(name));
            }
        }
        return Optional.empty();
    }

    private static boolean touchesExportSignature(PbsAst.TopDecl declaration, List<Span> edited) {
        if (p.studio.compiler.pbs.PbsGenericInstantiation.parameters(declaration).stream()
                .anyMatch(parameter ->
                        edited.stream()
                                .anyMatch(site -> parameter.span().contains(site.getStart())))) {
            return true;
        }
        if (!(declaration instanceof PbsAst.FunctionDecl function)) return false;
        return function.parameters().stream()
                        .anyMatch(parameter -> touchesType(parameter.typeRef(), edited))
                || touchesType(function.returnType(), edited)
                || touchesType(function.resultErrorType(), edited);
    }

    private static boolean touchesType(PbsAst.TypeRef type, List<Span> edited) {
        return type != null
                && edited.stream().anyMatch(site -> type.span().contains(site.getStart()));
    }

    @Override
    public boolean documentLinksSupported() {
        return true;
    }

    @Override
    public List<FrontendDocumentLink> documentLinks(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.physicalModuleFileByReference() == null
                || ast.imports() == null) {
            return List.of();
        }
        final ArrayList<FrontendDocumentLink> links = new ArrayList<>();
        for (final PbsAst.ImportDecl importDecl : ast.imports()) {
            if (importDecl == null || importDecl.moduleRef() == null) {
                continue;
            }
            final PbsAst.ModuleRef moduleRef = importDecl.moduleRef();
            final Span span = moduleRef.span();
            if (span == null
                    || span.isNone()
                    || moduleRef.project() == null
                    || moduleRef.project().isBlank()) {
                continue;
            }
            final Path target =
                    surface.physicalModuleFileByReference()
                            .get(
                                    new ModuleReference(
                                            moduleRef.project(), moduleRef.pathSegments()));
            if (target == null) {
                continue;
            }
            links.add(
                    new FrontendDocumentLink(
                            target, toOffset(span.getStart()), toOffset(span.getEnd())));
        }
        return List.copyOf(links);
    }

    @Override
    public boolean foldingRangesSupported() {
        return true;
    }

    @Override
    public List<FrontendFoldingRange> foldingRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        return PbsStructureRanges.foldingRanges(
                request == null || request.documentText() == null ? "" : request.documentText());
    }

    @Override
    public boolean selectionRangesSupported() {
        return true;
    }

    @Override
    public List<FrontendSelectionRange> selectionRanges(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final List<Integer> offsets) {
        return PbsStructureRanges.selectionRanges(
                request == null || request.documentText() == null ? "" : request.documentText(),
                offsets);
    }

    @Override
    public boolean callHierarchySupported() {
        return true;
    }

    @Override
    public List<FrontendCallHierarchyItem> prepareCallHierarchy(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset) {
        final PbsAst.File ast = callHierarchyAst(editorialContext);
        if (ast == null) {
            return List.of();
        }
        return PbsCallHierarchy.prepare(ast, offset).stream().map(this::toCallItem).toList();
    }

    @Override
    public List<FrontendCallSite> incomingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return callSites(callHierarchyAst(editorialContext), target, true);
    }

    @Override
    public List<FrontendCallSite> outgoingCalls(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final FrontendCallHierarchyItem target) {
        return callSites(callHierarchyAst(editorialContext), target, false);
    }

    private List<FrontendCallSite> callSites(
            final PbsAst.File ast, final FrontendCallHierarchyItem target, final boolean incoming) {
        if (ast == null || target == null) {
            return List.of();
        }
        final PbsCallHierarchy.Callable callable =
                new PbsCallHierarchy.Callable(
                        target.name(), target.method(), target.startOffset(), target.endOffset());
        final var calls =
                incoming
                        ? PbsCallHierarchy.incomingCalls(ast, callable)
                        : PbsCallHierarchy.outgoingCalls(ast, callable);
        return calls.stream()
                .map(call ->
                        new FrontendCallSite(
                                toCallItem(incoming ? call.caller() : call.callee()),
                                call.startOffset(),
                                call.endOffset()))
                .toList();
    }

    private static PbsAst.File callHierarchyAst(final FrontendEditorialContext editorialContext) {
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)) {
            return null;
        }
        return ast;
    }

    private FrontendCallHierarchyItem toCallItem(final PbsCallHierarchy.Callable callable) {
        return new FrontendCallHierarchyItem(
                callable.name(), callable.method(), callable.startOffset(), callable.endOffset());
    }

    @Override
    public boolean formattingSupported() {
        return true;
    }

    @Override
    public Optional<String> formatDocument(final FrontendDocumentRequest request) {
        return Optional.of(
                PbsDocumentFormatter.format(
                        request == null || request.documentText() == null
                                ? ""
                                : request.documentText()));
    }

    @Override
    public boolean codeActionsSupported() {
        return true;
    }

    @Override
    public List<FrontendCodeAction> codeActions(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return List.of();
        }
        final FileId fileId = ast.span() == null ? null : ast.span().getFileId();
        final Path path = pathForRegularSource(fileId, fileTable);
        if (path == null || !path.equals(request.documentPath().toAbsolutePath().normalize())) {
            return List.of();
        }
        final boolean interfaceModule =
                editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface
                        && surface.sourceKindByFile() != null
                        && surface.sourceKindByFile().get(fileId) == SourceKind.SDK_INTERFACE;
        final ArrayList<FrontendCodeAction> actions = new ArrayList<>();
        for (final PbsQuickFix repair : PbsQuickFixCollector.collect(ast, interfaceModule)) {
            actions.add(
                    new FrontendCodeAction(
                            repair.title(),
                            repair.diagnosticCode(),
                            path,
                            repair.startOffset(),
                            repair.endOffset(),
                            repair.newText()));
        }
        return List.copyOf(actions);
    }

    private PbsEditorialRename editorialRename(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final int offset,
            final String newName) {
        if (request == null
                || editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)
                || !(editorialContext.sourceFiles() instanceof FileTableReader fileTable)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        final EditorialDocument cursorDocument =
                new EditorialDocument(
                        request.documentText(), ast, typedSupplementalTopDecls, feSurfaceContext);
        return editorialSupportService.rename(
                cursorDocument,
                offset,
                newName,
                projectDocuments(request, editorialContext, cursorDocument, fileTable));
    }

    @Override
    public p.studio.compiler.services.FrontendAssetRelocation relocateAsset(
            FrontendDocumentRequest request,
            FrontendEditorialContext context,
            int assetId,
            String newAddress) {
        if (newAddress == null || !newAddress.startsWith("assets.") || newAddress.contains("/"))
            return p.studio.compiler.services.FrontendAssetRelocation.refused(
                    "Invalid PBS asset address");
        var issues = DiagnosticSink.empty();
        var tokens = PbsLexer.lex("@@" + newAddress, FileId.none(), issues);
        if (issues.hasErrors()
                || tokens.size() != 2
                || !tokens.getFirst().lexeme().equals("@@" + newAddress))
            return p.studio.compiler.services.FrontendAssetRelocation.refused(
                    "Invalid PBS asset address");
        boolean needsPrefix =
                !java.util.Arrays.stream(newAddress.split("\\."))
                        .allMatch(PbsLexer::isIdentifierLexeme);
        if (!(context.syntaxTree() instanceof PbsAst.File ast)
                || !(context.supplementalDeclarations() instanceof ReadOnlyList<?> declarations)
                || !(context.semanticContext() instanceof FESurfaceContext surface)
                || !(context.sourceFiles() instanceof FileTableReader files))
            return p.studio.compiler.services.FrontendAssetRelocation.unsupported();
        @SuppressWarnings("unchecked")
        var supplemental = (ReadOnlyList<PbsAst.TopDecl>) declarations;
        var cursor = new EditorialDocument(request.documentText(), ast, supplemental, surface);
        var edits = new LinkedHashMap<String, FrontendRenameEdit>();
        for (var document : projectDocuments(request, context, cursor, files))
            for (var use : editorialSupportService.assetReferences(document, assetId)) {
                var span = use.span();
                String replacement = use.prefixed() || needsPrefix ? "@@" + newAddress : newAddress;
                var mapped = toFrontendLocation(new PbsEditorialLocation(span), files);
                if (mapped.isEmpty())
                    return p.studio.compiler.services.FrontendAssetRelocation.refused(
                            "Asset use is outside editable sources");
                var location = mapped.orElseThrow();
                if (location.path().startsWith(request.projectRoot()))
                    edits.put(
                            location.path() + ":" + location.startOffset(),
                            new FrontendRenameEdit(
                                    location.path(),
                                    location.startOffset(),
                                    location.endOffset(),
                                    replacement));
            }
        return p.studio.compiler.services.FrontendAssetRelocation.applied(
                List.copyOf(edits.values()));
    }

    private List<FrontendDefinitionLocation> physicalIdentity(
            final PbsEditorialRename planned, final FileTableReader fileTable) {
        final ArrayList<FrontendDefinitionLocation> locations = new ArrayList<>();
        for (final PbsEditorialLocation location : planned.identity()) {
            toFrontendLocation(location, fileTable).ifPresent(locations::add);
        }
        return List.copyOf(locations);
    }

    @Override
    public List<FrontendSemanticToken> semanticTokens(final FrontendDocumentRequest request) {
        return semanticTokens(request, null);
    }

    @Override
    public List<FrontendSemanticToken> semanticTokens(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext) {
        final String text =
                request == null || request.documentText() == null ? "" : request.documentText();
        if (editorialContext != null
                && editorialContext.syntaxTree() instanceof BarrelDocument barrel) {
            return barrelTokens(semanticTokenProvider.tokenizeBarrel(text), barrel);
        }
        final var baseline =
                semanticTokenProvider.tokenizeSource(text, presentationParseMode(editorialContext));
        if (editorialContext == null
                || !(editorialContext.syntaxTree() instanceof PbsAst.File ast)
                || !(editorialContext.supplementalDeclarations()
                        instanceof ReadOnlyList<?> supplementalTopDecls)
                || !(editorialContext.semanticContext()
                        instanceof FESurfaceContext feSurfaceContext)) {
            return baseline.tokens();
        }
        @SuppressWarnings("unchecked")
        final ReadOnlyList<PbsAst.TopDecl> typedSupplementalTopDecls =
                (ReadOnlyList<PbsAst.TopDecl>) supplementalTopDecls;
        return PbsSemanticTokenOverlay.apply(
                baseline.tokens(),
                text,
                ast,
                typedSupplementalTopDecls,
                feSurfaceContext,
                editorialSupportService,
                baseline.syntaxOffsets());
    }

    private static PbsParser.ParseMode presentationParseMode(FrontendEditorialContext context) {
        if (context != null
                && context.syntaxTree() instanceof PbsAst.File file
                && file.span() != null
                && context.projectSurface() instanceof PbsSemanticReadSurface surface
                && surface.sourceKindByFile().get(file.span().getFileId())
                        == SourceKind.SDK_INTERFACE) {
            return PbsParser.ParseMode.INTERFACE_MODULE;
        }
        return PbsParser.ParseMode.ORDINARY;
    }

    private static List<FrontendSemanticToken> barrelTokens(
            List<FrontendSemanticToken> baseline, BarrelDocument barrel) {
        final var kinds = new HashMap<Integer, PbsSemanticKind>();
        barrel.ast()
                .nameSpans()
                .forEach((item, span) -> {
                    if (barrel.boundSymbols().contains(item))
                        kinds.put(Math.toIntExact(span.getStart()), barrelKind(item));
                    if (item instanceof PbsAst.BarrelRomItem rom
                            && rom.keywordSpan().length() > 0) {
                        kinds.put(
                                Math.toIntExact(rom.keywordSpan().getStart()),
                                PbsSemanticKind.KEYWORD);
                    }
                });
        barrel.ast()
                .parameterNameSpans()
                .forEach(span ->
                        kinds.put(Math.toIntExact(span.getStart()), PbsSemanticKind.PARAMETER));
        return baseline.stream()
                .map(token -> {
                    final var kind = kinds.get(token.startOffset());
                    return kind == null
                            ? token
                            : new FrontendSemanticToken(
                                    token.startOffset(), token.endOffset(), kind.semanticKey());
                })
                .toList();
    }

    public List<FrontendSemanticToken> semanticTokens(final String documentText) {
        return semanticTokenProvider.tokenize(documentText == null ? "" : documentText);
    }

    private static PbsAst.ModuleRef moduleRefAt(final PbsAst.File ast, final int offset) {
        if (ast == null || ast.imports() == null || offset < 0) {
            return null;
        }
        for (final PbsAst.ImportDecl importDecl : ast.imports()) {
            if (importDecl == null
                    || importDecl.moduleRef() == null
                    || importDecl.moduleRef().span() == null) {
                continue;
            }
            final long start = importDecl.moduleRef().span().getStart();
            final long end = importDecl.moduleRef().span().getEnd();
            if (end > start && start <= offset && offset <= end) {
                return importDecl.moduleRef();
            }
        }
        return null;
    }

    private static List<FrontendCompletionCandidate> moduleCompletions(
            final List<String> labels, String source, PbsAst.ModuleRef reference, int offset) {
        if (labels == null || labels.isEmpty()) {
            return List.of();
        }
        final var span = reference.span();
        final String projectName =
                p.studio.compiler.pbs.PbsSourceNames.project(reference.project());
        final String path = ":" + String.join("/", reference.pathSegments().asList());
        final byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        boolean replaceable = false;
        boolean quoted = false;
        String prefix = "";
        if (span.getStart() >= 0
                && span.getEnd() <= bytes.length
                && reference.pathSegments().stream()
                        .allMatch(p.studio.compiler.pbs.lexer.PbsLexer::isIdentifierLexeme)) {
            final String spelling =
                    new String(
                            bytes,
                            (int) span.getStart(),
                            (int) span.length(),
                            StandardCharsets.UTF_8);
            replaceable =
                    spelling.equals("@" + projectName + path)
                            || projectName.equals(reference.project())
                                    && spelling.equals("@\"" + projectName + "\"" + path);
            quoted = spelling.startsWith("@\"");
            if (replaceable) {
                prefix =
                        new String(
                                bytes,
                                (int) span.getStart(),
                                offset - (int) span.getStart(),
                                StandardCharsets.UTF_8);
            }
        }
        final ArrayList<FrontendCompletionCandidate> candidates = new ArrayList<>();
        for (final String label : labels) {
            if (label == null || label.isBlank()) {
                continue;
            }
            final String insert = quoted ? quoteCompletionProject(label) : label;
            if (!insert.startsWith(prefix)) continue;
            candidates.add(
                    new FrontendCompletionCandidate(
                            label,
                            FrontendSymbolKind.MODULE,
                            "module",
                            "",
                            "",
                            replaceable
                                    ? Optional.of(
                                            new FrontendCompletionCandidate.Replacement(
                                                    (int) span.getStart(),
                                                    (int) span.getEnd(),
                                                    insert))
                                    : Optional.empty()));
        }
        return List.copyOf(candidates);
    }

    private static String quoteCompletionProject(String label) {
        if (!label.startsWith("@") || label.startsWith("@\"")) return label;
        final int separator = label.indexOf(':');
        final int end = separator < 0 ? label.length() : separator;
        return "@\"" + label.substring(1, end) + "\"" + label.substring(end);
    }

    private FrontendHover toFrontendHover(
            final PbsEditorialResolvedSymbol symbol, final FrontendEditorialContext context) {
        return new FrontendHover(
                symbol.displayName(),
                toFrontendSymbolKind(symbol.kind()),
                symbol.detail(),
                symbol.origin(),
                symbol.signatures().stream().map(this::toFrontendSignature).toList(),
                FrontendDocumentation.markdown(symbol.documentation()),
                documentationResource(symbol, context));
    }

    private static p.studio.api.localization.ModuleResources.ResourceId documentationResource(
            PbsEditorialResolvedSymbol symbol, FrontendEditorialContext context) {
        if (symbol.documentationCode().isBlank()
                || symbol.declarationSpan() == null
                || symbol.declarationSpan().isNone()
                || !(context.sourceFiles() instanceof FileTableReader files)
                || !(context.projectSurface() instanceof PbsSemanticReadSurface surface))
            return null;
        var handle = files.get(symbol.declarationSpan().getFileId());
        if (handle == null || handle.getCanonPath() == null) return null;
        var directory = handle.getCanonPath().toAbsolutePath().normalize().getParent();
        var virtual = Path.of("/virtual/stdlib");
        String module = null;
        if (directory != null && directory.startsWith(virtual)) {
            var relative = virtual.relativize(directory);
            if (relative.getNameCount() > 0) {
                String owner = relative.getName(0).toString();
                String path =
                        relative.getNameCount() == 1
                                ? ""
                                : relative.subpath(1, relative.getNameCount())
                                        .toString()
                                        .replace(java.io.File.separatorChar, '/');
                module = "@" + owner + ":" + path;
            }
        } else if (directory != null) {
            for (var entry : surface.physicalModuleFileByReference().entrySet()) {
                if (!directory.equals(entry.getValue().toAbsolutePath().normalize().getParent()))
                    continue;
                String candidate =
                        "@"
                                + entry.getKey().project()
                                + ":"
                                + String.join("/", entry.getKey().pathSegments().asList());
                if (module != null && !module.equals(candidate)) return null;
                module = candidate;
            }
        }
        return module == null
                ? null
                : new p.studio.api.localization.ModuleResources.ResourceId(
                        module,
                        symbol.documentationCode(),
                        p.studio.api.localization.ModuleResources.Format.MARKDOWN);
    }

    private FrontendSignatureHelp toFrontendSignatureHelp(
            final PbsEditorialSignatureHelp signatureHelp) {
        return new FrontendSignatureHelp(
                signatureHelp.signatures().stream().map(this::toFrontendSignature).toList(),
                signatureHelp.activeSignature(),
                signatureHelp.activeParameter());
    }

    private FrontendSignature toFrontendSignature(
            final p.studio.compiler.pbs.semantics.PbsEditorialSignature signature) {
        return new FrontendSignature(signature.label(), signature.parameterLabels(), "");
    }

    private FrontendSymbolKind toFrontendSymbolKind(final PbsEditorialSymbolKind kind) {
        return FrontendSymbolKind.valueOf(kind.name());
    }

    private Optional<FrontendWorkspaceSymbol> toFrontendWorkspaceSymbol(
            final PbsEditorialWorkspaceSymbol symbol,
            final Path path,
            final ReadOnlyList<PbsToken> tokens) {
        if (symbol == null || path == null || symbol.span() == null || symbol.span().isNone()) {
            return Optional.empty();
        }
        final var selection =
                declarationSelection(symbol.name(), symbol.kind(), symbol.span(), tokens);
        return Optional.of(
                new FrontendWorkspaceSymbol(
                        symbol.name(),
                        toFrontendSymbolKind(symbol.kind()),
                        symbol.detail(),
                        symbol.containerName(),
                        path,
                        toOffset(selection.getStart()),
                        toOffset(selection.getEnd())));
    }

    private FrontendDocumentSymbol toFrontendDocumentSymbol(
            PbsEditorialDocumentSymbol symbol, ReadOnlyList<PbsToken> tokens) {
        final var declaration = symbol.span();
        final var selection =
                declarationSelection(symbol.name(), symbol.kind(), declaration, tokens);
        return new FrontendDocumentSymbol(
                symbol.name(),
                toFrontendSymbolKind(symbol.kind()),
                symbol.detail(),
                toOffset(declaration.getStart()),
                toOffset(declaration.getEnd()),
                toOffset(selection.getStart()),
                toOffset(selection.getEnd()),
                symbol.children().stream()
                        .map(child -> toFrontendDocumentSymbol(child, tokens))
                        .toList());
    }

    private static ReadOnlyList<PbsToken> declarationTokens(String text, FileId file) {
        return PbsLexer.lex(text, file, DiagnosticSink.empty());
    }

    /** Narrows the authored declaration envelope to its name when the grammar identifies it. */
    private static Span declarationSelection(
            String name,
            PbsEditorialSymbolKind kind,
            Span declaration,
            ReadOnlyList<PbsToken> tokens) {
        int low = 0;
        int high = tokens.size();
        while (low < high) {
            final int middle = (low + high) >>> 1;
            if (tokens.get(middle).start() < declaration.getStart()) low = middle + 1;
            else high = middle;
        }
        final var prefix =
                switch (kind) {
                    case FUNCTION, METHOD -> PbsTokenKind.FN;
                    case CONSTRUCTOR -> PbsTokenKind.CTOR;
                    case STRUCT -> PbsTokenKind.STRUCT;
                    case BUILTIN_TYPE -> PbsTokenKind.TYPE;
                    case SERVICE -> PbsTokenKind.SERVICE;
                    case CONTRACT -> PbsTokenKind.CONTRACT;
                    case HOST -> PbsTokenKind.HOST;
                    case ENUM -> PbsTokenKind.ENUM;
                    case ERROR -> PbsTokenKind.ERROR;
                    case GLOBAL -> PbsTokenKind.GLOBAL;
                    case CONST -> PbsTokenKind.CONST;
                    default -> null;
                };
        PbsTokenKind previous = null;
        for (int i = low; i < tokens.size(); i++) {
            final var token = tokens.get(i);
            if (token.start() >= declaration.getEnd()
                    || token.kind() == PbsTokenKind.LEFT_BRACE
                    || token.kind() == PbsTokenKind.LEFT_PAREN) break;
            if (token.kind() == PbsTokenKind.COMMENT) continue;
            if (token.kind() == PbsTokenKind.IDENTIFIER
                    && token.lexeme().equals(name)
                    && (i == low
                            || previous != null && previous == prefix
                            || kind == PbsEditorialSymbolKind.FIELD
                                    && i + 1 < tokens.size()
                                    && tokens.get(i + 1).kind() == PbsTokenKind.COLON)) {
                return new Span(declaration.getFileId(), token.start(), token.end());
            }
            previous = token.kind();
        }
        return new Span(declaration.getFileId(), declaration.getStart(), declaration.getStart());
    }

    private List<EditorialDocument> projectDocuments(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext editorialContext,
            final EditorialDocument cursorDocument,
            final FileTableReader fileTable) {
        if (!(editorialContext.projectSurface() instanceof PbsSemanticReadSurface surface)
                || surface.astByFile() == null
                || surface.astByFile().isEmpty()) {
            return List.of(cursorDocument);
        }
        final ArrayList<EditorialDocument> documents = new ArrayList<>();
        for (final var entry : surface.astByFile().entrySet()) {
            if (!isRegularSource(entry.getKey(), fileTable)) {
                continue;
            }
            final PbsAst.File fileAst = entry.getValue();
            if (fileAst == null) {
                continue;
            }
            final ReadOnlyList<PbsAst.TopDecl> fileSupplementals =
                    fileAst == cursorDocument.ast()
                            ? cursorDocument.supplementalTopDecls()
                            : surface.supplementalTopDeclsByFile()
                                    .getOrDefault(entry.getKey(), ReadOnlyList.empty());
            documents.add(
                    new EditorialDocument(
                            textForFile(entry.getKey(), fileTable, request),
                            fileAst,
                            fileSupplementals,
                            cursorDocument.feSurfaceContext()));
        }
        if (documents.isEmpty()) {
            return List.of(cursorDocument);
        }
        return List.copyOf(documents);
    }

    private Path pathForRegularSource(final FileId fileId, final FileTableReader fileTable) {
        if (!isRegularSource(fileId, fileTable)) {
            return null;
        }
        return fileTable.get(fileId).getCanonPath().toAbsolutePath().normalize();
    }

    private boolean isRegularSource(final FileId fileId, final FileTableReader fileTable) {
        if (fileId == null || fileId.isNone() || fileTable == null) {
            return false;
        }
        final var sourceHandle = fileTable.get(fileId);
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return false;
        }
        return Files.isRegularFile(sourceHandle.getCanonPath().toAbsolutePath().normalize());
    }

    private String textForFile(
            final FileId fileId,
            final FileTableReader fileTable,
            final FrontendDocumentRequest request) {
        final var sourceHandle = fileTable.get(fileId);
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return "";
        }
        final Path path = sourceHandle.getCanonPath().toAbsolutePath().normalize();
        if (request != null
                && request.documentPath() != null
                && path.equals(request.documentPath().toAbsolutePath().normalize())) {
            return request.documentText() == null ? "" : request.documentText();
        }
        return sourceHandle.observedText().orElse("");
    }

    private static String frontendLocationKey(final FrontendDefinitionLocation location) {
        return location.path() + ":" + location.startOffset() + ":" + location.endOffset();
    }

    private Optional<FrontendDefinitionLocation> toFrontendLocation(
            final PbsEditorialLocation location, final FileTableReader fileTable) {
        if (location == null || fileTable == null) {
            return Optional.empty();
        }
        final Span span = location.span();
        if (span == null
                || span.isNone()
                || span.getFileId() == null
                || span.getFileId().isNone()) {
            return Optional.empty();
        }
        final var sourceHandle = fileTable.get(span.getFileId());
        if (sourceHandle == null || sourceHandle.getCanonPath() == null) {
            return Optional.empty();
        }
        final Path path = sourceHandle.getCanonPath().toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return Optional.of(
                new FrontendDefinitionLocation(
                        path, toOffset(span.getStart()), toOffset(span.getEnd())));
    }

    private static int toOffset(final long value) {
        if (value <= 0L) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, value);
    }
}
