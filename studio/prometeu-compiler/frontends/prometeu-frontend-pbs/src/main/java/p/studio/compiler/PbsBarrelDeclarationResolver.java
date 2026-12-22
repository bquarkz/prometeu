package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.util.*;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.PbsSemanticKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.*;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.parser.*;
import p.studio.compiler.services.*;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsBarrelDeclarationResolver {
    static FrontendDeclarationResult resolve(FrontendDeclarationSnapshot request, Runnable check) {
        var snapshot = request.sources();
        var current = snapshot.document();
        var docs = new ArrayList<FrontendSourceDocument>();
        for (var doc : snapshot.sources()) {
            if (!doc.path().equals(current.path())) docs.add(doc);
        }
        docs.add(current);
        var sources =
                new LinkedHashMap<List<String>, List<PbsModuleVisibilityValidator.SourceFile>>();
        var barrels =
                new LinkedHashMap<List<String>, List<PbsModuleVisibilityValidator.BarrelFile>>();
        var byId = new LinkedHashMap<FileId, FrontendSourceDocument>();
        var invalid = new HashSet<List<String>>();
        var dependencies = new HashMap<List<String>, Set<List<String>>>();
        List<String> targetKey = null;
        PbsAst.BarrelFile target = null;
        int nextId = 1;
        for (var doc : docs) {
            check.run();
            if (doc.moduleProject() == null || doc.sourceRole() == FrontendSourceRole.UNKNOWN)
                continue;
            var key = new ArrayList<String>();
            key.add(doc.moduleProject());
            key.addAll(doc.modulePath());
            var id = new FileId(nextId++);
            byId.put(id, doc);
            var sink = DiagnosticSink.empty();
            var tokens = PbsLexer.lex(doc.text(), id, sink, Integer.MAX_VALUE, check);
            if (doc.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                var barrel = PbsBarrelParser.parse(tokens, id, sink, check);
                barrels.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.BarrelFile(id, barrel));
                if (doc.path().equals(current.path())) {
                    target = barrel;
                    targetKey = key;
                }
            } else {
                var mode =
                        doc.origin().equals("CORE") || doc.origin().equals("SDK")
                                ? PbsParser.ParseMode.INTERFACE_MODULE
                                : PbsParser.ParseMode.ORDINARY;
                var ast = PbsParser.parse(tokens, id, sink, mode, check);
                for (var imp : ast.imports()) {
                    if (imp.moduleRef() == null || imp.moduleRef().project() == null) {
                        invalid.add(key);
                        continue;
                    }
                    var dependency = new ArrayList<String>();
                    dependency.add(imp.moduleRef().project());
                    dependency.addAll(imp.moduleRef().pathSegments().asList());
                    dependencies.computeIfAbsent(key, ignored -> new HashSet<>()).add(dependency);
                }
                sources.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.SourceFile(id, ast));
            }
            if (sink.hasErrors()) invalid.add(key);
        }
        if (target == null) return result(FrontendDeclarationStatus.UNAVAILABLE);
        var visited = new HashSet<List<String>>();
        var pending = new ArrayDeque<List<String>>();
        pending.add(targetKey);
        while (!pending.isEmpty()) {
            check.run();
            var key = pending.removeFirst();
            if (!visited.add(key)) continue;
            if (invalid.contains(key)) return result(FrontendDeclarationStatus.PARTIAL);
            pending.addAll(dependencies.getOrDefault(key, Set.of()));
        }
        int byteOffset =
                current.text()
                        .substring(0, request.offsetUtf16())
                        .getBytes(StandardCharsets.UTF_8)
                        .length;
        PbsAst.BarrelItem item = null;
        for (var entry : target.nameSpans().entrySet())
            if (entry.getValue().contains(byteOffset)) {
                if (item != null) return result(FrontendDeclarationStatus.PARTIAL);
                item = entry.getKey();
            }
        if (item == null)
            return result(
                    request.contextComplete()
                            ? FrontendDeclarationStatus.NO_RESULT
                            : FrontendDeclarationStatus.PARTIAL);
        var keys = new LinkedHashSet<List<String>>(sources.keySet());
        keys.addAll(barrels.keySet());
        var units = new ArrayList<PbsModuleVisibilityValidator.ModuleUnit>();
        for (var key : keys) {
            if (invalid.contains(key)) continue;
            units.add(
                    new PbsModuleVisibilityValidator.ModuleUnit(
                            new PbsModuleVisibilityValidator.ModuleCoordinates(
                                    key.getFirst(), ReadOnlyList.wrap(key.subList(1, key.size()))),
                            ReadOnlyList.wrap(sources.getOrDefault(key, List.of())),
                            ReadOnlyList.wrap(barrels.getOrDefault(key, List.of()))));
        }
        var bound =
                new PbsModuleVisibilityValidator()
                        .boundBarrelDeclarations(ReadOnlyList.wrap(units), new NameTable(), check)
                        .get(item);
        if (bound == null)
            return result(
                    request.contextComplete()
                            ? FrontendDeclarationStatus.NO_RESULT
                            : FrontendDeclarationStatus.PARTIAL);
        var dest = byId.get(bound.getFileId());
        if (dest == null) return result(FrontendDeclarationStatus.UNAVAILABLE);
        var tokens =
                PbsLexer.lex(
                        dest.text(),
                        bound.getFileId(),
                        DiagnosticSink.empty(),
                        Integer.MAX_VALUE,
                        check);
        var mode =
                dest.origin().equals("CORE") || dest.origin().equals("SDK")
                        ? PbsParser.ParseMode.INTERFACE_MODULE
                        : PbsParser.ParseMode.ORDINARY;
        var parsed = PbsParser.parseForPresentation(tokens, bound.getFileId(), mode, check);
        var declaration =
                parsed.file().topDecls().stream()
                        .filter(d ->
                                d.span().getFileId().equals(bound.getFileId())
                                        && d.span().getStart() == bound.getStart()
                                        && d.span().getEnd() == bound.getEnd())
                        .findFirst()
                        .orElse(null);
        if (declaration == null) return result(FrontendDeclarationStatus.PARTIAL);
        String name = PbsGenericInstantiation.name(declaration);
        if (name == null) return result(FrontendDeclarationStatus.PARTIAL);
        var kind = declarationKind(declaration);
        if (kind == null) return result(FrontendDeclarationStatus.PARTIAL);
        var candidates =
                tokens.stream()
                        .filter(t ->
                                t.kind() == PbsTokenKind.IDENTIFIER
                                        && t.lexeme().equals(name)
                                        && t.start() >= bound.getStart()
                                        && t.end() <= bound.getEnd()
                                        && parsed.names().get(t.start()) == kind)
                        .toList();
        if (candidates.size() != 1) return result(FrontendDeclarationStatus.PARTIAL);
        var token = candidates.getFirst();
        int start = utf16(dest.text(), token.start()), end = utf16(dest.text(), token.end());
        if (start < 0 || end < start) return result(FrontendDeclarationStatus.UNAVAILABLE);
        return new FrontendDeclarationResult(
                invalid.isEmpty()
                        ? FrontendDeclarationStatus.FOUND
                        : FrontendDeclarationStatus.PARTIAL,
                List.of(
                        new FrontendDeclarationTarget(
                                dest.path(),
                                start,
                                end,
                                name,
                                FrontendDeclarationTargetKind.DECLARATION)));
    }

    private static PbsSemanticKind declarationKind(PbsAst.TopDecl d) {
        return switch (d) {
            case PbsAst.FunctionDecl ignored -> PbsSemanticKind.FUNCTION;
            case PbsAst.RomDecl ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.StructDecl ignored -> PbsSemanticKind.STRUCT;
            case PbsAst.BuiltinTypeDecl ignored -> PbsSemanticKind.BUILTIN_TYPE;
            case PbsAst.ContractDecl ignored -> PbsSemanticKind.CONTRACT;
            case PbsAst.HostDecl ignored -> PbsSemanticKind.HOST;
            case PbsAst.ServiceDecl ignored -> PbsSemanticKind.SERVICE;
            case PbsAst.EnumDecl ignored -> PbsSemanticKind.ENUM;
            case PbsAst.ErrorDecl ignored -> PbsSemanticKind.ERROR;
            case PbsAst.GlobalDecl ignored -> PbsSemanticKind.GLOBAL;
            case PbsAst.ConstDecl ignored -> PbsSemanticKind.CONST;
            default -> null;
        };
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
