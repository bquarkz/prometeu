package p.studio.ui.javafx.code;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fxmisc.richtext.CodeArea;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;

record CodeHoverTarget(
        CodeArea area,
        Supplier<ProjectDocuments.Document> document,
        ProjectSourceReader.InstalledSource installed,
        String language,
        BooleanSupplier allowed) {}
