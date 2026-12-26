package p.studio.compiler;

import static p.studio.compiler.PbsFrontendDocumentSupport.barrelKind;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import p.studio.api.localization.ModuleResources;
import p.studio.api.localization.ModuleResources.ResourceId;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.semantics.PbsEditorialCompletionCandidate;
import p.studio.compiler.pbs.semantics.PbsEditorialResolvedSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSignature;
import p.studio.compiler.pbs.semantics.PbsEditorialSignatureHelp;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendCompletionCandidate;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendDocumentation;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendHover;
import p.studio.compiler.services.FrontendSignature;
import p.studio.compiler.services.FrontendSignatureHelp;
import p.studio.compiler.services.FrontendSymbolKind;
import p.studio.compiler.services.PbsFrontendPhaseService.BarrelDocument;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendCursorService {
    private final PbsEditorialSupportService editorialSupportService;

    PbsFrontendCursorService(PbsEditorialSupportService editorialSupportService) {
        this.editorialSupportService = editorialSupportService;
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

    public boolean completionSupported() {
        return true;
    }

    public List<String> completionTriggerCharacters() {
        return PbsFrontendCompletionProvider.COMPLETION_TRIGGERS;
    }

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
                                PbsFrontendSymbolService.toFrontendSymbolKind(candidate.kind()),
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

    public boolean signatureHelpSupported() {
        return true;
    }

    public List<String> signatureHelpTriggerCharacters() {
        return List.of("(", ",");
    }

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
        final String projectName = PbsSourceNames.project(reference.project());
        final String path = ":" + String.join("/", reference.pathSegments().asList());
        final byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        boolean replaceable = false;
        boolean quoted = false;
        String prefix = "";
        if (span.getStart() >= 0
                && span.getEnd() <= bytes.length
                && reference.pathSegments().stream().allMatch(PbsLexer::isIdentifierLexeme)) {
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
                PbsFrontendSymbolService.toFrontendSymbolKind(symbol.kind()),
                symbol.detail(),
                symbol.origin(),
                symbol.signatures().stream().map(this::toFrontendSignature).toList(),
                FrontendDocumentation.markdown(symbol.documentation()),
                documentationResource(symbol, context));
    }

    private static ResourceId documentationResource(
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
                                        .replace(File.separatorChar, '/');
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
                : new ResourceId(
                        module, symbol.documentationCode(), ModuleResources.Format.MARKDOWN);
    }

    private FrontendSignatureHelp toFrontendSignatureHelp(
            final PbsEditorialSignatureHelp signatureHelp) {
        return new FrontendSignatureHelp(
                signatureHelp.signatures().stream().map(this::toFrontendSignature).toList(),
                signatureHelp.activeSignature(),
                signatureHelp.activeParameter());
    }

    private FrontendSignature toFrontendSignature(final PbsEditorialSignature signature) {
        return new FrontendSignature(signature.label(), signature.parameterLabels(), "");
    }
}
