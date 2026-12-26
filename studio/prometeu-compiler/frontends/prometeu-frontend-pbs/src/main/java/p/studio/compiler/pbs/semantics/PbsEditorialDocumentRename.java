package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.hasPhysicalSpan;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.intersects;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKey;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKeys;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.CallableFrame;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

/** Selects rename sites and checks name collisions within one document. */
final class PbsEditorialDocumentRename {
    private final PbsAst.File ast;
    private final PbsEditorialTokens lexical;
    private final PbsEditorialScope editorialScope;
    private final PbsEditorialDeclarationLocations declarations;
    private final IntFunction<List<PbsEditorialLocation>> identityAt;
    private final Set<String> topLevelBindingNames;

    PbsEditorialDocumentRename(
            PbsAst.File ast,
            PbsEditorialTokens lexical,
            PbsEditorialScope editorialScope,
            PbsEditorialDeclarationLocations declarations,
            IntFunction<List<PbsEditorialLocation>> identityAt,
            Set<String> topLevelBindingNames) {
        this.ast = ast;
        this.lexical = lexical;
        this.editorialScope = editorialScope;
        this.declarations = declarations;
        this.identityAt = identityAt;
        this.topLevelBindingNames = topLevelBindingNames;
    }

    RenameCursor renameCursorAt(final int offset) {
        final Integer tokenIndex = lexical.identifierTokenIndexAt(offset);
        if (tokenIndex == null) {
            return RenameCursor.refused("not an identifier");
        }
        final PbsToken token = lexical.token(tokenIndex);
        final String lexeme = token.lexeme();
        if (isImportAliasLexeme(lexeme)) {
            return RenameCursor.refused("import alias");
        }
        List<PbsEditorialLocation> identity = identityAt.apply(tokenIndex);
        if (identity.isEmpty()) {
            identity = declarations.localLocations(lexeme, offset);
        }
        if (identity.isEmpty()) {
            identity = declarations.parameterLocations(lexeme, offset);
        }
        if (isErrorCaseLabel(lexeme, offset, identity)) {
            return RenameCursor.refused("error case label");
        }
        if (identity.isEmpty()) {
            return RenameCursor.refused("not renameable");
        }
        if (isImplementationMethodIdentity(locationKeys(identity))) {
            return RenameCursor.refused(
                    "renaming this method requires renaming the contract across its implementations");
        }
        final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
        final Span placeholderSpan = new Span(fileId, token.start(), token.end());
        if (!hasPhysicalSpan(placeholderSpan)) {
            return RenameCursor.refused("not renameable");
        }
        return new RenameCursor(
                lexeme, new PbsEditorialLocation(placeholderSpan), identity, null);
    }

    List<PbsEditorialLocation> renameSitesMatching(
            final Set<String> identityKeys, final String originalName) {
        if (identityKeys == null
                || identityKeys.isEmpty()
                || originalName == null
                || originalName.isBlank()) {
            return List.of();
        }
        final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
        final LinkedHashMap<String, PbsEditorialLocation> sites = new LinkedHashMap<>();
        for (int index = 0; index < lexical.all().size(); index++) {
            final var token = lexical.token(index);
            if (token.kind() != PbsTokenKind.IDENTIFIER
                    || !originalName.equals(token.lexeme())) {
                continue;
            }
            if (isImportAliasLexeme(token.lexeme())
                            && declarations.declarationAt(token.start()) == null
                    || !intersects(identityAt.apply(index), identityKeys)) {
                continue;
            }
            final Span usageSpan = new Span(fileId, token.start(), token.end());
            if (!hasPhysicalSpan(usageSpan)) {
                continue;
            }
            sites.putIfAbsent(locationKey(usageSpan), new PbsEditorialLocation(usageSpan));
        }
        return List.copyOf(sites.values());
    }

