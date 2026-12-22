package p.studio.ui.javafx.code;

import p.studio.editor.CodeTextSplice;

/** Maps untouched half-open ranges across a single editor replacement. */
final class CodeDiagnosticEdits {
    static CodeDiagnosticRange map(CodeDiagnosticRange range, CodeTextSplice edit) {
        if (range.start() < 0) return range;
        int start = edit.start();
        int end = edit.end();
        int delta = edit.inserted().length() - (end - start);
        if (range.start() == range.end() && range.start() == start) return null;
        if (range.end() <= start) return range;
        if (range.start() >= end)
            return new CodeDiagnosticRange(range.start() + delta, range.end() + delta);
        return null;
    }

    private CodeDiagnosticEdits() {}
}
