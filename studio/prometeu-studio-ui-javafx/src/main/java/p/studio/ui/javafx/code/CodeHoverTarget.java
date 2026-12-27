package p.studio.ui.javafx.code;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fxmisc.richtext.CodeArea;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;

record CodeHoverTarget(
        CodeArea area,
        Supplier<ProjectDocuments.Document> document,
        ProjectSourceReader.Request request,
        String language,
        BooleanSupplier allowed,
        BooleanSupplier consultationAllowed) {
    ProjectSourceReader.InstalledSource installed() {
        return request instanceof ProjectSourceReader.InstalledSource installed ? installed : null;
    }

    static ProjectSourceReader.Request consultationRequest(
            ProjectSourceReader.Request request, ProjectSourceReader.Snapshot source) {
        if (request instanceof ProjectSourceReader.InstalledSource) return request;
        return request instanceof ProjectSourceReader.SolutionSource
                        && source != null
                        && source.origin() == ProjectSourceReader.Origin.STUDIO_MANAGED
                        && source.revision().isPresent()
                ? request
                : null;
    }

    CodeHoverTarget(
            CodeArea area,
            Supplier<ProjectDocuments.Document> document,
            ProjectSourceReader.InstalledSource installed,
            String language,
            BooleanSupplier allowed) {
        this(area, document, installed, language, allowed, allowed);
    }
}
