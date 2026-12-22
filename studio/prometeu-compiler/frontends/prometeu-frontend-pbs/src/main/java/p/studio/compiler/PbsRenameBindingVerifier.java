package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAst.File;
import p.studio.compiler.pbs.ast.PbsAst.TopDecl;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.semantics.PbsDeclarationSemanticsValidator;
import p.studio.compiler.services.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Checks that every identifier still resolves to the same physical declarations. */
final class PbsRenameBindingVerifier {
    private PbsRenameBindingVerifier() {}

    static boolean verify(
            FrontendHighlightSnapshot before,
            FrontendHighlightSnapshot after,
            List<FrontendCapturedRenameEdit> edits,
            Runnable check) {
        var oldSources = sources(before);
        var newSources = sources(after);
        if (!oldSources.keySet().equals(newSources.keySet())) return false;
        if (!verifyDeclarationCollisions(before, after, check)) return false;
        for (var entry : oldSources.entrySet()) {
            check.run();
            var oldSource = entry.getValue();
            var newSource = newSources.get(entry.getKey());
            if (oldSource.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                if (!verifyBarrel(before, after, oldSource, newSource, oldSources, edits, check))
                    return false;
                continue;
            }
            if (oldSource.sourceRole() != FrontendSourceRole.SOURCE) return false;
            var oldDoc = PbsReferenceDocument.create(before, oldSource, check);
            var newDoc = PbsReferenceDocument.create(after, newSource, check);
            if (oldDoc.syntaxIncomplete()
                    || newDoc.syntaxIncomplete()
                    || oldDoc.context().incomplete()
                    || newDoc.context().incomplete()) return false;
            if (localCollisions(newDoc.ast()).stream().anyMatch(count -> count > 0)) return false;
            var oldTokens =
                    oldDoc.tokens().stream()
                            .filter(t -> t.kind() == PbsTokenKind.IDENTIFIER)
                            .toList();
            var newTokens =
                    newDoc.tokens().stream()
                            .filter(t -> t.kind() == PbsTokenKind.IDENTIFIER)
                            .toList();
            if (oldTokens.size() != newTokens.size()) return false;
            for (int i = 0; i < oldTokens.size(); i++) {
                check.run();
                var oldToken = oldTokens.get(i);
                var newToken = newTokens.get(i);
                if (map(oldSource.path(), oldToken.start(), false, oldSources, edits)
                                != newToken.start()
                        || map(oldSource.path(), oldToken.end(), true, oldSources, edits)
                                != newToken.end()) return false;
                var oldBindings = bindings(oldDoc, oldToken.start());
                var newBindings = bindings(newDoc, newToken.start());
                if (oldBindings == null || newBindings == null) return false;
                var mapped = new HashSet<PbsReferenceIdentity>();
                for (var identity : oldBindings) {
                    int start =
                            map(
                                    identity.sourceKey(),
                                    identity.startByte(),
                                    false,
                                    oldSources,
                                    edits);
                    int end =
                            map(identity.sourceKey(), identity.endByte(), true, oldSources, edits);
                    if (start < 0 || end < 0) return false;
                    mapped.add(new PbsReferenceIdentity(identity.sourceKey(), start, end));
                }
                if (!mapped.equals(newBindings)) return false;
            }
        }
        return true;
    }

    private static List<Integer> localCollisions(File ast) {
        var counts = new ArrayList<Integer>();
        new PbsAstRewriter() {
            private int duplicates(List<String> names) {
                return names.size() - new HashSet<>(names).size();
            }

            @Override
            public PbsAst.TopDecl declaration(PbsAst.TopDecl declaration) {
                if (declaration instanceof PbsAst.StructDecl struct) {
                    counts.add(
                            duplicates(
                                    struct.fields().stream()
                                            .map(PbsAst.StructField::name)
                                            .toList()));
                }
                return super.declaration(declaration);
            }

            private int callableDuplicates(List<PbsAst.Parameter> parameters, PbsAst.Block body) {
                var names = new ArrayList<String>();
                parameters.forEach(p -> names.add(p.name()));
                if (body != null) {
                    for (var statement : body.statements()) {
                        if (statement instanceof PbsAst.LetStatement let) names.add(let.name());
                    }
                }
                return duplicates(names);
            }

            @Override
            public PbsAst.FunctionDecl function(PbsAst.FunctionDecl function) {
                counts.add(callableDuplicates(function.parameters().asList(), function.body()));
                return super.function(function);
            }

            @Override
            public PbsAst.CtorDecl constructor(PbsAst.CtorDecl ctor) {
                counts.add(callableDuplicates(ctor.parameters().asList(), ctor.body()));
                return super.constructor(ctor);
            }

            @Override
            public PbsAst.FunctionSignature signature(PbsAst.FunctionSignature signature) {
                counts.add(
                        duplicates(
                                signature.parameters().stream()
                                        .map(PbsAst.Parameter::name)
                                        .toList()));
                return super.signature(signature);
            }

            @Override
            public PbsAst.Expression expression(
                    PbsAst.Expression expression, PbsAst.TypeRef expected) {
                if (expression instanceof PbsAst.LambdaExpr lambda) {
                    counts.add(callableDuplicates(lambda.parameters().asList(), lambda.body()));
                }
                return super.expression(expression, expected);
            }

            @Override
            public PbsAst.Block block(PbsAst.Block block) {
                if (block != null) {
                    counts.add(
                            duplicates(
                                    block.statements().stream()
                                            .filter(s -> s instanceof PbsAst.LetStatement)
                                            .map(s -> ((PbsAst.LetStatement) s).name())
                                            .toList()));
                }
                return super.block(block);
            }
        }.file(ast);
        return counts;
    }

