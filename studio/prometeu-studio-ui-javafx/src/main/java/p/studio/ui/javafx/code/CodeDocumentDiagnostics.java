package p.studio.ui.javafx.code;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectLanguageService.Severity;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;
import p.studio.ui.javafx.code.CodeTreeCell.Issues;

/** Last confirmed source diagnostics for the open documents of one Code workspace. */
final class CodeDocumentDiagnostics {
    record Observation(String documentId, Issues issues) {}

    private final Map<String, Observation> project = new HashMap<>();
    private final Map<String, Observation> installed = new HashMap<>();

    // The language presentation calls this only after checking the exact editor revision.
    boolean complete(Snapshot source, ViewPresentation view) {
        if (!view.diagnosticsAvailable()) {
            return false;
        }
        int errors = 0;
        int warnings = 0;
        for (var issue : view.diagnostics()) {
            if (issue.start() == null || issue.message() == null) {
                continue;
            }
            if (issue.severity() == Severity.ERROR) {
                errors++;
            } else if (issue.severity() == Severity.WARNING) {
                warnings++;
            }
        }
        var entries = entries(source);
        var key = key(source);
        if (errors == 0 && warnings == 0) {
            return entries.remove(key) != null;
        }
        var observation = new Observation(source.id(), new Issues(errors, warnings));
        return !observation.equals(entries.put(key, observation));
    }

    boolean retire(Snapshot source) {
        var entries = entries(source);
        var key = key(source);
        var previous = entries.get(key);
        return previous != null && previous.documentId().equals(source.id()) && entries.remove(key, previous);
    }

    Observation project(String relativePath) {
        return project.get(relativePath);
    }

    Observation installed(String sourceId) {
        return installed.get(sourceId);
    }

    void clearProject() {
        project.clear();
    }

    void clear() {
        clearProject();
        installed.clear();
    }

    <T> Map<String, Issues> descendants(List<T> roots, Function<T, String> rowId,
                                        Function<T, List<T>> children, Function<T, Observation> lookup) {
        if (project.isEmpty() && installed.isEmpty()) {
            return Map.of();
        }
        var result = new HashMap<String, Issues>();
        for (var root : roots) {
            collect(root, rowId, children, lookup, result);
        }
        return result;
    }

    private static <T> Map<String, Issues> collect(T branch, Function<T, String> rowId,
                                                   Function<T, List<T>> children, Function<T, Observation> lookup,
                                                   Map<String, Issues> result) {
        var descendants = new HashMap<String, Issues>();
        for (var child : children.apply(branch)) {
            descendants.putAll(collect(child, rowId, children, lookup, result));
        }
        if (!descendants.isEmpty()) {
            var issues = Issues.NONE;
            for (var counts : descendants.values()) {
                issues = issues.add(counts);
            }
            result.put(rowId.apply(branch), issues);
        }
        var own = lookup.apply(branch);
        if (own != null) {
            descendants.put(own.documentId(), own.issues());
        }
        return descendants;
    }

    private Map<String, Observation> entries(Snapshot source) {
        return isInstalled(source) ? installed : project;
    }

    private static String key(Snapshot source) {
        return isInstalled(source) ? source.id() : source.path();
    }

    private static boolean isInstalled(Snapshot source) {
        return switch (source.origin()) {
            case PROJECT, STUDIO_MANAGED -> false;
            case SDK, CORE -> true;
        };
    }
}
