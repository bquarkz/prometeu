package p.studio.compiler.models;

import java.nio.file.Path;
import java.util.*;

/** Versioned project declarations; selection does not change AppMode or project identity. */
public record TestTargets(int schemaVersion, List<Target> targets) {
    public TestTargets {
        if (schemaVersion != 1)
            throw new IllegalArgumentException("testTargets.schemaVersion must be 1");
        targets = List.copyOf(targets);
        if (targets.stream().map(Target::id).distinct().count() != targets.size())
            throw new IllegalArgumentException("Duplicate test target ID");
    }

    public static TestTargets empty() {
        return new TestTargets(1, List.of());
    }

    public Optional<Target> find(String id) {
        return targets.stream().filter(t -> t.id().equals(id)).findFirst();
    }

    public record Target(
            String id,
            String entrypoint,
            List<String> sourceRoots,
            List<String> supportRoots,
            List<String> exclusions,
            List<String> cases,
            int logTag) {
        public Target {
            if (id == null
                    || !id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
                    || id.equals("production"))
                throw new IllegalArgumentException("Invalid or reserved test target ID");
            path(entrypoint);
            sourceRoots = paths(sourceRoots);
            supportRoots = paths(supportRoots);
            exclusions = paths(exclusions);
            cases = List.copyOf(cases);
            if (sourceRoots.isEmpty()
                    || exclusions.contains(entrypoint)
                    || logTag < 0
                    || logTag > 65535
                    || new HashSet<>(cases).size() != cases.size()
                    || cases.stream().anyMatch(c -> !c.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")))
                throw new IllegalArgumentException("Invalid test target sources, cases or logTag");
        }

        private static List<String> paths(List<String> paths) {
            paths = List.copyOf(paths);
            paths.forEach(Target::path);
            if (new HashSet<>(paths).size() != paths.size())
                throw new IllegalArgumentException("Duplicate test target path");
            return paths;
        }

        private static void path(String value) {
            Objects.requireNonNull(value);
            var path = Path.of(value);
            if (value.isBlank()
                    || path.isAbsolute()
                    || path.normalize().startsWith("..")
                    || value.equals(".")
                    || value.contains("\\")
                    || !path.normalize().toString().equals(value))
                throw new IllegalArgumentException(
                        "Expected normalized project-relative target path");
        }
    }
}
