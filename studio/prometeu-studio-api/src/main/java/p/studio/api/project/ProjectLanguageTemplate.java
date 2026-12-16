package p.studio.api.project;

import java.util.List;
import java.util.Objects;

public record ProjectLanguageTemplate(
        String languageId,
        List<StdlibOption> stdlibOptions,
        StdlibOption defaultStdlib,
        List<String> sourceRoots,
        String defaultSourceRoot) {
    public ProjectLanguageTemplate {
        languageId = Objects.requireNonNull(languageId, "languageId");
        stdlibOptions = List.copyOf(stdlibOptions);
        Objects.requireNonNull(defaultStdlib, "defaultStdlib");
        sourceRoots = List.copyOf(sourceRoots);
        defaultSourceRoot = Objects.requireNonNull(defaultSourceRoot, "defaultSourceRoot");
    }

    public enum Stability {
        DEFAULT,
        STABLE,
        EXPERIMENTAL
    }

    public record StdlibOption(int version, Stability stability) {
        public StdlibOption {
            Objects.requireNonNull(stability, "stability");
        }

        @Override
        public String toString() {
            return switch (stability) {
                case DEFAULT -> version + " (default)";
                case STABLE -> version + " (stable)";
                case EXPERIMENTAL -> version + " (experimental)";
            };
        }
    }
}
