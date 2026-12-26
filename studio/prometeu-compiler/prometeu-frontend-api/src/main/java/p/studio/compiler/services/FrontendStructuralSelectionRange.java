package p.studio.compiler.services;

/** A half-open UTF-8 byte interval in the analyzed source. */
public record FrontendStructuralSelectionRange(int startOffset, int endOffset) {}
