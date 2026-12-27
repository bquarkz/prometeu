package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.services.*;

public final class PbsFrontendUsagesProvider implements FrontendUsagesProvider {
    @Override
    public FrontendUsagesResult search(
            FrontendDeclarationSnapshot request,
            Optional<FrontendDeclarationTarget> selected,
            BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        try {
            check.run();
            var requested = request.sources();
            var source = requested.document();
            int offset = request.offsetUtf16();
            if (offset < 0
                    || offset > source.text().length()
                    || (offset > 0
                            && offset < source.text().length()
                            && Character.isSurrogatePair(
                                    source.text().charAt(offset - 1),
                                    source.text().charAt(offset))))
                return result(FrontendUsagesStatus.UNAVAILABLE);
            var sameLanguage = new ArrayList<FrontendSourceDocument>();
            for (var candidate : requested.sources()) {
                check.run();
                if (source.languageId().equals(candidate.languageId())) sameLanguage.add(candidate);
            }
            var snapshot =
                    new FrontendHighlightSnapshot(
                            source, sameLanguage, requested.contextIdentity());
            var capturedRequest =
                    new FrontendDeclarationSnapshot(snapshot, offset, request.contextComplete());
            if (source.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                var resolution =
                        PbsBarrelDeclarationResolver.resolveWithOrigin(capturedRequest, check);
                var declaration = resolution.declaration();
                if ((declaration.status() != FrontendDeclarationStatus.FOUND
                                && declaration.status() != FrontendDeclarationStatus.PARTIAL)
                        || declaration.targets().size() != 1)
                    return result(FrontendUsagesStatus.PARTIAL, resolution.origin());
                var target = declaration.targets().getFirst();
                var targetSource =
                        snapshot.sources().stream()
                                .filter(d -> d.path().equals(target.sourceKey()))
                                .findFirst()
                                .orElse(null);
                if (targetSource == null)
                    return result(FrontendUsagesStatus.PARTIAL, resolution.origin());
                var captured =
                        new ArrayList<>(
                                snapshot.sources().stream()
                                        .filter(d -> !d.path().equals(source.path()))
                                        .toList());
                captured.add(source);
                var redirected =
                        new FrontendHighlightSnapshot(
                                targetSource, captured, snapshot.contextIdentity());
                var result =
                        search(
                                new FrontendDeclarationSnapshot(
                                        redirected, target.startUtf16(), request.contextComplete()),
                                selected,
                                cancelled);
                var status =
                        declaration.status() == FrontendDeclarationStatus.PARTIAL
                                        && result.status() == FrontendUsagesStatus.COMPLETE
                                ? FrontendUsagesStatus.PARTIAL
                                : result.status();
                return new FrontendUsagesResult(
                        status, result.declarations(), result.usages(), resolution.origin());
            }
            var initial = PbsReferenceDocument.create(snapshot, source, check);
            int byteOffset =
                    source.text().substring(0, offset).getBytes(StandardCharsets.UTF_8).length;
            var token =
                    initial.tokens().stream()
                            .filter(t ->
                                    (t.kind() == PbsTokenKind.IDENTIFIER
                                                    || t.kind() == PbsTokenKind.VOID)
                                            && t.start() <= byteOffset
                                            && byteOffset < t.end())
                            .findFirst()
                            .orElse(null);
            if (token == null || isImportPath(initial, token.start()))
                return result(FrontendUsagesStatus.NO_SYMBOL);
            int originStart = PbsFrontendCompletionProvider.utf16(source.text(), token.start());
            int originEnd = PbsFrontendCompletionProvider.utf16(source.text(), token.end());
            var origin =
                    originStart >= 0 && originEnd > originStart
                            ? Optional.of(
                                    new FrontendUsageLocation(
                                            source.path(), originStart, originEnd))
                            : Optional.<FrontendUsageLocation>empty();
            var identities = new LinkedHashSet<PbsReferenceIdentity>();
            boolean unresolvedIdentity = false;
            for (var location : initial.definitions().apply(token.start())) {
                var identity = PbsReferenceIdentity.of(initial, location.span());
                if (identity != null) identities.add(identity);
                else unresolvedIdentity = true;
            }
            for (var imp : initial.ast().imports()) {
                for (var item : imp.items()) {
                    if (!item.span().contains(token.start())
                            || !(token.lexeme().equals(item.name())
                                    || token.lexeme().equals(item.alias()))) continue;
                    identities.clear();
                    for (var span :
                            initial.context()
                                    .selected()
                                    .getOrDefault(
                                            item.alias() == null ? item.name() : item.alias(),
                                            List.of())) {
                        var identity = PbsReferenceIdentity.of(initial, span);
                        if (identity != null) identities.add(identity);
                    }
                }
            }
            if (identities.isEmpty() && isCall(initial, token.start())) {
                for (var location : initial.candidates().apply(token.start())) {
                    var identity = PbsReferenceIdentity.of(initial, location.span());
                    if (identity == null) unresolvedIdentity = true;
                    else identities.add(identity);
                }
                if (identities.size() == 1) return result(FrontendUsagesStatus.PARTIAL, origin);
            }
            var resolved = new PbsFrontendDeclarationProvider().resolve(capturedRequest, cancelled);
            if (unresolvedIdentity) return result(FrontendUsagesStatus.PARTIAL, origin);
            if (identities.isEmpty()) {
                if (resolved.status() == FrontendDeclarationStatus.PRIMITIVE)
                    return result(FrontendUsagesStatus.PRIMITIVE, origin);
                if (isCall(initial, token.start()))
                    return result(FrontendUsagesStatus.PARTIAL, origin);
                return result(
                        request.contextComplete()
                                        && !initial.context().incomplete()
                                        && !initial.syntaxIncomplete()
                                ? FrontendUsagesStatus.NO_SYMBOL
                                : FrontendUsagesStatus.PARTIAL,
                        origin);
            }
            var sources = new LinkedHashMap<java.nio.file.Path, FrontendSourceDocument>();
            for (var doc : snapshot.sources()) sources.put(doc.path(), doc);
            sources.put(source.path(), source);
            var declarations = new ArrayList<FrontendDeclarationTarget>();
            var byTarget = new LinkedHashMap<FrontendDeclarationTarget, PbsReferenceIdentity>();
            for (var identity : identities) {
                var doc = sources.get(identity.sourceKey());
                if (doc == null) continue;
                var parsed = PbsReferenceDocument.create(snapshot, doc, check);
                var candidates =
                        parsed.tokens().stream()
                                .filter(t ->
                                        t.kind() == PbsTokenKind.IDENTIFIER
                                                && t.start() >= identity.startByte()
                                                && t.end() <= identity.endByte()
                                                && parsed.declarations().apply(t.start()) != null
                                                && identity.equals(
                                                        PbsReferenceIdentity.of(
                                                                parsed,
                                                                parsed.declarations()
                                                                        .apply(t.start()))))
                                .toList();
                if (candidates.size() != 1) continue;
                var name = candidates.getFirst();
                int start = PbsFrontendCompletionProvider.utf16(doc.text(), name.start()),
                        end = PbsFrontendCompletionProvider.utf16(doc.text(), name.end());
                if (start < 0 || end < start) continue;
                var target =
                        new FrontendDeclarationTarget(
                                doc.path(),
                                start,
                                end,
                                name.lexeme(),
                                FrontendDeclarationTargetKind.DECLARATION);
                declarations.add(target);
                byTarget.put(target, identity);
            }
            if (declarations.isEmpty() || declarations.size() != identities.size())
                return new FrontendUsagesResult(
                        FrontendUsagesStatus.PARTIAL, declarations, List.of(), origin);
            if (selected.isEmpty() && declarations.size() > 1)
                return new FrontendUsagesResult(
                        FrontendUsagesStatus.CHOICE_REQUIRED, declarations, List.of(), origin);
            var target = selected.orElse(declarations.getFirst());
            var identity = byTarget.get(target);
            if (identity == null) return result(FrontendUsagesStatus.UNAVAILABLE);
            boolean partial =
                    !request.contextComplete()
                            || initial.context().incomplete()
                            || initial.syntaxIncomplete();
            var usages = new LinkedHashSet<FrontendUsageLocation>();
            for (var doc : sources.values()) {
                check.run();
                if (doc.origin().equals("CORE") || doc.origin().equals("SDK")) continue;
                if (doc.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                    var barrelSnapshot =
                            new FrontendHighlightSnapshot(
                                    doc, List.copyOf(sources.values()), snapshot.contextIdentity());
                    var sink = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
                    var barrelTokens =
                            p.studio.compiler.pbs.lexer.PbsLexer.lex(
                                    doc.text(),
                                    new p.studio.compiler.source.identifiers.FileId(
                                            Integer.MAX_VALUE),
                                    sink,
                                    Integer.MAX_VALUE,
                                    check);
                    var barrel =
                            p.studio.compiler.pbs.parser.PbsBarrelParser.parse(
                                    barrelTokens,
                                    new p.studio.compiler.source.identifiers.FileId(
                                            Integer.MAX_VALUE),
                                    sink,
                                    check);
                    if (sink.hasErrors()) partial = true;
                    var boundNames = new java.util.HashSet<String>();
                    for (var entry : barrel.nameSpans().values()) {
                        int
                                start =
                                        PbsFrontendCompletionProvider.utf16(
                                                doc.text(), (int) entry.getStart()),
                                end =
                                        PbsFrontendCompletionProvider.utf16(
                                                doc.text(), (int) entry.getEnd());
                        if (start < 0 || end < start) {
                            partial = true;
                            continue;
                        }
                        var resolvedBarrel =
                                PbsBarrelDeclarationResolver.resolve(
                                        new FrontendDeclarationSnapshot(
                                                barrelSnapshot, start, request.contextComplete()),
                                        check);
                        if (resolvedBarrel.status() != FrontendDeclarationStatus.FOUND)
                            partial = true;
                        if ((resolvedBarrel.status() == FrontendDeclarationStatus.FOUND
                                        || resolvedBarrel.status()
                                                == FrontendDeclarationStatus.PARTIAL)
                                && resolvedBarrel.targets().contains(target)) {
                            usages.add(new FrontendUsageLocation(doc.path(), start, end));
                            boundNames.add(doc.text().substring(start, end));
                        }
                    }
                    for (var moduleDoc : sources.values()) {
                        if (moduleDoc.sourceRole() != FrontendSourceRole.SOURCE
                                || !java.util.Objects.equals(
                                        PbsHighlightImports.moduleOwner(moduleDoc),
                                        PbsHighlightImports.moduleOwner(doc))
                                || !moduleDoc.modulePath().equals(doc.modulePath())) continue;
                        var moduleParsed = PbsReferenceDocument.create(snapshot, moduleDoc, check);
                        for (var imp : moduleParsed.ast().imports())
                            for (var imported : imp.items()) {
                                String localName =
                                        imported.alias() == null
                                                ? imported.name()
                                                : imported.alias();
                                var found = new java.util.HashSet<PbsReferenceIdentity>();
                                for (var span :
                                        moduleParsed
                                                .context()
                                                .selected()
                                                .getOrDefault(localName, List.of())) {
                                    var candidateIdentity =
                                            PbsReferenceIdentity.of(moduleParsed, span);
                                    if (candidateIdentity != null) found.add(candidateIdentity);
                                }
                                if (found.size() == 1 && found.contains(identity))
                                    boundNames.add(localName);
                            }
                        for (var candidate : moduleParsed.tokens()) {
                            if (candidate.kind() != PbsTokenKind.IDENTIFIER
                                    || isImportPath(moduleParsed, candidate.start())) continue;
                            var definitions = moduleParsed.definitions().apply(candidate.start());
                            var found = new java.util.HashSet<PbsReferenceIdentity>();
                            for (var definition : definitions) {
                                var candidateIdentity =
                                        PbsReferenceIdentity.of(moduleParsed, definition.span());
                                if (candidateIdentity != null) found.add(candidateIdentity);
                            }
                            if (found.size() == 1 && found.contains(identity))
                                boundNames.add(candidate.lexeme());
                        }
                    }
                    for (var item : barrel.items()) {
                        if (!(item
                                instanceof
                                p.studio.compiler.pbs.ast.PbsAst.BarrelFunctionItem function))
                            continue;
                        var names = new java.util.HashSet<>(boundNames);
                        for (var parameter : function.typeParameters())
                            names.remove(parameter.name());
                        for (var type : function.parameterTypes())
                            addBarrelTypeUsages(type, names, barrelTokens, doc, usages);
                        addBarrelTypeUsages(
                                function.returnType(), names, barrelTokens, doc, usages);
                        addBarrelTypeUsages(
                                function.resultErrorType(), names, barrelTokens, doc, usages);
                    }
                    continue;
                }
                try {
                    var parsed =
                            doc.path().equals(source.path())
                                    ? initial
                                    : PbsReferenceDocument.create(snapshot, doc, check);
                    partial |= parsed.context().incomplete() || parsed.syntaxIncomplete();
                    for (var candidate : parsed.tokens()) {
                        check.run();
                        if (candidate.kind() != PbsTokenKind.IDENTIFIER
                                || isImportPath(parsed, candidate.start())) continue;
                        var defs = new LinkedHashSet<PbsReferenceIdentity>();
                        for (var location : parsed.definitions().apply(candidate.start())) {
                            var found = PbsReferenceIdentity.of(parsed, location.span());
                            if (found == null) partial = true;
                            else defs.add(found);
                        }
                        for (var imp : parsed.ast().imports()) {
                            for (var item : imp.items()) {
                                if (!item.span().contains(candidate.start())
                                        || !(candidate.lexeme().equals(item.name())
                                                || candidate.lexeme().equals(item.alias())))
                                    continue;
                                defs.clear();
                                for (var span :
                                        parsed.context()
                                                .selected()
                                                .getOrDefault(
                                                        item.alias() == null
                                                                ? item.name()
                                                                : item.alias(),
                                                        List.of())) {
                                    var found = PbsReferenceIdentity.of(parsed, span);
                                    if (found == null) partial = true;
                                    else defs.add(found);
                                }
                            }
                        }
                        if (defs.isEmpty() && isCall(parsed, candidate.start())) partial = true;
                        if (defs.size() > 1) {
                            if (defs.contains(identity)) partial = true;
                            continue;
                        }
                        if (!defs.contains(identity)) continue;
                        int
                                start =
                                        PbsFrontendCompletionProvider.utf16(
                                                doc.text(), candidate.start()),
                                end =
                                        PbsFrontendCompletionProvider.utf16(
                                                doc.text(), candidate.end());
                        if (start < 0 || end < start) {
                            partial = true;
                            continue;
                        }
                        if (doc.path().equals(target.sourceKey())
                                && start == target.startUtf16()
                                && end == target.endUtf16()) continue;
                        usages.add(new FrontendUsageLocation(doc.path(), start, end));
                    }
                } catch (CancellationException ex) {
                    throw ex;
                } catch (RuntimeException ex) {
                    partial = true;
                }
            }
            return new FrontendUsagesResult(
                    partial ? FrontendUsagesStatus.PARTIAL : FrontendUsagesStatus.COMPLETE,
                    List.of(target),
                    List.copyOf(usages),
                    origin);
        } catch (CancellationException ex) {
            return result(FrontendUsagesStatus.CANCELLED);
        } catch (RuntimeException ex) {
            return result(FrontendUsagesStatus.FAILED);
        }
    }

