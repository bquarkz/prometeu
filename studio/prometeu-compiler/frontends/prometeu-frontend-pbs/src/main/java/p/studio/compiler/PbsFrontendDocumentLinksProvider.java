package p.studio.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.FrontendDeclarationStatus;
import p.studio.compiler.services.FrontendDeclarationTarget;
import p.studio.compiler.services.FrontendDeclarationTargetKind;
import p.studio.compiler.services.FrontendDocumentLinksProvider;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

final class PbsFrontendDocumentLinksProvider implements FrontendDocumentLinksProvider {
    private record Module(String project, List<String> path) {}

    @Override
    public Result resolve(FrontendHighlightSnapshot snapshot, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        var document = snapshot.document();
        if (document.sourceRole() == FrontendSourceRole.MODULE_SURFACE)
            return new Result(FrontendDeclarationStatus.NO_RESULT, List.of());
        var text = document.text();
        var file = new FileId(Integer.MAX_VALUE);
        var diagnostics = DiagnosticSink.empty();
        var tokens = PbsLexer.lex(text, file, diagnostics, Integer.MAX_VALUE, check);
        var mode =
                document.origin().equals("CORE") || document.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var parsed = PbsParser.parse(tokens, file, diagnostics, mode, check);
        var surfaces = new HashMap<Module, List<FrontendSourceDocument>>();
        var sourceOccurrences = new HashMap<java.nio.file.Path, Integer>();
        for (var source : snapshot.sources()) {
            check.run();
            sourceOccurrences.merge(source.path(), 1, Integer::sum);
            if (source.sourceRole() == FrontendSourceRole.MODULE_SURFACE
                    && admittedModuleOrigin(source)
                    && document.languageId().equals(source.languageId()))
                surfaces.computeIfAbsent(
                                new Module(source.moduleProject(), source.modulePath()),
                                ignored -> new ArrayList<>())
                        .add(source);
        }
        var errors =
                diagnostics.asCollection().stream()
                        .filter(diagnostic -> diagnostic.getSeverity().isError())
                        .map(diagnostic -> diagnostic.getSpan())
                        .filter(span -> !span.isNone())
                        .toList();
        var links = new ArrayList<Link>();
        boolean partial = diagnostics.hasErrors();
        for (var imported : parsed.imports()) {
            check.run();
            var module = imported.moduleRef();
            if (errors.stream().anyMatch(span -> overlaps(imported.span(), span))) continue;
            var matches =
                    surfaces.getOrDefault(
                            new Module(module.project(), module.pathSegments().asList()),
                            List.of());
            if (matches.size() != 1 || sourceOccurrences.get(matches.getFirst().path()) != 1) {
                partial = true;
                continue;
            }
            Span range = module.span();
            int start =
                    PbsFrontendCompletionProvider.utf16(text, Math.toIntExact(range.getStart()));
            int end = PbsFrontendCompletionProvider.utf16(text, Math.toIntExact(range.getEnd()));
            if (start < 0 || end <= start) {
                partial = true;
                continue;
            }
            var target = matches.getFirst();
            int targetOffset = target.text().startsWith("\ufeff") ? 1 : 0;
            links.add(
                    new Link(
                            start,
                            end,
                            new FrontendDeclarationTarget(
                                    target.path(),
                                    targetOffset,
                                    targetOffset,
                                    text.substring(start, end),
                                    FrontendDeclarationTargetKind.IMPORT)));
        }
        check.run();
        var status =
                partial
                        ? FrontendDeclarationStatus.PARTIAL
                        : links.isEmpty()
                                ? FrontendDeclarationStatus.NO_RESULT
                                : FrontendDeclarationStatus.FOUND;
        return new Result(status, links);
    }

    private static boolean admittedModuleOrigin(FrontendSourceDocument source) {
        if (source.moduleProject() == null) return false;
        return switch (source.moduleProject()) {
            case "core" -> source.origin().equals("CORE");
            case "sdk" -> source.origin().equals("SDK");
            default -> !source.origin().equals("CORE") && !source.origin().equals("SDK");
        };
    }

    private static boolean overlaps(Span imported, Span error) {
        return imported.getStart() <= error.getEnd() && error.getStart() < imported.getEnd();
    }
}
