package p.studio.compiler.services;

public record FrontendEditorialContext(
        Object syntaxTree,
        Object supplementalDeclarations,
        Object semanticContext,
        Object sourceFiles,
        Object projectSurface) {

    public FrontendEditorialContext(
            final Object syntaxTree,
            final Object supplementalDeclarations,
            final Object semanticContext) {
        this(syntaxTree, supplementalDeclarations, semanticContext, null, null);
    }

    public FrontendEditorialContext(
            final Object syntaxTree,
            final Object supplementalDeclarations,
            final Object semanticContext,
            final Object sourceFiles) {
        this(syntaxTree, supplementalDeclarations, semanticContext, sourceFiles, null);
    }
}
