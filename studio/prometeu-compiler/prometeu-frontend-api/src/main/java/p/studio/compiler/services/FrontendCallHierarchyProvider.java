package p.studio.compiler.services;

import java.util.List;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendCallHierarchyProvider {
    Result resolve(FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled);

    record Edge(
            FrontendDeclarationTarget caller,
            FrontendDeclarationTarget callee,
            FrontendDeclarationTarget site) {}

    record Result(
            FrontendDeclarationStatus status,
            List<FrontendDeclarationTarget> roots,
            List<Edge> edges) {
        public Result {
            roots = List.copyOf(roots);
            edges = List.copyOf(edges);
        }
    }
}
