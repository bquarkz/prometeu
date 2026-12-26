package p.studio.compiler;

import java.nio.file.Path;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

/** An AST declaration span keyed by the source captured for this search. */
record PbsReferenceIdentity(Path sourceKey, int startByte, int endByte) {
    static PbsReferenceIdentity of(PbsReferenceDocument document, Span span) {
        return of(document.source().path(), document.context(), span);
    }

    static PbsReferenceIdentity of(Path source, PbsDeclarationContext context, Span span) {
        var path =
                span.getFileId().equals(new FileId(Integer.MAX_VALUE))
                        ? source
                        : context.paths().get(span.getFileId());
        return path == null
                ? null
                : new PbsReferenceIdentity(path, (int) span.getStart(), (int) span.getEnd());
    }
}
