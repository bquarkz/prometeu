package p.studio.compiler.pbs;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.FrontendSemanticToken;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialResolvedSymbol;
import p.studio.compiler.pbs.semantics.PbsEditorialSupportService;
import p.studio.utilities.structures.ReadOnlyList;

public final class PbsSemanticTokenOverlay {
    private static final Set<String> LEXICAL_KEYS =
            Set.of(
                    PbsSemanticKind.COMMENT.semanticKey(),
                    PbsSemanticKind.STRING.semanticKey(),
                    PbsSemanticKind.NUMBER.semanticKey(),
                    PbsSemanticKind.LITERAL.semanticKey(),
                    PbsSemanticKind.KEYWORD.semanticKey(),
                    PbsSemanticKind.OPERATOR.semanticKey(),
                    PbsSemanticKind.PUNCTUATION.semanticKey(),
                    PbsSemanticKind.IMPLEMENTS.semanticKey());

    private PbsSemanticTokenOverlay() {}

    public static List<FrontendSemanticToken> apply(
            final List<FrontendSemanticToken> baseline,
            final String documentText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final PbsEditorialSupportService editorialSupportService) {
        return apply(
                baseline,
                documentText,
                ast,
                supplementalTopDecls,
                feSurfaceContext,
                editorialSupportService,
                Set.of());
    }

    public static List<FrontendSemanticToken> apply(
            final List<FrontendSemanticToken> baseline,
            final String documentText,
            final PbsAst.File ast,
            final ReadOnlyList<PbsAst.TopDecl> supplementalTopDecls,
            final FESurfaceContext feSurfaceContext,
            final PbsEditorialSupportService editorialSupportService,
            final Set<Integer> syntaxOffsets) {
        if (baseline == null
                || baseline.isEmpty()
                || ast == null
                || editorialSupportService == null) {
            return baseline == null ? List.of() : List.copyOf(baseline);
        }
        final String text = documentText == null ? "" : documentText;
        final ReadOnlyList<PbsAst.TopDecl> supplementals =
                supplementalTopDecls == null ? ReadOnlyList.empty() : supplementalTopDecls;
        final FESurfaceContext surface =
                feSurfaceContext == null ? FESurfaceContext.empty() : feSurfaceContext;
        try {
            final var resolve =
                    editorialSupportService.hoverResolver(text, ast, supplementals, surface);
            final var overlaid = new ArrayList<FrontendSemanticToken>(baseline.size());
            for (final var token : baseline) {
                overlaid.add(overlay(token, resolve, syntaxOffsets));
            }
            return List.copyOf(overlaid);
        } catch (RuntimeException unavailable) {
            return List.copyOf(baseline);
        }
    }

    private static FrontendSemanticToken overlay(
            final FrontendSemanticToken token,
            final IntFunction<Optional<PbsEditorialResolvedSymbol>> resolve,
            final Set<Integer> syntaxOffsets) {
        if (token == null
                || LEXICAL_KEYS.contains(token.semanticKey())
                || syntaxOffsets.contains(token.startOffset())) {
            return token;
        }
        try {
            final String resolvedKey =
                    resolve.apply(token.startOffset())
                            .map(PbsSemanticTokenOverlay::semanticKey)
                            .orElse(null);
            if (resolvedKey == null || resolvedKey.equals(token.semanticKey())) {
                return token;
            }
            return new FrontendSemanticToken(token.startOffset(), token.endOffset(), resolvedKey);
        } catch (final RuntimeException ignored) {
            return token;
        }
    }

    private static String semanticKey(final PbsEditorialResolvedSymbol symbol) {
        if (symbol == null || symbol.kind() == null) {
            return null;
        }
        final PbsSemanticKind kind =
                switch (symbol.kind()) {
                    case FUNCTION -> PbsSemanticKind.FUNCTION;
                    case METHOD -> PbsSemanticKind.METHOD;
                    case CONSTRUCTOR -> PbsSemanticKind.CONSTRUCTOR;
                    case STRUCT -> PbsSemanticKind.STRUCT;
                    case BUILTIN_TYPE -> PbsSemanticKind.BUILTIN_TYPE;
                    case SERVICE -> PbsSemanticKind.SERVICE;
                    case HOST -> PbsSemanticKind.HOST;
                    case CONTRACT -> PbsSemanticKind.CONTRACT;
                    case CALLBACK -> PbsSemanticKind.CALLBACK;
                    case ENUM -> PbsSemanticKind.ENUM;
                    case ERROR -> PbsSemanticKind.ERROR;
                    case GLOBAL -> PbsSemanticKind.GLOBAL;
                    case CONST -> PbsSemanticKind.CONST;
                    case LOCAL -> PbsSemanticKind.LOCAL;
                    case PARAMETER -> PbsSemanticKind.PARAMETER;
                    case FIELD -> PbsSemanticKind.FIELD;
                    case KEYWORD -> null;
                };
        return kind == null ? null : kind.semanticKey();
    }
}
