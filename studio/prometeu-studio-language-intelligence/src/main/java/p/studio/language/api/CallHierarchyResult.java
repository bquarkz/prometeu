package p.studio.language.api;

import java.util.List;

public record CallHierarchyResult(
        DeclarationStatus status, List<DeclarationTarget> roots, List<CallHierarchyEdge> edges) {
    public CallHierarchyResult {
        roots = List.copyOf(roots);
        edges = List.copyOf(edges);
    }
}
