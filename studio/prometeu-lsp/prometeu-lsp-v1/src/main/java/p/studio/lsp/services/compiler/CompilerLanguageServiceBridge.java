package p.studio.lsp.services.compiler;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.services.FrontendCallHierarchyItem;
import p.studio.compiler.services.FrontendCallSite;
import p.studio.compiler.services.FrontendCodeAction;
import p.studio.compiler.services.FrontendCompletionCandidate;
import p.studio.compiler.services.FrontendDefinitionLocation;
import p.studio.compiler.services.FrontendDocumentLink;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendDocumentSymbol;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendHover;
import p.studio.compiler.services.FrontendLanguageService;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.services.FrontendRenameEdit;
import p.studio.compiler.services.FrontendRenameResult;
import p.studio.compiler.services.FrontendSelectionRange;
import p.studio.compiler.services.FrontendSignature;
import p.studio.compiler.services.FrontendSignatureHelp;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.services.FrontendWorkspaceRequest;
import p.studio.compiler.services.FrontendWorkspaceSymbol;
import p.studio.compiler.source.diagnostics.ConsumedSources;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.lsp.messages.*;
import p.studio.lsp.services.LanguageServiceBridge;
import p.studio.utilities.logs.LogAggregator;

public final class CompilerLanguageServiceBridge implements LanguageServiceBridge {
    public record ViewerDocument(
            FrontendSourceDocument source, List<BaselineDocumentIssue> issues) {
        public ViewerDocument {
            issues = List.copyOf(issues);
        }
    }

    public boolean supportsExternalSources(final LspProjectContext context) {
        return frontendProvider(context)
                .languageService()
                .map(p.studio.compiler.services.FrontendLanguageService::supportsExternalSources)
                .orElse(false);
    }

    public Optional<p.studio.compiler.services.FrontendSourceDocument> currentSource(
            final LspProjectContext context, final Path path) {
        final var provider = frontendProvider(context);
        return editorialDocument(context, provider, path.toUri().toString(), null)
                .flatMap(document ->
                        provider.languageService()
                                .orElseThrow()
                                .sourceDocument(
                                        new FrontendDocumentRequest(
                                                context.projectRoot(), path, document.text()),
                                        document.editorialContext(),
                                        path));
    }

    public BaselineHover externalHover(
            final LspProjectContext context,
            final String uri,
            final int line,
            final int character,
            final ExternalSourceRegistry registry,
            final String consumer) {
        final var source = registry.source(consumer, uri);
        return sourceHoverAtOffset(
                        context,
                        source,
                        new DocumentPositionMapper(source.text()).byteOffsetOf(line, character))
                .orElseGet(() -> new BaselineHover("No symbol information."));
    }

    public Optional<BaselineHover> externalSymbolHover(
            final LspProjectContext context,
            final String uri,
            final int line,
            final int character,
            final ExternalSourceRegistry registry,
            final String consumer) {
        return sourceHover(context, registry.source(consumer, uri), line, character);
    }

    public Optional<BaselineHover> externalSymbolHover(
            final LspProjectContext context,
            final String uri,
            final int line,
            final int character,
            final ExternalSourceRegistry registry,
            final String consumer,
            final Locale locale,
            final int stdlib) {
        return sourceHover(
                context, registry.source(consumer, uri), line, character, locale, stdlib);
    }

    public Optional<BaselineHover> sourceHover(
            final LspProjectContext context,
            final FrontendSourceDocument source,
            final int line,
            final int character) {
        final var positions = new DocumentPositionMapper(source.text());
        if (!positions.contains(line, character)) {
            return Optional.empty();
        }
        return sourceHoverAtOffset(context, source, positions.byteOffsetOf(line, character));
    }

    public Optional<BaselineHover> sourceHover(
            final LspProjectContext context,
            final FrontendSourceDocument source,
            final int line,
            final int character,
            final Locale locale,
            final int stdlib) {
        final var positions = new DocumentPositionMapper(source.text());
        if (!positions.contains(line, character)) return Optional.empty();
        return frontendProvider(context)
                .languageService()
                .orElseThrow()
                .hover(
                        new FrontendDocumentRequest(
                                context.projectRoot(), source.path(), source.text()),
                        source.context(),
                        positions.byteOffsetOf(line, character))
                .map(symbol -> {
                    var resource = symbol.documentationResource();
                    if (resource == null) return new BaselineHover(formatHoverMarkdown(symbol));
                    var layout =
                            p.studio.api.project.ProjectDependencyRoots.layoutForProject(
                                    context.projectRoot());
                    var translations =
                            frontendProvider(context)
                                    .authoringResources(
                                            context.projectRoot(),
                                            layout.dependencies(),
                                            stdlib,
                                            layout.sourceRoots());
                    if (translations.isEmpty())
                        return new BaselineHover(formatHoverMarkdown(symbol));
                    String translated =
                            translations
                                    .orElseThrow()
                                    .resolve(resource, locale, symbol.documentation().text());
                    var localized =
                            new FrontendHover(
                                    symbol.displayName(),
                                    symbol.kind(),
                                    symbol.detail(),
                                    symbol.origin(),
                                    symbol.signatures(),
                                    p.studio.compiler.services.FrontendDocumentation.markdown(
                                            translated),
                                    resource);
                    return new BaselineHover(formatHoverMarkdown(localized));
                });
    }

    private Optional<BaselineHover> sourceHoverAtOffset(
            LspProjectContext context, FrontendSourceDocument source, int offset) {
        return frontendProvider(context)
                .languageService()
                .orElseThrow()
                .hover(
                        new FrontendDocumentRequest(
                                context.projectRoot(), source.path(), source.text()),
                        source.context(),
                        offset)
                .map(symbol -> new BaselineHover(formatHoverMarkdown(symbol)));
    }

    public BaselineSemanticTokens externalSemanticTokens(
            final LspProjectContext context,
            final String uri,
            final ExternalSourceRegistry registry,
            final String consumer) {
        return sourceSemanticTokens(context, registry.source(consumer, uri));
    }

    public BaselineSemanticTokens sourceSemanticTokens(
            final LspProjectContext context, final FrontendSourceDocument source) {
        final var provider = frontendProvider(context);
        final var tokens =
                provider.languageService()
                        .orElseThrow()
                        .semanticTokens(
                                new FrontendDocumentRequest(
                                        context.projectRoot(), source.path(), source.text()),
                                source.context());
        final var mapped =
                SourceSemanticTokenRanges.project(
                        source.text(), tokens, Integer.MAX_VALUE, () -> {});
        return new BaselineSemanticTokens(
                provider.specification().getSemanticPresentation().semanticKeys(), mapped);
    }

