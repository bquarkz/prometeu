package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendSignatureHelpProvider implements FrontendSignatureHelpProvider {
    public Set<String> triggerCharacters() {
        return Set.of("(", ",");
    }

    public Set<String> retriggerCharacters() {
        return Set.of(",");
    }

    public FrontendSignatureHelpResult resolve(
            FrontendDeclarationSnapshot request,
            FrontendSignatureHelpReason reason,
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
                        && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset))
                || document.sourceRole() == FrontendSourceRole.MODULE_SURFACE)
            return new FrontendSignatureHelpResult(List.of(), OptionalInt.empty(), 0, false, false);
        var id = new FileId(Integer.MAX_VALUE);
        var tokens = PbsLexer.lex(text, id, DiagnosticSink.empty(), Integer.MAX_VALUE, check);
        var mode =
                document.origin().equals("CORE") || document.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var parsed = PbsParser.parseForPresentation(tokens, id, mode, check);
        var holder = new PbsDeclarationContext[1];
        PbsHighlightImports.captureSignatureHelp(
                snapshot, parsed.file(), check, context -> holder[0] = context);
        if (holder[0] == null)
            return new FrontendSignatureHelpResult(List.of(), OptionalInt.empty(), 0, false, false);
        var context = holder[0];
        boolean[] incomplete = {false};
        int[] range = {-1, -1};
        var result =
                new PbsEditorialSupportService()
                        .signatureHelp(
                                text,
                                parsed.file(),
                                ReadOnlyList.wrap(context.supplemental()),
                                FESurfaceContext.empty(),
                                text.substring(0, offset).getBytes(StandardCharsets.UTF_8).length,
                                check,
                                context.bindings(),
                                incomplete,
                                range);
        check.run();
        boolean missingResource =
                result.stream()
                        .flatMap(r -> r.signatures().stream())
                        .anyMatch(signature ->
                                !signature.documentationCode().isBlank()
                                        && resource(signature, context, snapshot, id).isEmpty());
        return new FrontendSignatureHelpResult(
                result.map(r ->
                                r.signatures().stream()
                                        .map(s ->
                                                new FrontendSignature(
                                                        s.label(),
                                                        s.parameterLabels(),
                                                        s.documentation(),
                                                        resource(s, context, snapshot, id),
                                                        s.compatibility()))
                                        .toList())
                        .orElse(List.of()),
                OptionalInt.empty(),
                result.map(r -> r.activeParameter()).orElse(0),
                request.contextComplete()
                        && !context.incomplete()
                        && !incomplete[0]
                        && !missingResource,
                true,
                range[0] < 0
                        ? java.util.Optional.empty()
                        : java.util.Optional.of(
                                new FrontendSignatureHelpRange(
                                        new String(
                                                        text.getBytes(StandardCharsets.UTF_8),
                                                        0,
                                                        range[0],
                                                        StandardCharsets.UTF_8)
                                                .length(),
                                        new String(
                                                        text.getBytes(StandardCharsets.UTF_8),
                                                        0,
                                                        range[1],
                                                        StandardCharsets.UTF_8)
                                                .length())));
    }

    private static java.util.Optional<FrontendDocumentationResource> resource(
            p.studio.compiler.pbs.semantics.PbsEditorialSignature signature,
            PbsDeclarationContext context,
            FrontendHighlightSnapshot snapshot,
            FileId currentId) {
        if (signature.documentationCode().isBlank() || signature.declarationSpan() == null)
            return java.util.Optional.empty();
        var span = signature.declarationSpan();
        var path =
                currentId.equals(span.getFileId())
                        ? snapshot.document().path()
                        : context.paths().get(span.getFileId());
        if (path == null) return java.util.Optional.empty();
        var source =
                snapshot.sources().stream()
                        .filter(item -> item.path().equals(path))
                        .findFirst()
                        .orElse(null);
        if (source == null && snapshot.document().path().equals(path)) source = snapshot.document();
        if (source == null || source.moduleProject() == null) return java.util.Optional.empty();
        return java.util.Optional.of(
                new FrontendDocumentationResource(
                        source.path(),
                        source.moduleProject(),
                        source.modulePath(),
                        signature.documentationCode()));
    }

    @Override
    public FrontendSignatureHelpResult resolveDocumentation(
            FrontendSignatureHelpResult result,
            FrontendDocumentationContext context,
            java.util.Locale locale,
            BooleanSupplier cancelled) {
        return PbsSignatureDocumentation.resolve(
                result, java.util.Optional.of(context), locale, cancelled);
    }
}
