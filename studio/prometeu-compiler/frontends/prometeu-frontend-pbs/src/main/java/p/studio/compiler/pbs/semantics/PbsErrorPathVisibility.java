package p.studio.compiler.pbs.semantics;

import java.util.List;
import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;

final class PbsErrorPathVisibility {
    private PbsErrorPathVisibility() {}

    static boolean sameError(
            String written,
            PbsFlowSemanticSupport.TypeView expected,
            PbsFlowSemanticSupport.Model model) {
        if (written == null || expected == null) return false;
        if (model.sourceBindings == null) return written.equals(expected.name());
        var candidates =
                model.sourceBindings.declarations().getOrDefault(written, List.of()).stream()
                        .filter(PbsAst.ErrorDecl.class::isInstance)
                        .map(PbsAst.ErrorDecl.class::cast)
                        .toList();
        if (candidates.size() != 1) return false;
        var target =
                expected.sourceType() == null
                        ? null
                        : model.contractTypes.declaration(expected.sourceType());
        return target instanceof PbsAst.ErrorDecl
                && target.span().equals(candidates.getFirst().span());
    }

    static Set<String> cases(
            PbsFlowSemanticSupport.TypeView expected, PbsFlowSemanticSupport.Model model) {
        if (expected == null) return Set.of();
        var target =
                expected.sourceType() == null
                        ? null
                        : model.contractTypes.declaration(expected.sourceType());
        if (target instanceof PbsAst.ErrorDecl error) return Set.copyOf(error.cases().asList());
        return model.sourceBindings == null
                ? model.errors.getOrDefault(expected.name(), Set.of())
                : Set.of();
    }
}
