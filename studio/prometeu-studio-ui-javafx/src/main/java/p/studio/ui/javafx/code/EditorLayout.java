package p.studio.ui.javafx.code;

import java.util.*;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.session.ViewDiagnostic;

public interface EditorLayout {
    OptionalInt afterOpening(int offset);

    OptionalInt beforeClosing(int offset, String character);

    OptionalInt afterInsertingOpening(int offset, String character);

    default List<ViewDiagnostic> warnings(
            EditorIndentationSetup indentation, int limit, BooleanSupplier cancelled) {
        return List.of();
    }
}
