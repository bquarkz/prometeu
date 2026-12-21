package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsFrontendDeclarationProvider implements FrontendDeclarationProvider {
    @Override
    public FrontendDeclarationResult resolve(
            FrontendDeclarationSnapshot request, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        var snapshot = request.sources();
        var document = snapshot.document();
        String text = document.text();
        int offset = request.offsetUtf16();
        if (offset < 0
                || offset > text.length()
                || offset > 0
                        && offset < text.length()
                        && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset)))
            return result(FrontendDeclarationStatus.UNAVAILABLE);
        if (document.sourceRole() == FrontendSourceRole.MODULE_SURFACE)
            return PbsBarrelDeclarationResolver.resolve(request, check);
        int byteOffset = text.substring(0, offset).getBytes(StandardCharsets.UTF_8).length;
        var currentId = new FileId(Integer.MAX_VALUE);
        var tokens =
                PbsLexer.lex(text, currentId, DiagnosticSink.empty(), Integer.MAX_VALUE, check);
        var token =
                tokens.stream()
                        .filter(t ->
                                (t.kind() == PbsTokenKind.IDENTIFIER
                                                || t.kind() == PbsTokenKind.VOID)
                                        && t.start() <= byteOffset
                                        && byteOffset < t.end())
                        .findFirst()
                        .orElse(null);
        if (token == null) return result(FrontendDeclarationStatus.NO_RESULT);
        var mode =
                document.origin().equals("CORE") || document.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var parsed = PbsParser.parseForPresentation(tokens, currentId, mode, check);
        boolean builtinDeclaration =
                parsed.file().topDecls().stream()
                        .anyMatch(d ->
                                d instanceof p.studio.compiler.pbs.ast.PbsAst.BuiltinTypeDecl b
                                        && b.name().equals(token.lexeme())
                                        && tokens.stream()
                                                .filter(t ->
                                                        t.kind() == PbsTokenKind.IDENTIFIER
                                                                && t.lexeme().equals(b.name())
                                                                && b.span().contains(t.start()))
                                                .findFirst()
                                                .map(t -> t.start() == token.start())
                                                .orElse(false));
        if (!builtinDeclaration
                && (token.kind() == PbsTokenKind.VOID
                        || parsed.names().get(token.start()) == PbsSemanticKind.BUILTIN_TYPE
                                && p.studio.compiler.pbs.PbsPrimitiveTypes.contains(
                                        token.lexeme())))
            return result(FrontendDeclarationStatus.PRIMITIVE);
        var declaredKind = parsed.names().get(token.start());
        if (declaredKind != null
                && java.util.Set.of(
                                PbsSemanticKind.FUNCTION,
                                PbsSemanticKind.METHOD,
                                PbsSemanticKind.PARAMETER,
                                PbsSemanticKind.LOCAL,
                                PbsSemanticKind.FIELD,
                                PbsSemanticKind.STRUCT,
                                PbsSemanticKind.BUILTIN_TYPE,
                                PbsSemanticKind.CONTRACT,
                                PbsSemanticKind.SERVICE,
                                PbsSemanticKind.HOST,
                                PbsSemanticKind.CONST,
                                PbsSemanticKind.GLOBAL,
                                PbsSemanticKind.ENUM)
                        .contains(declaredKind))
            return result(FrontendDeclarationStatus.ALREADY_DECLARATION);
        var holder = new PbsDeclarationContext[1];
        PbsHighlightImports.resolve(snapshot, parsed.file(), check, context -> holder[0] = context);
        if (holder[0] == null) return result(FrontendDeclarationStatus.UNAVAILABLE);
        var context = holder[0];
        var service = new PbsEditorialSupportService();
        var hover =
                service.hoverResolver(
                                text,
                                parsed.file(),
                                ReadOnlyList.wrap(context.supplemental()),
                                FESurfaceContext.empty(),
                                check,
                                context.bindings())
                        .apply(token.start());
        if (hover.isEmpty())
            return result(
                    request.contextComplete() && !context.incomplete()
                            ? FrontendDeclarationStatus.NO_RESULT
                            : FrontendDeclarationStatus.PARTIAL);
        boolean local =
                hover.get().kind() == p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind.LOCAL
                        || hover.get().kind()
                                == p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind.PARAMETER;
        if (!local && hover.get().declarationSpan() == null)
            return result(
                    context.incomplete() || !request.contextComplete()
                            ? FrontendDeclarationStatus.PARTIAL
                            : FrontendDeclarationStatus.NO_RESULT);
        var declaration = hover.get().declarationSpan();
        var locations =
                service.definition(
                        text,
                        parsed.file(),
                        ReadOnlyList.wrap(context.supplemental()),
                        FESurfaceContext.empty(),
                        token.start(),
                        check,
                        context.bindings());
        String declarationName = hover.get().displayName();
        p.studio.compiler.pbs.ast.PbsAst.ImportItem aliasItem = null;
        for (var imp : parsed.file().imports())
            for (var item : imp.items()) {
                if (!local
                        && item.alias() != null
                        && item.alias().equals(token.lexeme())
                        && context.selected().getOrDefault(item.alias(), List.of()).stream()
                                .anyMatch(span -> sameSpan(span, declaration))) {
                    if (aliasItem != null) return result(FrontendDeclarationStatus.PARTIAL);
                    aliasItem = item;
                    declarationName = item.name();
                }
            }
        final String targetName = declarationName;
        var output = new ArrayList<FrontendDeclarationTarget>();
        for (var location : locations) {
            check.run();
            var span = location.span();
            if (!local
                    && hover.get().kind()
                            != p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind.FUNCTION
                    && hover.get().kind()
                            != p.studio.compiler.pbs.semantics.PbsEditorialSymbolKind.METHOD
                    && !sameSpan(span, declaration)) continue;
            var path =
                    span.getFileId().equals(currentId)
                            ? document.path()
                            : context.paths().get(span.getFileId());
            if (path == null) continue;
            var dest =
                    snapshot.sources().stream()
                            .filter(d -> d.path().equals(path))
                            .findFirst()
                            .orElse(path.equals(document.path()) ? document : null);
            if (dest == null) continue;
            var destTokens =
                    PbsLexer.lex(
                            dest.text(),
                            span.getFileId(),
                            DiagnosticSink.empty(),
                            Integer.MAX_VALUE,
                            check);
            var destMode =
                    dest.origin().equals("CORE") || dest.origin().equals("SDK")
                            ? PbsParser.ParseMode.INTERFACE_MODULE
                            : PbsParser.ParseMode.ORDINARY;
            var destParsed =
                    PbsParser.parseForPresentation(destTokens, span.getFileId(), destMode, check);
            var candidates =
                    destTokens.stream()
                            .filter(t ->
                                    t.kind() == PbsTokenKind.IDENTIFIER
                                            && t.lexeme().equals(targetName)
                                            && t.start() >= span.getStart()
                                            && t.end() <= span.getEnd()
                                            && destParsed.names().get(t.start()) != null
                                            && destParsed
                                                    .names()
                                                    .get(t.start())
                                                    .name()
                                                    .equals(hover.get().kind().name()))
                            .toList();
            if (candidates.size() != 1) continue;
            var chosen = candidates.getFirst();
            int start = utf16(dest.text(), chosen.start());
            int end = utf16(dest.text(), chosen.end());
            if (start < 0 || end < start) continue;
            if (path.equals(document.path()) && token.start() == chosen.start())
                return result(FrontendDeclarationStatus.ALREADY_DECLARATION);
            output.add(
                    new FrontendDeclarationTarget(
                            path,
                            start,
                            end,
                            hover.get().displayName(),
                            FrontendDeclarationTargetKind.DECLARATION));
        }
        if (output.isEmpty())
            return result(
                    request.contextComplete() && !context.incomplete()
                            ? FrontendDeclarationStatus.NO_RESULT
                            : FrontendDeclarationStatus.PARTIAL);
        if (aliasItem != null) {
            final var item = aliasItem;
            var aliases =
                    tokens.stream()
                            .filter(t ->
                                    t.kind() == PbsTokenKind.IDENTIFIER
                                            && t.lexeme().equals(item.alias())
                                            && t.start() >= item.span().getStart()
                                            && t.end() <= item.span().getEnd())
                            .toList();
            if (aliases.size() == 1) {
                var alias = aliases.getFirst();
                int start = utf16(text, alias.start());
                int end = utf16(text, alias.end());
                if (start >= 0 && end >= start)
                    output.add(
                            0,
                            new FrontendDeclarationTarget(
                                    document.path(),
                                    start,
                                    end,
                                    item.alias(),
                                    FrontendDeclarationTargetKind.IMPORT));
            }
        }
        return new FrontendDeclarationResult(FrontendDeclarationStatus.FOUND, output);
    }

    private static boolean sameSpan(
            p.studio.compiler.source.Span a, p.studio.compiler.source.Span b) {
        return a != null
                && b != null
                && a.getFileId().equals(b.getFileId())
                && a.getStart() == b.getStart()
                && a.getEnd() == b.getEnd();
    }

    private static int utf16(String text, int bytes) {
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            if (count == bytes) return i;
            int cp = text.codePointAt(i);
            count += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        return count == bytes ? text.length() : -1;
    }

    private static FrontendDeclarationResult result(FrontendDeclarationStatus status) {
        return new FrontendDeclarationResult(status, List.of());
    }
}
