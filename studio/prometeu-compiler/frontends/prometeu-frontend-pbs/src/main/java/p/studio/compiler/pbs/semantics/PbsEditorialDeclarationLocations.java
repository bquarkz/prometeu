package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsLambdaTraversal;
import p.studio.compiler.pbs.ast.PbsTypeTraversal;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.CallableFrame;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialDeclarationLocations {
    private final PbsAst.File ast;
    private final PbsEditorialTokens lexical;
    private final PbsEditorialScope editorialScope;
    private List<PbsEditorialDocumentSymbol> declarationSymbols;

    PbsEditorialDeclarationLocations(
            PbsAst.File ast, PbsEditorialTokens lexical, PbsEditorialScope editorialScope) {
        this.ast = ast;
        this.lexical = lexical;
        this.editorialScope = editorialScope;
    }

    Span declarationAt(final int offset) {
        final Integer index = lexical.identifierTokenIndexAt(offset);
        if (index == null) return null;
        final var token = lexical.token(index);
        final var name = new Span(ast.span().getFileId(), token.start(), token.end());
        for (var declaration : ast.topDecls()) {
            if (declaration instanceof PbsAst.EnumDecl enumeration) {
                for (var entry : enumeration.cases()) {
                    if (entry.name().equals(token.lexeme())
                            && entry.span().getStart() == token.start()) return entry.span();
                }
            }
        }
        if (declarationSymbols == null) declarationSymbols = PbsAstDocumentSymbols.list(ast);
        final Span symbol = symbolDeclarationAt(declarationSymbols, name, index);
        if (symbol != null) return symbol;
        final var typeParameter = typeParameterAt(token.lexeme(), offset);
        if (typeParameter != null
                && locationKey(name).equals(locationKey(typeParameter.span()))) {
            return typeParameter.span();
        }
        final var frame = editorialScope.callableFrameAt(offset, true);
        if (frame == null || frame.body() == null) {
            return signatureParameterAt(name, token.lexeme());
        }
        final Span binding =
                bindingSpan(
                        frame.body(),
                        token.lexeme(),
                        offset,
                        frame.parameters().stream()
                                .filter(parameter -> token.lexeme().equals(parameter.name()))
                                .map(PbsAst.Parameter::span)
                                .findFirst()
                                .orElse(null));
        return binding != null
                        && binding.getFileId().equals(name.getFileId())
                        && binding.getEnd() >= name.getEnd()
                        && (binding.getStart() == name.getStart()
                                || loopNameFollows(index, binding))
                ? binding
                : null;
    }

    private Span signatureParameterAt(final Span name, final String spelling) {
        for (final var declaration : ast.topDecls()) {
            if (!declaration.span().contains(name.getStart())) continue;
            final ReadOnlyList<PbsAst.FunctionSignature> signatures =
                    switch (declaration) {
                        case PbsAst.HostDecl host -> host.signatures();
                        case PbsAst.ContractDecl contract -> contract.signatures();
                        case PbsAst.BuiltinTypeDecl builtin -> builtin.signatures();
                        default -> ReadOnlyList.empty();
                    };
            for (final var signature : signatures) {
                for (final var parameter : signature.parameters()) {
                    final var span = parameter.span();
                    if (parameter.name().equals(spelling)
                            && span.getFileId().equals(name.getFileId())
                            && span.getStart() == name.getStart()
                            && span.getEnd() >= name.getEnd()) return span;
                }
            }
        }
        return null;
    }

    private boolean loopNameFollows(final int index, final Span span) {
        final Integer preceding = lexical.previousSignificantTokenIndex(index);
        return preceding != null
                && lexical.token(preceding).kind() == PbsTokenKind.FOR
                && lexical.token(preceding).start() == span.getStart();
    }

    private Span symbolDeclarationAt(
            final List<PbsEditorialDocumentSymbol> symbols, final Span name, final int index) {
        for (final var symbol : symbols) {
            final Span span = symbol.span();
            if (!name.getFileId().equals(span.getFileId()) || !span.contains(name.getStart()))
                continue;
            if (symbol.name().equals(lexical.token(index).lexeme())
                    && beginsDeclaration(symbol.kind(), span, index)) {
                return span;
            }
            final Span child = symbolDeclarationAt(symbol.children(), name, index);
            if (child != null) return child;
        }
        return null;
    }

    private boolean beginsDeclaration(
            final PbsEditorialSymbolKind kind, final Span span, final int index) {
        final Integer preceding = lexical.previousSignificantTokenIndex(index);
        if (preceding == null) return false;
        final var previous = lexical.token(preceding);
        return switch (kind) {
            case FUNCTION, METHOD ->
                    previous.kind() == PbsTokenKind.FN && previous.start() == span.getStart();
            case CONSTRUCTOR ->
                    previous.kind() == PbsTokenKind.CTOR && previous.start() == span.getStart();
            case FIELD ->
                    lexical.token(index).start() == span.getStart()
                            || fieldPrefixStartsAt(preceding, span);
            case STRUCT, SERVICE, HOST, CONTRACT, ENUM, ERROR, GLOBAL, CONST, BUILTIN_TYPE -> {
                if (kind == PbsEditorialSymbolKind.STRUCT
                        && previous.lexeme().equals("rom")
                        && previous.start() == span.getStart()) yield true;
                Integer start = lexical.previousSignificantTokenIndex(preceding);
                if (kind == PbsEditorialSymbolKind.BUILTIN_TYPE && start != null) {
                    start = lexical.previousSignificantTokenIndex(start);
                }
                yield start != null
                        && lexical.token(start).kind() == PbsTokenKind.DECLARE
                        && lexical.token(start).start() == span.getStart();
            }
            default -> false;
        };
    }

    private boolean fieldPrefixStartsAt(final int preceding, final Span span) {
        Integer index = preceding;
        if (lexical.token(index).kind() == PbsTokenKind.MUT)
            index = lexical.previousSignificantTokenIndex(index);
        if (index != null && lexical.token(index).kind() == PbsTokenKind.PUB) {
            if (lexical.token(index).start() == span.getStart()) return true;
            index = lexical.previousSignificantTokenIndex(index);
        }
        while (index != null
                && lexical.token(index).kind() == PbsTokenKind.RIGHT_BRACKET
                && lexical.token(index).start() >= span.getStart()) {
            do {
                index = lexical.previousSignificantTokenIndex(index);
            } while (index != null
                    && lexical.token(index).kind() != PbsTokenKind.LEFT_BRACKET
                    && lexical.token(index).start() > span.getStart());
            if (index == null || lexical.token(index).kind() != PbsTokenKind.LEFT_BRACKET)
                return false;
            if (lexical.token(index).start() == span.getStart()) return true;
            index = lexical.previousSignificantTokenIndex(index);
        }
        return false;
    }

    List<PbsEditorialLocation> parameterLocations(
            final String symbolName, final int offset) {
        final CallableFrame callableFrame = editorialScope.callableFrameAt(offset);
        if (callableFrame == null) {
            return List.of();
        }
        for (final var parameter : callableFrame.parameters()) {
            if (symbolName.equals(parameter.name())) {
                return locations(
                        bindingSpan(
                                callableFrame.body(), symbolName, offset, parameter.span()));
            }
        }
        return List.of();
    }

    List<PbsEditorialLocation> localLocations(
            final String symbolName, final int offset) {
        final CallableFrame callableFrame = editorialScope.callableFrameAt(offset);
        if (callableFrame == null) {
            return List.of();
        }
        Span seed = null;
        for (var parameter : callableFrame.parameters())
            if (parameter.name().equals(symbolName)) seed = parameter.span();
        return locations(bindingSpan(callableFrame.body(), symbolName, offset, seed));
    }

    private Span bindingSpan(
            final PbsAst.Block block,
            final String symbolName,
            final int offset,
            final Span current) {
        Span found = current;
        for (final var statement : block.statements()) {
            if (statement.span().getStart() >= offset) {
                break;
            }
            if (statement instanceof PbsAst.LetStatement letStatement
                    && symbolName.equals(letStatement.name())
                    && (letStatement.initializer() == null
                            || !letStatement.initializer().span().contains(offset))) {
                found =
                        letStatement.nameSpan() == null
                                ? letStatement.span()
                                : letStatement.nameSpan();
            }
            if (statement.span().contains(offset)) {
                var lambda = PbsLambdaTraversal.enclosing(statement, offset);
                if (lambda != null) {
                    for (var parameter : lambda.parameters())
                        if (parameter.name().equals(symbolName)
                                && (parameter.span().contains(offset)
                                        || lambda.body().span().contains(offset)))
                            return bindingSpan(
                                    lambda.body(), symbolName, offset, parameter.span());
                    if (lambda.body().span().contains(offset)) {
                        boolean captured =
                                lambda.captures().stream()
                                        .anyMatch(c -> c.name().equals(symbolName));
                        return bindingSpan(
                                lambda.body(), symbolName, offset, captured ? found : null);
                    }
                }
                if (statement instanceof PbsAst.IfStatement ifStatement) {
                    if (symbolName.equals(ifStatement.bindingName())
                            && ifStatement.bindingSpan() != null
                            && ifStatement.bindingSpan().contains(offset))
                        return ifStatement.bindingSpan();
                    if (ifStatement.thenBlock().span().contains(offset)) {
                        return bindingSpan(
                                ifStatement.thenBlock(),
                                symbolName,
                                offset,
                                symbolName.equals(ifStatement.bindingName())
                                        ? ifStatement.bindingSpan()
                                        : found);
                    }
                    if (ifStatement.elseBlock() != null
                            && ifStatement.elseBlock().span().contains(offset)) {
                        return bindingSpan(ifStatement.elseBlock(), symbolName, offset, found);
                    }
                    if (ifStatement.elseIf() != null
                            && ifStatement.elseIf().span().contains(offset)) {
                        final var nestedBlock =
                                new PbsAst.Block(
                                        ReadOnlyList.wrap(List.of(ifStatement.elseIf())),
                                        null,
                                        ifStatement.elseIf().span());
                        return bindingSpan(nestedBlock, symbolName, offset, found);
                    }
                } else if (statement instanceof PbsAst.ForStatement forStatement) {
                    Span loopFound = found;
                    if (symbolName.equals(forStatement.iteratorName())) {
                        loopFound = forStatement.span();
                        final Integer index = lexical.identifierTokenIndexAt(offset);
                        if (index != null && loopNameFollows(index, loopFound))
                            return loopFound;
                    }
                    if (forStatement.body().span().contains(offset)) {
                        return bindingSpan(forStatement.body(), symbolName, offset, loopFound);
                    }
                } else if (statement instanceof PbsAst.WhileStatement whileStatement
                        && whileStatement.body().span().contains(offset)) {
                    return bindingSpan(whileStatement.body(), symbolName, offset, found);
                }
                return found;
            }
        }
        return found;
    }

    PbsAst.TypeParameter typeParameterAt(String name, long offset) {
        for (var declaration : ast.topDecls())
            if (declaration.span().contains(offset)) {
                for (var parameter : PbsGenericInstantiation.parameters(declaration))
                    if (parameter.name().equals(name)) {
                        if (parameter.span().contains(offset)) return parameter;
                        var found = new boolean[1];
                        PbsTypeTraversal.visit(
                                declaration, t -> findTypeAt(t, name, offset, found));
                        if (found[0]) return parameter;
                    }
            }
        return null;
    }

    private void findTypeAt(PbsAst.TypeRef type, String name, long offset, boolean[] found) {
        if (type == null) return;
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE
                && type.name().equals(name)
                && type.span().getStart() <= offset
                && offset < type.span().getStart() + name.length()) found[0] = true;
        findTypeAt(type.inner(), name, offset, found);
        type.arguments().forEach(t -> findTypeAt(t, name, offset, found));
        type.fields().forEach(f -> findTypeAt(f.typeRef(), name, offset, found));
    }

    static List<PbsEditorialLocation> locations(final Span... spans) {
        final ArrayList<PbsEditorialLocation> locations = new ArrayList<>();
        if (spans == null) {
            return List.of();
        }
        for (final Span span : spans) {
            if (hasPhysicalSpan(span)) {
                locations.add(new PbsEditorialLocation(span));
            }
        }
        return List.copyOf(locations);
    }

    static boolean hasPhysicalSpan(final Span span) {
        return span != null
                && !span.isNone()
                && span.getFileId() != null
                && !span.getFileId().isNone();
    }

    static boolean intersects(
            final List<PbsEditorialLocation> locations, final Set<String> identityKeys) {
        if (locations == null || locations.isEmpty()) {
            return false;
        }
        for (final PbsEditorialLocation location : locations) {
            if (location != null
                    && location.span() != null
                    && identityKeys.contains(locationKey(location.span()))) {
                return true;
            }
        }
        return false;
    }

    static Set<String> locationKeys(final List<PbsEditorialLocation> locations) {
        final LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (locations == null) {
            return Set.of();
        }
        for (final PbsEditorialLocation location : locations) {
            if (location != null && location.span() != null) {
                keys.add(locationKey(location.span()));
            }
        }
        return Set.copyOf(keys);
    }

    static String locationKey(final Span span) {
        final FileId fileId = span.getFileId();
        final int fileNumber = fileId == null ? -1 : fileId.getId();
        return fileNumber + ":" + span.getStart() + ":" + span.getEnd();
    }
}
