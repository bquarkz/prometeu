package p.studio.compiler;

import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

record RenameSourceSpan(FileId file, long start, long end) {
    RenameSourceSpan(Span span) {
        this(span.getFileId(), span.getStart(), span.getEnd());
    }
}