    private static boolean verifyDeclarationCollisions(
            FrontendHighlightSnapshot before, FrontendHighlightSnapshot after, Runnable check) {
        var oldCounts = declarationCollisions(before, check);
        var newCounts = declarationCollisions(after, check);
        for (var entry : newCounts.entrySet()) {
            if (entry.getValue() > oldCounts.getOrDefault(entry.getKey(), 0L)) return false;
        }
        return true;
    }

    private static Map<String, Long> declarationCollisions(
            FrontendHighlightSnapshot snapshot, Runnable check) {
        var modules = new HashMap<String, List<TopDecl>>();
        var spans = new HashMap<String, Span>();
        for (var doc : sources(snapshot).values()) {
            if (doc.sourceRole() != FrontendSourceRole.SOURCE || doc.readOnly()) continue;
            var parsed = PbsReferenceDocument.create(snapshot, doc, check);
            String module = doc.moduleProject() + ":" + String.join("/", doc.modulePath());
            modules.computeIfAbsent(module, ignored -> new ArrayList<>())
                    .addAll(parsed.ast().topDecls().asList());
            spans.put(module, parsed.ast().span());
        }
        var counts = new HashMap<String, Long>();
        for (var entry : modules.entrySet()) {
            var ast =
                    new File(
                            ReadOnlyList.empty(),
                            ReadOnlyList.wrap(entry.getValue()),
                            spans.get(entry.getKey()));
            var sink = DiagnosticSink.empty();
            new PbsDeclarationSemanticsValidator(null).validate(ast, sink);
            for (var diagnostic : sink.asCollection()) {
                if (diagnostic.getCode().equals("E_SEM_DUPLICATE_CALLABLE_SHAPE")
                        || diagnostic.getCode().equals("E_SEM_DUPLICATE_DECLARATION")) {
                    counts.merge(
                            entry.getKey()
                                    + ":"
                                    + diagnostic.getCode()
                                    + ":"
                                    + diagnostic.getMessage(),
                            1L,
                            Long::sum);
                }
            }
        }
        return counts;
    }

