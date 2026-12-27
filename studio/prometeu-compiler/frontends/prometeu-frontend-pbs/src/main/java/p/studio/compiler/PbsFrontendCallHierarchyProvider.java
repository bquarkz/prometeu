package p.studio.compiler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.compiler.services.FrontendCallHierarchyProvider;
import p.studio.compiler.services.FrontendDeclarationSnapshot;
import p.studio.compiler.services.FrontendDeclarationStatus;
import p.studio.compiler.services.FrontendDeclarationTarget;
import p.studio.compiler.services.FrontendDeclarationTargetKind;
import p.studio.compiler.services.FrontendHighlightSnapshot;
import p.studio.compiler.services.FrontendSignatureCompatibility;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.FrontendSourceRole;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendCallHierarchyProvider implements FrontendCallHierarchyProvider {
    @Override
    public Result resolve(FrontendDeclarationSnapshot request, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        var snapshot = request.sources();
        var document = snapshot.document();
        int offset = request.offsetUtf16();
        if (offset < 0
                || offset > document.text().length()
                || offset > 0
                        && offset < document.text().length()
                        && Character.isSurrogatePair(
                                document.text().charAt(offset - 1), document.text().charAt(offset)))
            return new Result(FrontendDeclarationStatus.UNAVAILABLE, List.of(), List.of());

        var sources = new LinkedHashMap<Path, List<FrontendSourceDocument>>();
        for (var source : snapshot.sources()) {
            check.run();
            if (source.languageId().equals(document.languageId()))
                sources.computeIfAbsent(source.path(), ignored -> new ArrayList<>()).add(source);
        }
        var focus = sources.computeIfAbsent(document.path(), ignored -> List.of(document));
        if (focus.size() != 1)
            return new Result(FrontendDeclarationStatus.UNAVAILABLE, List.of(), List.of());
        sources.put(document.path(), List.of(document));
        var captured =
                new FrontendHighlightSnapshot(
                        document,
                        sources.values().stream().flatMap(List::stream).toList(),
                        snapshot.contextIdentity());
        var documents = new ArrayList<DocumentCalls>();
        var declarations = new LinkedHashMap<PbsReferenceIdentity, FrontendDeclarationTarget>();
        boolean partial = !request.contextComplete();
        var modules = PbsHighlightImports.hierarchyIndex(captured, check);
        for (var candidates : sources.values()) {
            check.run();
            if (candidates.size() != 1) {
                partial = true;
                continue;
            }
            var source = candidates.getFirst();
            if (source.sourceRole() == FrontendSourceRole.MODULE_SURFACE) continue;
            var parsed = HierarchyDocument.create(captured, source, check, modules);
            var calls = new DocumentCalls(parsed, check, declarations);
            calls.file(parsed.ast());
            documents.add(calls);
            partial |=
                    parsed.syntaxIncomplete() || parsed.context().incomplete() || calls.unsupported;
        }

        var edges = new ArrayList<Edge>();
        FrontendDeclarationTarget root = null;
        int byteOffset =
                document.text().substring(0, offset).getBytes(StandardCharsets.UTF_8).length;
        for (var calls : documents) {
            check.run();
            boolean current = calls.document.source().path().equals(document.path());
            if (current) root = calls.enclosing(byteOffset);
            var service = new PbsEditorialSupportService();
            var parsed = calls.document;
            var supplemental = ReadOnlyList.wrap(parsed.context().supplemental());
            var confirmed =
                    calls.sites.isEmpty()
                            ? null
                            : service.confirmedCalls(
                                    parsed.source().text(),
                                    parsed.ast(),
                                    supplemental,
                                    check,
                                    parsed.context().bindings());
            var constructorIncomplete = new boolean[1];
            var constructorRange = new int[] {-1, -1};
            var constructors =
                    calls.sites.stream()
                                    .anyMatch(site -> site.expression() instanceof PbsAst.NewExpr)
                            ? service.constructorCandidates(
                                    parsed.source().text(),
                                    parsed.ast(),
                                    supplemental,
                                    check,
                                    parsed.context().bindings(),
                                    constructorIncomplete,
                                    constructorRange)
                            : null;
            for (var site : calls.sites) {
                check.run();
                Span span;
                boolean underCaret =
                        current
                                && (site.name().start() <= byteOffset
                                                && byteOffset < site.name().end()
                                        || site.expression() instanceof PbsAst.NewExpr constructor
                                                && constructor.typeNameSpan().contains(byteOffset));
                if (underCaret) root = null;
                if (site.expression() instanceof PbsAst.NewExpr constructor) {
                    span =
                            constructor(
                                    parsed,
                                    constructor,
                                    constructors,
                                    constructorIncomplete,
                                    constructorRange);
                } else {
                    var found = confirmed.apply((int) site.name().start());
                    span = found.size() == 1 ? found.getFirst().span() : null;
                }
                var key =
                        span == null
                                ? null
                                : PbsReferenceIdentity.of(
                                        parsed.source().path(), parsed.context(), span);
                var callee = key == null ? null : declarations.get(key);
                if (callee == null
                        || !request.contextComplete()
                                && !site.caller().sourceKey().equals(callee.sourceKey())) {
                    // A missing source may conceal another declaration at the same coordinates.
                    partial = true;
                    continue;
                }
                var target = calls.target(site.name(), callee.label());
                if (target == null) {
                    partial = true;
                    continue;
                }
                edges.add(new Edge(site.caller(), callee, target));
                if (underCaret) root = callee;
            }
        }
        check.run();
        if (root == null)
            return new Result(
                    partial
                            ? FrontendDeclarationStatus.PARTIAL
                            : FrontendDeclarationStatus.NO_RESULT,
                    List.of(),
                    List.of());
        return new Result(
                partial ? FrontendDeclarationStatus.PARTIAL : FrontendDeclarationStatus.FOUND,
                List.of(root),
                edges.stream().distinct().toList());
    }

    private static Span constructor(
            HierarchyDocument document,
            PbsAst.NewExpr constructor,
            java.util.function.IntFunction<
                            java.util.Optional<
                                    p.studio.compiler.pbs.semantics.PbsEditorialSignatureHelp>>
                    resolver,
            boolean[] incomplete,
            int[] range) {
        var close =
                document.positions()
                        .endingAt(
                                constructor.span().getEnd(),
                                token -> token.kind() == PbsTokenKind.RIGHT_PAREN);
        if (close == null) return null;
        incomplete[0] = false;
        range[0] = -1;
        range[1] = -1;
        var help = resolver.apply((int) close.start());
        if (incomplete[0] || help.isEmpty() || range[1] != close.start()) return null;
        var exact =
                help.orElseThrow().signatures().stream()
                        .filter(signature ->
                                signature.parameterLabels().size() == constructor.arguments().size()
                                        && signature.compatibility()
                                                != FrontendSignatureCompatibility.INCOMPATIBLE)
                        .toList();
        if (exact.size() != 1
                || exact.getFirst().compatibility() != FrontendSignatureCompatibility.COMPATIBLE)
            return null;
        return exact.getFirst().declarationSpan();
    }

    private record HierarchyDocument(
            FrontendSourceDocument source,
            SourcePositions positions,
            PbsAst.File ast,
            PbsDeclarationContext context,
            boolean syntaxIncomplete) {
        static HierarchyDocument create(
                FrontendHighlightSnapshot snapshot,
                FrontendSourceDocument source,
                Runnable check,
                PbsHighlightImports.ModuleIndex modules) {
            var id = new FileId(Integer.MAX_VALUE);
            var sink = DiagnosticSink.empty();
            var tokens = PbsLexer.lex(source.text(), id, sink, Integer.MAX_VALUE, check);
            var mode =
                    source.origin().equals("CORE") || source.origin().equals("SDK")
                            ? PbsParser.ParseMode.INTERFACE_MODULE
                            : PbsParser.ParseMode.ORDINARY;
            var ast = PbsParser.parse(tokens, id, sink, mode, check);
            var context =
                    PbsHighlightImports.hierarchyContext(
                            new FrontendHighlightSnapshot(
                                    source, snapshot.sources(), snapshot.contextIdentity()),
                            ast,
                            check,
                            modules);
            return new HierarchyDocument(
                    source,
                    new SourcePositions(source.text(), tokens, check),
                    ast,
                    context,
                    sink.hasErrors());
        }
    }

    /** Per-source index for the byte-based tokens and UTF-16 editor offsets. */
    private static final class SourcePositions {
        private final String text;
        private final List<PbsToken> tokens;
        private final int[] bytesAtUtf16;

        SourcePositions(String text, ReadOnlyList<PbsToken> tokens, Runnable check) {
            this.text = text;
            this.tokens = tokens.asList();
            bytesAtUtf16 = new int[text.length() + 1];
            int bytes = 0;
            for (int offset = 0; offset < text.length(); ) {
                check.run();
                int cp = text.codePointAt(offset);
                bytesAtUtf16[offset++] = bytes;
                if (Character.isSupplementaryCodePoint(cp)) bytesAtUtf16[offset++] = bytes;
                bytes += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            }
            bytesAtUtf16[text.length()] = bytes;
        }

        int utf16(int byteOffset) {
            int offset = java.util.Arrays.binarySearch(bytesAtUtf16, byteOffset);
            if (offset > 0
                    && offset < text.length()
                    && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset))) {
                return offset - 1;
            }
            return offset;
        }

        Iterable<PbsToken> within(long start, long end) {
            return tokens.subList(lowerBound(start, false), lowerBound(end, false));
        }

        PbsToken endingAt(long end, java.util.function.Predicate<PbsToken> match) {
            for (int i = lowerBound(end, true); i < tokens.size(); i++) {
                var token = tokens.get(i);
                if (token.end() != end) break;
                if (match.test(token)) return token;
            }
            return null;
        }

        private int lowerBound(long position, boolean byEnd) {
            int first = 0;
            int last = tokens.size();
            while (first < last) {
                int middle = (first + last) >>> 1;
                var token = tokens.get(middle);
                if ((byEnd ? token.end() : token.start()) < position) first = middle + 1;
                else last = middle;
            }
            return first;
        }
    }

    private record Site(
            FrontendDeclarationTarget caller, PbsToken name, PbsAst.Expression expression) {}

    private record Callable(Span span, FrontendDeclarationTarget target) {}

    private static final class DocumentCalls extends PbsAstRewriter {
        private final HierarchyDocument document;
        private final Runnable check;
        private final Map<PbsReferenceIdentity, FrontendDeclarationTarget> declarations;
        private final List<Callable> local = new ArrayList<>();
        private final List<Site> sites = new ArrayList<>();
        private FrontendDeclarationTarget caller;
        private String owner = "";
        private boolean unsupported;

        DocumentCalls(
                HierarchyDocument document,
                Runnable check,
                Map<PbsReferenceIdentity, FrontendDeclarationTarget> declarations) {
            this.document = document;
            this.check = check;
            this.declarations = declarations;
        }

        FrontendDeclarationTarget enclosing(int offset) {
            return local.stream()
                    .filter(item -> item.span().contains(offset))
                    .min(
                            java.util.Comparator.comparingLong(
                                    item -> item.span().getEnd() - item.span().getStart()))
                    .map(Callable::target)
                    .orElse(null);
        }

        @Override
        public PbsAst.TopDecl declaration(PbsAst.TopDecl declaration) {
            check.run();
            var previous = owner;
            owner =
                    switch (declaration) {
                        case PbsAst.StructDecl value -> value.name();
                        case PbsAst.BuiltinTypeDecl value -> value.name();
                        case PbsAst.HostDecl value -> value.name();
                        case PbsAst.ContractDecl value -> value.name();
                        case PbsAst.ServiceDecl value -> value.name();
                        case PbsAst.ImplementsDecl value -> value.ownerType().surface();
                        default -> "";
                    };
            if (declaration instanceof PbsAst.StructDecl value)
                register(value.name(), value.name(), value.span(), false, false);
            var result = super.declaration(declaration);
            owner = previous;
            return result;
        }

        @Override
        public PbsAst.FunctionDecl function(PbsAst.FunctionDecl declaration) {
            var previous = caller;
            caller =
                    register(
                            declaration.name(),
                            label(declaration.name(), declaration.parameters()),
                            declaration.span(),
                            true,
                            false);
            var result = super.function(declaration);
            caller = previous;
            return result;
        }

        @Override
        public PbsAst.CtorDecl constructor(PbsAst.CtorDecl declaration) {
            var previous = caller;
            caller =
                    register(
                            declaration.name(),
                            label(declaration.name(), declaration.parameters()),
                            declaration.span(),
                            false,
                            true);
            var result = super.constructor(declaration);
            caller = previous;
            return result;
        }

        @Override
        public PbsAst.FunctionSignature signature(PbsAst.FunctionSignature declaration) {
            register(
                    declaration.name(),
                    label(declaration.name(), declaration.parameters()),
                    declaration.span(),
                    true,
                    false);
            return super.signature(declaration);
        }

        private String label(String name, ReadOnlyList<PbsAst.Parameter> parameters) {
            return (owner.isEmpty() ? "" : owner + ".")
                    + name
                    + "("
                    + parameters.stream()
                            .map(parameter -> parameter.typeRef().surface())
                            .collect(Collectors.joining(", "))
                    + ")";
        }

        private FrontendDeclarationTarget register(
                String name, String label, Span span, boolean fn, boolean ctor) {
            check.run();
            var key = PbsReferenceIdentity.of(document.source().path(), document.context(), span);
            if (key == null) return null;
            boolean expectName = !fn && !ctor;
            for (var token : document.positions().within(span.getStart(), span.getEnd())) {
                if (token.end() > span.getEnd()) break;
                if (expectName
                        && token.kind() == PbsTokenKind.IDENTIFIER
                        && token.lexeme().equals(name)) {
                    var target = target(token, label);
                    if (target != null) {
                        declarations.put(key, target);
                        local.add(new Callable(span, target));
                    }
                    return target;
                }
                if (fn && token.kind() == PbsTokenKind.FN
                        || ctor && token.kind() == PbsTokenKind.CTOR) expectName = true;
            }
            return null;
        }

        @Override
        public PbsAst.Expression expression(PbsAst.Expression expression, PbsAst.TypeRef expected) {
            check.run();
            if (caller != null) {
                var callee =
                        switch (expression) {
                            case PbsAst.CallExpr call when !call.incomplete() -> call.callee();
                            case PbsAst.ApplyExpr apply -> apply.callee();
                            case null, default -> null;
                        };
                var token =
                        expression instanceof PbsAst.NewExpr constructor
                                ? constructorName(constructor)
                                : switch (callee) {
                                    case PbsAst.IdentifierExpr identifier ->
                                            firstName(identifier.span(), identifier.authoredName());
                                    case PbsAst.MemberExpr member ->
                                            document.positions()
                                                    .endingAt(
                                                            member.span().getEnd(),
                                                            tokenAtEnd ->
                                                                    tokenAtEnd.kind()
                                                                                    == PbsTokenKind
                                                                                            .IDENTIFIER
                                                                            && tokenAtEnd
                                                                                    .lexeme()
                                                                                    .equals(
                                                                                            member
                                                                                                    .memberName()));
                                    case null, default -> null;
                                };
                if (token != null) sites.add(new Site(caller, token, expression));
                else if (expression instanceof PbsAst.CallExpr
                        || expression instanceof PbsAst.ApplyExpr
                        || expression instanceof PbsAst.NewExpr) unsupported = true;
            }
            return super.expression(expression, expected);
        }

        private PbsToken constructorName(PbsAst.NewExpr constructor) {
            if (constructor.ctorName() == null)
                return firstName(constructor.typeNameSpan(), constructor.authoredTypeName());
            PbsToken name = null;
            for (var token :
                    document.positions()
                            .within(
                                    constructor.typeNameSpan().getEnd(),
                                    constructor.span().getEnd())) {
                if (token.kind() == PbsTokenKind.LEFT_PAREN) break;
                if (token.kind() == PbsTokenKind.IDENTIFIER
                        && token.lexeme().equals(constructor.ctorName())) name = token;
            }
            return name;
        }

        private PbsToken firstName(Span span, String name) {
            for (var token : document.positions().within(span.getStart(), span.getEnd())) {
                if (token.end() <= span.getEnd()
                        && token.kind() == PbsTokenKind.IDENTIFIER
                        && token.lexeme().equals(name)) return token;
            }
            return null;
        }

        private FrontendDeclarationTarget target(PbsToken token, String label) {
            int start = document.positions().utf16(token.start());
            int end = document.positions().utf16(token.end());
            return start < 0 || end <= start
                    ? null
                    : new FrontendDeclarationTarget(
                            document.source().path(),
                            start,
                            end,
                            label,
                            FrontendDeclarationTargetKind.DECLARATION);
        }
    }
}
