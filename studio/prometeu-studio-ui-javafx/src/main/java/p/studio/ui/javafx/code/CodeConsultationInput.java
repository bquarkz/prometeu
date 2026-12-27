package p.studio.ui.javafx.code;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.fxmisc.richtext.CodeArea;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.language.api.HighlightSnapshot;

record CodeConsultationInput(
        CodeArea area,
        ProjectDocuments.Document revision,
        ProjectSourceReader.Request request,
        String language,
        String text,
        boolean manual) {
    Optional<HighlightSnapshot> capture(CodeHighlightContext context, BooleanSupplier cancelled) {
        return revision == null
                ? context.captureConsultation(request, cancelled)
                : context.captureConsultation(revision, cancelled);
    }

    static String normalize(String text) {
        return (text.startsWith("\ufeff") ? text.substring(1) : text)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
    }

    static int rawOffset(String raw, int normalizedOffset) {
        int rawOffset = raw.startsWith("\ufeff") ? 1 : 0;
        for (int i = 0; i < normalizedOffset; i++) {
            if (rawOffset >= raw.length()) return -1;
            char current = raw.charAt(rawOffset++);
            if (current == '\r' && rawOffset < raw.length() && raw.charAt(rawOffset) == '\n')
                rawOffset++;
        }
        return CodeLanguagePresentation.navigationOffset(raw, rawOffset) == normalizedOffset
                ? rawOffset
                : -1;
    }
}
