package p.studio.ui.javafx.code;

import java.util.List;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.QuickFix;

final class CodeQuickFixes {
    private CodeQuickFixes() {}

    static boolean valid(String text, List<Diagnostic> requested, QuickFix fix) {
        int start = fix.startUtf16();
        int end = fix.endUtf16();
        return requested.contains(fix.diagnostic())
                && CodeEditorTarget.characterBoundary(text, start)
                && CodeEditorTarget.characterBoundary(text, end)
                && end >= start
                && !text.substring(start, end).equals(fix.replacement());
    }
}
