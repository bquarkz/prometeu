package p.studio.language.api;

public record CallHierarchyEdge(
        DeclarationTarget caller, DeclarationTarget callee, DeclarationTarget site) {}
