package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader.Format;
import p.studio.api.project.ProjectSourceReader.LineEndings;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.Severity;
import p.studio.api.session.ProjectLanguageService.ViewDiagnostic;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;

final class CodeDocumentDiagnosticsTest {
    private record Row(String id, String path, List<Row> children) {}

    @Test
    void aggregatesPhysicalDocumentsOnceAndKeepsLastConfirmedAnalysisWithinTheWorkspace() {
        var diagnostics = new CodeDocumentDiagnostics();
        var projectSource =
                source("local:project/src/control.pbs", "src/control.pbs", Origin.PROJECT);
        var installedSource = source("src/control.pbs", "SDK/input/control.pbs", Origin.SDK);
        var siblingSource =
                source("local:project/spec/control.pbs", "spec/control.pbs", Origin.PROJECT);
        var firstOccurrence = new Row("production", projectSource.path(), List.of());
        var secondOccurrence = new Row("test", projectSource.path(), List.of());
        var parent = new Row("entrypoints", null, List.of(firstOccurrence, secondOccurrence));
        var confirmed =
                new ViewPresentation(
                        List.of(), List.of(issue(Severity.ERROR), issue(Severity.WARNING)), true);

        assertTrue(diagnostics.complete(projectSource, confirmed));
        assertTrue(diagnostics.complete(installedSource, confirmed));
        assertFalse(diagnostics.complete(projectSource, confirmed));
        assertFalse(
                diagnostics.complete(
                        projectSource, new ViewPresentation(List.of(), List.of(), false)));
        assertNull(diagnostics.project(siblingSource.path()));
        var summary =
                diagnostics.descendants(
                        List.of(parent),
                        Row::id,
                        Row::children,
                        row -> diagnostics.project(row.path()));
        assertEquals(new CodeTreeCell.Issues(1, 1), summary.get(parent.id()));
        assertEquals(
                new CodeTreeCell.Issues(1, 1),
                diagnostics.installed(installedSource.id()).issues());

        assertTrue(
                diagnostics.complete(
                        projectSource, new ViewPresentation(List.of(), List.of(), true)));
        assertNull(diagnostics.project(projectSource.path()));
        assertNotNull(diagnostics.installed(installedSource.id()));
        assertTrue(diagnostics.complete(projectSource, confirmed));
        assertTrue(diagnostics.retire(projectSource));
        assertNull(diagnostics.project(projectSource.path()));

        diagnostics.clear();
        assertNull(diagnostics.installed(installedSource.id()));
        assertTrue(
                diagnostics
                        .descendants(
                                List.of(parent),
                                Row::id,
                                Row::children,
                                row -> diagnostics.project(row.path()))
                        .isEmpty());
    }

    private static Snapshot source(String id, String path, Origin origin) {
        return new Snapshot(
                id, path, origin, "pbs", "", new Format(false, LineEndings.NONE, false, "", 0));
    }

    private static ViewDiagnostic issue(Severity severity) {
        var position = new Position(0, 0);
        return new ViewDiagnostic(position, position, severity, "test", "Diagnostic");
    }
}