    private static void addBarrelTypeUsages(
            p.studio.compiler.pbs.ast.PbsAst.TypeRef type,
            java.util.Set<String> names,
            p.studio.utilities.structures.ReadOnlyList<p.studio.compiler.pbs.lexer.PbsToken> tokens,
            FrontendSourceDocument doc,
            java.util.Set<FrontendUsageLocation> usages) {
        if (type == null) return;
        if (names.contains(type.name())) {
            for (var token : tokens) {
                if (token.kind() == PbsTokenKind.IDENTIFIER
                        && token.lexeme().equals(type.name())
                        && token.start() == type.span().getStart()) {
                    int start = PbsFrontendCompletionProvider.utf16(doc.text(), token.start()),
                            end = PbsFrontendCompletionProvider.utf16(doc.text(), token.end());
                    if (start >= 0 && end >= start)
                        usages.add(new FrontendUsageLocation(doc.path(), start, end));
                }
            }
        }
        addBarrelTypeUsages(type.inner(), names, tokens, doc, usages);
        for (var arg : type.arguments()) addBarrelTypeUsages(arg, names, tokens, doc, usages);
        for (var field : type.fields())
            addBarrelTypeUsages(field.typeRef(), names, tokens, doc, usages);
    }

    private static boolean isCall(PbsReferenceDocument document, int offset) {
        var tokens = document.tokens().stream().toList();
        for (int i = 0; i + 1 < tokens.size(); i++) {
            if (tokens.get(i).start() == offset) {
                int next = i + 1;
                while (next < tokens.size() && tokens.get(next).kind() == PbsTokenKind.COMMENT)
                    next++;
                return next < tokens.size() && tokens.get(next).kind() == PbsTokenKind.LEFT_PAREN;
            }
        }
        return false;
    }

    private static boolean isImportPath(PbsReferenceDocument document, int offset) {
        for (var imp : document.ast().imports()) {
            if (imp.moduleRef() != null && imp.moduleRef().span().contains(offset)) return true;
        }
        return false;
    }

    private static FrontendUsagesResult result(
            FrontendUsagesStatus status, Optional<FrontendUsageLocation> origin) {
        return new FrontendUsagesResult(status, List.of(), List.of(), origin);
    }

    private static FrontendUsagesResult result(FrontendUsagesStatus status) {
        return new FrontendUsagesResult(status, List.of(), List.of());
    }
}