    private static boolean verifyBarrel(
            FrontendHighlightSnapshot before,
            FrontendHighlightSnapshot after,
            FrontendSourceDocument oldSource,
            FrontendSourceDocument newSource,
            Map<Path, FrontendSourceDocument> oldSources,
            List<FrontendCapturedRenameEdit> edits,
            Runnable check) {
        var id = new FileId(Integer.MAX_VALUE);
        var oldSink = DiagnosticSink.empty();
        var newSink = DiagnosticSink.empty();
        var oldTokens = PbsLexer.lex(oldSource.text(), id, oldSink, Integer.MAX_VALUE, check);
        var newTokens = PbsLexer.lex(newSource.text(), id, newSink, Integer.MAX_VALUE, check);
        var oldAst = PbsBarrelParser.parse(oldTokens, id, oldSink, check);
        var newAst = PbsBarrelParser.parse(newTokens, id, newSink, check);
        if (oldSink.hasErrors()
                || newSink.hasErrors()
                || oldAst.nameSpans().size() != newAst.nameSpans().size()) return false;
        var oldSpans =
                oldAst.nameSpans().values().stream()
                        .sorted(Comparator.comparingLong(x -> x.getStart()))
                        .toList();
        var newSpans =
                newAst.nameSpans().values().stream()
                        .sorted(Comparator.comparingLong(x -> x.getStart()))
                        .toList();
        for (int i = 0; i < oldSpans.size(); i++) {
            var oldSpan = oldSpans.get(i);
            var newSpan = newSpans.get(i);
            if (map(oldSource.path(), (int) oldSpan.getStart(), false, oldSources, edits)
                            != newSpan.getStart()
                    || map(oldSource.path(), (int) oldSpan.getEnd(), true, oldSources, edits)
                            != newSpan.getEnd()) return false;
            int oldOffset = utf16(oldSource.text(), (int) oldSpan.getStart());
            int newOffset = utf16(newSource.text(), (int) newSpan.getStart());
            if (oldOffset < 0 || newOffset < 0) return false;
            var oldRequest =
                    new FrontendDeclarationSnapshot(
                            new FrontendHighlightSnapshot(
                                    oldSource, before.sources(), before.contextIdentity()),
                            oldOffset,
                            true);
            var newRequest =
                    new FrontendDeclarationSnapshot(
                            new FrontendHighlightSnapshot(
                                    newSource, after.sources(), after.contextIdentity()),
                            newOffset,
                            true);
            var oldResult = PbsBarrelDeclarationResolver.resolve(oldRequest, check);
            var newResult = PbsBarrelDeclarationResolver.resolve(newRequest, check);
            if (oldResult.status() != FrontendDeclarationStatus.FOUND
                    || newResult.status() != FrontendDeclarationStatus.FOUND) return false;
            var mapped = new HashSet<String>();
            var actual = new HashSet<String>();
            for (var target : oldResult.targets()) {
                var doc = oldSources.get(target.sourceKey());
                if (doc == null) return false;
                int startByte =
                        doc.text()
                                .substring(0, target.startUtf16())
                                .getBytes(StandardCharsets.UTF_8)
                                .length;
                int endByte =
                        doc.text()
                                .substring(0, target.endUtf16())
                                .getBytes(StandardCharsets.UTF_8)
                                .length;
                int start = map(doc.path(), startByte, false, oldSources, edits);
                int end = map(doc.path(), endByte, true, oldSources, edits);
                if (start < 0 || end < 0) return false;
                mapped.add(doc.path() + ":" + start + ":" + end);
            }
            var newSources = sources(after);
            for (var target : newResult.targets()) {
                var doc = newSources.get(target.sourceKey());
                if (doc == null) return false;
                int start =
                        doc.text()
                                .substring(0, target.startUtf16())
                                .getBytes(StandardCharsets.UTF_8)
                                .length;
                int end =
                        doc.text()
                                .substring(0, target.endUtf16())
                                .getBytes(StandardCharsets.UTF_8)
                                .length;
                actual.add(doc.path() + ":" + start + ":" + end);
            }
            if (!mapped.equals(actual)) return false;
        }
        return true;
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

    private static Set<PbsReferenceIdentity> bindings(PbsReferenceDocument document, int offset) {
        var result = new HashSet<PbsReferenceIdentity>();
        for (var imp : document.ast().imports()) {
            for (var item : imp.items()) {
                if (item.span().contains(offset)) {
                    var selected =
                            document.context()
                                    .selected()
                                    .get(item.alias() == null ? item.name() : item.alias());
                    if (selected == null || selected.isEmpty()) return null;
                    for (var span : selected) {
                        var identity = PbsReferenceIdentity.of(document, span);
                        if (identity == null) return null;
                        result.add(identity);
                    }
                    return result;
                }
            }
        }
        for (var location : document.definitions().apply(offset)) {
            var identity = PbsReferenceIdentity.of(document, location.span());
            if (identity == null) return null;
            result.add(identity);
        }
        return result;
    }

    private static Map<Path, FrontendSourceDocument> sources(FrontendHighlightSnapshot snapshot) {
        var result = new HashMap<Path, FrontendSourceDocument>();
        for (var source : snapshot.sources()) result.put(source.path(), source);
        result.put(snapshot.document().path(), snapshot.document());
        return result;
    }

    private static int map(
            Path source,
            int position,
            boolean end,
            Map<Path, FrontendSourceDocument> sources,
            List<FrontendCapturedRenameEdit> edits) {
        var doc = sources.get(source);
        if (doc == null) return -1;
        int delta = 0;
        for (var edit : edits) {
            if (!edit.sourceKey().equals(source)) continue;
            int start =
                    doc.text()
                            .substring(0, edit.startUtf16())
                            .getBytes(StandardCharsets.UTF_8)
                            .length;
            int finish =
                    doc.text()
                            .substring(0, edit.endUtf16())
                            .getBytes(StandardCharsets.UTF_8)
                            .length;
            int replacement = edit.replacementText().getBytes(StandardCharsets.UTF_8).length;
            if (position > start && position < finish) return -1;
            if (position >= finish) delta += replacement - (finish - start);
            else if (position == start && end) return -1;
        }
        return position + delta;
    }
}
