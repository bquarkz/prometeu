package p.studio.compiler;

import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import p.studio.compiler.services.*;

/** Rename analysis is conservative until all bindings can be checked after an edit. */
public final class PbsFrontendRenameProvider implements FrontendRenameProvider {
    private final PbsFrontendUsagesProvider usages = new PbsFrontendUsagesProvider();

    @Override
    public FrontendRenameIdentification identify(
            FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled) {
        var result = identifyTarget(snapshot, cancelled);
        if (result.candidates().isEmpty()) return result;
        var text = snapshot.sources().document().text();
        var sink = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
        var tokens =
                p.studio.compiler.pbs.lexer.PbsLexer.lex(
                        text,
                        new p.studio.compiler.source.identifiers.FileId(Integer.MAX_VALUE),
                        sink,
                        Integer.MAX_VALUE,
                        () -> {
                            if (cancelled.getAsBoolean())
                                throw new java.util.concurrent.CancellationException();
                        });
        int offset =
                text.substring(0, snapshot.offsetUtf16())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        .length;
        for (var token : tokens) {
            if (token.kind() == p.studio.compiler.pbs.lexer.PbsTokenKind.IDENTIFIER
                    && token.start() <= offset
                    && offset < token.end()) {
                return new FrontendRenameIdentification(
                        result.status(),
                        result.candidates(),
                        utf16(text, token.start()),
                        utf16(text, token.end()));
            }
        }
        return result;
    }

