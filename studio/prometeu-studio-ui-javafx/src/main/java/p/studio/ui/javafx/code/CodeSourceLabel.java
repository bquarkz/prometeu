package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.Locale;
import p.studio.api.session.ProjectHighlightSource;

/** Human-readable source location; capture keys and source IDs remain internal. */
final class CodeSourceLabel {
    private CodeSourceLabel() {}

    static String location(ProjectHighlightSource source) {
        if (!"CORE".equals(source.origin()) && !"SDK".equals(source.origin()))
            return source.path().toString();
        var parts = new ArrayList<String>();
        parts.add(
                source.moduleProject() == null || source.moduleProject().isBlank()
                        ? source.origin().toLowerCase(Locale.ROOT)
                        : source.moduleProject());
        parts.addAll(source.modulePath());
        return String.join(" / ", parts) + " · " + source.name();
    }
}
