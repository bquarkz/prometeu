package p.studio.ui.javafx.code;

import java.util.Objects;
import p.studio.api.execution.ExecutionDiagnostic.Excerpt;
import p.studio.api.execution.ExecutionSources.Source;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;

final class CodeExecutionSource {
    private CodeExecutionSource() {}

    static Source confirmed(Excerpt excerpt) {
        if (excerpt == null || !"available".equals(excerpt.availability())) return null;
        var source = excerpt.source();
        return source != null
                        && source.reference() != null
                        && Objects.equals(source.kind(), excerpt.sourceKind())
                        && Objects.equals(source.logicalPath(), excerpt.logicalPath())
                        && Objects.equals(source.sha256(), excerpt.revision())
                ? source
                : null;
    }

    static boolean capturedTab(Source source) {
        return switch (source.reference().kind()) {
            case GENERATED -> "generated".equals(source.kind());
            case SOLUTION -> "dependency".equals(source.kind());
            default -> false;
        };
    }

    static ProjectSourceReader.Request openRequest(Source source) {
        return switch (source.reference().kind()) {
            case FILE -> new ProjectSourceReader.FileEntry(source.reference().value());
            case INSTALLED -> new ProjectSourceReader.InstalledSource(source.reference().value());
            case SOLUTION -> new ProjectSourceReader.SolutionSource(source.reference().value());
            case GENERATED -> null;
        };
    }

    static String capturedText(Source source) {
        String text = source.text();
        return (text.startsWith("\ufeff") ? text.substring(1) : text)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
    }

    static String capturedTabId(Source source) {
        return "debug-source:"
                + source.kind()
                + ":"
                + source.languageId()
                + ":"
                + source.sha256()
                + ":"
                + source.reference().value();
    }

    static boolean matches(
            Excerpt excerpt,
            CodeDocumentRef reference,
            String revision,
            ProjectSourceReader.Origin origin,
            String documentId,
            String documentPath) {
        var source = confirmed(excerpt);
        return source != null
                && matchesReference(source.reference(), reference, origin, documentId, documentPath)
                && source.sha256().equals(revision);
    }

    static boolean matchesReference(
            CodeDocumentRef source,
            CodeDocumentRef reference,
            ProjectSourceReader.Origin origin,
            String documentId,
            String documentPath) {
        if (source.equals(reference)) return true;
        if (origin != ProjectSourceReader.Origin.PROJECT) return false;
        return switch (source.kind()) {
            case FILE -> source.value().equals(documentPath);
            case SOLUTION ->
                    source.value().equals(documentId)
                            || ("local:" + source.value()).equals(documentId);
            default -> false;
        };
    }
}
