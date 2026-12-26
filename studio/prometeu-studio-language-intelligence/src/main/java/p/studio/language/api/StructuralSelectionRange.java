package p.studio.language.api;

/** A half-open UTF-16 interval in the analyzed source. */
public record StructuralSelectionRange(int startUtf16, int endUtf16) {}