    public Optional<ViewerDocument> viewerProjectSource(
            final LspProjectContext context, final Path path, final String text) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) {
            return Optional.empty();
        }
        final var pipeline = pipelineContext(context, provider, Map.of(path, text));
        final var analysis =
                BuilderPipelineService.INSTANCE.analyze(pipeline, LogAggregator.empty());
        if (pipeline.assetSurface == null) {
            return Optional.empty();
        }
        final var file = findFileId(pipeline, path);
        if (file == null) {
            return Optional.empty();
        }
        final var issues =
                documentAnalysis(context, path.toUri().toString(), path, text, analysis).issues();
        final var editorial =
                language.orElseThrow()
                        .prepareEditorialContext(phaseContext(pipeline), file)
                        .orElseGet(() -> new FrontendEditorialContext(null, null, null));
        return Optional.of(
                new ViewerDocument(
                        new FrontendSourceDocument(
                                path,
                                text,
                                "project",
                                path.getFileName().toString(),
                                context.languageId(),
                                true,
                                editorial),
                        issues));
    }

    public Optional<ViewerDocument> viewerBundledSource(
            final LspProjectContext context,
            final FrontendBundledSources.Family family,
            final List<String> module,
            final String member) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) {
            return Optional.empty();
        }
        final var pipeline = pipelineContext(context, provider, Map.of());
        BuilderPipelineService.INSTANCE.analyze(pipeline, LogAggregator.empty());
        if (pipeline.assetSurface == null) {
            return Optional.empty();
        }
        final var diagnostics = DiagnosticSink.empty();
        return language.orElseThrow()
                .bundledDocument(phaseContext(pipeline), family, module, member, diagnostics)
                .map(document -> {
                    final var mapper = new DocumentPositionMapper(document.source().text());
                    final var issues =
                            diagnostics.asCollection().stream()
                                    .filter(issue ->
                                            document.fileId().equals(issue.getSpan().getFileId()))
                                    .map(issue -> {
                                        final var start =
                                                mapper.positionOf((int) issue.getSpan().getStart());
                                        final var end =
                                                mapper.positionOf((int) issue.getSpan().getEnd());
                                        final var severity =
                                                issue.getSeverity().isError()
                                                        ? BaselineIssueSeverity.ERROR
                                                        : BaselineIssueSeverity.WARNING;
                                        return new BaselineDocumentIssue(
                                                start.line(),
                                                start.character(),
                                                end.line(),
                                                end.character(),
                                                severity,
                                                context.languageId(),
                                                issue.getMessage(),
                                                issue.getCode(),
                                                p.studio.utilities.json.ImmutableJson.fields(
                                                        "prometeu",
                                                        p.studio.utilities.json.ImmutableJson
                                                                .fields(
                                                                        "issue",
                                                                        p.studio.utilities.json
                                                                                .ImmutableJson
                                                                                .fields(
                                                                                        "templateId",
                                                                                                issue
                                                                                                        .getTemplateId(),
                                                                                        "templateParameters",
                                                                                                issue
                                                                                                        .getPlaceholders()))));
                                    })
                                    .toList();
                    return new ViewerDocument(document.source(), issues);
                });
    }

    /** Exact compiler navigation data for in-process Studio consumers. */
    public record DefinitionTarget(
            Path path,
            String text,
            FrontendSourceDocument source,
            DocumentPosition start,
            DocumentPosition end) {}

    public record NavigationTargets(
            boolean usages, boolean hasLocations, List<DefinitionTarget> targets) {}

    /** An absent result indicates a position outside the origin's UTF-16 coordinate space. */
    public Optional<NavigationTargets> editorNavigation(
            LspProjectContext context,
            Path path,
            String text,
            int line,
            int character,
            Runnable checkCancelled) {
        final var positions = new DocumentPositionMapper(text, checkCancelled);
        if (!positions.contains(line, character)) return Optional.empty();
        final var provider = frontendProvider(context);
        return Optional.of(
                editorialDocument(context, provider, path.toUri().toString(), text)
                        .map(document ->
                                exactNavigation(
                                        context,
                                        path,
                                        text,
                                        document.editorialContext(),
                                        positions.byteOffsetOf(line, character),
                                        checkCancelled))
                        .orElseGet(() -> new NavigationTargets(false, false, List.of())));
    }

    /** Resolves on the retained semantic context of the exact read-only document. */
    public Optional<NavigationTargets> sourceNavigation(
            LspProjectContext context,
            FrontendSourceDocument source,
            int line,
            int character,
            Runnable checkCancelled) {
        final var positions = new DocumentPositionMapper(source.text(), checkCancelled);
        if (!positions.contains(line, character)) return Optional.empty();
        return Optional.of(
                exactNavigation(
                        context,
                        source.path(),
                        source.text(),
                        source.context(),
                        positions.byteOffsetOf(line, character),
                        checkCancelled));
    }

    private NavigationTargets exactNavigation(
            LspProjectContext context,
            Path path,
            String text,
            FrontendEditorialContext editorial,
            int offset,
            Runnable checkCancelled) {
        final var frontend = frontendProvider(context).languageService();
        if (frontend.isEmpty()) return new NavigationTargets(false, false, List.of());
        checkCancelled.run();
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        final var usages = frontend.orElseThrow().usagesAtDeclaration(request, editorial, offset);
        final var locations =
                usages.orElseGet(
                        () -> frontend.orElseThrow().definition(request, editorial, offset));
        final var targets = new ArrayList<DefinitionTarget>();
        for (final var location : locations) {
            checkCancelled.run();
            final var source = location.source();
            final var target = location.path().toAbsolutePath().normalize();
            if (source == null && !target.startsWith(context.projectRoot())) continue;
            final var targetText =
                    source != null
                            ? source.text()
                            : workspaceOverlays.containsKey(target)
                                    ? workspaceOverlays.get(target)
                                    : textForDefinitionTarget(target, path, text);
            if (targetText == null) continue;
            final var mapper = new DocumentPositionMapper(targetText, checkCancelled);
            final var start = mapper.positionOf(location.startOffset());
            final var end = mapper.positionOf(location.endOffset());
            if (location.startOffset() <= location.endOffset()
                    && mapper.byteOffsetOf(start.line(), start.character())
                            == location.startOffset()
                    && mapper.byteOffsetOf(end.line(), end.character()) == location.endOffset()) {
                targets.add(new DefinitionTarget(target, targetText, source, start, end));
            }
        }
        checkCancelled.run();
        return new NavigationTargets(
                usages.isPresent(), !locations.isEmpty(), List.copyOf(targets));
    }

    public BaselineDefinition navigation(
            final LspProjectContext context,
            final String uri,
            final String text,
            final int line,
            final int character,
            final ExternalSourceRegistry registry,
            final String consumer) {
        final var provider = frontendProvider(context);
        final var service = provider.languageService().orElseThrow();
        final EditorialDocument document;
        final Path path;
        if (uri.startsWith("prometeu-source:")) {
            final var source = registry.source(consumer, uri);
            document = new EditorialDocument(source.text(), source.context());
            path = source.path();
        } else {
            final var result = editorialDocument(context, provider, uri, text);
            if (result.isEmpty()) return BaselineDefinition.empty();
            document = result.orElseThrow();
            path = normalizeDocumentPath(uri);
        }
        final var request =
                new FrontendDocumentRequest(context.projectRoot(), path, document.text());
        final var locations =
                service.definition(
                        request,
                        document.editorialContext(),
                        new DocumentPositionMapper(document.text()).byteOffsetOf(line, character));
        final var mapped = new ArrayList<BaselineDefinitionLocation>();
        for (var location : locations) {
            final var source = location.source();
            if (source == null) {
                mapped.addAll(mapDefinitionLocations(List.of(location), path, document.text()));
                continue;
            }
            final String targetUri =
                    source.readOnly()
                            ? registry.register(consumer, source)
                            : source.path().toUri().toString();
            final var mapper = new DocumentPositionMapper(source.text());
            final var start = mapper.positionOf(location.startOffset());
            final var end = mapper.positionOf(location.endOffset());
            mapped.add(
                    new BaselineDefinitionLocation(
                            targetUri,
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character()));
        }
        return new BaselineDefinition(List.copyOf(mapped));
    }

    private Map<Path, String> workspaceOverlays = Map.of();
    private ScenePlayComposition scenePlay;

    public CompilerLanguageServiceBridge withOverlays(Map<Path, String> overlays) {
        return withOverlays(overlays, scenePlay);
    }

    /** Captures the request's unsaved buffers and selected Play composition. */
    public CompilerLanguageServiceBridge withOverlays(
            Map<Path, String> overlays, ScenePlayComposition scenePlay) {
        var view = new CompilerLanguageServiceBridge(frontendProviderResolver, layouts);
        view.animationNavigation = animationNavigation;
        view.workspaceOverlays = Map.copyOf(overlays);
        view.scenePlay = scenePlay;
        return view;
    }

    private SourceProviderFactory sources(Map<Path, String> current) {
        var merged = new java.util.HashMap<>(workspaceOverlays);
        merged.putAll(current);
        return SourceProviderFactory.overlayUtf8(merged);
    }

    private final p.animation.GlyphBankLayoutSource layouts;
    private p.animation.AnimationOriginNavigation animationNavigation;
    private final Function<String, FrontendProvider> frontendProviderResolver;

    public CompilerLanguageServiceBridge() {
        this(FrontendRegistryService::require);
    }

    public CompilerLanguageServiceBridge(p.animation.GlyphBankLayoutSource layouts) {
        this(FrontendRegistryService::require, layouts);
    }

    public CompilerLanguageServiceBridge(
            p.animation.GlyphBankLayoutSource layouts,
            p.animation.AnimationOriginNavigation navigation) {
        this(FrontendRegistryService::require, layouts);
        this.animationNavigation = navigation;
    }

    public void openAnimationOrigin(
            LspProjectContext context,
            String uri,
            int offset,
            ExternalSourceRegistry registry,
            String consumer) {
        if (animationNavigation == null || offset < 0)
            throw new IllegalArgumentException("Animation origin navigation is unavailable");
        registry.revalidate(consumer, uri, path -> currentSource(context, path));
        var source = registry.source(consumer, uri);
        if (!source.origin().equals("generated"))
            throw new IllegalArgumentException("Source is not generated animation");
        var origin =
                source.origins().stream()
                        .filter(o ->
                                o.assetUuid() != null
                                        && offset >= o.startOffset()
                                        && offset < o.endOffset())
                        .findFirst()
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "No authored animation field at this position"));
        animationNavigation.open(
                context.projectRoot(),
                java.util.UUID.fromString(origin.assetUuid()),
                origin.jsonPointer());
    }

    CompilerLanguageServiceBridge(
            final Function<String, FrontendProvider> frontendProviderResolver) {
        this(frontendProviderResolver, null);
    }

    private CompilerLanguageServiceBridge(
            Function<String, FrontendProvider> frontendProviderResolver,
            p.animation.GlyphBankLayoutSource layouts) {
        this.layouts = layouts;
        this.frontendProviderResolver =
                Objects.requireNonNull(frontendProviderResolver, "frontendProviderResolver");
    }

    @Override
    public BaselineServerDescription describeServer(final LspProjectContext context) {
        Objects.requireNonNull(context, "context");
        final var frontend = frontendSpec(context);
        final var presentation = frontend.getSemanticPresentation();
        final var languageService = frontendProvider(context).languageService();
        final boolean languageServicePresent = languageService.isPresent();
        final boolean codeActionsSupported =
                languageService.map(FrontendLanguageService::codeActionsSupported).orElse(false);
        final boolean documentLinksSupported =
                languageService.map(FrontendLanguageService::documentLinksSupported).orElse(false);
        final boolean foldingRangesSupported =
                languageService.map(FrontendLanguageService::foldingRangesSupported).orElse(false);
        final boolean selectionRangesSupported =
                languageService
                        .map(FrontendLanguageService::selectionRangesSupported)
                        .orElse(false);
        final boolean formattingSupported =
                languageService
                        .map(service ->
                                frontend.getDocumentLayout().isPresent()
                                        || service.formattingSupported())
                        .orElse(false);
        final boolean callHierarchySupported =
                languageService.map(FrontendLanguageService::callHierarchySupported).orElse(false);
        return new BaselineServerDescription(
                "Prometeu Studio LSP",
                "0.1.0",
                context.languageId(),
                true,
                languageService.map(FrontendLanguageService::completionSupported).orElse(false),
                languageService.map(FrontendLanguageService::signatureHelpSupported).orElse(false),
                languageServicePresent,
                languageServicePresent,
                languageServicePresent,
                languageServicePresent,
                languageServicePresent,
                codeActionsSupported,
                documentLinksSupported,
                foldingRangesSupported,
                selectionRangesSupported,
                formattingSupported,
                callHierarchySupported,
                presentation.semanticKeys(),
                presentation.hostProjections().stream()
                        .map(this::mapSemanticHostProjection)
                        .toList(),
                visualThemes(presentation),
                presentation.defaultThemeId(),
                languageService
                        .map(FrontendLanguageService::completionTriggerCharacters)
                        .orElseGet(List::of),
                languageService
                        .map(FrontendLanguageService::signatureHelpTriggerCharacters)
                        .orElseGet(List::of),
                languageService
                        .map(FrontendLanguageService::signatureHelpRetriggerCharacters)
                        .orElseGet(List::of));
    }

    @Override
    public BaselineDocumentAnalysis analyzeDocument(
            final LspProjectContext context, final String documentUri, final String text) {
        Objects.requireNonNull(context, "context");
        final Path documentPath = normalizeDocumentPath(documentUri);
        final String effectiveText = text == null ? "" : text;
        final AnalysisSnapshot snapshot =
                analyzeProject(context, Map.of(documentPath, effectiveText));
        return documentAnalysis(context, documentUri, documentPath, effectiveText, snapshot);
    }

    private BaselineDocumentAnalysis documentAnalysis(
            final LspProjectContext context,
            final String documentUri,
            final Path documentPath,
            final String effectiveText,
            final AnalysisSnapshot snapshot) {
        var analysisId = java.util.UUID.randomUUID().toString();
        var sources =
                p.studio.compiler.source.diagnostics.SourceReference.snapshot(snapshot.fileTable());
        var allIssues =
                p.studio.compiler.source.diagnostics.CompilerDiagnosticProjection.issues(
                        snapshot.diagnostics(),
                        sources,
                        p.studio.compiler.source.diagnostics.CompilerDiagnosticProjection
                                .capturedText(snapshot.fileTable()),
                        context.projectRoot(),
                        analysisId);
        var view =
                p.studio.utilities.json.DiagnosticPayloads.view(
                        allIssues,
                        "project",
                        p.studio.utilities.json.DiagnosticPayloads.evaluate(allIssues),
                        java.util.List.of(
                                p.studio.utilities.json.DiagnosticPayloads.stage(
                                        "analysis",
                                        p.studio.utilities.json.DiagnosticPayloads.evaluate(
                                                allIssues))),
                        "partial");
        String digest;
        try {
            digest =
                    java.util.HexFormat.of()
                            .formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    effectiveText.getBytes(
                                                            StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        var details =
                p.studio.utilities.json.ImmutableJson.fields(
                        "analysisId",
                        analysisId,
                        "document",
                        p.studio.utilities.json.ImmutableJson.fields(
                                "uri", documentUri, "sha256", digest),
                        "issues",
                        view.issues(),
                        "summary",
                        view.summary(),
                        "configuration",
                        p.studio.utilities.json.ImmutableJson.fields(
                                "languageId",
                                snapshot.frontendSpec().getLanguageId(),
                                "sdkVersion",
                                snapshot.resolvedWorkspace().stdlib(),
                                "target",
                                snapshot.resolvedWorkspace().target().name(),
                                "vmProfile",
                                "core-v1",
                                "revisionAvailability",
                                "not-recorded"),
                        "inputs",
                        p.studio.compiler.source.diagnostics.CompilerDiagnosticProjection.inputs(
                                sources, context.projectRoot()));
        return new BaselineDocumentAnalysis(
                mapDiagnostics(
                        snapshot,
                        documentPath,
                        effectiveText,
                        context.languageId(),
                        allIssues,
                        view.issues(),
                        analysisId),
                details);
    }

    @Override
    public BaselineCompletion completion(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.filter(FrontendLanguageService::completionSupported).isEmpty()) {
            return new BaselineCompletion(false, List.of());
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final var positions = new DocumentPositionMapper(document.text());
                    if (!positions.contains(line, character))
                        return new BaselineCompletion(false, List.of());
                    final int offset = positions.byteOffsetOf(line, character);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    final List<FrontendCompletionCandidate> candidates =
                            languageService
                                    .orElseThrow()
                                    .completion(request, document.editorialContext(), offset);
                    return new BaselineCompletion(
                            false,
                            candidates.stream()
                                    .map(candidate ->
                                            mapCompletionItem(candidate, positions, offset))
                                    .toList());
                })
                .orElseGet(() -> new BaselineCompletion(false, List.of()));
    }

    @Override
    public BaselineHover hover(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return new BaselineHover("No symbol information.");
        }
        return editorialDocument(context, provider, documentUri, text)
                .flatMap(document -> {
                    final int offset =
                            new DocumentPositionMapper(document.text())
                                    .byteOffsetOf(line, character);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    return languageService
                            .orElseThrow()
                            .hover(request, document.editorialContext(), offset);
                })
                .map(symbol -> new BaselineHover(formatHoverMarkdown(symbol)))
                .orElseGet(() -> new BaselineHover("No symbol information."));
    }

    @Override
    public BaselineDefinition definition(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return BaselineDefinition.empty();
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final int offset =
                            new DocumentPositionMapper(document.text())
                                    .byteOffsetOf(line, character);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    final List<FrontendDefinitionLocation> locations =
                            languageService
                                    .orElseThrow()
                                    .definition(request, document.editorialContext(), offset);
                    return new BaselineDefinition(
                            mapDefinitionLocations(
                                    locations.stream()
                                            .filter(location ->
                                                    location.source() == null
                                                            || !location.source().readOnly())
                                            .toList(),
                                    request.documentPath(),
                                    document.text()));
                })
                .orElseGet(BaselineDefinition::empty);
    }

    @Override
    public BaselineReferences references(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character,
            final boolean includeDeclaration) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return BaselineReferences.empty();
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final int offset =
                            new DocumentPositionMapper(document.text())
                                    .byteOffsetOf(line, character);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    final LinkedHashMap<String, FrontendDefinitionLocation> merged =
                            new LinkedHashMap<>();
                    for (final FrontendDefinitionLocation location :
                            languageService
                                    .orElseThrow()
                                    .references(request, document.editorialContext(), offset)) {
                        merged.putIfAbsent(frontendLocationKey(location), location);
                    }
                    if (includeDeclaration) {
                        for (final FrontendDefinitionLocation location :
                                languageService
                                        .orElseThrow()
                                        .definition(request, document.editorialContext(), offset)) {
                            merged.putIfAbsent(frontendLocationKey(location), location);
                        }
                    }
                    return new BaselineReferences(
                            mapDefinitionLocations(
                                    List.copyOf(merged.values()),
                                    request.documentPath(),
                                    document.text()));
                })
                .orElseGet(BaselineReferences::empty);
    }

    @Override
    public BaselineDocumentSymbols documentSymbols(
            final LspProjectContext context, final String documentUri, final String text) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return BaselineDocumentSymbols.empty();
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    return new BaselineDocumentSymbols(
                            mapDocumentSymbols(
                                    languageService
                                            .orElseThrow()
                                            .documentSymbols(request, document.editorialContext()),
                                    document.text()));
                })
                .orElseGet(BaselineDocumentSymbols::empty);
    }

    @Override
    public BaselineWorkspaceSymbols workspaceSymbols(
            final LspProjectContext context, final String query) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return BaselineWorkspaceSymbols.empty();
        }
        final var pipelineContext = pipelineContext(context, provider, Map.of());
        BuilderPipelineService.INSTANCE.analyze(pipelineContext, LogAggregator.empty());
        if (pipelineContext.assetSurface == null) {
            return BaselineWorkspaceSymbols.empty();
        }
        final FrontendPhaseContext frontendPhaseContext =
                new FrontendPhaseContext(
                        pipelineContext.resolvedWorkspace.graph().projectTable(),
                        pipelineContext.fileTable,
                        pipelineContext.resolvedWorkspace.stack(),
                        pipelineContext.resolvedWorkspace.stdlib(),
                        pipelineContext.resolvedWorkspace.target(),
                        HostAdmissionContext.permissiveDefault(),
                        pipelineContext.assetSurface);
        return languageService
                .orElseThrow()
                .prepareEditorialContext(frontendPhaseContext)
                .map(editorialContext ->
                        new BaselineWorkspaceSymbols(
                                mapWorkspaceSymbols(
                                        languageService
                                                .orElseThrow()
                                                .workspaceSymbols(
                                                        new FrontendWorkspaceRequest(
                                                                context.projectRoot(), query),
                                                        editorialContext))))
                .orElseGet(BaselineWorkspaceSymbols::empty);
    }

    /** Positions belong to this exact captured text and never to a later file read. */
    public record ExactSymbol(
            String name,
            FrontendSymbolKind kind,
            String detail,
            String container,
            Path path,
            String text,
            DocumentPosition start,
            DocumentPosition end,
            List<ExactSymbol> children) {}

    public record CatalogMember(
            FrontendBundledSources.Family family,
            List<String> module,
            String member,
            String id,
            String displayPath) {}

    public record CatalogSymbol(
            ExactSymbol symbol,
            String qualifiedName,
            String markdown,
            CatalogMember member,
            boolean publicApi) {}

    public record DocumentationCatalog(List<CatalogSymbol> symbols, boolean partial) {
        public DocumentationCatalog {
            symbols = List.copyOf(symbols);
        }
    }

    /**
     * Builds all references from one compiler snapshot, including installed sources not imported by
     * the project.
     */
    public Optional<DocumentationCatalog> documentationSymbols(
            LspProjectContext context,
            List<CatalogMember> members,
            Locale locale,
            int stdlib,
            Runnable check) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) return Optional.empty();
        check.run();
        final var pipeline = pipelineContext(context, provider, Map.of());
        BuilderPipelineService.INSTANCE.analyze(pipeline, LogAggregator.empty());
        check.run();
        if (pipeline.assetSurface == null) return Optional.empty();
        final var phase = phaseContext(pipeline);
        final var editorial = language.orElseThrow().prepareEditorialContext(phase);
        if (editorial.isEmpty()) return Optional.empty();
        final var layout =
                p.studio.api.project.ProjectDependencyRoots.layoutForProject(context.projectRoot());
        final var resources =
                provider.authoringResources(
                        context.projectRoot(), layout.dependencies(), stdlib, layout.sourceRoots());
        final var result = new ArrayList<CatalogSymbol>();
        final var dependencies = new HashSet<Path>();
        for (final var id : pipeline.resolvedWorkspace.graph().projectTable().identifiers()) {
            if (!id.equals(pipeline.resolvedWorkspace.mainProjectId()))
                dependencies.add(
                        pipeline.resolvedWorkspace.graph().projectDescriptor(id).getRootPath());
        }
        final var files = new HashMap<Path, Optional<SymbolFile>>();
        final var contexts = new HashMap<Path, Optional<FrontendEditorialContext>>();
        final var publicOffsets = new HashMap<Path, Set<Integer>>();
        boolean partial = false;
        for (final var symbol :
                language.orElseThrow()
                        .workspaceSymbols(
                                new FrontendWorkspaceRequest(context.projectRoot(), ""),
                                editorial.orElseThrow())) {
            check.run();
            final var path = symbol.path();
            if (!path.startsWith(context.projectRoot())
                    || dependencies.stream().anyMatch(path::startsWith)) continue;
            final var file =
                    files.computeIfAbsent(
                            path, ignored -> symbolFile(pipeline, path, Integer.MAX_VALUE, check));
            if (file.isEmpty()) {
                partial = true;
                continue;
            }
            final var captured = file.orElseThrow();
            final var range =
                    exactEditRange(captured.positions(), symbol.startOffset(), symbol.endOffset());
            if (range.isEmpty()) {
                partial = true;
                continue;
            }
            final var exact =
                    new ExactSymbol(
                            symbol.name(),
                            symbol.kind(),
                            symbol.detail(),
                            symbol.containerName(),
                            path,
                            captured.text(),
                            range.orElseThrow().start(),
                            range.orElseThrow().end(),
                            List.of());
            final var documentContext =
                    contexts.computeIfAbsent(
                            path,
                            ignored -> {
                                final var fileId = findFileId(pipeline, path);
                                return fileId == null
                                        ? Optional.empty()
                                        : language.orElseThrow()
                                                .prepareEditorialContext(phase, fileId);
                            });
            final var request =
                    new FrontendDocumentRequest(context.projectRoot(), path, captured.text());
            final var hover =
                    documentContext.flatMap(value ->
                            language.orElseThrow().hover(request, value, symbol.startOffset()));
            final var exposed =
                    publicOffsets.computeIfAbsent(
                            path,
                            ignored ->
                                    documentContext
                                            .map(value ->
                                                    language.orElseThrow()
                                                            .publicDocumentationOffsets(
                                                                    request, value))
                                            .orElseGet(Set::of));
            final var qualified =
                    symbol.containerName().isBlank()
                            ? symbol.name()
                            : symbol.containerName() + "." + symbol.name();
            result.add(
                    new CatalogSymbol(
                            exact,
                            qualified,
                            catalogMarkdown(hover, resources, locale),
                            null,
                            exposed.contains(symbol.startOffset())));
        }
        for (final var member : members) {
            check.run();
            try {
                final var bundled =
                        language.orElseThrow()
                                .bundledDocument(
                                        phase,
                                        member.family(),
                                        member.module(),
                                        member.member(),
                                        DiagnosticSink.empty());
                if (bundled.isEmpty()) {
                    partial = true;
                    continue;
                }
                final var source = bundled.orElseThrow().source();
                final var memberSymbols = new ArrayList<CatalogSymbol>();
                final var request =
                        new FrontendDocumentRequest(
                                context.projectRoot(), source.path(), source.text());
                final var exposed =
                        language.orElseThrow()
                                .publicDocumentationOffsets(request, source.context());
                for (final var symbol : sourceDocumentSymbols(context, source, check)) {
                    catalogChildren(
                            memberSymbols,
                            symbol,
                            "",
                            member,
                            context,
                            source,
                            language.orElseThrow(),
                            resources,
                            locale,
                            exposed,
                            check);
                }
                result.addAll(memberSymbols);
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException unavailable) {
                check.run();
                partial = true;
            }
        }
        check.run();
        return Optional.of(new DocumentationCatalog(result, partial));
    }

    private void catalogChildren(
            List<CatalogSymbol> result,
            ExactSymbol symbol,
            String prefix,
            CatalogMember member,
            LspProjectContext context,
            FrontendSourceDocument source,
            FrontendLanguageService language,
            Optional<p.studio.compiler.services.FrontendAuthoringResources> resources,
            Locale locale,
            Set<Integer> exposed,
            Runnable check) {
        check.run();
        final var qualified = prefix.isBlank() ? symbol.name() : prefix + "." + symbol.name();
        final var mapper = new DocumentPositionMapper(source.text());
        final int offset = mapper.byteOffsetOf(symbol.start().line(), symbol.start().character());
        final var hover =
                language.hover(
                        new FrontendDocumentRequest(
                                context.projectRoot(), source.path(), source.text()),
                        source.context(),
                        offset);
        result.add(
                new CatalogSymbol(
                        symbol,
                        qualified,
                        catalogMarkdown(hover, resources, locale),
                        member,
                        exposed.contains(offset)));
        for (final var child : symbol.children())
            catalogChildren(
                    result, child, qualified, member, context, source, language, resources, locale,
                    exposed, check);
    }

    private String catalogMarkdown(
            Optional<FrontendHover> hover,
            Optional<p.studio.compiler.services.FrontendAuthoringResources> resources,
            Locale locale) {
        if (hover.isEmpty() || hover.orElseThrow().documentation().isBlank()) return "";
        var symbol = hover.orElseThrow();
        if (symbol.documentationResource() != null && resources.isPresent()) {
            final var translated =
                    resources
                            .orElseThrow()
                            .resolve(
                                    symbol.documentationResource(),
                                    locale,
                                    symbol.documentation().text());
            symbol =
                    new FrontendHover(
                            symbol.displayName(),
                            symbol.kind(),
                            symbol.detail(),
                            symbol.origin(),
                            symbol.signatures(),
                            p.studio.compiler.services.FrontendDocumentation.markdown(translated),
                            symbol.documentationResource());
        }
        return formatHoverMarkdown(symbol);
    }

    /** Parses a single admitted file without depending on the project's asset analysis. */
    public List<ExactSymbol> standaloneSymbols(
            LspProjectContext context, Path path, String text, Runnable check) {
        final var language = frontendProvider(context).languageService();
        if (language.isEmpty()) return List.of();
        check.run();
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        return exactDocumentSymbolNodes(
                language.orElseThrow().documentSymbols(request),
                path,
                text,
                "",
                new DocumentPositionMapper(text, check),
                check);
    }

    public Optional<List<ExactSymbol>> editorDocumentSymbols(
            LspProjectContext context, Path path, String text, Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        checkCancelled.run();
        return editorialDocument(context, provider, path.toUri().toString(), text)
                .map(document ->
                        exactDocumentSymbols(
                                context, path, text, document.editorialContext(), checkCancelled));
    }

    public List<ExactSymbol> sourceDocumentSymbols(
            LspProjectContext context, FrontendSourceDocument source, Runnable checkCancelled) {
        return exactDocumentSymbols(
                context, source.path(), source.text(), source.context(), checkCancelled);
    }

    private List<ExactSymbol> exactDocumentSymbols(
            LspProjectContext context,
            Path path,
            String text,
            FrontendEditorialContext editorial,
            Runnable checkCancelled) {
        final var language = frontendProvider(context).languageService();
        if (language.isEmpty()) return List.of();
        checkCancelled.run();
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        final var symbols = language.orElseThrow().documentSymbols(request, editorial);
        return exactDocumentSymbolNodes(
                symbols,
                path,
                text,
                "",
                new DocumentPositionMapper(text, checkCancelled),
                checkCancelled);
    }

    private static List<ExactSymbol> exactDocumentSymbolNodes(
            List<FrontendDocumentSymbol> symbols,
            Path path,
            String text,
            String container,
            DocumentPositionMapper mapper,
            Runnable checkCancelled) {
        final var result = new ArrayList<ExactSymbol>();
        for (final var symbol : symbols) {
            checkCancelled.run();
            final var range =
                    exactEditRange(mapper, symbol.selectionStart(), symbol.selectionEnd());
            if (range.isEmpty()
                    || symbol.selectionStart() < symbol.rangeStart()
                    || symbol.selectionEnd() > symbol.rangeEnd()
                    || exactEditRange(mapper, symbol.rangeStart(), symbol.rangeEnd()).isEmpty())
                continue;
            final var selection = range.orElseThrow();
            result.add(
                    new ExactSymbol(
                            symbol.name(),
                            symbol.kind(),
                            symbol.detail(),
                            container,
                            path,
                            text,
                            selection.start(),
                            selection.end(),
                            exactDocumentSymbolNodes(
                                    symbol.children(),
                                    path,
                                    text,
                                    symbol.name(),
                                    mapper,
                                    checkCancelled)));
        }
        return List.copyOf(result);
    }

    public Optional<List<ExactSymbol>> editorWorkspaceSymbols(
            LspProjectContext context, String query, Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) return Optional.empty();
        checkCancelled.run();
        final var pipeline = pipelineContext(context, provider, Map.of());
        BuilderPipelineService.INSTANCE.analyze(pipeline, LogAggregator.empty());
        checkCancelled.run();
        if (pipeline.assetSurface == null) return Optional.empty();
        return language.orElseThrow()
                .prepareEditorialContext(phaseContext(pipeline))
                .map(editorial -> {
                    final var request = new FrontendWorkspaceRequest(context.projectRoot(), query);
                    final var symbols = language.orElseThrow().workspaceSymbols(request, editorial);
                    final var mapped = new ArrayList<ExactSymbol>();
                    final var files = new HashMap<Path, Optional<SymbolFile>>();
                    final var workspace = pipeline.resolvedWorkspace;
                    final var dependencyRoots = new HashSet<Path>();
                    for (final var id : workspace.graph().projectTable().identifiers()) {
                        if (!id.equals(workspace.mainProjectId())) {
                            dependencyRoots.add(
                                    workspace.graph().projectDescriptor(id).getRootPath());
                        }
                    }
                    final var root = context.projectRoot();
                    int remainingBytes = 32 * 1024 * 1024;
                    for (final var symbol : symbols) {
                        checkCancelled.run();
                        if (mapped.size() >= 512) break;
                        final var path = symbol.path();
                        if (!path.startsWith(root)
                                || dependencyRoots.stream().anyMatch(path::startsWith)) continue;
                        var file = files.get(path);
                        if (file == null) {
                            file =
                                    symbolFile(
                                            pipeline,
                                            path,
                                            Math.min(remainingBytes, 4 * 1024 * 1024),
                                            checkCancelled);
                            files.put(path, file);
                            if (file.isPresent()) remainingBytes -= file.orElseThrow().bytes();
                        }
                        if (file.isEmpty()) continue;
                        final var captured = file.orElseThrow();
                        exactEditRange(
                                        captured.positions(),
                                        symbol.startOffset(),
                                        symbol.endOffset())
                                .ifPresent(range ->
                                        mapped.add(
                                                new ExactSymbol(
                                                        symbol.name(),
                                                        symbol.kind(),
                                                        symbol.detail(),
                                                        symbol.containerName(),
                                                        path,
                                                        captured.text(),
                                                        range.start(),
                                                        range.end(),
                                                        List.of())));
                    }
                    return List.copyOf(mapped);
                });
    }

    private record SymbolFile(String text, DocumentPositionMapper positions, int bytes) {}

    private Optional<SymbolFile> symbolFile(
            BuilderPipelineContext pipeline, Path path, int maxBytes, Runnable checkCancelled) {
        final var id = findFileId(pipeline, path);
        if (id == null) return Optional.empty();
        final var file = pipeline.fileTable.get(id);
        if (!file.getProjectId().equals(pipeline.resolvedWorkspace.mainProjectId())
                || file.mixedRevisions()
                || file.getRelativePath().startsWith(Path.of("@stdlib"))
                || file.getRelativePath().startsWith(Path.of("@generated")))
            return Optional.empty();
        try {
            final var captured = file.observation(maxBytes);
            if (captured.isEmpty()) return Optional.empty();
            final var bytes = captured.orElseThrow().bytes();
            final var text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .decode(java.nio.ByteBuffer.wrap(bytes))
                            .toString();
            return Optional.of(
                    new SymbolFile(
                            text, new DocumentPositionMapper(text, checkCancelled), bytes.length));
        } catch (IllegalStateException | java.nio.charset.CharacterCodingException unavailable) {
            return Optional.empty();
        }
    }

    @Override
    public BaselinePrepareRename prepareRename(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        return prepareRename(context, documentUri, text, line, character, false, () -> {});
    }

    /** Studio requires a complete semantic graph before exposing editor rename. */
    public BaselinePrepareRename editorPrepareRename(
            LspProjectContext context,
            Path path,
            String text,
            int line,
            int character,
            Runnable checkCancelled) {
        return prepareRename(
                context, path.toUri().toString(), text, line, character, true, checkCancelled);
    }

    private BaselinePrepareRename prepareRename(
            LspProjectContext context,
            String documentUri,
            String text,
            int line,
            int character,
            boolean requireComplete,
            Runnable checkCancelled) {
        checkCancelled.run();
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) return BaselinePrepareRename.none();
        final Path path = normalizeDocumentPath(documentUri);
        return editorialDocument(context, provider, documentUri, text)
                .flatMap(document -> {
                    checkCancelled.run();
                    if (requireComplete
                            && document.analysis().diagnostics().stream()
                                    .anyMatch(BuildingIssue::isError)) {
                        return Optional.empty();
                    }
                    final var mapper = new DocumentPositionMapper(document.text(), checkCancelled);
                    if (!mapper.contains(line, character)) return Optional.empty();
                    final var request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(), path, document.text());
                    return language.orElseThrow()
                            .prepareRename(
                                    request,
                                    document.editorialContext(),
                                    mapper.byteOffsetOf(line, character))
                            .filter(location ->
                                    path.equals(location.path().toAbsolutePath().normalize()))
                            .flatMap(location ->
                                    exactEditRange(
                                                    mapper,
                                                    location.startOffset(),
                                                    location.endOffset())
                                            .filter(EditRange::nonempty))
                            .map(range ->
                                    new BaselineDefinitionLocation(
                                            path.toUri().toString(),
                                            range.start().line(),
                                            range.start().character(),
                                            range.end().line(),
                                            range.end().character()));
                })
                .map(BaselinePrepareRename::of)
                .orElseGet(BaselinePrepareRename::none);
    }

    private record EditRange(DocumentPosition start, DocumentPosition end) {
        boolean nonempty() {
            return !start.equals(end);
        }
    }

    /** Manifest and dependency topology observed by the same pipeline as the editor action. */
    public record EditorProjectInput(
            Path root, String manifestSha256, List<Integer> dependencies) {}

    /** Exact compiler inputs shared by Studio's delayed editor transactions. */
    public record EditorInputs(
            int mainProjectId,
            int stdlib,
            String target,
            ScenePlayComposition composition,
            List<EditorProjectInput> projects,
            List<ConsumedSources.Source> sources) {}

    public record ObservedRename(BaselineRename rename, EditorInputs inputs) {
        private static ObservedRename withoutInputs(BaselineRename result) {
            return new ObservedRename(result, null);
        }
    }

    @Override
    public BaselineRename rename(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character,
            final String newName) {
        return renameObserved(context, documentUri, text, line, character, newName, false, () -> {})
                .rename();
    }

    public ObservedRename editorRename(
            final LspProjectContext context,
            final Path path,
            final String text,
            final int line,
            final int character,
            final String newName,
            Runnable checkCancelled) {
        return renameObserved(
                context,
                path.toUri().toString(),
                text,
                line,
                character,
                newName,
                true,
                checkCancelled);
    }

    /** Resolves resource usages through the configured frontend, without a cursor symbol. */
    public ObservedRename editorAssetRelocation(
            LspProjectContext context, int assetId, String newAddress, Runnable cancelled) {
        var provider = frontendProvider(context);
        var language = provider.languageService();
        if (language.isEmpty()) return ObservedRename.withoutInputs(BaselineRename.unsupported());
        boolean foundSource = false;
        try {
            for (String sourceRoot : provider.specification().getSourceRoots()) {
                var root = context.projectRoot().resolve(sourceRoot);
                if (!Files.isDirectory(root)) continue;
                try (var paths = Files.walk(root)) {
                    for (var path : paths.filter(Files::isRegularFile).sorted().toList()) {
                        cancelled.run();
                        String name = path.getFileName().toString();
                        int dot = name.lastIndexOf('.');
                        if (dot < 0
                                || !provider.specification()
                                        .getAllowedExtensions()
                                        .contains(name.substring(dot + 1))) continue;
                        foundSource = true;
                        String text =
                                workspaceOverlays.containsKey(path)
                                        ? workspaceOverlays.get(path)
                                        : Files.readString(path);
                        var document =
                                editorialDocument(context, provider, path.toUri().toString(), text);
                        if (document.isEmpty()) continue;
                        var exact = document.orElseThrow();
                        if (exact.analysis().diagnostics().stream()
                                .anyMatch(BuildingIssue::isError))
                            return ObservedRename.withoutInputs(
                                    BaselineRename.refused(
                                            "Fix analysis errors before moving the bank"));
                        var result =
                                language.orElseThrow()
                                        .relocateAsset(
                                                new FrontendDocumentRequest(
                                                        context.projectRoot(), path, exact.text()),
                                                exact.editorialContext(),
                                                assetId,
                                                newAddress);
                        if (!result.supported()) continue;
                        if (!result.valid())
                            return ObservedRename.withoutInputs(
                                    BaselineRename.refused(result.message()));
                        var edits = mapRenameEdits(result.edits(), exact.pipeline(), cancelled);
                        if (edits.size() != result.edits().size())
                            return ObservedRename.withoutInputs(
                                    BaselineRename.refused(
                                            "Asset references have no exact editable ranges"));
                        var inputs = editorInputs(exact.pipeline(), cancelled);
                        if (inputs.isEmpty())
                            return ObservedRename.withoutInputs(
                                    BaselineRename.refused(
                                            "Resource inputs could not be captured"));
                        return new ObservedRename(
                                BaselineRename.applied(edits), inputs.orElseThrow());
                    }
                }
            }
            return ObservedRename.withoutInputs(
                    foundSource ? BaselineRename.unsupported() : BaselineRename.applied(List.of()));
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** Analyzes the proposed text using an isolated set of overlays. */
    public boolean editorRenameResultValid(
            LspProjectContext context, Map<Path, String> replacements, Runnable checkCancelled) {
        checkCancelled.run();
        final var trial = analyzeProject(context, replacements);
        checkCancelled.run();
        return trial.resolvedWorkspace() != null
                && trial.diagnostics().stream().noneMatch(BuildingIssue::isError);
    }

    private ObservedRename renameObserved(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character,
            final String newName,
            boolean captureInputs,
            Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) {
            return ObservedRename.withoutInputs(BaselineRename.unsupported());
        }
        checkCancelled.run();
        final var document = editorialDocument(context, provider, documentUri, text);
        checkCancelled.run();
        if (document.isEmpty())
            return ObservedRename.withoutInputs(BaselineRename.refused("No renameable symbol"));
        final var exact = document.orElseThrow();
        if (captureInputs
                && exact.analysis().diagnostics().stream().anyMatch(BuildingIssue::isError)) {
            return ObservedRename.withoutInputs(
                    BaselineRename.refused("Fix project analysis errors before renaming"));
        }
        final var mapper = new DocumentPositionMapper(exact.text(), checkCancelled);
        if (!mapper.contains(line, character)) {
            return ObservedRename.withoutInputs(
                    BaselineRename.refused("The editor position is unavailable"));
        }
        final var request =
                new FrontendDocumentRequest(
                        context.projectRoot(), normalizeDocumentPath(documentUri), exact.text());
        final var result =
                language.orElseThrow()
                        .rename(
                                request,
                                exact.editorialContext(),
                                mapper.byteOffsetOf(line, character),
                                newName);
        checkCancelled.run();
        if (!result.applied())
            return ObservedRename.withoutInputs(
                    result.status() == FrontendRenameResult.Status.UNSUPPORTED
                            ? BaselineRename.unsupported()
                            : BaselineRename.refused(result.message()));

        final var pipeline = exact.pipeline();
        final var mapped = mapRenameEdits(result.edits(), pipeline, checkCancelled);
        if (mapped.isEmpty()) {
            return ObservedRename.withoutInputs(
                    BaselineRename.refused("A rename target has no exact source range"));
        }
        final var rename = BaselineRename.applied(mapped);
        if (!captureInputs) return ObservedRename.withoutInputs(rename);

        return editorInputs(pipeline, checkCancelled)
                .map(inputs -> new ObservedRename(rename, inputs))
                .orElseGet(() ->
                        ObservedRename.withoutInputs(
                                BaselineRename.refused(
                                        "The complete rename inputs could not be captured")));
    }

    private Optional<EditorInputs> editorInputs(
            BuilderPipelineContext pipeline, Runnable checkCancelled) {
        final List<ConsumedSources.Source> captured;
        try {
            captured =
                    ConsumedSources.capture(
                            pipeline.fileTable, 4 * 1024 * 1024, 4096, 32L * 1024 * 1024);
        } catch (IllegalStateException unavailable) {
            return Optional.empty();
        }
        checkCancelled.run();
        final var workspace = pipeline.resolvedWorkspace;
        final var graph = workspace.graph();
        final var projects = new ArrayList<EditorProjectInput>();
        for (final var id : graph.projectTable().identifiers()) {
            final var project = graph.projectDescriptor(id);
            projects.add(
                    new EditorProjectInput(
                            project.getRootPath(),
                            project.getManifestSha256(),
                            graph.dependencies(id).stream()
                                    .map(p.studio.compiler.source.identifiers.ProjectId::getIndex)
                                    .toList()));
        }
        return Optional.of(
                new EditorInputs(
                        workspace.mainProjectId().getIndex(),
                        workspace.stdlib(),
                        workspace.target().name(),
                        scenePlay,
                        List.copyOf(projects),
                        captured));
    }

    public record ExactRange(DocumentPosition start, DocumentPosition end) {
        static ExactRange from(EditRange range) {
            return new ExactRange(range.start(), range.end());
        }
    }

    public record ExactLink(ExactRange range, DefinitionTarget target) {}

    public record ExactStructure(List<ExactRange> folds, List<ExactLink> links) {}

    public ExactStructure editorStructure(
            LspProjectContext context, Path path, String text, Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        final var language = provider.languageService();
        if (language.isEmpty()) return new ExactStructure(List.of(), List.of());
        final var service = language.orElseThrow();
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        final var mapper = new DocumentPositionMapper(text, checkCancelled);
        final var folds = exactFolds(service, request, mapper, checkCancelled);
        if (!service.documentLinksSupported()) return new ExactStructure(folds, List.of());
        final var links =
                editorialDocument(context, provider, path.toUri().toString(), text)
                        .map(document ->
                                exactLinks(
                                        service,
                                        request,
                                        document.editorialContext(),
                                        mapper,
                                        checkCancelled))
                        .orElseGet(List::of);
        return new ExactStructure(folds, links);
    }

    public ExactStructure sourceStructure(
            LspProjectContext context, FrontendSourceDocument source, Runnable checkCancelled) {
        final var language = frontendProvider(context).languageService();
        if (language.isEmpty()) return new ExactStructure(List.of(), List.of());
        final var service = language.orElseThrow();
        final var request =
                new FrontendDocumentRequest(context.projectRoot(), source.path(), source.text());
        final var mapper = new DocumentPositionMapper(source.text(), checkCancelled);
        return new ExactStructure(
                exactFolds(service, request, mapper, checkCancelled),
                exactLinks(service, request, source.context(), mapper, checkCancelled));
    }

    private static List<ExactRange> exactFolds(
            FrontendLanguageService service,
            FrontendDocumentRequest request,
            DocumentPositionMapper mapper,
            Runnable checkCancelled) {
        if (!service.foldingRangesSupported()) return List.of();
        final var folds = new LinkedHashSet<ExactRange>();
        for (final var fold : service.foldingRanges(request, null)) {
            checkCancelled.run();
            exactEditRange(mapper, fold.startOffset(), fold.endOffset())
                    .filter(range -> range.end().line() > range.start().line())
                    .map(ExactRange::from)
                    .ifPresent(folds::add);
        }
        return List.copyOf(folds);
    }

    private static List<ExactLink> exactLinks(
            FrontendLanguageService service,
            FrontendDocumentRequest request,
            FrontendEditorialContext editorial,
            DocumentPositionMapper mapper,
            Runnable checkCancelled) {
        if (!service.documentLinksSupported()
                || !(editorial.sourceFiles()
                        instanceof p.studio.compiler.source.tables.FileTableReader files)) {
            return List.of();
        }
        final var authored = service.documentLinks(request, editorial);
        if (authored.isEmpty()) return List.of();
        final var captured = new HashMap<Path, Optional<DefinitionTarget>>();
        final var handles = new HashMap<Path, SourceHandle>();
        for (final var id : files.identifiers()) {
            checkCancelled.run();
            final var handle = files.get(id);
            if (handle != null) handles.putIfAbsent(handle.getCanonPath(), handle);
        }
        final var result = new LinkedHashSet<ExactLink>();
        for (final var link : authored) {
            checkCancelled.run();
            final var span =
                    exactEditRange(mapper, link.startOffset(), link.endOffset())
                            .filter(EditRange::nonempty);
            final var target =
                    captured.computeIfAbsent(
                            link.path(),
                            path -> {
                                final var handle = handles.get(path);
                                if (handle == null || handle.mixedRevisions())
                                    return Optional.empty();
                                final var text = handle.observedText();
                                if (text.isEmpty()) return Optional.empty();
                                final var source =
                                        service.sourceDocument(request, editorial, path)
                                                .orElse(null);
                                if (handle.mixedRevisions()
                                        || source != null
                                                && !source.text().equals(text.orElseThrow())) {
                                    return Optional.empty();
                                }
                                final var zero = new DocumentPosition(0, 0);
                                return Optional.of(
                                        new DefinitionTarget(
                                                path, text.orElseThrow(), source, zero, zero));
                            });
            if (span.isPresent() && target.isPresent()) {
                result.add(
                        new ExactLink(ExactRange.from(span.orElseThrow()), target.orElseThrow()));
            }
        }
        return List.copyOf(result);
    }

    public List<ExactRange> editorSelections(
            LspProjectContext context,
            Path path,
            String text,
            DocumentPosition caret,
            Runnable checkCancelled) {
        final var language =
                frontendProvider(context)
                        .languageService()
                        .filter(FrontendLanguageService::selectionRangesSupported);
        if (language.isEmpty()) return List.of();
        final var mapper = new DocumentPositionMapper(text, checkCancelled);
        if (!mapper.contains(caret.line(), caret.character())) return List.of();
        final int offset = mapper.byteOffsetOf(caret.line(), caret.character());
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        final var ranges = language.orElseThrow().selectionRanges(request, null, List.of(offset));
        if (ranges.size() != 1) return List.of();
        final var result = new ArrayList<ExactRange>();
        int start = offset;
        int end = offset;
        int depth = 0;
        for (var range = ranges.getFirst(); range != null; range = range.parent()) {
            checkCancelled.run();
            final var exact = exactEditRange(mapper, range.startOffset(), range.endOffset());
            if (++depth > 64
                    || exact.isEmpty()
                    || range.startOffset() > start
                    || range.endOffset() < end) return List.of();
            if (range.startOffset() != start || range.endOffset() != end)
                result.add(ExactRange.from(exact.orElseThrow()));
            start = range.startOffset();
            end = range.endOffset();
        }
        return List.copyOf(result);
    }

    public record ExactCall(FrontendCallHierarchyItem item, ExactRange range, ExactRange site) {}

    /** Exactly one of the caret or provider item selects the call-hierarchy operation. */
    public Optional<List<ExactCall>> editorCalls(
            LspProjectContext context,
            Path path,
            String text,
            DocumentPosition caret,
            FrontendCallHierarchyItem item,
            boolean incoming,
            Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        checkCancelled.run();
        return editorialDocument(context, provider, path.toUri().toString(), text)
                .map(document ->
                        exactCalls(
                                context,
                                path,
                                text,
                                document.editorialContext(),
                                caret,
                                item,
                                incoming,
                                checkCancelled));
    }

    public List<ExactCall> sourceCalls(
            LspProjectContext context,
            FrontendSourceDocument source,
            DocumentPosition caret,
            FrontendCallHierarchyItem item,
            boolean incoming,
            Runnable checkCancelled) {
        return exactCalls(
                context,
                source.path(),
                source.text(),
                source.context(),
                caret,
                item,
                incoming,
                checkCancelled);
    }

    private List<ExactCall> exactCalls(
            LspProjectContext context,
            Path path,
            String text,
            FrontendEditorialContext editorial,
            DocumentPosition caret,
            FrontendCallHierarchyItem item,
            boolean incoming,
            Runnable checkCancelled) {
        final var service = callHierarchyService(frontendProvider(context));
        if (service == null) return List.of();
        final var mapper = new DocumentPositionMapper(text, checkCancelled);
        final var request = new FrontendDocumentRequest(context.projectRoot(), path, text);
        final var result = new ArrayList<ExactCall>();
        if (item == null) {
            if (!mapper.contains(caret.line(), caret.character())) return List.of();
            for (final var prepared :
                    service.prepareCallHierarchy(
                            request,
                            editorial,
                            mapper.byteOffsetOf(caret.line(), caret.character()))) {
                checkCancelled.run();
                exactEditRange(mapper, prepared.startOffset(), prepared.endOffset())
                        .filter(EditRange::nonempty)
                        .ifPresent(range ->
                                result.add(new ExactCall(prepared, ExactRange.from(range), null)));
            }
        } else {
            if (exactEditRange(mapper, item.startOffset(), item.endOffset()).isEmpty())
                return List.of();
            final var calls =
                    incoming
                            ? service.incomingCalls(request, editorial, item)
                            : service.outgoingCalls(request, editorial, item);
            for (final var call : calls) {
                checkCancelled.run();
                final var span =
                        exactEditRange(mapper, call.item().startOffset(), call.item().endOffset())
                                .filter(EditRange::nonempty);
                final var site =
                        exactEditRange(mapper, call.startOffset(), call.endOffset())
                                .filter(EditRange::nonempty);
                if (span.isPresent() && site.isPresent()) {
                    result.add(
                            new ExactCall(
                                    call.item(),
                                    ExactRange.from(span.orElseThrow()),
                                    ExactRange.from(site.orElseThrow())));
                }
            }
        }
        return List.copyOf(result);
    }

    @Override
    public BaselineDocumentLinks documentLinks(
            final LspProjectContext context, final String documentUri, final String text) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty() || !languageService.orElseThrow().documentLinksSupported()) {
            return BaselineDocumentLinks.empty();
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    return new BaselineDocumentLinks(
                            mapDocumentLinks(
                                    languageService
                                            .orElseThrow()
                                            .documentLinks(request, document.editorialContext()),
                                    document.text()));
                })
                .orElseGet(BaselineDocumentLinks::empty);
    }

    @Override
    public List<BaselineCallHierarchyItem> prepareCallHierarchy(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        final var provider = frontendProvider(context);
        final var languageService = callHierarchyService(provider);
        if (languageService == null) {
            return List.of();
        }
        try {
            return editorialDocument(context, provider, documentUri, text)
                    .map(document -> {
                        final DocumentPositionMapper mapper =
                                new DocumentPositionMapper(document.text());
                        final int offset = mapper.byteOffsetOf(line, character);
                        return languageService
                                .prepareCallHierarchy(
                                        callRequest(context, documentUri, document.text()),
                                        document.editorialContext(),
                                        offset)
                                .stream()
                                .map(item -> toBaselineItem(item, documentUri, mapper))
                                .toList();
                    })
                    .orElseGet(List::of);
        } catch (final BuildException ignored) {
            return List.of();
        }
    }

    @Override
    public List<BaselineCallSite> incomingCalls(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final BaselineCallHierarchyItem target) {
        return directedCalls(context, documentUri, text, target, true);
    }

    @Override
    public List<BaselineCallSite> outgoingCalls(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final BaselineCallHierarchyItem target) {
        return directedCalls(context, documentUri, text, target, false);
    }

    private List<BaselineCallSite> directedCalls(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final BaselineCallHierarchyItem target,
            final boolean incoming) {
        final var provider = frontendProvider(context);
        final var languageService = callHierarchyService(provider);
        if (languageService == null || target == null) {
            return List.of();
        }
        try {
            return editorialDocument(context, provider, documentUri, text)
                    .map(document -> {
                        final DocumentPositionMapper mapper =
                                new DocumentPositionMapper(document.text());
                        final FrontendCallHierarchyItem frontendTarget =
                                new FrontendCallHierarchyItem(
                                        target.name(),
                                        target.method(),
                                        mapper.byteOffsetOf(
                                                target.startLine(), target.startCharacter()),
                                        mapper.byteOffsetOf(
                                                target.endLine(), target.endCharacter()));
                        final List<FrontendCallSite> calls =
                                incoming
                                        ? languageService.incomingCalls(
                                                callRequest(context, documentUri, document.text()),
                                                document.editorialContext(),
                                                frontendTarget)
                                        : languageService.outgoingCalls(
                                                callRequest(context, documentUri, document.text()),
                                                document.editorialContext(),
                                                frontendTarget);
                        return calls.stream()
                                .map(call ->
                                        new BaselineCallSite(
                                                toBaselineItem(call.item(), documentUri, mapper),
                                                mapper.positionOf(call.startOffset()).line(),
                                                mapper.positionOf(call.startOffset()).character(),
                                                mapper.positionOf(call.endOffset()).line(),
                                                mapper.positionOf(call.endOffset()).character()))
                                .toList();
                    })
                    .orElseGet(List::of);
        } catch (final BuildException ignored) {
            return List.of();
        }
    }

    private FrontendLanguageService callHierarchyService(FrontendProvider provider) {
        final var languageService = provider.languageService();
        if (languageService.isEmpty() || !languageService.orElseThrow().callHierarchySupported()) {
            return null;
        }
        return languageService.orElseThrow();
    }

    private FrontendDocumentRequest callRequest(
            final LspProjectContext context, final String documentUri, final String text) {
        return new FrontendDocumentRequest(
                context.projectRoot(),
                normalizeDocumentPath(documentUri),
                text == null ? "" : text);
    }

    private BaselineCallHierarchyItem toBaselineItem(
            final FrontendCallHierarchyItem item,
            final String documentUri,
            final DocumentPositionMapper mapper) {
        final DocumentPosition start = mapper.positionOf(item.startOffset());
        final DocumentPosition end = mapper.positionOf(item.endOffset());
        return new BaselineCallHierarchyItem(
                item.name(),
                item.method(),
                documentUri,
                start.line(),
                start.character(),
                end.line(),
                end.character());
    }

    /** Prepares frontend layout from caller-admitted text without creating a project analysis. */
    public Optional<FrontendDocumentLayout.Snapshot> prepareDocumentLayout(
            LspProjectContext context, String text, Runnable checkCancelled) {
        return frontendSpec(context)
                .getDocumentLayout()
                .map(layout -> layout.prepare(text, checkCancelled));
    }

    /** Formats a project editor using its effective indentation mode and width. */
    public Optional<String> formatEditorDocument(
            LspProjectContext context,
            String text,
            FrontendDocumentLayout.Indentation indentation,
            Runnable checkCancelled) {
        return prepareDocumentLayout(context, text, checkCancelled)
                .flatMap(layout -> layout.format(indentation, checkCancelled));
    }

    @Override
    public BaselineFormatting formatDocument(
            LspProjectContext context, String documentUri, String text) {
        return formatDocument(context, documentUri, text, 4, true);
    }

    @Override
    public BaselineFormatting formatDocument(
            LspProjectContext context,
            String documentUri,
            String text,
            int tabSize,
            boolean insertSpaces) {
        Objects.requireNonNull(context, "context");
        final String effectiveText = text == null ? "" : text;
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) return BaselineFormatting.empty();
        final var layout = provider.specification().getDocumentLayout();
        final String formatted;
        if (layout.isPresent()) {
            var indentation =
                    tabSize > 0
                            ? new FrontendDocumentLayout.Indentation(!insertSpaces, tabSize)
                            : new FrontendDocumentLayout.Indentation(false, 4);
            formatted =
                    layout.orElseThrow()
                            .prepare(effectiveText, () -> {})
                            .format(indentation, () -> {})
                            .orElse(effectiveText);
        } else {
            formatted =
                    languageService
                            .filter(FrontendLanguageService::formattingSupported)
                            .flatMap(language ->
                                    language.formatDocument(
                                            new FrontendDocumentRequest(
                                                    context.projectRoot(),
                                                    normalizeDocumentPath(documentUri),
                                                    effectiveText)))
                            .orElse(effectiveText);
        }
        if (formatted.equals(effectiveText)) {
            return BaselineFormatting.empty();
        }
        final DocumentPosition end =
                new DocumentPositionMapper(effectiveText)
                        .positionOf(effectiveText.getBytes(StandardCharsets.UTF_8).length);
        return new BaselineFormatting(
                List.of(new BaselineTextEdit(0, 0, end.line(), end.character(), formatted)));
    }

    @Override
    public BaselineFoldingRanges foldingRanges(
            final LspProjectContext context, final String documentUri, final String text) {
        return structureRanges(context, documentUri, text, true, List.of()).folding();
    }

    @Override
    public BaselineSelectionRanges selectionRanges(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final List<DocumentPosition> positions) {
        return structureRanges(
                        context,
                        documentUri,
                        text,
                        false,
                        positions == null ? List.of() : positions)
                .selection();
    }

    private StructureRanges structureRanges(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final boolean folding,
            final List<DocumentPosition> positions) {
        Objects.requireNonNull(context, "context");
        final var languageService = frontendProvider(context).languageService();
        if (languageService.isEmpty()) {
            return StructureRanges.empty();
        }
        final boolean supported =
                folding
                        ? languageService.orElseThrow().foldingRangesSupported()
                        : languageService.orElseThrow().selectionRangesSupported();
        if (!supported) {
            return StructureRanges.empty();
        }
        final String effectiveText = text == null ? "" : text;
        final FrontendDocumentRequest request =
                new FrontendDocumentRequest(
                        context.projectRoot(), normalizeDocumentPath(documentUri), effectiveText);
        final DocumentPositionMapper mapper = new DocumentPositionMapper(effectiveText);
        if (folding) {
            return new StructureRanges(
                    new BaselineFoldingRanges(
                            mapFoldingRanges(
                                    languageService.orElseThrow().foldingRanges(request, null),
                                    mapper)),
                    BaselineSelectionRanges.empty());
        }
        final ArrayList<Integer> offsets = new ArrayList<>();
        for (final DocumentPosition position : positions) {
            if (position == null) {
                offsets.add(0);
                continue;
            }
            offsets.add(mapper.byteOffsetOf(position.line(), position.character()));
        }
        return new StructureRanges(
                BaselineFoldingRanges.empty(),
                new BaselineSelectionRanges(
                        mapSelectionRanges(
                                languageService
                                        .orElseThrow()
                                        .selectionRanges(request, null, offsets),
                                mapper)));
    }

    private List<BaselineFoldingRange> mapFoldingRanges(
            final List<FrontendFoldingRange> ranges, final DocumentPositionMapper mapper) {
        if (ranges == null || ranges.isEmpty()) {
            return List.of();
        }
        final ArrayList<BaselineFoldingRange> mapped = new ArrayList<>();
        for (final FrontendFoldingRange range : ranges) {
            final DocumentPosition start = mapper.positionOf(range.startOffset());
            final DocumentPosition end = mapper.positionOf(range.endOffset());
            mapped.add(
                    new BaselineFoldingRange(
                            start.line(), start.character(), end.line(), end.character()));
        }
        return List.copyOf(mapped);
    }

    private List<BaselineSelectionRange> mapSelectionRanges(
            final List<FrontendSelectionRange> ranges, final DocumentPositionMapper mapper) {
        if (ranges == null || ranges.isEmpty()) {
            return List.of();
        }
        final ArrayList<BaselineSelectionRange> mapped = new ArrayList<>();
        for (final FrontendSelectionRange range : ranges) {
            mapped.add(mapSelectionRange(range, mapper));
        }
        return List.copyOf(mapped);
    }

    private BaselineSelectionRange mapSelectionRange(
            final FrontendSelectionRange range, final DocumentPositionMapper mapper) {
        if (range == null) {
            return null;
        }
        final DocumentPosition start = mapper.positionOf(range.startOffset());
        final DocumentPosition end = mapper.positionOf(range.endOffset());
        return new BaselineSelectionRange(
                start.line(),
                start.character(),
                end.line(),
                end.character(),
                mapSelectionRange(range.parent(), mapper));
    }

    private record StructureRanges(
            BaselineFoldingRanges folding, BaselineSelectionRanges selection) {
        private static StructureRanges empty() {
            return new StructureRanges(
                    BaselineFoldingRanges.empty(), BaselineSelectionRanges.empty());
        }
    }

    @Override
    public BaselineCodeActions codeActions(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final List<BaselineCodeActionDiagnostic> diagnostics) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty() || !languageService.orElseThrow().codeActionsSupported()) {
            return BaselineCodeActions.empty();
        }
        if (diagnostics == null || diagnostics.isEmpty()) {
            return BaselineCodeActions.empty();
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final Path documentPath = normalizeDocumentPath(documentUri);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(), documentPath, document.text());
                    final List<FrontendCodeAction> repairs =
                            languageService
                                    .orElseThrow()
                                    .codeActions(request, document.editorialContext());
                    return new BaselineCodeActions(
                            mapCodeActions(
                                    repairs,
                                    documentUri,
                                    documentPath,
                                    document.text(),
                                    diagnostics,
                                    () -> {}));
                })
                .orElseGet(BaselineCodeActions::empty);
    }

    public record EditorDiagnostic(
            BaselineCodeActionDiagnostic range, BaselineIssueSeverity severity, String message) {
        boolean matches(BaselineDocumentIssue issue) {
            return range.code().equals(issue.code())
                    && range.startLine() == issue.startLine()
                    && range.startCharacter() == issue.startCharacter()
                    && range.endLine() == issue.endLine()
                    && range.endCharacter() == issue.endCharacter()
                    && severity == issue.severity()
                    && Objects.equals(message, issue.message());
        }
    }

    /** A current diagnostic may legitimately have no safe text repairs. */
    public record ObservedCodeActions(
            boolean currentDiagnostic, List<BaselineCodeAction> actions, EditorInputs inputs) {}

    /** Re-resolves a published diagnostic before asking the frontend for fixes. */
    public Optional<ObservedCodeActions> editorCodeActions(
            LspProjectContext context,
            Path path,
            String text,
            EditorDiagnostic diagnostic,
            Runnable checkCancelled) {
        final var provider = frontendProvider(context);
        final var language =
                provider.languageService().filter(FrontendLanguageService::codeActionsSupported);
        if (language.isEmpty()) return Optional.empty();
        checkCancelled.run();
        final var uri = path.toUri().toString();
        return editorialDocument(context, provider, uri, text)
                .flatMap(document -> {
                    checkCancelled.run();
                    final var issues =
                            documentAnalysis(context, uri, path, text, document.analysis())
                                    .issues();
                    if (issues.stream().noneMatch(diagnostic::matches)) {
                        return Optional.of(new ObservedCodeActions(false, List.of(), null));
                    }
                    final var request =
                            new FrontendDocumentRequest(context.projectRoot(), path, text);
                    final var repairs =
                            language.orElseThrow()
                                    .codeActions(request, document.editorialContext());
                    final var mapped =
                            mapCodeActions(
                                    repairs,
                                    uri,
                                    path,
                                    text,
                                    List.of(diagnostic.range()),
                                    checkCancelled);
                    if (mapped.isEmpty())
                        return Optional.of(new ObservedCodeActions(true, List.of(), null));
                    return editorInputs(document.pipeline(), checkCancelled)
                            .map(inputs -> new ObservedCodeActions(true, mapped, inputs));
                });
    }

    @Override
    public BaselineSignatureHelp signatureHelp(
            final LspProjectContext context,
            final String documentUri,
            final String text,
            final int line,
            final int character) {
        return signatureHelp(context, documentUri, text, line, character, false);
    }

    public BaselineSignatureHelp editorSignatureHelp(
            LspProjectContext context, String documentUri, String text, int line, int character) {
        return signatureHelp(context, documentUri, text, line, character, true);
    }

    private BaselineSignatureHelp signatureHelp(
            LspProjectContext context,
            String documentUri,
            String text,
            int line,
            int character,
            boolean exactPosition) {
        Objects.requireNonNull(context, "context");
        final var provider = frontendProvider(context);
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return new BaselineSignatureHelp(List.of(), 0, 0);
        }
        return editorialDocument(context, provider, documentUri, text)
                .map(document -> {
                    final var positions = new DocumentPositionMapper(document.text());
                    if (exactPosition && !positions.contains(line, character))
                        return FrontendSignatureHelp.empty();
                    final int offset = positions.byteOffsetOf(line, character);
                    final FrontendDocumentRequest request =
                            new FrontendDocumentRequest(
                                    context.projectRoot(),
                                    normalizeDocumentPath(documentUri),
                                    document.text());
                    return languageService
                            .orElseThrow()
                            .signatureHelp(request, document.editorialContext(), offset);
                })
                .map(this::mapSignatureHelp)
                .orElseGet(() -> new BaselineSignatureHelp(List.of(), 0, 0));
    }

    @Override
    public BaselineSemanticTokens semanticTokens(
            final LspProjectContext context, final String documentUri, final String text) {
        Objects.requireNonNull(context, "context");
        final String effectiveText = text == null ? "" : text;
        final Path documentPath = normalizeDocumentPath(documentUri);
        final var provider = frontendProvider(context);
        final var frontend = provider.specification();
        final FrontendSemanticPresentationSpec presentation = frontend.getSemanticPresentation();
        final FrontendDocumentRequest request =
                new FrontendDocumentRequest(context.projectRoot(), documentPath, effectiveText);
        final List<FrontendSemanticToken> tokens =
                provider.languageService()
                        .map(languageService ->
                                semanticTokens(
                                        provider,
                                        languageService,
                                        context,
                                        documentUri,
                                        documentPath,
                                        request))
                        .orElseGet(List::of);
        final var positionMapper = new DocumentPositionMapper(effectiveText);
        final var semanticTokens = new ArrayList<BaselineSemanticToken>();

        for (final FrontendSemanticToken token : tokens) {
            final DocumentPosition start = positionMapper.positionOf(token.startOffset());
            final DocumentPosition end = positionMapper.positionOf(token.endOffset());
            final int length = Math.max(1, end.character() - start.character());
            semanticTokens.add(
                    new BaselineSemanticToken(
                            start.line(), start.character(), length, token.semanticKey()));
        }

        return new BaselineSemanticTokens(presentation.semanticKeys(), semanticTokens);
    }

    private List<FrontendSemanticToken> semanticTokens(
            final FrontendProvider provider,
            final FrontendLanguageService languageService,
            final LspProjectContext context,
            final String documentUri,
            final Path documentPath,
            final FrontendDocumentRequest request) {
        try {
            return editorialDocument(context, provider, documentUri, request.documentText())
                    .map(document ->
                            languageService.semanticTokens(
                                    new FrontendDocumentRequest(
                                            context.projectRoot(), documentPath, document.text()),
                                    document.editorialContext()))
                    .orElseGet(() -> languageService.semanticTokens(request));
        } catch (final BuildException ignored) {
            return languageService.semanticTokens(request);
        }
    }

    @Override
    public String onSave(final LspProjectContext context, final String documentUri) {
        Objects.requireNonNull(context, "context");
        return "Prometeu Studio saw save: " + documentUri;
    }

    private AnalysisSnapshot analyzeProject(
            final LspProjectContext context, final Map<Path, String> overlays) {
        final var pipelineContext = pipelineContext(context, frontendProvider(context), overlays);
        return BuilderPipelineService.INSTANCE.analyze(pipelineContext, LogAggregator.empty());
    }

    private BuilderPipelineContext pipelineContext(
            LspProjectContext context, FrontendProvider provider, Map<Path, String> overlays) {
        final var pipelineContext =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(
                                false,
                                context.projectRoot().toString(),
                                "core-v1",
                                sources(overlays)),
                        languageId ->
                                languageId.equals(provider.specification().getLanguageId())
                                        ? Optional.of(provider)
                                        : Optional.empty());
        pipelineContext.glyphBankLayoutSource = layouts;
        pipelineContext.scenePlay = scenePlay;
        pipelineContext.allowIncompleteAuthoring = true;
        return pipelineContext;
    }

    private Optional<EditorialDocument> editorialDocument(
            final LspProjectContext context,
            final FrontendProvider provider,
            final String documentUri,
            final String text) {
        final var languageService = provider.languageService();
        if (languageService.isEmpty()) {
            return Optional.empty();
        }
        final Path documentPath = normalizeDocumentPath(documentUri);
        final var pipelineContext =
                pipelineContext(
                        context, provider, text == null ? Map.of() : Map.of(documentPath, text));
        final var snapshot =
                BuilderPipelineService.INSTANCE.analyze(pipelineContext, LogAggregator.empty());
        if (pipelineContext.assetSurface == null) {
            return Optional.empty();
        }
        final FileId fileId = findFileId(pipelineContext, documentPath);
        if (fileId == null) {
            return Optional.empty();
        }
        return languageService
                .orElseThrow()
                .prepareEditorialContext(phaseContext(pipelineContext), fileId)
                .map(editorialContext ->
                        new EditorialDocument(
                                text == null ? readCurrentText(pipelineContext, fileId) : text,
                                editorialContext,
                                pipelineContext,
                                snapshot));
    }

    private static FrontendPhaseContext phaseContext(final BuilderPipelineContext pipeline) {
        return new FrontendPhaseContext(
                pipeline.resolvedWorkspace.graph().projectTable(),
                pipeline.fileTable,
                pipeline.resolvedWorkspace.stack(),
                pipeline.resolvedWorkspace.stdlib(),
                pipeline.resolvedWorkspace.target(),
                HostAdmissionContext.permissiveDefault(),
                pipeline.assetSurface);
    }

    private FileId findFileId(
            final BuilderPipelineContext pipelineContext, final Path documentPath) {
        for (int fileIndex = 0; fileIndex < pipelineContext.fileTable.size(); fileIndex += 1) {
            final FileId candidate = new FileId(fileIndex);
            final var sourceHandle = pipelineContext.fileTable.get(candidate);
            if (sourceHandle != null
                    && sourceHandle
                            .getCanonPath()
                            .toAbsolutePath()
                            .normalize()
                            .equals(documentPath)) {
                return candidate;
            }
        }
        return null;
    }

    private String readCurrentText(
            final BuilderPipelineContext pipelineContext, final FileId fileId) {
        final var sourceHandle = pipelineContext.fileTable.get(fileId);
        if (sourceHandle == null) {
            return "";
        }
        return sourceHandle.readUtf8().orElse("");
    }

    private List<BaselineDocumentIssue> mapDiagnostics(
            final AnalysisSnapshot snapshot,
            final Path documentPath,
            final String text,
            final String languageId,
            final List<Map<String, Object>> allIssues,
            final List<Map<String, Object>> visibleIssues,
            final String analysisId) {
        final ArrayList<BaselineDocumentIssue> issues = new ArrayList<>();
        int diagnosticIndex = -1;
        var visibleIds =
                visibleIssues.stream()
                        .map(i -> (String) i.get("issueId"))
                        .collect(java.util.stream.Collectors.toSet());
        for (final BuildingIssue diagnostic : snapshot.diagnostics()) {
            diagnosticIndex++;
            if (diagnostic.getFileId() == null || diagnostic.getFileId() < 0) {
                continue;
            }
            final int fileIndex = diagnostic.getFileId();
            if (fileIndex >= snapshot.fileTable().size()) {
                continue;
            }
            final var sourceHandle = snapshot.fileTable().get(new FileId(fileIndex));
            if (!sourceHandle.getCanonPath().toAbsolutePath().normalize().equals(documentPath)) {
                continue;
            }
            if (diagnostic.getStart() == null || diagnostic.getEnd() == null) continue;
            var projected = allIssues.get(diagnosticIndex);
            var origin = (Map<?, ?>) projected.get("origin");
            if (origin == null || !(origin.get("range") instanceof Map<?, ?> recordedRange))
                continue;
            var identity = (String) projected.get("issueId");
            var data =
                    p.studio.utilities.json.ImmutableJson.fields(
                            "prometeu",
                            p.studio.utilities.json.ImmutableJson.fields(
                                    "version",
                                    1,
                                    "analysisId",
                                    analysisId,
                                    "issueId",
                                    identity,
                                    "issue",
                                    visibleIds.contains(identity) ? projected : null,
                                    "limitations",
                                    visibleIds.contains(identity)
                                            ? java.util.List.of()
                                            : java.util.List.of(
                                                    p.studio.utilities.json.DiagnosticPayloads
                                                            .limitation(
                                                                    "LIMIT_EXCEEDED",
                                                                    "Issue details omitted by public budget"))));
            issues.add(toBaselineIssue(diagnostic, recordedRange, languageId, data));
        }
        return List.copyOf(issues);
    }

    private BaselineDocumentIssue toBaselineIssue(
            final BuildingIssue diagnostic,
            final Map<?, ?> recordedRange,
            final String languageId,
            final Map<String, Object> data) {
        final var start = (Map<?, ?>) recordedRange.get("start");
        final var end = (Map<?, ?>) recordedRange.get("end");
        final String code = diagnostic.getCode() == null ? "" : diagnostic.getCode().trim();
        return new BaselineDocumentIssue(
                ((Number) start.get("line")).intValue(),
                ((Number) start.get("character")).intValue(),
                ((Number) end.get("line")).intValue(),
                ((Number) end.get("character")).intValue(),
                diagnostic.isError() ? BaselineIssueSeverity.ERROR : BaselineIssueSeverity.WARNING,
                languageId,
                diagnostic.getMessage(),
                code,
                data);
    }

    private Path normalizeDocumentPath(final String documentUri) {
        return Path.of(URI.create(Objects.requireNonNull(documentUri, "documentUri")))
                .toAbsolutePath()
                .normalize();
    }

    private BaselineCompletionItem mapCompletionItem(
            final FrontendCompletionCandidate candidate,
            DocumentPositionMapper positions,
            int caretOffset) {
        return new BaselineCompletionItem(
                candidate.label(),
                mapCompletionKind(candidate.kind()),
                candidate.detail(),
                candidate.documentation().isBlank()
                        ? candidate.origin()
                        : candidate.documentation(),
                candidate
                        .replacement()
                        .flatMap(edit -> completionEdit(positions, caretOffset, edit)));
    }

    private static Optional<BaselineTextEdit> completionEdit(
            DocumentPositionMapper positions,
            int caretOffset,
            FrontendCompletionCandidate.Replacement edit) {
        final var start = positions.positionOf(edit.startOffset());
        final var end = positions.positionOf(edit.endOffset());
        if (start.line() != end.line()
                || edit.startOffset() > caretOffset
                || edit.endOffset() < caretOffset
                || positions.byteOffsetOf(start.line(), start.character()) != edit.startOffset()
                || positions.byteOffsetOf(end.line(), end.character()) != edit.endOffset()) {
            return Optional.empty();
        }
        return Optional.of(
                new BaselineTextEdit(
                        start.line(), start.character(), end.line(), end.character(), edit.text()));
    }

    /** Projects the frontend theme catalogue shared by first paint and the language view. */
    public static List<BaselineVisualTheme> visualThemes(
            FrontendSemanticPresentationSpec presentation) {
        return presentation.themes().stream()
                .map(CompilerLanguageServiceBridge::mapVisualTheme)
                .toList();
    }

    private static BaselineVisualTheme mapVisualTheme(final FrontendVisualThemeSpec theme) {
        return new BaselineVisualTheme(
                theme.themeId(),
                theme.displayName(),
                mapEditorPalette(theme.editorPalette()),
                theme.tokenStyles().stream()
                        .map(CompilerLanguageServiceBridge::mapTokenStyle)
                        .toList(),
                BaselineVisualTheme.ThemeTone.valueOf(theme.tone().name()));
    }

    private BaselineSemanticHostProjection mapSemanticHostProjection(
            final FrontendHostProjectionSpec hostProjection) {
        return new BaselineSemanticHostProjection(
                hostProjection.hostId(),
                hostProjection.tokenProjections().stream()
                        .map(this::mapSemanticHostProjectionEntry)
                        .toList());
    }

    private BaselineSemanticHostProjectionEntry mapSemanticHostProjectionEntry(
            final FrontendHostProjectionEntrySpec tokenProjection) {
        return new BaselineSemanticHostProjectionEntry(
                tokenProjection.semanticKey(),
                tokenProjection.hostTokenType(),
                tokenProjection.hostTokenModifiers(),
                tokenProjection.fallbackTokenType(),
                tokenProjection.fallbackTokenModifiers());
    }

    private static BaselineEditorPalette mapEditorPalette(final FrontendEditorPaletteSpec palette) {
        return new BaselineEditorPalette(
                palette.baseForeground(),
                palette.selectionBackground(),
                palette.activeHighlightBackground(),
                palette.lineNumberForeground(),
                palette.statusChipBackground(),
                palette.statusChipBorder(),
                palette.statusChipForeground());
    }

    private static BaselineTokenStyle mapTokenStyle(final FrontendTokenStyleSpec tokenStyle) {
        return new BaselineTokenStyle(
                tokenStyle.semanticKey(),
                tokenStyle.foreground(),
                tokenStyle.italic(),
                tokenStyle.bold(),
                tokenStyle.underline());
    }

    private BaselineSignatureHelp mapSignatureHelp(final FrontendSignatureHelp signatureHelp) {
        return new BaselineSignatureHelp(
                signatureHelp.signatures().stream()
                        .map(signature ->
                                new BaselineSignature(
                                        signature.label(),
                                        signature.parameterLabels(),
                                        signature.documentation()))
                        .toList(),
                signatureHelp.activeSignature(),
                signatureHelp.activeParameter());
    }

    private p.studio.compiler.models.FrontendSpec frontendSpec(final LspProjectContext context) {
        return frontendProvider(context).specification();
    }

    private FrontendProvider frontendProvider(final LspProjectContext context) {
        return frontendProviderResolver.apply(context.languageId());
    }

    private BaselineCompletionItemKind mapCompletionKind(final FrontendSymbolKind kind) {
        return switch (kind) {
            case KEYWORD -> BaselineCompletionItemKind.KEYWORD;
            case LOCAL, PARAMETER -> BaselineCompletionItemKind.VARIABLE;
            case FIELD -> BaselineCompletionItemKind.FIELD;
            case FUNCTION -> BaselineCompletionItemKind.FUNCTION;
            case METHOD -> BaselineCompletionItemKind.METHOD;
            case CONSTRUCTOR -> BaselineCompletionItemKind.CONSTRUCTOR;
            case STRUCT -> BaselineCompletionItemKind.STRUCT;
            case BUILTIN_TYPE -> BaselineCompletionItemKind.BUILTIN_TYPE;
            case SERVICE -> BaselineCompletionItemKind.SERVICE;
            case HOST -> BaselineCompletionItemKind.HOST;
            case CONTRACT -> BaselineCompletionItemKind.CONTRACT;
            case CALLBACK -> BaselineCompletionItemKind.CALLBACK;
            case ENUM -> BaselineCompletionItemKind.ENUM;
            case ERROR -> BaselineCompletionItemKind.ERROR;
            case GLOBAL -> BaselineCompletionItemKind.GLOBAL;
            case CONST -> BaselineCompletionItemKind.CONST;
            case MODULE -> BaselineCompletionItemKind.MODULE;
        };
    }

    private static String frontendLocationKey(final FrontendDefinitionLocation location) {
        return location.path() + ":" + location.startOffset() + ":" + location.endOffset();
    }

    private List<BaselineDocumentSymbol> mapDocumentSymbols(
            final List<FrontendDocumentSymbol> symbols, final String documentText) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        final DocumentPositionMapper mapper =
                new DocumentPositionMapper(documentText == null ? "" : documentText);
        final ArrayList<BaselineDocumentSymbol> mapped = new ArrayList<>();
        for (final FrontendDocumentSymbol symbol : symbols) {
            mapped.add(mapDocumentSymbol(symbol, mapper));
        }
        return List.copyOf(mapped);
    }

    private BaselineDocumentSymbol mapDocumentSymbol(
            final FrontendDocumentSymbol symbol, final DocumentPositionMapper mapper) {
        final DocumentPosition rangeStart = mapper.positionOf(symbol.rangeStart());
        final DocumentPosition rangeEnd = mapper.positionOf(symbol.rangeEnd());
        final DocumentPosition selectionStart = mapper.positionOf(symbol.selectionStart());
        final DocumentPosition selectionEnd = mapper.positionOf(symbol.selectionEnd());
        final ArrayList<BaselineDocumentSymbol> children = new ArrayList<>();
        for (final FrontendDocumentSymbol child : symbol.children()) {
            children.add(mapDocumentSymbol(child, mapper));
        }
        return new BaselineDocumentSymbol(
                symbol.name(),
                BaselineDocumentSymbolKind.valueOf(symbol.kind().name()),
                symbol.detail(),
                rangeStart.line(),
                rangeStart.character(),
                rangeEnd.line(),
                rangeEnd.character(),
                selectionStart.line(),
                selectionStart.character(),
                selectionEnd.line(),
                selectionEnd.character(),
                children);
    }

    private List<BaselineWorkspaceSymbol> mapWorkspaceSymbols(
            final List<FrontendWorkspaceSymbol> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return List.of();
        }
        final LinkedHashMap<Path, DocumentPositionMapper> mappers = new LinkedHashMap<>();
        final ArrayList<BaselineWorkspaceSymbol> mapped = new ArrayList<>();
        for (final FrontendWorkspaceSymbol symbol : symbols) {
            final DocumentPositionMapper mapper =
                    mappers.computeIfAbsent(symbol.path(), this::mapperForPath);
            if (mapper == null) {
                continue;
            }
            final DocumentPosition start = mapper.positionOf(symbol.startOffset());
            final DocumentPosition end = mapper.positionOf(symbol.endOffset());
            mapped.add(
                    new BaselineWorkspaceSymbol(
                            symbol.name(),
                            BaselineDocumentSymbolKind.valueOf(symbol.kind().name()),
                            symbol.detail(),
                            symbol.containerName(),
                            symbol.path().toUri().toString(),
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character()));
        }
        return List.copyOf(mapped);
    }

    private DocumentPositionMapper mapperForPath(final Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return null;
        }
        try {
            return new DocumentPositionMapper(Files.readString(path, StandardCharsets.UTF_8));
        } catch (final Exception ignored) {
            return null;
        }
    }

    private List<BaselineCodeAction> mapCodeActions(
            final List<FrontendCodeAction> repairs,
            final String documentUri,
            final Path documentPath,
            final String documentText,
            final List<BaselineCodeActionDiagnostic> diagnostics,
            Runnable checkCancelled) {
        if (repairs == null || repairs.isEmpty()) {
            return List.of();
        }
        final var mapper =
                new DocumentPositionMapper(
                        documentText == null ? "" : documentText, checkCancelled);
        final ArrayList<BaselineCodeAction> mapped = new ArrayList<>();
        for (final FrontendCodeAction repair : repairs) {
            checkCancelled.run();
            if (!repair.path().toAbsolutePath().normalize().equals(documentPath)) {
                continue;
            }
            final var range = exactEditRange(mapper, repair.startOffset(), repair.endOffset());
            if (range.isEmpty()) continue;
            final var start = range.orElseThrow().start();
            final var end = range.orElseThrow().end();
            final boolean matched =
                    diagnostics.stream()
                            .anyMatch(diagnostic ->
                                    repair.diagnosticCode().equals(diagnostic.code())
                                            && diagnostic.startLine() == start.line()
                                            && diagnostic.startCharacter() == start.character()
                                            && diagnostic.endLine() == end.line()
                                            && diagnostic.endCharacter() == end.character());
            if (!matched) {
                continue;
            }
            mapped.add(
                    new BaselineCodeAction(
                            repair.title(),
                            repair.diagnosticCode(),
                            documentUri,
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character(),
                            repair.newText()));
        }
        return List.copyOf(mapped);
    }

    private List<BaselineRenameEdit> mapRenameEdits(
            final List<FrontendRenameEdit> edits,
            final BuilderPipelineContext pipeline,
            Runnable checkCancelled) {
        final var mapped = new ArrayList<BaselineRenameEdit>();
        final var mappers = new HashMap<Path, DocumentPositionMapper>();
        for (final var edit : edits) {
            checkCancelled.run();
            final var path = edit.path().toAbsolutePath().normalize();
            var mapper = mappers.get(path);
            if (mapper == null) {
                final var fileId = findFileId(pipeline, path);
                if (fileId == null) return List.of();
                final var source = pipeline.fileTable.get(fileId);
                final var text = source.observedText();
                if (source.mixedRevisions() || text.isEmpty()) return List.of();
                mapper = new DocumentPositionMapper(text.orElseThrow(), checkCancelled);
                mappers.put(path, mapper);
            }
            final var range =
                    exactEditRange(mapper, edit.startOffset(), edit.endOffset())
                            .filter(EditRange::nonempty);
            if (range.isEmpty()) return List.of();
            final var start = range.orElseThrow().start();
            final var end = range.orElseThrow().end();
            mapped.add(
                    new BaselineRenameEdit(
                            path.toUri().toString(),
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character(),
                            edit.newText()));
        }
        return List.copyOf(mapped);
    }

    private static Optional<EditRange> exactEditRange(
            DocumentPositionMapper mapper, int byteStart, int byteEnd) {
        if (byteStart < 0 || byteEnd < byteStart) return Optional.empty();
        final var start = mapper.positionOf(byteStart);
        final var end = mapper.positionOf(byteEnd);
        return mapper.byteOffsetOf(start.line(), start.character()) == byteStart
                        && mapper.byteOffsetOf(end.line(), end.character()) == byteEnd
                ? Optional.of(new EditRange(start, end))
                : Optional.empty();
    }

    private List<BaselineDocumentLink> mapDocumentLinks(
            final List<FrontendDocumentLink> links, final String currentDocumentText) {
        if (links == null || links.isEmpty()) {
            return List.of();
        }
        final DocumentPositionMapper mapper =
                new DocumentPositionMapper(currentDocumentText == null ? "" : currentDocumentText);
        final ArrayList<BaselineDocumentLink> mapped = new ArrayList<>();
        for (final FrontendDocumentLink link : links) {
            final DocumentPosition start = mapper.positionOf(link.startOffset());
            final DocumentPosition end = mapper.positionOf(link.endOffset());
            mapped.add(
                    new BaselineDocumentLink(
                            link.path().toUri().toString(),
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character()));
        }
        return List.copyOf(mapped);
    }

    private List<BaselineDefinitionLocation> mapDefinitionLocations(
            final List<FrontendDefinitionLocation> locations,
            final Path currentDocumentPath,
            final String currentDocumentText) {
        if (locations == null || locations.isEmpty()) {
            return List.of();
        }
        final ArrayList<BaselineDefinitionLocation> mapped = new ArrayList<>();
        for (final FrontendDefinitionLocation location : locations) {
            // Legacy physical-only surfaces (references/symbols) do not inherit
            // external-document coverage from the enriched definition DTO.
            if (location.source() != null && !Files.isRegularFile(location.path())) continue;
            final String targetText =
                    location.source() != null
                            ? location.source().text()
                            : textForDefinitionTarget(
                                    location.path(), currentDocumentPath, currentDocumentText);
            if (targetText == null) {
                continue;
            }
            final DocumentPositionMapper mapper = new DocumentPositionMapper(targetText);
            final DocumentPosition start = mapper.positionOf(location.startOffset());
            final DocumentPosition end = mapper.positionOf(location.endOffset());
            mapped.add(
                    new BaselineDefinitionLocation(
                            location.path().toUri().toString(),
                            start.line(),
                            start.character(),
                            end.line(),
                            end.character()));
        }
        return List.copyOf(mapped);
    }

    private String textForDefinitionTarget(
            final Path path, final Path currentDocumentPath, final String currentDocumentText) {
        if (path.equals(currentDocumentPath)) {
            return currentDocumentText == null ? "" : currentDocumentText;
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (final Exception ignored) {
            return null;
        }
    }

    private String formatHoverMarkdown(final FrontendHover symbol) {
        final StringBuilder markdown = new StringBuilder();
        final List<FrontendSignature> signatures = symbol.signatures();
        if (!signatures.isEmpty()) {
            markdown.append("```pbs\n");
            if (symbol.kind() == p.studio.compiler.services.FrontendSymbolKind.CONTRACT
                    || symbol.kind() == p.studio.compiler.services.FrontendSymbolKind.STRUCT)
                markdown.append(symbol.displayName()).append('\n');
            for (int index = 0; index < signatures.size(); index += 1) {
                if (index > 0) {
                    markdown.append('\n');
                }
                markdown.append(signatures.get(index).label());
            }
            markdown.append("\n```");
        } else if (!symbol.detail().isBlank()) {
            markdown.append("```pbs\n").append(symbol.displayName());
            if (!symbol.detail().isBlank()) {
                markdown.append(" : ").append(symbol.detail());
            }
            markdown.append("\n```");
        }
        final String kindLabel = symbol.kind().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        if (markdown.length() > 0) {
            markdown.append("\n\n");
        }
        markdown.append("**").append(kindLabel).append("**");
        if (!symbol.origin().isBlank()) {
            markdown.append(" from `").append(symbol.origin()).append('`');
        }
        if (!symbol.documentation().isBlank()) {
            markdown.append("\n\n").append(symbol.documentation().text());
        }
        return markdown.toString();
    }

    private record EditorialDocument(
            String text,
            FrontendEditorialContext editorialContext,
            BuilderPipelineContext pipeline,
            AnalysisSnapshot analysis) {
        EditorialDocument(String text, FrontendEditorialContext editorialContext) {
            this(text, editorialContext, null, null);
        }
    }
}
