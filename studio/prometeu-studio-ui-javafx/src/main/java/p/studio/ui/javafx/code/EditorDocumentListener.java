package p.studio.ui.javafx.code;

import org.fxmisc.richtext.model.PlainTextChange;
import p.studio.api.session.ProjectDocuments;

/** Optional composition hooks around changes to one editor document. */
public interface EditorDocumentListener {
    default void beforeChange(PlainTextChange change, boolean rendering) {}

    default void committed(ProjectDocuments.Document next, PlainTextChange change) {}

    default void rejected(RuntimeException error) {}

    default void unboundChanged() {}

    default boolean canSynchronize() {
        return true;
    }

    default boolean acceptSnapshot(ProjectDocuments.Document latest) {
        return true;
    }

    default void synchronizedDocument(
            ProjectDocuments.Document previous, ProjectDocuments.Document latest) {}
}
