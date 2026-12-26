package p.studio.core.session;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;

/** Expected surface identities, including sources that could not be read. */
record ProjectHighlightModuleInventory(
        boolean solutionEnumerated,
        Set<String> installedFamiliesEnumerated,
        Map<Module, Set<ProjectSourceReader.Request>> sources) {
    static final String SOLUTION = "solution";

    record Module(String inventory, String owner, List<String> segments) {
        Module {
            segments = List.copyOf(segments);
        }
    }

    ProjectHighlightModuleInventory {
        installedFamiliesEnumerated = Set.copyOf(installedFamiliesEnumerated);
        var immutable = new HashMap<Module, Set<ProjectSourceReader.Request>>();
        sources.forEach((module, ids) -> immutable.put(module, Set.copyOf(ids)));
        sources = Map.copyOf(immutable);
    }

    boolean confirms(ProjectHighlightSource source) {
        if (source.role() != ProjectHighlightSourceRole.MODULE_SURFACE
                || source.moduleProject() == null
                || source.request().isEmpty()) return false;
        boolean installed =
                Arrays.stream(ProjectBundledSources.Family.values())
                        .anyMatch(family -> family.name().equals(source.origin()));
        if (installed
                ? !installedFamiliesEnumerated.contains(source.origin())
                : !solutionEnumerated) return false;
        var module =
                new Module(
                        installed ? source.origin() : SOLUTION,
                        source.moduleProject(),
                        source.modulePath());
        var expected = sources.getOrDefault(module, Set.of());
        return expected.size() == 1 && expected.contains(source.request().orElseThrow());
    }

    static void include(
            Map<Module, Set<ProjectSourceReader.Request>> sources,
            Module module,
            ProjectSourceReader.Request source) {
        sources.computeIfAbsent(module, ignored -> new HashSet<>()).add(source);
    }
}
