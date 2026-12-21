package p.studio.compiler.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import p.studio.compiler.pbs.ast.PbsAst;

public final class PbsImportIndex {
    private PbsImportIndex() {}

    public static <K> void propagate(
            Map<K, Map<String, ArrayList<PbsAst.TopDecl>>> index,
            List<PbsImportEdge<K>> edges,
            BiPredicate<PbsImportEdge<K>, PbsAst.TopDecl> allowed,
            Runnable check) {
        boolean changed;
        do {
            changed = false;
            for (var edge : edges) {
                check.run();
                var target = index.get(edge.target());
                var source = index.get(edge.source());
                if (target == null || source == null) continue;
                for (var declaration :
                        new ArrayList<>(
                                target.getOrDefault(edge.importedName(), new ArrayList<>()))) {
                    check.run();
                    if (!allowed.test(edge, declaration)) continue;
                    var candidates =
                            source.computeIfAbsent(edge.localName(), ignored -> new ArrayList<>());
                    if (candidates.stream().noneMatch(d -> d.span().equals(declaration.span()))) {
                        candidates.add(declaration);
                        changed = true;
                    }
                }
            }
        } while (changed);
    }
}