    private FrontendRenameIdentification identifyTarget(
            FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean())
            return new FrontendRenameIdentification(FrontendRenameStatus.CANCELLED, List.of());
        try {
            var source = snapshot.sources().document();
            if (source.sourceRole() == FrontendSourceRole.SOURCE
                    && snapshot.offsetUtf16() <= source.text().length()) {
                int offset =
                        source.text()
                                .substring(0, snapshot.offsetUtf16())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                .length;
                var parsed =
                        PbsReferenceDocument.create(
                                snapshot.sources(),
                                source,
                                () -> {
                                    if (cancelled.getAsBoolean())
                                        throw new java.util.concurrent.CancellationException();
                                });
                for (var imp : parsed.ast().imports())
                    for (var item : imp.items()) {
                        var span = item.aliasSpan();
                        if (span != null && span.contains(offset)) {
                            int start = utf16(source.text(), (int) span.getStart());
                            int end = utf16(source.text(), (int) span.getEnd());
                            if (start >= 0 && end >= start)
                                return new FrontendRenameIdentification(
                                        FrontendRenameStatus.COMPLETE,
                                        List.of(
                                                new FrontendDeclarationTarget(
                                                        source.path(),
                                                        start,
                                                        end,
                                                        item.alias(),
                                                        FrontendDeclarationTargetKind.IMPORT)));
                        }
                    }
                boolean importedName = false;
                for (var imp : parsed.ast().imports())
                    for (var item : imp.items())
                        if (item.nameSpan() != null
                                && item.nameSpan().contains(offset)
                                && item.alias() != null) importedName = true;
                var physicalAlias = reexportedAlias(snapshot, parsed, offset, cancelled);
                if (physicalAlias != null)
                    return new FrontendRenameIdentification(
                            FrontendRenameStatus.COMPLETE, List.of(physicalAlias));
                if (!importedName) {
                    var resolved =
                            new PbsFrontendDeclarationProvider().resolve(snapshot, cancelled);
                    if (resolved.status() == FrontendDeclarationStatus.FOUND) {
                        var aliases =
                                resolved.targets().stream()
                                        .filter(t ->
                                                t.kind() == FrontendDeclarationTargetKind.IMPORT)
                                        .toList();
                        if (aliases.size() == 1)
                            return new FrontendRenameIdentification(
                                    FrontendRenameStatus.COMPLETE, aliases);
                        if (aliases.size() > 1)
                            return new FrontendRenameIdentification(
                                    FrontendRenameStatus.CHOICE_REQUIRED, aliases);
                    }
                }
            } else if (source.sourceRole() == FrontendSourceRole.MODULE_SURFACE
                    && snapshot.offsetUtf16() <= source.text().length()) {
                int offset =
                        source.text()
                                .substring(0, snapshot.offsetUtf16())
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                .length;
                var parsed =
                        PbsReferenceDocument.create(
                                snapshot.sources(),
                                source,
                                () -> {
                                    if (cancelled.getAsBoolean())
                                        throw new java.util.concurrent.CancellationException();
                                });
                var physicalAlias = reexportedAlias(snapshot, parsed, offset, cancelled);
                if (physicalAlias != null)
                    return new FrontendRenameIdentification(
                            FrontendRenameStatus.COMPLETE, List.of(physicalAlias));
            }
        } catch (PbsAmbiguousAliasException ex) {
            return new FrontendRenameIdentification(FrontendRenameStatus.INCOMPLETE, List.of());
        } catch (java.util.concurrent.CancellationException ex) {
            return new FrontendRenameIdentification(FrontendRenameStatus.CANCELLED, List.of());
        } catch (RuntimeException ex) {
            return new FrontendRenameIdentification(FrontendRenameStatus.FAILED, List.of());
        }
        var result = usages.search(snapshot, Optional.empty(), cancelled);
        var status =
                switch (result.status()) {
                    case COMPLETE -> FrontendRenameStatus.COMPLETE;
                    case CHOICE_REQUIRED -> FrontendRenameStatus.CHOICE_REQUIRED;
                    case NO_SYMBOL, PRIMITIVE -> FrontendRenameStatus.NO_SYMBOL;
                    case PARTIAL -> FrontendRenameStatus.INCOMPLETE;
                    case UNAVAILABLE -> FrontendRenameStatus.UNAVAILABLE;
                    case CANCELLED -> FrontendRenameStatus.CANCELLED;
                    case FAILED -> FrontendRenameStatus.FAILED;
                };
        return new FrontendRenameIdentification(status, result.declarations());
    }

    @Override
    public FrontendRenameAnalysis analyze(
            FrontendDeclarationSnapshot snapshot,
            FrontendDeclarationTarget selected,
            String newName,
            BooleanSupplier cancelled) {
        try {
            Runnable check =
                    () -> {
                        if (cancelled.getAsBoolean())
                            throw new java.util.concurrent.CancellationException();
                    };
            check.run();
            if (!snapshot.contextComplete()) return incomplete();
            var sink = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
            var tokens =
                    p.studio.compiler.pbs.lexer.PbsLexer.lex(
                            newName,
                            new p.studio.compiler.source.identifiers.FileId(Integer.MAX_VALUE),
                            sink,
                            Integer.MAX_VALUE,
                            check);
            var identifiers =
                    tokens.stream()
                            .filter(t -> t.kind() != p.studio.compiler.pbs.lexer.PbsTokenKind.EOF)
                            .toList();
            if (sink.hasErrors()
                    || identifiers.size() != 1
                    || identifiers.getFirst().kind()
                            != p.studio.compiler.pbs.lexer.PbsTokenKind.IDENTIFIER
                    || !identifiers.getFirst().lexeme().equals(newName))
                return new FrontendRenameAnalysis(
                        FrontendRenameStatus.INVALID_NAME,
                        List.of("Invalid PBS identifier."),
                        List.of());
            boolean alias = selected.kind() == FrontendDeclarationTargetKind.IMPORT;
            var result =
                    usages.search(
                            snapshot, alias ? Optional.empty() : Optional.of(selected), cancelled);
            if (result.status() == FrontendUsagesStatus.CANCELLED)
                throw new java.util.concurrent.CancellationException();
            if (result.status() != FrontendUsagesStatus.COMPLETE) return incomplete();
            var sources = new java.util.LinkedHashMap<java.nio.file.Path, FrontendSourceDocument>();
            for (var doc : snapshot.sources().sources()) sources.put(doc.path(), doc);
            sources.put(snapshot.sources().document().path(), snapshot.sources().document());
            var declaration = sources.get(selected.sourceKey());
            if (declaration == null) return incomplete();
            if (declaration.readOnly()
                    || declaration.origin().equals("CORE")
                    || declaration.origin().equals("SDK"))
                return new FrontendRenameAnalysis(
                        FrontendRenameStatus.READ_ONLY,
                        List.of("Declaration is read-only."),
                        List.of());
            var parsed = PbsReferenceDocument.create(snapshot.sources(), declaration, check);
            int byteOffset =
                    declaration
                            .text()
                            .substring(0, selected.startUtf16())
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                            .length;
            var kind = parsed.names().get(byteOffset);
            p.studio.compiler.pbs.ast.PbsAst.ImportItem aliasItem = null;
            if (alias) {
                for (var imp : parsed.ast().imports())
                    for (var item : imp.items()) {
                        var span = item.aliasSpan();
                        if (span != null
                                && span.getStart() == byteOffset
                                && item.alias().equals(selected.label())) aliasItem = item;
                    }
                if (aliasItem == null) return incomplete();
            } else if (kind != p.studio.compiler.pbs.PbsSemanticKind.LOCAL
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.PARAMETER
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.STRUCT
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.CONTRACT
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.FUNCTION
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.FIELD
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.GLOBAL
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.CONST
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.ENUM
                    && kind != p.studio.compiler.pbs.PbsSemanticKind.METHOD) return incomplete();
            var declarationSpan = parsed.declarations().apply(byteOffset);
            var targetIdentity =
                    declarationSpan == null
                            ? null
                            : PbsReferenceIdentity.of(parsed, declarationSpan);
            if (!alias && targetIdentity == null) return incomplete();
            var edits = new java.util.ArrayList<FrontendCapturedRenameEdit>();
            var locations = new java.util.ArrayList<FrontendUsageLocation>(result.usages());
            locations.add(
                    new FrontendUsageLocation(
                            selected.sourceKey(), selected.startUtf16(), selected.endUtf16()));
            var aliasModules =
                    alias
                            ? aliasModules(snapshot.sources(), declaration, selected.label(), check)
                            : java.util.Set.<String>of();
            if (!alias && kind == p.studio.compiler.pbs.PbsSemanticKind.METHOD) {
                var implementations =
                        PbsContractRenamePlanner.implementations(
                                snapshot, selected, check, cancelled);
                if (implementations == null) return incomplete();
                locations.addAll(implementations);
            }
            for (var location : new java.util.LinkedHashSet<>(locations)) {
                if (alias) {
                    var locationDoc = sources.get(location.sourceKey());
                    if (locationDoc == null
                            || !aliasLocation(
                                    snapshot.sources(),
                                    locationDoc,
                                    location,
                                    declaration,
                                    aliasItem,
                                    selected.label(),
                                    aliasModules,
                                    check)) continue;
                }
                var doc = sources.get(location.sourceKey());
                if (doc == null || doc.readOnly() || location.endUtf16() > doc.text().length())
                    return incomplete();
                String expected = doc.text().substring(location.startUtf16(), location.endUtf16());
                if (!expected.equals(selected.label())) continue;
                if (!alias
                        && !doc.path().equals(selected.sourceKey())
                        && preserveAlias(
                                snapshot.sources(),
                                doc,
                                location,
                                selected.label(),
                                targetIdentity,
                                check)) continue;
                edits.add(
                        new FrontendCapturedRenameEdit(
                                doc.path(),
                                location.startUtf16(),
                                location.endUtf16(),
                                expected,
                                newName));
            }
            var changed = new java.util.ArrayList<FrontendSourceDocument>();
            for (var doc : sources.values()) {
                var content = new StringBuilder(doc.text());
                var docEdits =
                        edits.stream()
                                .filter(e -> e.sourceKey().equals(doc.path()))
                                .sorted(
                                        java.util.Comparator.comparingInt(
                                                        FrontendCapturedRenameEdit::startUtf16)
                                                .reversed())
                                .toList();
                int limit = content.length();
                for (var edit : docEdits) {
                    if (edit.endUtf16() > limit) return incomplete();
                    content.replace(edit.startUtf16(), edit.endUtf16(), edit.replacementText());
                    limit = edit.startUtf16();
                }
                changed.add(
                        new FrontendSourceDocument(
                                doc.path(),
                                content.toString(),
                                doc.origin(),
                                doc.name(),
                                doc.languageId(),
                                doc.readOnly(),
                                doc.context(),
                                doc.origins(),
                                doc.generationRevision(),
                                doc.moduleProject(),
                                doc.modulePath(),
                                doc.sourceRole()));
            }
            var changedDocument =
                    changed.stream()
                            .filter(d -> d.path().equals(snapshot.sources().document().path()))
                            .findFirst()
                            .orElseThrow();
            var changedSnapshot =
                    new FrontendHighlightSnapshot(
                            changedDocument, changed, snapshot.sources().contextIdentity());
            if (!PbsRenameBindingVerifier.verify(snapshot.sources(), changedSnapshot, edits, check))
                return new FrontendRenameAnalysis(
                        FrontendRenameStatus.CONFLICT,
                        List.of("Renaming changes symbol resolution or cannot be verified."),
                        List.of());
            return new FrontendRenameAnalysis(FrontendRenameStatus.COMPLETE, List.of(), edits);
        } catch (java.util.concurrent.CancellationException ex) {
            return new FrontendRenameAnalysis(FrontendRenameStatus.CANCELLED, List.of(), List.of());
        } catch (RuntimeException ex) {
            return incomplete();
        }
    }

    private static FrontendDeclarationTarget reexportedAlias(
            FrontendDeclarationSnapshot request,
            PbsReferenceDocument initial,
            int offset,
            BooleanSupplier cancelled) {
        var token =
                initial.tokens().stream()
                        .filter(t ->
                                t.kind() == p.studio.compiler.pbs.lexer.PbsTokenKind.IDENTIFIER
                                        && t.start() <= offset
                                        && offset < t.end())
                        .findFirst()
                        .orElse(null);
        if (token == null) return null;
        var identities = new java.util.HashSet<PbsReferenceIdentity>();
        for (var location : initial.definitions().apply(token.start())) {
            var identity = PbsReferenceIdentity.of(initial, location.span());
            if (identity != null) identities.add(identity);
        }
        var identity = identities.size() == 1 ? identities.iterator().next() : null;
        var docs = new java.util.LinkedHashMap<java.nio.file.Path, FrontendSourceDocument>();
        for (var doc : request.sources().sources()) docs.put(doc.path(), doc);
        docs.put(request.sources().document().path(), request.sources().document());
        String current = module(request.sources().document());
        String name = token.lexeme();
        boolean physical = false;
        if (request.sources().document().sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
            var fileId = new p.studio.compiler.source.identifiers.FileId(Integer.MAX_VALUE);
            var sink = p.studio.compiler.source.diagnostics.DiagnosticSink.empty();
            Runnable check =
                    () -> {
                        if (cancelled.getAsBoolean())
                            throw new java.util.concurrent.CancellationException();
                    };
            var tokens =
                    p.studio.compiler.pbs.lexer.PbsLexer.lex(
                            request.sources().document().text(),
                            fileId,
                            sink,
                            Integer.MAX_VALUE,
                            check);
            var barrel =
                    p.studio.compiler.pbs.parser.PbsBarrelParser.parse(tokens, fileId, sink, check);
            if (sink.hasErrors()
                    || barrel.nameSpans().values().stream()
                            .noneMatch(span -> span.contains(offset))) return null;
            physical = true;
        }
        for (var imp : initial.ast().imports())
            for (var item : imp.items()) {
                if (item.nameSpan() != null
                        && item.nameSpan().contains(offset)
                        && imp.moduleRef() != null) {
                    physical = true;
                    var ref = imp.moduleRef();
                    current = ref.project() + ":" + String.join("/", ref.pathSegments().asList());
                }
            }
        var seen = new java.util.HashSet<String>();
        while (seen.add(current)) {
            var matches =
                    new java.util.ArrayList<
                            java.util.Map.Entry<
                                    FrontendSourceDocument,
                                    p.studio.compiler.pbs.ast.PbsAst.ImportDecl>>();
            var aliases = new java.util.ArrayList<FrontendDeclarationTarget>();
            for (var doc : docs.values()) {
                if (doc.sourceRole() != FrontendSourceRole.SOURCE || !module(doc).equals(current))
                    continue;
                var parsed =
                        PbsReferenceDocument.create(
                                request.sources(),
                                doc,
                                () -> {
                                    if (cancelled.getAsBoolean())
                                        throw new java.util.concurrent.CancellationException();
                                });
                for (var imp : parsed.ast().imports())
                    for (var item : imp.items()) {
                        if (!(item.alias() == null ? item.name() : item.alias()).equals(name))
                            continue;
                        boolean same =
                                physical
                                        || (identity != null
                                                && parsed
                                                        .context()
                                                        .selected()
                                                        .getOrDefault(name, List.of())
                                                        .stream()
                                                        .map(span ->
                                                                PbsReferenceIdentity.of(
                                                                        parsed, span))
                                                        .anyMatch(identity::equals));
                        if (!same) continue;
                        if (item.alias() != null) {
                            int start = utf16(doc.text(), (int) item.aliasSpan().getStart());
                            int end = utf16(doc.text(), (int) item.aliasSpan().getEnd());
                            aliases.add(
                                    new FrontendDeclarationTarget(
                                            doc.path(),
                                            start,
                                            end,
                                            name,
                                            FrontendDeclarationTargetKind.IMPORT));
                            continue;
                        }
                        if (imp.moduleRef() != null) matches.add(java.util.Map.entry(doc, imp));
                    }
            }
            if (aliases.size() == 1 && matches.isEmpty()) return aliases.getFirst();
            if (!aliases.isEmpty() || matches.size() > 1) throw new PbsAmbiguousAliasException();
            if (matches.isEmpty()) return null;
            var ref = matches.getFirst().getValue().moduleRef();
            current = ref.project() + ":" + String.join("/", ref.pathSegments().asList());
        }
        return null;
    }

    private static String module(FrontendSourceDocument doc) {
        return doc.moduleProject() + ":" + String.join("/", doc.modulePath());
    }

    private static java.util.Set<String> aliasModules(
            FrontendHighlightSnapshot snapshot,
            FrontendSourceDocument declaration,
            String name,
            Runnable check) {
        var modules = new java.util.HashSet<String>();
        modules.add(module(declaration));
        boolean changed;
        do {
            changed = false;
            for (var doc : snapshot.sources()) {
                check.run();
                if (doc.sourceRole() != FrontendSourceRole.SOURCE) continue;
                var parsed = PbsReferenceDocument.create(snapshot, doc, check);
                for (var imp : parsed.ast().imports()) {
                    var ref = imp.moduleRef();
                    if (ref == null
                            || !modules.contains(
                                    ref.project()
                                            + ":"
                                            + String.join("/", ref.pathSegments().asList())))
                        continue;
                    for (var item : imp.items())
                        if (item.name().equals(name) && item.alias() == null)
                            changed |= modules.add(module(doc));
                }
            }
        } while (changed);
        return modules;
    }

    private static boolean aliasLocation(
            FrontendHighlightSnapshot snapshot,
            FrontendSourceDocument doc,
            FrontendUsageLocation location,
            FrontendSourceDocument declaration,
            p.studio.compiler.pbs.ast.PbsAst.ImportItem aliasItem,
            String name,
            java.util.Set<String> modules,
            Runnable check) {
        int start =
                doc.text()
                        .substring(0, location.startUtf16())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        .length;
        if (doc.path().equals(declaration.path())
                && aliasItem.nameSpan() != null
                && aliasItem.nameSpan().getStart() == start) return false;
        if (doc.sourceRole() == FrontendSourceRole.MODULE_SURFACE)
            return modules.contains(module(doc));
        var parsed = PbsReferenceDocument.create(snapshot, doc, check);
        for (var imp : parsed.ast().imports())
            for (var item : imp.items()) {
                if (item.aliasSpan() != null && item.aliasSpan().getStart() == start)
                    return doc.path().equals(declaration.path())
                            && item.aliasSpan().getStart() == aliasItem.aliasSpan().getStart();
                if (item.nameSpan() == null || item.nameSpan().getStart() != start) continue;
                var ref = imp.moduleRef();
                return ref != null
                        && item.name().equals(name)
                        && modules.contains(
                                ref.project()
                                        + ":"
                                        + String.join("/", ref.pathSegments().asList()));
            }
        return modules.contains(module(doc));
    }

    private static boolean preserveAlias(
            FrontendHighlightSnapshot snapshot,
            FrontendSourceDocument source,
            FrontendUsageLocation location,
            String name,
            PbsReferenceIdentity target,
            Runnable check) {
        var all = new java.util.LinkedHashMap<java.nio.file.Path, FrontendSourceDocument>();
        for (var doc : snapshot.sources()) all.put(doc.path(), doc);
        all.put(snapshot.document().path(), snapshot.document());
        for (var doc : all.values()) {
            boolean sameModule =
                    java.util.Objects.equals(doc.moduleProject(), source.moduleProject())
                            && doc.modulePath().equals(source.modulePath());
            if (!sameModule || doc.sourceRole() != FrontendSourceRole.SOURCE) continue;
            var parsed = PbsReferenceDocument.create(snapshot, doc, check);
            for (var imp : parsed.ast().imports())
                for (var item : imp.items()) {
                    if (item.alias() == null || !item.alias().equals(name)) continue;
                    boolean matches =
                            parsed
                                    .context()
                                    .selected()
                                    .getOrDefault(item.alias(), List.of())
                                    .stream()
                                    .map(span -> PbsReferenceIdentity.of(parsed, span))
                                    .anyMatch(target::equals);
                    if (!matches) continue;
                    if (doc.path().equals(source.path())) {
                        int start =
                                source.text()
                                        .substring(0, location.startUtf16())
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                        .length;
                        if (item.nameSpan() != null && item.nameSpan().getStart() == start)
                            return false;
                    }
                    return true;
                }
        }
        return false;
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

    private static FrontendRenameAnalysis incomplete() {
        return new FrontendRenameAnalysis(
                FrontendRenameStatus.INCOMPLETE,
                List.of("Rename binding verification is incomplete."),
                List.of());
    }
}
