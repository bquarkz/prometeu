package p.studio.compiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendHoverProvider implements FrontendHoverProvider {
    @Override
    public FrontendHoverResult hover(
            FrontendDeclarationSnapshot request, BooleanSupplier cancelled) {
        return hover(request, null, null, cancelled);
    }

    @Override
    public FrontendHoverResult hover(
            FrontendDeclarationSnapshot request,
            FrontendDocumentationContext resources,
            Locale locale,
            BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        var snapshot = request.sources();
        var document = snapshot.document();
        var text = document.text();
        int offset = request.offsetUtf16();
        if (offset < 0
                || offset > text.length()
                || offset > 0
                        && offset < text.length()
                        && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset)))
            return new FrontendHoverResult(List.of(), false, false);
        if (document.sourceRole() == FrontendSourceRole.MODULE_SURFACE)
            return resolveTargets(request, resources, locale, cancelled);
        int bytes = text.substring(0, offset).getBytes(StandardCharsets.UTF_8).length;
        var id = new FileId(Integer.MAX_VALUE);
        var tokens = PbsLexer.lex(text, id, DiagnosticSink.empty(), Integer.MAX_VALUE, check);
        var token =
                tokens.stream()
                        .filter(t ->
                                (t.kind() == PbsTokenKind.IDENTIFIER
                                                || t.kind() == PbsTokenKind.VOID)
                                        && t.start() <= bytes
                                        && bytes < t.end())
                        .findFirst()
                        .orElse(null);
        if (token == null)
            return new FrontendHoverResult(List.of(), request.contextComplete(), true);
        var mode =
                document.origin().equals("CORE") || document.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var parsed = PbsParser.parseForPresentation(tokens, id, mode, check);
        var holder = new PbsDeclarationContext[1];
        PbsHighlightImports.resolve(snapshot, parsed.file(), check, context -> holder[0] = context);
        if (holder[0] == null) return new FrontendHoverResult(List.of(), false, false);
        var context = holder[0];
        var resolved =
                new PbsEditorialSupportService()
                        .hoverResolver(
                                text,
                                parsed.file(),
                                ReadOnlyList.wrap(context.supplemental()),
                                FESurfaceContext.empty(),
                                check,
                                context.bindings())
                        .apply(token.start());
        boolean complete = request.contextComplete() && !context.incomplete();
        if (resolved.isEmpty()) return new FrontendHoverResult(List.of(), complete, true);
        var declaration = new PbsFrontendDeclarationProvider().resolve(request, cancelled);
        var targets =
                declaration.targets().stream()
                        .filter(target ->
                                target.kind() == FrontendDeclarationTargetKind.DECLARATION)
                        .toList();
        if (targets.size() > 1) return resolveTargets(request, resources, locale, cancelled);
        var symbol = resolved.orElseThrow();
        var owner = documentationOwner(request, context, id, symbol.declarationSpan());
        if (targets.size() == 1 && owner.isPresent() && !symbol.documentationCode().isBlank()) {
            var target = targets.getFirst();
            var source = owner.orElseThrow();
            var span = symbol.declarationSpan();
            int start =
                    PbsFrontendCompletionProvider.utf16(
                            source.text(), Math.toIntExact(span.getStart()));
            int end =
                    PbsFrontendCompletionProvider.utf16(
                            source.text(), Math.toIntExact(span.getEnd()));
            if (!target.sourceKey().equals(source.path())
                    || start < 0
                    || target.startUtf16() < start
                    || target.endUtf16() > end) {
                return resolveTargets(request, resources, locale, cancelled);
            }
        }
        String originalName = "";
        for (var imp : parsed.file().imports()) {
            for (var item : imp.items()) {
                if (item.alias() == null
                        || !item.alias().equals(token.lexeme())
                        || symbol.declarationSpan() == null) continue;
                var span = symbol.declarationSpan();
                boolean confirmed =
                        context.selected().getOrDefault(item.alias(), List.of()).stream()
                                .anyMatch(selected ->
                                        selected.getFileId().equals(span.getFileId())
                                                && selected.getStart() == span.getStart()
                                                && selected.getEnd() == span.getEnd());
                if (confirmed) originalName = item.name();
            }
        }
        String documentation = symbol.documentation();
        if (!symbol.documentationCode().isBlank()) {
            if (owner.isEmpty() || resources == null) {
                if (documentation.isBlank()) complete = false;
            } else {
                var source = owner.orElseThrow();
                boolean installed = source.origin().equals("CORE") || source.origin().equals("SDK");
                var resource =
                        new FrontendDocumentationResource(
                                source.path(),
                                source.moduleProject(),
                                source.modulePath(),
                                symbol.documentationCode());
                try {
                    documentation =
                            PbsDocumentationResources.find(
                                            resource,
                                            Optional.of(resources),
                                            installed ? resources.installed() : List.of(),
                                            installed
                                                    ? PbsDocumentationResources.Origin.INSTALLED
                                                    : PbsDocumentationResources.Origin
                                                            .PROJECT_OR_PUBLISHED,
                                            locale,
                                            cancelled)
                                    .orElse(documentation);
                } catch (IOException | IllegalArgumentException failure) {
                    complete = false;
                }
                check.run();
            }
        }
        var hover =
                new FrontendHover(
                        symbol.displayName(),
                        PbsFrontendSymbolService.toFrontendSymbolKind(symbol.kind()),
                        symbol.detail(),
                        symbol.origin(),
                        symbol.signatures().stream()
                                .map(s -> new FrontendSignature(s.label(), s.parameterLabels(), ""))
                                .toList(),
                        FrontendDocumentation.markdown(documentation),
                        null,
                        originalName);
        return new FrontendHoverResult(List.of(hover), complete, true);
    }

    private static Optional<FrontendSourceDocument> documentationOwner(
            FrontendDeclarationSnapshot request,
            PbsDeclarationContext context,
            FileId currentId,
            p.studio.compiler.source.Span span) {
        if (span == null || span.isNone()) return Optional.empty();
        var snapshot = request.sources();
        boolean current = currentId.equals(span.getFileId());
        var path = current ? snapshot.document().path() : context.paths().get(span.getFileId());
        if (path == null) return Optional.empty();
        var matches =
                snapshot.sources().stream().filter(source -> source.path().equals(path)).toList();
        if (matches.size() > 1 || matches.isEmpty() && !current) return Optional.empty();
        var source = current ? snapshot.document() : matches.getFirst();
        if (source.moduleProject() == null) return Optional.empty();
        if (source.origin().equals("CORE") && !source.moduleProject().equals("core")
                || source.origin().equals("SDK") && !source.moduleProject().equals("sdk"))
            return Optional.empty();
        return Optional.of(source);
    }

    private FrontendHoverResult resolveTargets(
            FrontendDeclarationSnapshot request,
            FrontendDocumentationContext resources,
            Locale locale,
            BooleanSupplier cancelled) {
        var resolution = new PbsFrontendDeclarationProvider().resolve(request, cancelled);
        var results = new java.util.ArrayList<FrontendHover>();
        boolean complete =
                request.contextComplete()
                        && resolution.status() != FrontendDeclarationStatus.PARTIAL
                        && resolution.status() != FrontendDeclarationStatus.UNAVAILABLE;
        for (var target : resolution.targets()) {
            if (target.kind() != FrontendDeclarationTargetKind.DECLARATION) continue;
            var matches =
                    request.sources().sources().stream()
                            .filter(item -> item.path().equals(target.sourceKey()))
                            .toList();
            var document = request.sources().document();
            var source =
                    matches.size() == 1
                            ? matches.getFirst()
                            : matches.isEmpty() && document.path().equals(target.sourceKey())
                                    ? document
                                    : null;
            if (source != null
                    && source.path().equals(document.path())
                    && target.startUtf16() == request.offsetUtf16()) {
                complete = false;
                continue;
            }
            if (source == null || source.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                complete = false;
                continue;
            }
            var captured =
                    new FrontendHighlightSnapshot(
                            source,
                            request.sources().sources(),
                            request.sources().contextIdentity());
            var item =
                    hover(
                            new FrontendDeclarationSnapshot(
                                    captured, target.startUtf16(), complete),
                            resources,
                            locale,
                            cancelled);
            results.addAll(item.candidates());
            if (!item.complete() || !item.available() || item.candidates().isEmpty())
                complete = false;
        }
        return new FrontendHoverResult(
                results, complete, resolution.status() != FrontendDeclarationStatus.UNAVAILABLE);
    }
}
