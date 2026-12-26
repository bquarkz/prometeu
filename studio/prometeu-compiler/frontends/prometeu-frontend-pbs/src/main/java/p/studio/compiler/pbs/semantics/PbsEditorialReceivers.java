package p.studio.compiler.pbs.semantics;

import static p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.*;

import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.ast.PbsAstRewriter;
import p.studio.compiler.pbs.lexer.PbsToken;
import p.studio.compiler.pbs.lexer.PbsTokenKind;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.ScopeState;
import p.studio.compiler.pbs.semantics.PbsEditorialSourceDeclarations.TopDeclSymbol;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsEditorialReceivers {
    private final PbsAst.File ast;
    private final PbsAst.File semanticAst;
    private final PbsEditorialTokens lexical;
    private final PbsEditorialScope editorialScope;
    private final PbsEditorialSourceDeclarations sourceDeclarations;
    private final Model model;
    private final Runnable check;

    PbsEditorialReceivers(
            PbsAst.File ast,
            PbsAst.File semanticAst,
            PbsEditorialTokens lexical,
            PbsEditorialScope editorialScope,
            PbsEditorialSourceDeclarations sourceDeclarations,
            Model model,
            Runnable check) {
        this.ast = ast;
        this.semanticAst = semanticAst;
        this.lexical = lexical;
        this.editorialScope = editorialScope;
        this.sourceDeclarations = sourceDeclarations;
        this.model = model;
        this.check = check;
    }

    TypeView resolveReceiverTypeBeforeDot(
            final int dotTokenIndex, final ScopeState scopeState) {
        final PbsAst.Expression receiver = receiverExpressionBefore(dotTokenIndex);
        if (receiver != null) {
            return editorialScope.analyzeExpressionType(
                    receiver,
                    scopeState.scope(),
                    null,
                    scopeState.returnType(),
                    scopeState.resultErrorName(),
                    scopeState.receiverType());
        }
        final List<String> segments = lexical.resolveChainSegmentsEndingAt(dotTokenIndex - 1);
        if (segments.isEmpty()) {
            return TypeView.unknown();
        }
        TypeView current = resolveBaseChainType(segments.getFirst(), scopeState);
        for (int index = 1; index < segments.size(); index += 1) {
            current = resolveChainMemberType(current, segments.get(index));
        }
        return current;
    }

    PbsAst.Expression receiverExpressionBefore(final int separatorIndex) {
        var receivers = new ArrayList<PbsAst.Expression>();
        var before = lexical.previousSignificantTokenIndex(separatorIndex);
        if (before != null) {
            var endingAt = lexical.token(before).end();
            boolean call = lexical.token(separatorIndex).kind() == PbsTokenKind.LEFT_PAREN;
            var visitor =
                    new PbsAstRewriter() {
                        @Override
                        public PbsAst.Expression expression(
                                PbsAst.Expression e, PbsAst.TypeRef expected) {
                            check.run();
                            if (call
                                    && e instanceof PbsAst.CallExpr application
                                    && application.callee().span().getEnd() == endingAt)
                                receivers.add(application.callee());
                            if (!call
                                    && e instanceof PbsAst.MemberExpr m
                                    && m.receiver().span().getEnd() == endingAt)
                                receivers.add(m.receiver());
                            return super.expression(e, expected);
                        }
                    };
            visitor.file(semanticAst);
            if (!receivers.isEmpty()) return receivers.getFirst();
        }
        // Locate only the fragment boundary here; grammar and overload selection
        // remain in the existing PBS parser and flow expression analyzer.
        int start = separatorIndex;
        int depth = 0;
        for (int index = separatorIndex - 1; index >= 0; index--) {
            final var kind = lexical.token(index).kind();
            if (kind == PbsTokenKind.COMMENT) {
                start = index;
                continue;
            }
            if (kind == PbsTokenKind.RIGHT_PAREN) {
                depth++;
            } else if (kind == PbsTokenKind.LEFT_PAREN) {
                if (depth == 0) break;
                depth--;
            } else if (depth == 0
                    && kind != PbsTokenKind.IDENTIFIER
                    && kind != PbsTokenKind.DOT
                    && kind != PbsTokenKind.THIS
                    && kind != PbsTokenKind.NEW) {
                break;
            }
            start = index;
        }
        if (start == separatorIndex || depth != 0) return null;
        final var fragment = new ArrayList<PbsToken>();
        for (int index = start; index < separatorIndex; index++)
            fragment.add(lexical.token(index));
        final int end = lexical.token(separatorIndex).start();
        fragment.add(new PbsToken(PbsTokenKind.EOF, "", end, end));
        return PbsParser.parseExpression(
                ReadOnlyList.wrap(fragment), ast.span().getFileId(), DiagnosticSink.empty());
    }

    private TypeView resolveBaseChainType(final String baseName, final ScopeState scopeState) {
        if ("this".equals(baseName)) {
            return scopeState.receiverType() == null
                    ? TypeView.unknown()
                    : scopeState.receiverType();
        }
        final TypeView localType = scopeState.scope().resolve(baseName);
        if (localType != null) {
            return localType;
        }
        final TopDeclSymbol importedSymbol = sourceDeclarations.importedSymbols().get(baseName);
        if (importedSymbol != null) {
            return typeForTopDecl(importedSymbol.decl());
        }
        final TopDeclSymbol topLevelSymbol = sourceDeclarations.topLevelSymbols().get(baseName);
        if (topLevelSymbol != null) {
            return typeForTopDecl(topLevelSymbol.decl());
        }
        final TopDeclSymbol supplementalSymbol = sourceDeclarations.supplementalSymbols().get(baseName);
        if (supplementalSymbol != null) {
            return typeForTopDecl(supplementalSymbol.decl());
        }
        if ("assets".equals(baseName)) {
            return TypeView.assetNamespace("assets");
        }
        return TypeView.unknown();
    }

    private TypeView resolveChainMemberType(
            final TypeView receiverType, final String memberName) {
        if (receiverType.kind() == Kind.STRUCT) {
            final StructInfo structInfo = model.structInfo(receiverType);
            if (structInfo == null) {
                return TypeView.unknown();
            }
            final StructFieldInfo field = structInfo.fields().get(memberName);
            return field == null ? TypeView.unknown() : field.type();
        }
        if (receiverType.kind() == Kind.ASSET_NAMESPACE) {
            final String candidate = receiverType.name() + "." + memberName;
            if (model.integerAssetMembers.contains(candidate)) return TypeView.intType();
            if (model.resolveAssetId(candidate) != null) {
                return TypeView.addressable(candidate);
            }
            if (model.isAssetNamespace(candidate)) {
                return TypeView.assetNamespace(candidate);
            }
        }
        return TypeView.unknown();
    }

    private TypeView typeForTopDecl(final PbsAst.TopDecl topDecl) {
        if (topDecl instanceof PbsAst.StructDecl structDecl) {
            return TypeView.struct(structDecl.name());
        }
        if (topDecl instanceof PbsAst.BuiltinTypeDecl builtinTypeDecl) {
            return TypeView.struct(builtinTypeDecl.name());
        }
        if (topDecl instanceof PbsAst.ServiceDecl serviceDecl) {
            return TypeView.service(serviceDecl.name());
        }
        if (topDecl instanceof PbsAst.HostDecl hostDecl) {
            return TypeView.service(hostDecl.name());
        }
        if (topDecl instanceof PbsAst.ContractDecl contractDecl) {
            return TypeView.contract(contractDecl.name());
        }
        if (topDecl instanceof PbsAst.EnumDecl enumDecl) {
            return TypeView.enumType(enumDecl.name());
        }
        if (topDecl instanceof PbsAst.ErrorDecl errorDecl) {
            return TypeView.error(errorDecl.name());
        }

        return TypeView.unknown();
    }

    boolean isBaseReceiver(final int dotTokenIndex, final ScopeState scopeState) {
        final Integer receiverIndex = lexical.previousSignificantTokenIndex(dotTokenIndex);
        return scopeState.implementation() != null
                && scopeState.implementation().override()
                && !scopeState.scope().entries().containsKey("base")
                && receiverIndex != null
                && lexical.token(receiverIndex).lexeme().equals("base")
                && receiverExpressionBefore(dotTokenIndex) instanceof PbsAst.IdentifierExpr id
                && !id.applied()
                && id.name().equals("base");
    }
}
