package p.studio.core.project;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import p.studio.api.project.ProjectFiles.Kind;

final class ProjectFileOwnership {
    private static final Set<String> STUDIO_DIRECTORIES = Set.of("assets", "scenes", "prefabs");

    private ProjectFileOwnership() { }

    static boolean isStudioManaged(Path relative, Kind kind) {
        String first = relative.getName(0).toString().toLowerCase(Locale.ROOT);
        if (relative.getNameCount() > 1) {
            return STUDIO_DIRECTORIES.contains(first);
        }
        return switch (kind) {
            case DIRECTORY -> STUDIO_DIRECTORIES.contains(first);
            case FILE -> first.equals("prometeu.json");
            case UNKNOWN -> STUDIO_DIRECTORIES.contains(first) || first.equals("prometeu.json");
        };
    }
}
