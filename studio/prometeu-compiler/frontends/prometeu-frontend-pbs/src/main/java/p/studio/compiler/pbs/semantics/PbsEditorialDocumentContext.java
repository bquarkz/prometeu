package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.hasPhysicalSpan;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.intersects;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locationKey;
import static p.studio.compiler.pbs.semantics.PbsEditorialDeclarationLocations.locations;
import static p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.topDeclName;
import static p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.PbsGenericInstantiation.Source;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsPrimitiveTypes;
import p.studio.compiler.pbs.PbsStdlibConstruction;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.ast.PbsTypeTraversal;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.semantics.PbsEditorialCallArguments.ArgumentSite;
import p.studio.compiler.pbs.semantics.PbsEditorialCallArguments.SignatureArguments;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.ScopeState;
import p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.TopDeclSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.BankReference;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService.Completion;
import p.studio.compiler.services.FrontendSignatureCompatibility;
import p.studio.compiler.services.PbsTypeDependencies;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialDocumentContext {
    private static final List<String> KEYWORDS =
            List.of(
                    "fn",
                    "declare",
                    "mixin",
                    "extends",
                    "with",
                    "override",
                    "sealed",
                    "private",
                    "let",
                    "const",
                    "global",
                    "struct",
                    "service",
                    "host",
                    "contract",
                    "enum",
                    "error",
                    "Fn",
                    "if",
                    "else",
                    "switch",
                    "for",
                    "iterate",
                    "from",
                    "until",
                    "step",
                    "while",
                    "break",
                    "continue",
                    "return",
                    "new",
                    "apply",
                    "handle",
                    "some",
                    "none",
                    "ok",
                    "err",
                    "true",
                    "false");

    private final String sourceText;
    private final Runnable check;
    private final PbsAst.File ast;
    private final PbsAst.File semanticAst;
    private final Map<Span, String> genericResolutions;
    private final Map<String, PbsAst.TopDecl> concreteSymbols;
    private final ReadOnlyList<PbsAst.TopDecl> editorialSupplementalTopDecls;
    private final PbsEditorialTokens lexical;
    private final Model model;
    private final PbsEditorialCallArguments callArguments;
    private final PbsFlowTypeOps typeOps = new PbsFlowTypeOps();
    private final PbsEditorialCallCompatibility callCompatibility =
            new PbsEditorialCallCompatibility(typeOps);
    private final PbsFlowExpressionAnalyzer expressionAnalyzer =
            new PbsFlowExpressionAnalyzer(typeOps);
    private final PbsEditorialScope editorialScope;
    private final PbsEditorialDeclarationLocations declarationLocations;
    private final PbsEditorialPresentation presentation;
    private final PbsEditorialArgumentCompletion argumentCompletion;
    private final PbsEditorialSourceDeclarations sourceDeclarations;
    private final PbsEditorialReceivers receivers;
    private final PbsEditorialMembers members;

    PbsEditorialDocumentContext(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext) {
        this(sourceText, ast, supplementalTopDecls, feSurfaceContext, () -> {});
    }

    PbsEditorialDocumentContext(
            final String sourceText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final Runnable check) {
        this.check = check;
        check.run();
        this.sourceText = sourceText == null ? "" : sourceText;
        this.ast = Objects.requireNonNull(ast, "ast");
        final ArrayList<PbsAst.TopDecl> expandedSupplementals =
                new ArrayList<>(
                        supplementalTopDecls == null ? List.of() : supplementalTopDecls.asList());
        var importedSymbols =
                PbsEditorialSourceDeclarations.buildImportedSymbols(
                        ast, expandedSupplementals, check);
        this.editorialSupplementalTopDecls = ReadOnlyList.wrap(expandedSupplementals);
        this.lexical = new PbsEditorialTokens(this.sourceText, check);
        var fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
        this.callArguments = new PbsEditorialCallArguments(lexical, fileId, check);
        var projection =
                PbsGenericInstantiation.needed(ast)
                        || expandedSupplementals.stream()
                                .anyMatch(d ->
                                        !PbsGenericInstantiation.parameters(
                                                                d
                                                                                instanceof
                                                                                PbsAst
                                                                                                .TypeBindingDecl
                                                                                        b
                                                                        ? b.declaration()
                                                                        : d)
                                                        .isEmpty()
                                                && !(d instanceof PbsAst.ContractDecl));
        var concrete = new LinkedHashMap<String, PbsAst.TopDecl>();
        if (projection) {
            var prepared =
                    new PbsGenericInstantiation(
                                    List.of(new Source(ast, editorialSupplementalTopDecls)),
                                    DiagnosticSink.empty(),
                                    feSurfaceContext,
                                    check)
                            .prepare();
            semanticAst = prepared.files().get(ast.span().getFileId());
            genericResolutions = prepared.resolutions();
            for (var d : semanticAst.topDecls())
                if (PbsContractTypes.applicationOrigin(d) != null)
                    concrete.put(PbsGenericInstantiation.name(d), d);
        } else {
            semanticAst = ast;
            genericResolutions = Map.of();
        }
        concreteSymbols = Map.copyOf(concrete);
        var modelSupplemental =
                ReadOnlyList.wrap(
                        editorialSupplementalTopDecls.stream()
                                .filter(d ->
                                        !projection
                                                || PbsGenericInstantiation.parameters(
                                                                d
                                                                                instanceof
                                                                                PbsAst
                                                                                                .TypeBindingDecl
                                                                                        b
                                                                        ? b.declaration()
                                                                        : d)
                                                        .isEmpty())
                                .toList());
        this.model =
                Model.from(
                        semanticAst,
                        modelSupplemental,
                        feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext,
                        DiagnosticSink.empty(),
                        check);
        this.sourceDeclarations =
                new PbsEditorialSourceDeclarations(
                        ast,
                        editorialSupplementalTopDecls,
                        importedSymbols,
                        concreteSymbols,
                        model,
                        check);
        this.presentation =
                new PbsEditorialPresentation(
                        ast,
                        editorialSupplementalTopDecls,
                        model,
                        typeOps,
                        sourceDeclarations::aliasExpandedTypeRef);
        this.argumentCompletion =
                new PbsEditorialArgumentCompletion(
                        model, typeOps, presentation, callArguments, callCompatibility, check);
        this.editorialScope =
                new PbsEditorialScope(
                        ast,
                        semanticAst,
                        model,
                        typeOps,
                        expressionAnalyzer,
                        sourceDeclarations::aliasExpandedTypeRef);
        this.declarationLocations =
                new PbsEditorialDeclarationLocations(ast, lexical, editorialScope);
        this.receivers =
                new PbsEditorialReceivers(
                        ast,
                        semanticAst,
                        lexical,
                        editorialScope,
                        sourceDeclarations,
                        model,
                        check);
        this.members =
                new PbsEditorialMembers(
                        ast, declarationLocations, sourceDeclarations, model, presentation, check);
    }

    Completion completionAt(int offset, FESurfaceContext feSurfaceContext) {
        if (lexical.inCompletionLiteralOrComment(offset)) {
            return new Completion(offset, offset, "", List.of());
        }
        var route = PbsAssetCompletion.at(sourceText, offset, feSurfaceContext, model.romModels);
        if (route != null) return route;
        final var word = lexical.completionWord(offset);
        final int start = word == null ? offset : word.start();
        final int end = word == null ? offset : word.end();
        final String prefix =
                start == offset
                        ? ""
                        : new String(
                                word.lexeme().getBytes(StandardCharsets.UTF_8),
                                0,
                                offset - start,
                                StandardCharsets.UTF_8);
        return new Completion(start, end, prefix, completionCandidates(offset, start, end));
    }

    Completion completionWithBindingsAt(
            int offset, PbsSourceBindings sourceBindings, boolean allowEmptyGeneralPrefix) {
        var visible = applySourceBindings(sourceBindings);
        if (lexical.inCompletionLiteralOrComment(offset))
            return new Completion(offset, offset, "", List.of());
        var word = lexical.completionWord(offset);
        int start = word == null ? offset : word.start();
        int end = word == null ? offset : word.end();
        String prefix =
                start == offset
                        ? ""
                        : new String(
                                word.lexeme().getBytes(StandardCharsets.UTF_8),
                                0,
                                offset - start,
                                StandardCharsets.UTF_8);
        var candidates =
                completionCandidates(
                        offset, start, end, visible, allowEmptyGeneralPrefix || !prefix.isEmpty());
        check.run();
        return new Completion(start, end, prefix, candidates);
    }

    private List<PbsEditorialCompletionCandidate> completionCandidates(
            int offset, int replacementStart, int replacementEnd) {
        return completionCandidates(offset, replacementStart, replacementEnd, null, true);
    }

    private List<PbsEditorialCompletionCandidate> completionCandidates(
            int offset,
            int replacementStart,
            int replacementEnd,
            Set<String> visible,
            boolean allowGeneralCompletions) {
        final Integer previousTokenIndex =
                lexical.previousSignificantTokenIndexAt(replacementStart);
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
            final var scopeState = editorialScope.scopeStateAt(offset);
            if (visible != null && !visibleReceiver(previousTokenIndex)) return List.of();
            if (receivers.isBaseReceiver(previousTokenIndex, scopeState)) {
                return members.baseCompletions(scopeState);
            }
            final TypeView receiverType =
                    receivers.resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
            var receiver = receivers.receiverExpressionBefore(previousTokenIndex);
            var candidates =
                    members.memberCompletions(receiverType, receiver instanceof PbsAst.ThisExpr);
            var argument = argumentSiteAt(replacementStart);
            if (argument == null || receiver == null || receiverType == null) return candidates;
            int receiverStart = (int) receiver.span().getStart();
            var beforeReceiver = lexical.previousSignificantTokenIndexAt(receiverStart);
            if (beforeReceiver == null) return candidates;
            var invocation = callArguments.completedInvocation(replacementEnd);
            var expected =
                    argumentTypes(
                            argument,
                            scopeState,
                            lexical.token(beforeReceiver),
                            receiverStart,
                            invocation == null ? replacementEnd : invocation.close().end());
            return expected.hasSlot()
                    ? argumentCompletion.members(
                            candidates,
                            receiverType,
                            expected.types(),
                            invocation,
                            (arguments, signatures) ->
                                    signatureArgumentTypes(
                                            arguments, scopeState, signatures, false))
                    : List.of();
        }
        if (previousTokenIndex != null
                && Set.of("with", "extends").contains(lexical.token(previousTokenIndex).lexeme())) {
            var mixins = new LinkedHashMap<String, PbsEditorialCompletionCandidate>();
            if (visible != null) {
                for (var entry : model.sourceBindings.declarations().entrySet()) {
                    for (var declaration : entry.getValue()) {
                        if (PbsMixins.isMixin(declaration))
                            mixins.putIfAbsent(
                                    entry.getKey(),
                                    new PbsEditorialCompletionCandidate(
                                            entry.getKey(),
                                            PbsEditorialSymbolKind.STRUCT,
                                            "mixin " + entry.getKey(),
                                            "source"));
                    }
                }
            } else {
                for (var symbols :
                        List.of(
                                sourceDeclarations.topLevelSymbols(),
                                sourceDeclarations.importedSymbols(),
                                sourceDeclarations.supplementalSymbols()))
                    for (var symbol : symbols.values())
                        if (PbsMixins.isMixin(symbol.decl()))
                            mixins.putIfAbsent(
                                    symbol.localName(),
                                    new PbsEditorialCompletionCandidate(
                                            symbol.localName(),
                                            PbsEditorialSymbolKind.STRUCT,
                                            "mixin " + symbol.localName(),
                                            symbol.origin()));
            }
            return List.copyOf(mixins.values());
        }
        if (!allowGeneralCompletions) return List.of();
        var scope = editorialScope.scopeStateAt(offset);
        var candidates = generalCompletions(scope, visible);
        var argument = argumentSiteAt(replacementStart);
        if (argument == null || previousTokenIndex == null) return candidates;
        var previous = lexical.token(previousTokenIndex);
        if (previous.kind() == PbsTokenKind.NEW || previous.kind() == PbsTokenKind.AS)
            return candidates;
        var expected = argumentTypes(argument, scope, previous, replacementStart, replacementEnd);
        return expected.hasSlot()
                ? argumentCompletion.values(
                        candidates,
                        scope,
                        expected.types(),
                        name -> sourceDeclarations.resolveTopDeclSymbol(name).decl())
                : List.of();
    }

    private boolean visibleReceiver(int dot) {
        Predicate<String> visibleType =
                name ->
                        PbsSourceNominalVisibility.isPrimitive(name)
                                || model
                                        .sourceBindings
                                        .declarations()
                                        .getOrDefault(name, List.of())
                                        .stream()
                                        .anyMatch(PbsTypeDependencies::isTypeDecl);
        var root = receivers.receiverExpressionBefore(dot);
        while (true) {
            if (root instanceof PbsAst.MemberExpr member) root = member.receiver();
            else if (root instanceof PbsAst.CallExpr call) root = call.callee();
            else if (root instanceof PbsAst.GroupExpr group) root = group.expression();
            else if (root instanceof PbsAst.IndexExpr index) root = index.receiver();
            else if (root instanceof PbsAst.AsExpr cast) {
                if (cast.contractType() != null && !visibleType.test(cast.contractType().name()))
                    return false;
                root = cast.expression();
            } else break;
        }
        if (root instanceof PbsAst.NewExpr allocation && !visibleType.test(allocation.typeName()))
            return false;
        if (root instanceof PbsAst.IdentifierExpr id && !visibleType.test(id.name())) {
            var symbol = hover((int) id.span().getStart());
            if (symbol.isPresent()
                    && switch (symbol.get().kind()) {
                        case BUILTIN_TYPE, STRUCT, HOST, SERVICE, CONTRACT, ENUM, ERROR -> true;
                        default -> false;
                    }) return false;
        }
        return true;
    }

    Optional<PbsEditorialResolvedSymbol> hoverAt(int offset, boolean bound) {
        check.run();
        Predicate<String> visibleType =
                name ->
                        !bound
                                || PbsSourceNominalVisibility.isPrimitive(name)
                                || model
                                        .sourceBindings
                                        .declarations()
                                        .getOrDefault(name, java.util.List.of())
                                        .stream()
                                        .anyMatch(PbsTypeDependencies::isTypeDecl);
        final Integer index = lexical.identifierTokenIndexAt(offset);
        if (index != null) {
            final Integer previous = lexical.previousSignificantTokenIndex(index);
            if (previous != null && lexical.token(previous).kind() == PbsTokenKind.DOT) {
                var root = receivers.receiverExpressionBefore(previous);
                while (true) {
                    if (root instanceof PbsAst.MemberExpr member) root = member.receiver();
                    else if (root instanceof PbsAst.CallExpr call) root = call.callee();
                    else if (root instanceof PbsAst.GroupExpr group) root = group.expression();
                    else if (root instanceof PbsAst.IndexExpr indexExpr)
                        root = indexExpr.receiver();
                    else if (root instanceof PbsAst.AsExpr cast) {
                        if (cast.contractType() != null
                                && !visibleType.test(cast.contractType().name()))
                            return Optional.empty();
                        root = cast.expression();
                    } else break;
                }
                if (root instanceof PbsAst.NewExpr allocation
                        && !visibleType.test(allocation.typeName())) return Optional.empty();
                if (root instanceof PbsAst.IdentifierExpr id && !visibleType.test(id.name())) {
                    var symbol = hover((int) id.span().getStart());
                    if (symbol.isPresent()
                            && switch (symbol.get().kind()) {
                                case BUILTIN_TYPE, STRUCT, HOST, SERVICE, CONTRACT, ENUM, ERROR ->
                                        true;
                                default -> false;
                            }) return Optional.empty();
                }
            }
        }
        return hover(offset);
    }

    Optional<PbsEditorialResolvedSymbol> hover(int offset) {
        final Integer tokenIndex = lexical.identifierTokenIndexAt(offset);
        if (tokenIndex == null) {
            return Optional.empty();
        }
        final var scopeState = editorialScope.scopeStateAt(offset);
        final var token = lexical.token(tokenIndex);
        var constructorDeclaration = constructorDeclarationHover(tokenIndex);
        if (constructorDeclaration.isPresent()) return constructorDeclaration;
        final var declaration = members.memberDeclarationHover(token.lexeme(), offset);
        if (declaration.isPresent()) return declaration;
        var generic = genericHover(token.lexeme(), offset);
        if (generic.isPresent()) return generic;
        final Integer previousTokenIndex = lexical.previousSignificantTokenIndex(tokenIndex);
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
            var constructor = namedConstructorHover(previousTokenIndex, token.lexeme());
            if (constructor.isPresent()) return constructor;
            if (receivers.isBaseReceiver(previousTokenIndex, scopeState)) {
                return members.baseMemberHover(token.lexeme(), scopeState);
            }
            final TypeView receiverType =
                    receivers.resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
            if (!members.visibleMember(
                    receiverType,
                    token.lexeme(),
                    receivers.receiverExpressionBefore(previousTokenIndex)
                            instanceof PbsAst.ThisExpr)) return Optional.empty();
            return members.resolveMemberHover(receiverType, token.lexeme());
        }
        return resolveSymbolHover(token.lexeme(), tokenIndex, scopeState);
    }

    private Optional<PbsEditorialResolvedSymbol> constructorDeclarationHover(int tokenIndex) {
        var previous = lexical.previousSignificantTokenIndex(tokenIndex);
        if (previous == null || lexical.token(previous).kind() != PbsTokenKind.CTOR)
            return Optional.empty();
        var token = lexical.token(tokenIndex);
        for (var declaration : ast.topDecls()) {
            check.run();
            if (!(declaration instanceof PbsAst.StructDecl owner)
                    || !owner.span().contains(token.start())) continue;
            for (var constructor : owner.ctors()) {
                if (!constructor.name().equals(token.lexeme())
                        || constructor.span().getStart() != lexical.token(previous).start())
                    continue;
                var signature =
                        presentation.signatureFromCtor(
                                owner.name() + "." + constructor.name(), constructor);
                return Optional.of(
                        presentation.constructorSymbolFromTopDecl(
                                new TopDeclSymbol(constructor.name(), owner, "current module"),
                                List.of(signature)));
            }
        }
        return Optional.empty();
    }

    private Optional<PbsEditorialResolvedSymbol> namedConstructorHover(int dot, String name) {
        var typeIndex = lexical.previousSignificantTokenIndex(dot);
        if (typeIndex == null || lexical.token(typeIndex).kind() != PbsTokenKind.IDENTIFIER)
            return Optional.empty();
        var keywordIndex = lexical.previousSignificantTokenIndex(typeIndex);
        if (keywordIndex == null || lexical.token(keywordIndex).kind() != PbsTokenKind.NEW)
            return Optional.empty();
        var typeName = lexical.token(typeIndex).lexeme();
        var owners = constructorDeclarations(typeName);
        if (owners.size() != 1
                || !(owners.getFirst() instanceof PbsAst.StructDecl owner)
                || PbsMixins.isMixin(owner)
                || !PbsStdlibConstruction.allowed(owner, ast, editorialSupplementalTopDecls))
            return Optional.empty();
        var signatures =
                owner.ctors().stream()
                        .filter(constructor -> constructor.name().equals(name))
                        .map(constructor ->
                                presentation.signatureFromCtor(typeName + "." + name, constructor))
                        .toList();
        if (signatures.isEmpty()) return Optional.empty();
        return Optional.of(
                presentation.constructorSymbolFromTopDecl(
                        new TopDeclSymbol(name, owner, typeName), signatures));
    }

    List<BankReference> assetReferences(int assetId) {
        var uses = new ArrayList<BankReference>();
        var explicitStarts = new HashSet<Long>();
        for (var token : lexical.all()) {
            if (token.kind() != PbsTokenKind.ASSET_ROUTE) continue;
            explicitStarts.add((long) token.start());
            int separator = token.lexeme().indexOf('/');
            int end = separator < 0 ? token.lexeme().length() : separator;
            String address = token.lexeme().substring(2, end);
            while (model.resolveAssetId(address) == null && address.lastIndexOf('.') > 0) {
                address = address.substring(0, address.lastIndexOf('.'));
            }
            end = 2 + address.length();
            if (Objects.equals(model.resolveAssetId(address), assetId)) {
                uses.add(
                        new BankReference(
                                new Span(
                                        ast.span().getFileId(), token.start(), token.start() + end),
                                true));
            }
        }
        new PbsAstRewriter() {
            @Override
            public PbsAst.Expression expression(
                    PbsAst.Expression expression, PbsAst.TypeRef expected) {
                if (expression instanceof PbsAst.MemberExpr member
                        && !explicitStarts.contains(member.span().getStart())) {
                    var scope = editorialScope.scopeStateAt((int) member.span().getEnd() - 1);
                    var type =
                            editorialScope.analyzeExpressionType(
                                    member,
                                    scope.scope(),
                                    null,
                                    scope.returnType(),
                                    scope.resultErrorName(),
                                    scope.receiverType());
                    String address =
                            type.kind() == Kind.ROM
                                    ? PbsFlowCallableResolutionAnalyzer.flattenAssetReference(
                                            member)
                                    : type.name();
                    if ((type.kind() == Kind.ROM || type.kind() == Kind.ADDRESSABLE)
                            && address != null
                            && Objects.equals(model.resolveAssetId(address), assetId))
                        uses.add(new BankReference(member.span(), false));
                }
                return super.expression(expression, expected);
            }
        }.file(ast);
        return List.copyOf(uses);
    }

    Optional<PbsEditorialSignatureHelp> signatureHelpAt(
            int offset, PbsSourceBindings sourceBindings, boolean[] incomplete, int[] callRange) {
        return signatureHelpAt(offset, sourceBindings, incomplete, callRange, false);
    }

    Optional<PbsEditorialSignatureHelp> signatureHelpAt(
            int offset,
            PbsSourceBindings sourceBindings,
            boolean[] incomplete,
            int[] callRange,
            boolean constructorIdentity) {
        if (sourceBindings != null) applySourceBindings(sourceBindings);
        check.run();
        final var argument =
                lexical.inSignatureLiteralOrComment(offset)
                        ? null
                        : argumentSiteAt(
                                offset,
                                sourceBindings == null
                                        ? Set.of()
                                        : sourceBindings.suppressedFunctionImports());
        final var callSite = argument == null ? null : callSite(argument);
        if (callSite == null) {
            return Optional.empty();
        }
        callRange[0] = lexical.token(argument.openToken()).start();
        callRange[1] = callArguments.endOfCall(callRange[0]);
        final var scopeState = editorialScope.scopeStateAt(offset);
        final var signatures =
                callSignatures(
                        callSite,
                        argument,
                        scopeState,
                        incomplete,
                        sourceBindings,
                        constructorIdentity);
        if (signatures.isEmpty()) {
            return Optional.empty();
        }
        var arguments = callArguments.read(callRange[0], offset, callRange[1], -1, true);
        boolean constructor =
                callSite.kind() == CallSiteKind.CONSTRUCTOR
                        || callSite.kind() == CallSiteKind.NAMED_CONSTRUCTOR;
        boolean indexedCollection =
                callSite.kind() == CallSiteKind.MEMBER
                        && Set.of("insert", "clearAt", "removeAt", "resize", "reserve")
                                .contains(callSite.name())
                        && model.isSdkIndexedCollection(
                                receivers.resolveReceiverTypeBeforeDot(
                                        callSite.memberDotTokenIndex(), scopeState));
        var candidates = signatures;
        if (!incomplete[0] && !indexedCollection) {
            var entered = arguments.enteredArguments();
            var values = signatureArgumentTypes(entered, scopeState, signatures, constructor);
            candidates =
                    signatures.stream()
                            .map(signature ->
                                    signature.withCompatibility(
                                            callCompatibility.compare(
                                                    signature, entered, values, constructor)))
                            .toList();
        }
        return Optional.of(
                new PbsEditorialSignatureHelp(
                        candidates, 0, arguments.activeParameter(callSite.activeParameter())));
    }

    Set<String> applySourceBindings(PbsSourceBindings sourceBindings) {
        var bindings =
                new LinkedHashMap<String, List<PbsAst.TopDecl>>(sourceBindings.declarations());
        var locals = new LinkedHashMap<String, List<PbsAst.TopDecl>>();
        for (var declaration : ast.topDecls()) {
            check.run();
            PbsSourceBindings.add(locals, topDeclName(declaration), declaration);
        }
        bindings.putAll(locals);
        model.applySourceBindings(new PbsSourceBindings(bindings), ast);
        return bindings.keySet();
    }

    private List<PbsEditorialCompletionCandidate> generalCompletions(
            final ScopeState scopeState, Set<String> visible) {
        final Map<String, PbsEditorialCompletionCandidate> completions = new LinkedHashMap<>();
        if (visible == null && model.hasAssetNamespaceRoot())
            completions.put(
                    "assets",
                    new PbsEditorialCompletionCandidate(
                            "assets", PbsEditorialSymbolKind.FIELD, "Project assets", ""));
        for (final var keyword : KEYWORDS) {
            final String detail =
                    switch (keyword) {
                        case "for" -> "for i: int from start until end { ... }";
                        case "iterate" -> "iterate array using item { ... }";
                        case "until" -> "Exclusive upper bound of a for loop";
                        case "from" -> "Starting value of a for loop";
                        case "step" -> "Optional increment of a for loop";
                        default -> "";
                    };
            completions.put(
                    keyword,
                    new PbsEditorialCompletionCandidate(
                            keyword, PbsEditorialSymbolKind.KEYWORD, detail, ""));
        }
        for (final var parameterName : scopeState.parameterNames()) {
            final TypeView type = scopeState.scope().resolve(parameterName);
            completions.put(
                    parameterName,
                    new PbsEditorialCompletionCandidate(
                            parameterName,
                            PbsEditorialSymbolKind.PARAMETER,
                            presentation.formatType(type),
                            "local parameter"));
        }
        for (final var entry : scopeState.scope().entries().entrySet()) {
            if (scopeState.parameterNames().contains(entry.getKey())
                    || entry.getKey().startsWith("$iterate_")) {
                continue;
            }
            completions.put(
                    entry.getKey(),
                    new PbsEditorialCompletionCandidate(
                            entry.getKey(),
                            PbsEditorialSymbolKind.LOCAL,
                            presentation.formatType(entry.getValue().type()),
                            entry.getValue().mutable()
                                    ? "local mutable binding"
                                    : "local const binding"));
        }
        if (visible != null) {
            for (var entry : model.sourceBindings.declarations().entrySet()) {
                check.run();
                if (entry.getValue().isEmpty()) continue;
                var first = entry.getValue().getFirst();
                var symbol = new TopDeclSymbol(entry.getKey(), first, "source");
                var candidate =
                        first instanceof PbsAst.FunctionDecl && entry.getValue().size() > 1
                                ? presentation.callableCompletion(
                                        symbol.localName(),
                                        PbsEditorialSymbolKind.FUNCTION,
                                        symbol.origin(),
                                        entry.getValue().stream()
                                                .filter(PbsAst.FunctionDecl.class::isInstance)
                                                .flatMap(function ->
                                                        presentation
                                                                .signaturesForTopDecl(function)
                                                                .stream())
                                                .toList())
                                : presentation.completionFromTopDecl(symbol);
                completions.putIfAbsent(entry.getKey(), candidate);
            }
        } else {
            for (final var entry : sourceDeclarations.importedSymbols().entrySet())
                completions.putIfAbsent(
                        entry.getKey(), presentation.completionFromTopDecl(entry.getValue()));
            for (final var entry : sourceDeclarations.supplementalSymbols().entrySet())
                completions.putIfAbsent(
                        entry.getKey(), presentation.completionFromTopDecl(entry.getValue()));
            for (final var entry : sourceDeclarations.topLevelSymbols().entrySet())
                completions.putIfAbsent(
                        entry.getKey(), presentation.completionFromTopDecl(entry.getValue()));
        }
        return List.copyOf(completions.values());
    }

    private Optional<PbsEditorialResolvedSymbol> resolveSymbolHover(
            final String symbolName, final int tokenIndex, final ScopeState scopeState) {
        final Scope.LocalSymbol localSymbol = scopeState.scope().entries().get(symbolName);
        if (localSymbol != null) {
            final var kind =
                    localSymbol.parameter()
                            ? PbsEditorialSymbolKind.PARAMETER
                            : PbsEditorialSymbolKind.LOCAL;
            final var origin =
                    localSymbol.parameter()
                            ? "local parameter"
                            : localSymbol.mutable()
                                    ? "local mutable binding"
                                    : "local const binding";
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            symbolName,
                            kind,
                            presentation.formatType(localSymbol.type()),
                            origin,
                            List.of(),
                            ""));
        }
        final Integer previousTokenIndex = lexical.previousSignificantTokenIndex(tokenIndex);
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.NEW) {
            final TopDeclSymbol topDeclSymbol = sourceDeclarations.resolveTopDeclSymbol(symbolName);
            if (topDeclSymbol != null) {
                return Optional.of(
                        presentation.constructorSymbolFromTopDecl(
                                topDeclSymbol, resolveConstructorSignatures(symbolName)));
            }
        }
        final TopDeclSymbol importedSymbol = sourceDeclarations.importedSymbols().get(symbolName);
        if (importedSymbol != null) {
            return Optional.of(
                    presentation.symbolFromTopDecl(
                            importedSymbol,
                            presentation.signaturesForTopDecl(importedSymbol.decl())));
        }
        final TopDeclSymbol supplementalSymbol =
                sourceDeclarations.supplementalSymbols().get(symbolName);
        if (supplementalSymbol != null) {
            return Optional.of(
                    presentation.symbolFromTopDecl(
                            supplementalSymbol,
                            presentation.signaturesForTopDecl(supplementalSymbol.decl())));
        }
        final TopDeclSymbol topLevelSymbol = sourceDeclarations.topLevelSymbols().get(symbolName);
        if (topLevelSymbol != null) {
            return Optional.of(
                    presentation.symbolFromTopDecl(
                            topLevelSymbol,
                            presentation.signaturesForTopDecl(topLevelSymbol.decl())));
        }
        if (PbsPrimitiveTypes.contains(symbolName)) {
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            symbolName,
                            PbsEditorialSymbolKind.BUILTIN_TYPE,
                            "builtin scalar type",
                            "",
                            List.of(),
                            ""));
        }
        return Optional.empty();
    }

    Span declarationAt(int offset) {
        return declarationLocations.declarationAt(offset);
    }

    List<PbsEditorialLocation> definitionAt(final int offset) {
        return definitionAt(offset, false);
    }

    List<PbsEditorialLocation> definitionAt(final int offset, boolean includeAmbiguousCandidates) {
        final Integer tokenIndex = lexical.identifierTokenIndexAt(offset);
        if (tokenIndex == null) {
            return List.of();
        }
        final var scopeState = editorialScope.scopeStateAt(offset);
        final var token = lexical.token(tokenIndex);
        if (model.sourceBindings != null) {
            var selectedCall = selectedCallAt(offset, scopeState, includeAmbiguousCandidates);
            if (selectedCall != null) return selectedCall;
        }
        var parameter = declarationLocations.typeParameterAt(token.lexeme(), offset);
        if (parameter != null) return List.of(new PbsEditorialLocation(parameter.span()));
        final Integer previousTokenIndex = lexical.previousSignificantTokenIndex(tokenIndex);
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.FN) {
            long start = lexical.token(previousTokenIndex).start();
            for (var declaration : ast.topDecls()) {
                if (declaration instanceof PbsAst.ImplementsDecl implementation
                        && implementation.span().contains(start)) {
                    for (var method : implementation.methods()) {
                        if (method.name().equals(token.lexeme())
                                && method.span().getStart() == start) {
                            return locations(method.span());
                        }
                    }
                }
            }
            for (var d : ast.topDecls())
                if (d instanceof PbsAst.StructDecl owner && owner.span().contains(start)) {
                    for (var method : owner.methods())
                        if (method.name().equals(token.lexeme())
                                && method.span().getFileId().equals(ast.span().getFileId())
                                && method.span().getStart() == start)
                            return locations(method.span());
                }
        }
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.DOT) {
            if (receivers.isBaseReceiver(previousTokenIndex, scopeState)) {
                final var previous = scopeState.implementation().previousImplementation();
                if (previous == null) return List.of();
                return previous.methods().stream()
                        .filter(method -> method.name().equals(token.lexeme()))
                        .flatMap(method -> locations(method.span()).stream())
                        .toList();
            }
            final TypeView receiverType =
                    receivers.resolveReceiverTypeBeforeDot(previousTokenIndex, scopeState);
            final Integer receiver = lexical.previousSignificantTokenIndex(previousTokenIndex);
            if (receiver != null
                    && lexical.token(receiver).kind() == PbsTokenKind.IDENTIFIER
                    && receivers.receiverExpressionBefore(previousTokenIndex)
                            instanceof PbsAst.IdentifierExpr) {
                var targets =
                        resolveSymbolDefinition(
                                lexical.token(receiver).lexeme(),
                                receiver,
                                scopeState,
                                lexical.token(receiver).start());
                var uniqueTargets = new LinkedHashMap<String, PbsEditorialLocation>();
                for (var target : targets)
                    uniqueTargets.putIfAbsent(locationKey(target.span()), target);
                if (uniqueTargets.size() == 1) {
                    var target = uniqueTargets.values().iterator().next();
                    var candidates = new ArrayList<PbsAst.TopDecl>();
                    ast.topDecls().forEach(candidates::add);
                    editorialSupplementalTopDecls.forEach(candidates::add);
                    var result = new LinkedHashMap<String, PbsEditorialLocation>();
                    for (var declaration : candidates) {
                        if (!(declaration instanceof PbsAst.EnumDecl enumeration)
                                || !locationKey(enumeration.span())
                                        .equals(locationKey(target.span()))) continue;
                        for (var entry : enumeration.cases())
                            if (entry.name().equals(token.lexeme()))
                                result.putIfAbsent(
                                        locationKey(entry.span()),
                                        new PbsEditorialLocation(entry.span()));
                    }
                    if (result.size() == 1) return List.copyOf(result.values());
                }
            }
            if (!members.visibleMember(
                    receiverType,
                    token.lexeme(),
                    receivers.receiverExpressionBefore(previousTokenIndex)
                            instanceof PbsAst.ThisExpr)) return List.of();
            return members.resolveMemberDefinition(receiverType, token.lexeme());
        }
        return resolveSymbolDefinition(token.lexeme(), tokenIndex, scopeState, offset);
    }

    List<PbsEditorialLocation> confirmedCallAt(int offset) {
        if (lexical.identifierTokenIndexAt(offset) == null) return List.of();
        var result = selectedCallAt(offset, editorialScope.scopeStateAt(offset), false);
        return result == null ? List.of() : result;
    }

    private List<PbsEditorialLocation> selectedCallAt(
            int offset, ScopeState scopeState, boolean includeAmbiguousCandidates) {
        var token = lexical.token(lexical.identifierTokenIndexAt(offset));
        var index = callSyntax();
        var syntax = index.projectedByStart().get((long) token.start());
        if (syntax == null) syntax = index.byEnd().get((long) token.end());
        if (syntax == null) return null;
        var call = syntax.call();
        var targetSpan = syntax.callee().span();
        var selected = new ArrayList<Span>();
        var expected = syntax.expected() == null ? null : model.typeFrom(syntax.expected());
        if (expected == null
                && syntax.statement() instanceof PbsAst.ReturnStatement returned
                && returned.value() != null
                && returned.value().span().equals(call.span())) expected = scopeState.returnType();
        model.callableSelection =
                (callee, declaration) -> {
                    if (callee.equals(targetSpan) && callee.contains(offset))
                        selected.add(declaration);
                };
        if (includeAmbiguousCandidates)
            model.callableAmbiguity =
                    (callee, declarations) -> {
                        if (callee.equals(targetSpan) && callee.contains(offset))
                            selected.addAll(declarations);
                    };
        try {
            if (syntax.statement() != null) {
                var assignmentAnalyzer =
                        new PbsFlowAssignmentAnalyzer(
                                typeOps, expressionAnalyzer, editorialScope::analyzeNestedBlock);
                var statementAnalyzer =
                        new PbsFlowStatementAnalyzer(
                                typeOps,
                                expressionAnalyzer,
                                assignmentAnalyzer::analyzeAssignmentStatement,
                                PbsFlowStatementAnalyzer.InlineHintCollector.noop());
                var body =
                        new PbsFlowBodyContext(
                                scopeState.scope().copy(),
                                scopeState.returnType(),
                                scopeState.resultErrorName(),
                                scopeState.receiverType(),
                                model,
                                DiagnosticSink.empty());
                statementAnalyzer.analyzeStatement(syntax.statement(), body);
            } else {
                editorialScope.analyzeExpressionType(
                        call,
                        scopeState.scope(),
                        expected,
                        scopeState.returnType(),
                        scopeState.resultErrorName(),
                        scopeState.receiverType());
            }
        } finally {
            model.callableSelection = null;
            model.callableAmbiguity = null;
        }
        var distinct = selected.stream().distinct().toList();
        return distinct.size() == 1 || includeAmbiguousCandidates && distinct.size() > 1
                ? distinct.stream().flatMap(span -> locations(span).stream()).toList()
                : List.of();
    }

    private record CallSyntax(
            PbsAst.Expression call,
            PbsAst.Expression callee,
            PbsAst.TypeRef expected,
            PbsAst.Statement statement) {}

    private record CallSyntaxIndex(
            Map<Long, CallSyntax> byEnd, Map<Long, CallSyntax> projectedByStart) {}

    private CallSyntaxIndex indexedCalls;

    private CallSyntaxIndex callSyntax() {
        if (indexedCalls != null) return indexedCalls;
        var byEnd = new HashMap<Long, CallSyntax>();
        var projectedByStart = new HashMap<Long, CallSyntax>();
        var statements = new ArrayDeque<PbsAst.Statement>();
        new PbsAstRewriter() {
            @Override
            public PbsAst.Statement statement(PbsAst.Statement statement) {
                statements.push(statement);
                try {
                    return super.statement(statement);
                } finally {
                    statements.pop();
                }
            }

            @Override
            public PbsAst.Expression expression(
                    PbsAst.Expression expression, PbsAst.TypeRef expected) {
                check.run();
                var callee =
                        switch (expression) {
                            case PbsAst.CallExpr call -> call.callee();
                            case PbsAst.ApplyExpr apply -> apply.callee();
                            case null, default -> null;
                        };
                if (callee != null && callee.span().getFileId().equals(ast.span().getFileId())) {
                    var item = new CallSyntax(expression, callee, expected, statements.peek());
                    byEnd.put(callee.span().getEnd(), item);
                    if (callee instanceof PbsAst.IdentifierExpr
                            && genericResolutions.containsKey(callee.span()))
                        projectedByStart.put(callee.span().getStart(), item);
                }
                return super.expression(expression, expected);
            }
        }.file(semanticAst);
        indexedCalls = new CallSyntaxIndex(Map.copyOf(byEnd), Map.copyOf(projectedByStart));
        return indexedCalls;
    }

    private Optional<PbsEditorialResolvedSymbol> genericHover(String name, long offset) {
        var parameter = declarationLocations.typeParameterAt(name, offset);
        if (parameter != null)
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            name,
                            PbsEditorialSymbolKind.PARAMETER,
                            "type parameter " + name,
                            "generic declaration",
                            List.of(),
                            ""));
        boolean symbolicScope =
                ast.topDecls().stream()
                        .anyMatch(d ->
                                !PbsGenericInstantiation.parameters(d).isEmpty()
                                        && d.span().contains(offset));
        for (var resolution : genericResolutions.entrySet()) {
            if (symbolicScope) break;
            if (!resolution.getKey().contains(offset)
                    || resolution.getKey().getFileId() == null
                    || !resolution.getKey().getFileId().equals(ast.span().getFileId())
                    || offset >= resolution.getKey().getStart() + name.length()) continue;
            var declaration = concreteSymbols.get(resolution.getValue());
            if (declaration == null) continue;
            var origin = PbsContractTypes.applicationOrigin(declaration);
            return Optional.of(
                    new PbsEditorialResolvedSymbol(
                            origin.display(),
                            presentation.symbolKind(declaration),
                            presentation.symbolKind(declaration).name().toLowerCase(Locale.ROOT)
                                    + " "
                                    + origin.display(),
                            "generic application",
                            presentation.signaturesForTopDecl(declaration),
                            presentation.documentationFromTopDecl(declaration)));
        }
        var references = new ArrayList<PbsAst.TypeRef>();
        for (var declaration : ast.topDecls()) PbsTypeTraversal.visit(declaration, references::add);
        var pending = new ArrayDeque<>(references);
        while (!pending.isEmpty()) {
            var reference = pending.removeFirst();
            if (reference.kind() == PbsAst.TypeRefKind.SIMPLE
                    && reference.name().equals(name)
                    && !reference.arguments().isEmpty()
                    && reference.span().getStart() <= offset
                    && offset < reference.span().getStart() + name.length()
                    && model.contractTypes.isContract(reference)) {
                var instance = model.contractTypes.resolve(reference);
                if (instance != null)
                    return Optional.of(
                            new PbsEditorialResolvedSymbol(
                                    instance.declaration().name(),
                                    PbsEditorialSymbolKind.CONTRACT,
                                    "contract " + instance.declaration().name(),
                                    "contract",
                                    presentation.signaturesForTopDecl(instance.declaration()),
                                    Model.documentationFromAttributes(
                                            instance.declaration().attributes())));
            }
            if (reference.inner() != null) pending.add(reference.inner());
            pending.addAll(reference.arguments().asList());
            reference.fields().forEach(f -> pending.add(f.typeRef()));
        }
        return Optional.empty();
    }

    List<PbsEditorialLocation> usagesMatching(
            final Set<String> identityKeys, final boolean usagesOnly) {
        if (identityKeys == null || identityKeys.isEmpty()) {
            return List.of();
        }
        final FileId fileId = ast.span() == null ? FileId.none() : ast.span().getFileId();
        final LinkedHashMap<String, PbsEditorialLocation> usages = new LinkedHashMap<>();
        for (final PbsToken token : lexical.all()) {
            if (token.kind() != PbsTokenKind.IDENTIFIER) {
                continue;
            }
            if (!intersects(definitionAt(token.start()), identityKeys)
                    || usagesOnly && declarationLocations.declarationAt(token.start()) != null) {
                continue;
            }
            final Span usageSpan = new Span(fileId, token.start(), token.end());
            if (!hasPhysicalSpan(usageSpan)) {
                continue;
            }
            usages.putIfAbsent(locationKey(usageSpan), new PbsEditorialLocation(usageSpan));
        }
        return List.copyOf(usages.values());
    }

    private List<PbsEditorialLocation> resolveSymbolDefinition(
            final String symbolName,
            final int tokenIndex,
            final ScopeState scopeState,
            final int offset) {
        if (scopeState.parameterNames().contains(symbolName)) {
            return declarationLocations.parameterLocations(symbolName, offset);
        }
        final Scope.LocalSymbol localSymbol = scopeState.scope().entries().get(symbolName);
        if (localSymbol != null) {
            return declarationLocations.localLocations(symbolName, offset);
        }
        final Integer previousTokenIndex = lexical.previousSignificantTokenIndex(tokenIndex);
        if (model.sourceBindings != null) {
            var declarations =
                    model.sourceBindings.declarations().getOrDefault(symbolName, List.of());
            var locations = new ArrayList<PbsEditorialLocation>();
            for (var declaration : declarations) {
                var symbol = new TopDeclSymbol(symbolName, declaration, "");
                locations.addAll(
                        previousTokenIndex != null
                                        && lexical.token(previousTokenIndex).kind()
                                                == PbsTokenKind.NEW
                                ? constructorLocations(symbol)
                                : topDeclLocations(symbol));
            }
            return List.copyOf(locations);
        }
        if (previousTokenIndex != null
                && lexical.token(previousTokenIndex).kind() == PbsTokenKind.NEW) {
            return constructorLocations(sourceDeclarations.resolveTopDeclSymbol(symbolName));
        }
        final TopDeclSymbol importedSymbol = sourceDeclarations.importedSymbols().get(symbolName);
        if (importedSymbol != null) {
            return topDeclLocations(importedSymbol);
        }
        final TopDeclSymbol supplementalSymbol =
                sourceDeclarations.supplementalSymbols().get(symbolName);
        if (supplementalSymbol != null) {
            return topDeclLocations(supplementalSymbol);
        }
        final TopDeclSymbol topLevelSymbol = sourceDeclarations.topLevelSymbols().get(symbolName);
        if (topLevelSymbol != null) {
            return topDeclLocations(topLevelSymbol);
        }
        return List.of();
    }

    private List<PbsEditorialLocation> constructorLocations(final TopDeclSymbol topDeclSymbol) {
        if (topDeclSymbol == null) {
            return List.of();
        }
        if (topDeclSymbol.decl() instanceof PbsAst.StructDecl structDecl) {
            if (structDecl.ctors().isEmpty()) {
                return locations(structDecl.span());
            }
            final ArrayList<Span> ctorSpans = new ArrayList<>();
            for (final var ctor : structDecl.ctors()) {
                ctorSpans.add(ctor.span());
            }
            return locations(ctorSpans.toArray(Span[]::new));
        }
        return topDeclLocations(topDeclSymbol);
    }

    private List<PbsEditorialLocation> topDeclLocations(final TopDeclSymbol topDeclSymbol) {
        if (topDeclSymbol == null) {
            return List.of();
        }
        return locations(topDeclSymbol.decl().span());
    }

    private List<PbsEditorialSignature> callSignatures(
            CallSite callSite,
            ArgumentSite argument,
            ScopeState scopeState,
            boolean[] incomplete,
            PbsSourceBindings capturedBindings,
            boolean constructorIdentity) {
        return switch (callSite.kind()) {
            case FUNCTION -> {
                if (capturedBindings != null
                        && capturedBindings.suppressedFunctionImports().contains(callSite.name())) {
                    if (scopeState.scope().resolve(callSite.name()) == null) {
                        incomplete[0] = true;
                        yield List.of();
                    }
                    if (argument.suppressedGenericFunction() != null) yield List.of();
                }
                yield resolveCallableSignatures(
                        callSite.name(), lexical.token(argument.openToken()).start(), scopeState);
            }
            case VALUE -> {
                var type = receivers.resolveReceiverTypeBeforeDot(argument.openToken(), scopeState);
                yield type.kind() == Kind.FN
                        ? List.of(presentation.signatureFromFnValue("Fn", type))
                        : List.of();
            }
            case MEMBER -> {
                if (receivers.isBaseReceiver(callSite.memberDotTokenIndex(), scopeState)) {
                    yield members.baseMemberHover(callSite.name(), scopeState)
                            .map(PbsEditorialResolvedSymbol::signatures)
                            .orElse(List.of());
                }
                final TypeView receiverType =
                        receivers.resolveReceiverTypeBeforeDot(
                                callSite.memberDotTokenIndex(), scopeState);
                yield members.resolveMemberSignatures(receiverType, callSite.name(), incomplete);
            }
            case CONSTRUCTOR, NAMED_CONSTRUCTOR, UNRESOLVED_GENERIC_CONSTRUCTOR ->
                    resolveConstructorCallSignatures(
                            callSite, argument, incomplete, capturedBindings, constructorIdentity);
        };
    }

    private List<PbsEditorialSignature> resolveCallableSignatures(
            final String callableName, int callOpen, final ScopeState scopeState) {
        var applied = concreteSymbols.get(callableName);
        if (applied instanceof PbsAst.FunctionDecl)
            return presentation.signaturesForTopDecl(applied);

        var callee =
                new PbsAst.IdentifierExpr(
                        callableName, new Span(ast.span().getFileId(), callOpen, callOpen));
        var target =
                expressionAnalyzer.analyzeExpression(
                        callee,
                        scopeState.scope(),
                        null,
                        scopeState.returnType(),
                        scopeState.resultErrorName(),
                        scopeState.receiverType(),
                        model,
                        DiagnosticSink.empty(),
                        ExprUse.CALL_TARGET,
                        true,
                        editorialScope::analyzeNestedBlock);
        if (target.type().kind() == Kind.FN) {
            return List.of(presentation.signatureFromFnValue(callableName, target.type()));
        }
        if (target.callables().isEmpty()) return List.of();

        // Keep the authored presentation for the declarations selected by the
        // semantic model, even when a type in that declaration is still unknown.
        var declarations =
                model.sourceBindings == null
                        ? Stream.concat(
                                        ast.topDecls().stream(),
                                        editorialSupplementalTopDecls.stream())
                                .toList()
                        : model.sourceBindings.declarations().getOrDefault(callableName, List.of());
        return target.callables().stream()
                .map(callable ->
                        declarations.stream()
                                .filter(decl ->
                                        decl instanceof PbsAst.FunctionDecl
                                                && decl.span().equals(callable.span()))
                                .findFirst()
                                .map(decl ->
                                        presentation
                                                .signaturesForTopDecl(decl)
                                                .getFirst()
                                                .withParameterTypes(callable.inputTypes()))
                                .orElseGet(() ->
                                        presentation
                                                .signaturesFromCallables(List.of(callable))
                                                .getFirst()))
                .map(signature -> signature.withCallableAlias(callableName))
                .toList();
    }

    private List<PbsEditorialSignature> resolveConstructorSignatures(final String typeName) {
        var owners = constructorDeclarations(typeName);
        return owners.size() == 1
                ? presentation.constructorSignaturesForTopDecl(owners.getFirst())
                : List.of();
    }

    private List<PbsEditorialSignature> resolveConstructorCallSignatures(
            CallSite site,
            ArgumentSite argument,
            boolean[] incomplete,
            PbsSourceBindings capturedBindings,
            boolean constructorIdentity) {
        var writtenType = writtenConstructorType(site, argument);
        if (capturedBindings != null
                && capturedBindings.suppressedTypeImports().contains(writtenType)) {
            incomplete[0] = true;
            return List.of();
        }
        var writtenOwners = constructorDeclarations(writtenType);
        if (capturedBindings != null) {
            // Local bindings in the editorial model replace captured bindings by name.
            // A competing captured type still makes the constructor owner ambiguous.
            var capturedOwners =
                    capturedBindings.declarations().getOrDefault(writtenType, List.of()).stream()
                            .filter(PbsEditorialDocumentContext::isConstructorOwnerType);
            writtenOwners =
                    Stream.concat(writtenOwners.stream(), capturedOwners).distinct().toList();
        }
        if (writtenOwners.size() > 1) {
            incomplete[0] = true;
            return List.of();
        }
        if (site.kind() == CallSiteKind.UNRESOLVED_GENERIC_CONSTRUCTOR) return List.of();
        var owners =
                writtenType.equals(site.name())
                        ? writtenOwners
                        : constructorDeclarations(site.name());
        if (owners.size() != 1) return List.of();
        var owner = owners.getFirst();
        if (site.kind() == CallSiteKind.CONSTRUCTOR)
            return presentation.constructorSignaturesForTopDecl(owner);
        if (!(owner instanceof PbsAst.StructDecl struct)
                || PbsMixins.isMixin(struct)
                || !PbsStdlibConstruction.allowed(struct, ast, editorialSupplementalTopDecls))
            return List.of();

        var display =
                struct.applicationOrigin() == null
                        ? struct.name()
                        : struct.applicationOrigin().display();
        return struct.ctors().stream()
                .filter(ctor -> ctor.name().equals(site.constructorName()))
                .map(ctor -> {
                    var signature =
                            presentation.signatureFromCtor(
                                    display + "." + site.constructorName(), ctor);
                    return constructorIdentity
                            ? signature.withResource("", ctor.span())
                            : presentation.withConstructorDocumentation(signature, struct);
                })
                .distinct()
                .toList();
    }

    private List<PbsAst.TopDecl> constructorDeclarations(final String typeName) {
        var applied = concreteSymbols.get(typeName);
        if (applied != null) return List.of(applied);
        if (model.sourceBindings != null)
            return model.sourceBindings.declarations().getOrDefault(typeName, List.of()).stream()
                    .filter(PbsEditorialDocumentContext::isConstructorOwnerType)
                    .toList();
        final TopDeclSymbol importedSymbol = sourceDeclarations.importedSymbols().get(typeName);
        if (importedSymbol != null && isConstructorOwnerType(importedSymbol.decl()))
            return List.of(importedSymbol.decl());
        final TopDeclSymbol topLevelSymbol = sourceDeclarations.topLevelSymbols().get(typeName);
        if (topLevelSymbol != null)
            return ast.topDecls().stream()
                    .filter(decl ->
                            isConstructorOwnerType(decl) && typeName.equals(topDeclName(decl)))
                    .toList();
        final TopDeclSymbol supplementalSymbol =
                sourceDeclarations.supplementalSymbols().get(typeName);
        return supplementalSymbol == null ? List.of() : List.of(supplementalSymbol.decl());
    }

    private static boolean isConstructorOwnerType(PbsAst.TopDecl declaration) {
        return PbsTypeDependencies.isTypeDecl(declaration)
                && !(declaration instanceof PbsAst.HostDecl);
    }

    private ArgumentSite argumentSiteAt(int offset) {
        return argumentSiteAt(offset, Set.of());
    }

    private ArgumentSite argumentSiteAt(int offset, Set<String> suppressedFunctions) {
        return callArguments.siteAt(
                offset,
                open -> suppressedGenericFunctionAt(open, suppressedFunctions),
                callee ->
                        explicitGenericAt(lexical.token(callee)) != null
                                || writtenGenericConstructorType(callee) != null);
    }

    private String suppressedGenericFunctionAt(int open, Set<String> suppressedFunctions) {
        if (suppressedFunctions.isEmpty()) return null;
        var before = lexical.previousSignificantTokenIndex(open);
        if (before == null || lexical.token(before).kind() != PbsTokenKind.GREATER) return null;
        return receivers.receiverExpressionBefore(open) instanceof PbsAst.IdentifierExpr id
                        && suppressedFunctions.contains(id.authoredName())
                ? id.authoredName()
                : null;
    }

    private ArgumentExpectation argumentTypes(
            ArgumentSite argument, ScopeState scope, PbsToken previous, int start, int end) {
        var open = lexical.token(argument.openToken());
        // The outer parameter type constrains the whole argument, not an operand
        // inside an operator expression or the receiver of a member access.
        if (argument.nested() || previous != open && previous.kind() != PbsTokenKind.COMMA)
            return ArgumentExpectation.UNKNOWN;
        var next =
                lexical.all().stream()
                        .filter(token ->
                                token.start() >= end && token.kind() != PbsTokenKind.COMMENT)
                        .findFirst()
                        .orElseThrow();
        if (switch (next.kind()) {
            case RIGHT_PAREN, COMMA, SEMICOLON, RIGHT_BRACE, EOF -> false;
            default -> true;
        }) return ArgumentExpectation.UNKNOWN;
        var incomplete = new boolean[1];
        var call = callSite(argument);
        if (call == null) return ArgumentExpectation.UNKNOWN;
        var signatures = callSignatures(call, argument, scope, incomplete, null, false);
        if (incomplete[0] || signatures.isEmpty()) return ArgumentExpectation.UNKNOWN;

        int callOpen = open.start();
        var arguments =
                callArguments.read(
                        callOpen, start, callArguments.endOfCall(callOpen), end, end >= start);
        int index =
                arguments.parameterIndex() < 0 ? argument.parameter() : arguments.parameterIndex();
        boolean constructor =
                call.kind() == CallSiteKind.CONSTRUCTOR
                        || call.kind() == CallSiteKind.NAMED_CONSTRUCTOR;
        var preceding =
                new SignatureArguments(
                        ReadOnlyList.wrap(arguments.expressions().stream().limit(index).toList()),
                        false,
                        true,
                        false,
                        index);
        var values = signatureArgumentTypes(preceding, scope, signatures, constructor);
        var prefixCandidates =
                signatures.stream()
                        .filter(signature ->
                                callCompatibility.compare(signature, preceding, values, constructor)
                                        != FrontendSignatureCompatibility.INCOMPATIBLE)
                        .toList();
        var candidates =
                narrowByFollowingArguments(arguments, index, scope, prefixCandidates, constructor);
        var types = new LinkedHashSet<TypeView>();
        for (var signature : candidates) {
            check.run();
            var inputs = signature.parameterTypes();
            if (inputs.size() != signature.parameterLabels().size())
                return ArgumentExpectation.UNKNOWN;
            if (!constructor && inputs.size() == 1 && inputs.getFirst().kind() == Kind.TUPLE) {
                if (index == 0 && arguments.expressions().size() <= 1) types.add(inputs.getFirst());
                inputs = inputs.getFirst().tupleFields().stream().map(TupleField::type).toList();
            } else if (!constructor
                    && inputs.size() > 1
                    && index == 0
                    && arguments.expressions().size() <= 1) {
                types.add(
                        TypeView.tuple(
                                inputs.stream().map(type -> new TupleField(null, type)).toList()));
            }
            if (index < inputs.size()) types.add(inputs.get(index));
        }
        return types.stream().allMatch(callCompatibility::isKnownSignatureType)
                ? new ArgumentExpectation(List.copyOf(types), !types.isEmpty())
                : ArgumentExpectation.UNKNOWN;
    }

    private List<PbsEditorialSignature> narrowByFollowingArguments(
            SignatureArguments arguments,
            int activeIndex,
            ScopeState scope,
            List<PbsEditorialSignature> candidates,
            boolean constructor) {
        if (!arguments.closed()
                || arguments.expressions().size() <= activeIndex + 1
                || candidates.size() < 2) return candidates;
        var values = signatureArgumentTypes(arguments, scope, candidates, constructor, activeIndex);
        int evidenceEnd = values.size();
        // A draft after the cursor only constrains a call through known argument types.
        while (evidenceEnd > activeIndex + 1
                && !callCompatibility.isKnownSignatureType(values.get(evidenceEnd - 1)))
            evidenceEnd--;
        if (evidenceEnd == activeIndex + 1) return candidates;
        var knownRange = values.subList(0, evidenceEnd);
        var draft =
                new SignatureArguments(arguments.expressions(), false, false, true, activeIndex);
        var compatible =
                candidates.stream()
                        .filter(signature ->
                                callCompatibility.compare(signature, draft, knownRange, constructor)
                                        != FrontendSignatureCompatibility.INCOMPATIBLE)
                        .toList();
        return compatible.isEmpty() ? candidates : compatible;
    }

    private String explicitGenericAt(PbsToken token) {
        for (var resolution : genericResolutions.entrySet()) {
            check.run();
            if (resolution.getKey().getEnd() == token.end()
                    && concreteSymbols.containsKey(resolution.getValue()))
                return resolution.getValue();
        }
        return null;
    }

    private String writtenGenericConstructorType(int close) {
        if (lexical.token(close).kind() != PbsTokenKind.GREATER) return null;
        int depth = 1;
        for (var index = lexical.previousSignificantTokenIndex(close);
                index != null;
                index = lexical.previousSignificantTokenIndex(index)) {
            check.run();
            switch (lexical.token(index).kind()) {
                case GREATER -> depth++;
                case LESS -> {
                    if (--depth != 0) continue;
                    var owner = lexical.previousSignificantTokenIndex(index);
                    if (owner == null || lexical.token(owner).kind() != PbsTokenKind.IDENTIFIER)
                        return null;
                    var introducer = lexical.previousSignificantTokenIndex(owner);
                    return introducer != null
                                    && lexical.token(introducer).kind() == PbsTokenKind.NEW
                            ? lexical.token(owner).lexeme()
                            : null;
                }
                case SEMICOLON, LEFT_BRACE, RIGHT_BRACE, NEW -> {
                    return null;
                }
                default -> {}
            }
        }
        return null;
    }

    private String writtenConstructorType(CallSite site, ArgumentSite argument) {
        int afterType =
                site.memberDotTokenIndex() >= 0 ? site.memberDotTokenIndex() : argument.openToken();
        var typeEnd = lexical.previousSignificantTokenIndex(afterType);
        if (typeEnd != null) {
            if (lexical.token(typeEnd).kind() == PbsTokenKind.IDENTIFIER)
                return lexical.token(typeEnd).lexeme();
            var name = writtenGenericConstructorType(typeEnd);
            if (name != null) return name;
        }
        return site.name();
    }

    private CallSite callSite(ArgumentSite argument) {
        var activeParameter = argument.parameter();
        if (argument.suppressedGenericFunction() != null)
            return new CallSite(
                    CallSiteKind.FUNCTION,
                    argument.suppressedGenericFunction(),
                    activeParameter,
                    -1);
        var calleeIndex = lexical.previousSignificantTokenIndex(argument.openToken());
        if (calleeIndex == null) return null;
        var calleeToken = lexical.token(calleeIndex);
        if (calleeToken.kind() == PbsTokenKind.GREATER
                || calleeToken.kind() == PbsTokenKind.GREATER_EQUAL) {
            var name = explicitGenericAt(calleeToken);
            if (name != null)
                return new CallSite(
                        concreteSymbols.get(name) instanceof PbsAst.StructDecl
                                ? CallSiteKind.CONSTRUCTOR
                                : CallSiteKind.FUNCTION,
                        name,
                        activeParameter,
                        -1);
            var writtenOwner = writtenGenericConstructorType(calleeIndex);
            if (writtenOwner != null)
                return new CallSite(
                        CallSiteKind.UNRESOLVED_GENERIC_CONSTRUCTOR,
                        writtenOwner,
                        activeParameter,
                        -1);
        }
        if (calleeToken.kind() != PbsTokenKind.IDENTIFIER) {
            return switch (calleeToken.kind()) {
                case RIGHT_PAREN, RIGHT_BRACKET, BANG ->
                        new CallSite(CallSiteKind.VALUE, "Fn", activeParameter, -1);
                default -> null;
            };
        }
        final Integer maybeDotIndex = lexical.previousSignificantTokenIndex(calleeIndex);
        if (maybeDotIndex != null && lexical.token(maybeDotIndex).kind() == PbsTokenKind.DOT) {
            var ownerIndex = lexical.previousSignificantTokenIndex(maybeDotIndex);
            if (ownerIndex != null)
                for (var resolution : genericResolutions.entrySet())
                    if (resolution.getKey().getEnd() == lexical.token(ownerIndex).end()
                            && concreteSymbols.get(resolution.getValue())
                                    instanceof PbsAst.StructDecl)
                        return new CallSite(
                                CallSiteKind.NAMED_CONSTRUCTOR,
                                resolution.getValue(),
                                activeParameter,
                                maybeDotIndex,
                                calleeToken.lexeme());
            if (ownerIndex != null) {
                var writtenOwner = writtenGenericConstructorType(ownerIndex);
                if (writtenOwner != null)
                    return new CallSite(
                            CallSiteKind.UNRESOLVED_GENERIC_CONSTRUCTOR,
                            writtenOwner,
                            activeParameter,
                            maybeDotIndex);
                var beforeOwner = lexical.previousSignificantTokenIndex(ownerIndex);
                if (beforeOwner != null && lexical.token(beforeOwner).kind() == PbsTokenKind.NEW)
                    return new CallSite(
                            CallSiteKind.NAMED_CONSTRUCTOR,
                            lexical.token(ownerIndex).lexeme(),
                            activeParameter,
                            maybeDotIndex,
                            calleeToken.lexeme());
            }
            return new CallSite(
                    CallSiteKind.MEMBER, calleeToken.lexeme(), activeParameter, maybeDotIndex);
        }
        if (maybeDotIndex != null && lexical.token(maybeDotIndex).kind() == PbsTokenKind.NEW) {
            // Contextual construction records the application on the whole
            // NewExpr span rather than on an explicit angular type suffix.
            for (var resolution : genericResolutions.entrySet())
                if (resolution.getKey().getStart() == lexical.token(maybeDotIndex).start()
                        && resolution.getKey().getEnd() >= calleeToken.end()
                        && concreteSymbols.get(resolution.getValue()) instanceof PbsAst.StructDecl)
                    return new CallSite(
                            CallSiteKind.CONSTRUCTOR, resolution.getValue(), activeParameter, -1);
            return new CallSite(
                    CallSiteKind.CONSTRUCTOR, calleeToken.lexeme(), activeParameter, -1);
        }
        return new CallSite(CallSiteKind.FUNCTION, calleeToken.lexeme(), activeParameter, -1);
    }

    private List<TypeView> signatureArgumentTypes(
            SignatureArguments arguments,
            ScopeState scope,
            List<PbsEditorialSignature> candidates,
            boolean constructor) {
        return signatureArgumentTypes(arguments, scope, candidates, constructor, -1);
    }

    private List<TypeView> signatureArgumentTypes(
            SignatureArguments arguments,
            ScopeState scope,
            List<PbsEditorialSignature> candidates,
            boolean constructor,
            int ignoredIndex) {
        // Overloaded calls infer their inputs before selecting an overload. A sole
        // callable supplies its positional expected types, including to nested expressions.
        var contextualCandidates =
                constructor
                        ? candidates.stream()
                                .filter(signature ->
                                        arguments.closed()
                                                ? signature.parameterLabels().size()
                                                        == arguments.expressions().size()
                                                : signature.parameterLabels().size()
                                                        >= arguments.expressions().size())
                                .toList()
                        : candidates;
        var expectedInputs =
                contextualCandidates.size() == 1
                        ? contextualCandidates.getFirst().parameterTypes()
                        : List.<TypeView>of();
        int argumentCount = arguments.expressions().size() + (arguments.nextArgument() ? 1 : 0);
        var types = new ArrayList<TypeView>(arguments.expressions().size());
        for (int i = 0; i < arguments.expressions().size(); i++) {
            check.run();
            if (i == ignoredIndex) {
                types.add(TypeView.unknown());
                continue;
            }
            var expected =
                    constructor
                            ? i < expectedInputs.size() ? expectedInputs.get(i) : null
                            : typeOps.expectedCallArgumentType(expectedInputs, argumentCount, i);
            var diagnostics = DiagnosticSink.empty();
            var type =
                    expressionAnalyzer
                            .analyzeExpression(
                                    arguments.expressions().get(i),
                                    scope.scope().copy(),
                                    expected,
                                    scope.returnType(),
                                    scope.resultErrorName(),
                                    scope.receiverType(),
                                    model,
                                    diagnostics,
                                    ExprUse.VALUE,
                                    true,
                                    editorialScope::analyzeNestedBlock)
                            .type();
            types.add(diagnostics.hasErrors() ? TypeView.unknown() : type);
        }
        return types;
    }

    private List<PbsEditorialLocation> renameIdentityAt(int tokenIndex) {
        final var token = lexical.token(tokenIndex);
        final var declaration = declarationLocations.declarationAt(token.start());
        if (declaration != null) {
            final var topLevel = sourceDeclarations.resolveTopDeclSymbol(token.lexeme());
            if (topLevel != null
                    && topLevel.decl() instanceof PbsAst.FunctionDecl
                    && ast.topDecls().stream()
                            .anyMatch(candidate ->
                                    candidate instanceof PbsAst.FunctionDecl
                                            && locationKey(declaration)
                                                    .equals(locationKey(candidate.span())))) {
                return topDeclLocations(topLevel);
            }
            return locations(declaration);
        }
        final var previous = lexical.previousSignificantTokenIndex(tokenIndex);
        if (previous != null && lexical.token(previous).kind() == PbsTokenKind.NEW) {
            final var type = sourceDeclarations.resolveTopDeclSymbol(token.lexeme());
            if (type != null && type.decl() instanceof PbsAst.StructDecl)
                return topDeclLocations(type);
        }
        return definitionAt(token.start());
    }

    PbsEditorialDocumentRename renameSupport() {
        return new PbsEditorialDocumentRename(
                ast,
                lexical,
                editorialScope,
                declarationLocations,
                this::renameIdentityAt,
                sourceDeclarations.topLevelBindingNames());
    }

    private record ArgumentExpectation(List<TypeView> types, boolean hasSlot) {
        private static final ArgumentExpectation UNKNOWN = new ArgumentExpectation(List.of(), true);
    }

    private enum CallSiteKind {
        FUNCTION,
        VALUE,
        MEMBER,
        CONSTRUCTOR,
        NAMED_CONSTRUCTOR,
        UNRESOLVED_GENERIC_CONSTRUCTOR
    }

    private record CallSite(
            CallSiteKind kind,
            String name,
            int activeParameter,
            int memberDotTokenIndex,
            String constructorName) {
        private CallSite(
                CallSiteKind kind, String name, int activeParameter, int memberDotTokenIndex) {
            this(kind, name, activeParameter, memberDotTokenIndex, null);
        }
    }
}
