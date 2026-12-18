package p.studio.core.project;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

final class ProjectFileVisibility {
    private static final Set<String> TECHNICAL_DIRECTORIES =
            Set.of(
                    ".git",
                    ".studio",
                    ".workspace",
                    ".prometeu",
                    ".gradle",
                    ".idea",
                    ".vscode",
                    ".codex",
                    ".cache",
                    ".pytest_cache",
                    ".mypy_cache",
                    ".ruff_cache",
                    "__pycache__",
                    "node_modules");
    private static final Set<String> PROJECT_OUTPUTS = Set.of("build", "target", "out");
    private static final Set<String> SYSTEM_FILES =
            Set.of(".git", ".ds_store", "thumbs.db", "desktop.ini");

    private ProjectFileVisibility() {}

    static boolean hidesDirectory(Path relative) {
        String name = relative.getFileName().toString().toLowerCase(Locale.ROOT);
        return TECHNICAL_DIRECTORIES.contains(name)
                || relative.getNameCount() == 1 && PROJECT_OUTPUTS.contains(name);
    }

    static boolean hidesFile(Path relative) {
        String name = relative.getFileName().toString().toLowerCase(Locale.ROOT);
        return SYSTEM_FILES.contains(name)
                || name.endsWith(".tmp")
                || name.endsWith(".swp")
                || name.endsWith("~");
    }
}