    private boolean isImportAliasLexeme(final String lexeme) {
        if (lexeme == null || lexeme.isBlank()) {
            return false;
        }
        for (final var importDecl : ast.imports()) {
            for (final var item : importDecl.items()) {
                if (item.alias() == null || item.alias().isBlank()) {
                    continue;
                }
                if (lexeme.equals(item.alias()) && !item.alias().equals(item.name())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isErrorCaseLabel(
            final String lexeme, final int offset, final List<PbsEditorialLocation> identity) {
        if (lexeme == null || lexeme.isBlank()) {
            return false;
        }
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.ErrorDecl errorDecl)) {
                continue;
            }
            if (lexeme.equals(errorDecl.name())
                    || !errorDecl.cases().asList().contains(lexeme)) {
                continue;
            }
            if (errorDecl.span() != null && errorDecl.span().contains(offset)) {
                return true;
            }
            final String errorKey = locationKey(errorDecl.span());
            for (final PbsEditorialLocation location : identity) {
                if (location != null
                        && location.span() != null
                        && errorKey.equals(locationKey(location.span()))) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean collides(final String newName, final RenameCursor renameCursor) {
        if (newName == null || newName.equals(renameCursor.originalName())) {
            return false;
        }
        final int offset = (int) renameCursor.placeholder().span().getStart();
        if (isLocalOrParameterIdentity(renameCursor)) {
            return localBindingNames(offset).contains(newName)
                    || topLevelBindingNames.contains(newName);
        }
        var fieldNames = structFieldNames(renameCursor);
        if (!fieldNames.isEmpty()) return fieldNames.contains(newName);
        var methodNames = methodNames(renameCursor);
        if (!methodNames.isEmpty()) return methodNames.contains(newName);
        var caseNames = enumCaseNames(renameCursor);
        if (!caseNames.isEmpty()) return caseNames.contains(newName);
        final var scope = editorialScope.scopeStateAt(offset);
        return topLevelBindingNames.contains(newName)
                || scope.parameterNames().contains(newName)
                || scope.scope().entries().containsKey(newName)
                || ast.topDecls().stream()
                        .filter(declaration -> declaration.span().contains(offset))
                        .flatMap(declaration ->
                                PbsGenericInstantiation.parameters(declaration).stream())
                        .anyMatch(parameter -> parameter.name().equals(newName));
    }

    private boolean isLocalOrParameterIdentity(final RenameCursor renameCursor) {
        final Set<String> keys = locationKeys(renameCursor.identity());
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.FunctionDecl functionDecl)
                    || functionDecl.body() == null) {
                continue;
            }
            for (final var parameter : functionDecl.parameters()) {
                if (keys.contains(locationKey(parameter.span()))) {
                    return true;
                }
            }
            if (containsLetNameSpan(functionDecl.body(), keys)) {
                return true;
            }
        }
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.StructDecl structDecl)) {
                continue;
            }
            for (final var method : structDecl.methods()) {
                if (method.body() == null) {
                    continue;
                }
                for (final var parameter : method.parameters()) {
                    if (keys.contains(locationKey(parameter.span()))) {
                        return true;
                    }
                }
                if (containsLetNameSpan(method.body(), keys)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean containsLetNameSpan(final PbsAst.Block block, final Set<String> keys) {
        if (block == null) {
            return false;
        }
        for (final var statement : block.statements()) {
            if (statement instanceof PbsAst.LetStatement letStatement
                    && letStatement.nameSpan() != null
                    && keys.contains(locationKey(letStatement.nameSpan()))) {
                return true;
            }
            if (statement instanceof PbsAst.IfStatement ifStatement) {
                if (ifStatement.bindingSpan() != null
                        && keys.contains(locationKey(ifStatement.bindingSpan()))) return true;
                if (containsLetNameSpan(ifStatement.thenBlock(), keys)
                        || containsLetNameSpan(ifStatement.elseBlock(), keys)) {
                    return true;
                }
            } else if (statement instanceof PbsAst.ForStatement forStatement) {
                if (containsLetNameSpan(forStatement.body(), keys)) {
                    return true;
                }
            } else if (statement instanceof PbsAst.WhileStatement whileStatement
                    && containsLetNameSpan(whileStatement.body(), keys)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> localBindingNames(final int offset) {
        final LinkedHashSet<String> names = new LinkedHashSet<>();
        final CallableFrame frame = editorialScope.callableFrameAt(offset);
        if (frame == null) {
            return Set.of();
        }
        names.addAll(frame.parameterNames());
        collectLetNames(frame.body(), names);
        return names;
    }

    private void collectLetNames(final PbsAst.Block block, final Set<String> names) {
        if (block == null) {
            return;
        }
        for (final var statement : block.statements()) {
            if (statement instanceof PbsAst.LetStatement letStatement) {
                names.add(letStatement.name());
            } else if (statement instanceof PbsAst.IfStatement ifStatement) {
                if (ifStatement.bindingName() != null) names.add(ifStatement.bindingName());
                collectLetNames(ifStatement.thenBlock(), names);
                collectLetNames(ifStatement.elseBlock(), names);
            } else if (statement instanceof PbsAst.ForStatement forStatement) {
                names.add(forStatement.iteratorName());
                collectLetNames(forStatement.body(), names);
            } else if (statement instanceof PbsAst.WhileStatement whileStatement) {
                collectLetNames(whileStatement.body(), names);
            }
        }
    }

    private Set<String> structFieldNames(final RenameCursor renameCursor) {
        final Set<String> keys = locationKeys(renameCursor.identity());
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.StructDecl structDecl)) {
                continue;
            }
            for (final var field : structDecl.fields()) {
                if (keys.contains(locationKey(field.span()))) {
                    final LinkedHashSet<String> names = new LinkedHashSet<>();
                    for (final var sibling : structDecl.fields()) {
                        names.add(sibling.name());
                    }
                    return names;
                }
            }
        }
        return Set.of();
    }

    private Set<String> methodNames(final RenameCursor renameCursor) {
        final Set<String> keys = locationKeys(renameCursor.identity());
        for (final var topDecl : ast.topDecls()) {
            if (topDecl instanceof PbsAst.StructDecl structDecl
                    && hasMethodIdentity(structDecl.methods(), keys)) {
                final Set<String> names = new LinkedHashSet<>();
                structDecl.methods().forEach(method -> names.add(method.name()));
                return names;
            }
        }
        return Set.of();
    }

    private boolean isImplementationMethodIdentity(final Set<String> keys) {
        for (var declaration : ast.topDecls()) {
            if (declaration instanceof PbsAst.ImplementsDecl implementation) {
                if (hasMethodIdentity(implementation.methods(), keys)) return true;
                var previous = implementation.previousImplementation();
                if (previous != null && hasMethodIdentity(previous.methods(), keys))
                    return true;
            }
        }
        return false;
    }

    private boolean hasMethodIdentity(
            final ReadOnlyList<PbsAst.FunctionDecl> methods, final Set<String> keys) {
        return methods.stream().anyMatch(method -> keys.contains(locationKey(method.span())));
    }

    private Set<String> enumCaseNames(final RenameCursor renameCursor) {
        final Set<String> keys = locationKeys(renameCursor.identity());
        for (final var topDecl : ast.topDecls()) {
            if (!(topDecl instanceof PbsAst.EnumDecl enumDecl)) {
                continue;
            }
            for (final var enumCase : enumDecl.cases()) {
                if (keys.contains(locationKey(enumCase.span()))) {
                    final LinkedHashSet<String> names = new LinkedHashSet<>();
                    for (final var sibling : enumDecl.cases()) {
                        names.add(sibling.name());
                    }
                    return names;
                }
            }
        }
        return Set.of();
    }

    record RenameCursor(
            String originalName,
            PbsEditorialLocation placeholder,
            List<PbsEditorialLocation> identity,
            String refusal) {

        private static RenameCursor refused(final String reason) {
            return new RenameCursor("", null, List.of(), reason);
        }
    }
}
