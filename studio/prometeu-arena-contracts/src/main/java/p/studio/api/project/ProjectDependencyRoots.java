package p.studio.api.project;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

/** Supplies compiler-resolved project roots to language-owned authoring providers. */
public interface ProjectDependencyRoots {
    List<Path> resolve(Path project);

    record Layout(List<Path> dependencies, Map<Path, List<Path>> sourceRoots) {
        public Layout {
            dependencies = List.copyOf(dependencies);
            sourceRoots = Map.copyOf(sourceRoots);
        }
    }

    default Layout layout(Path project) {
        return new Layout(resolve(project), Map.of());
    }

    static Layout layoutForProject(Path project) {
        return ServiceLoader.load(ProjectDependencyRoots.class)
                .findFirst()
                .map(resolver -> resolver.layout(project))
                .orElseGet(() -> new Layout(List.of(), Map.of()));
    }

    static List<Path> forProject(Path project) {
        return layoutForProject(project).dependencies();
    }
}
