package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryBenchmarkControlsTest {
    @TempDir Path temporary;

    @Test void existingFaultSeamRunsAfterStageWriteBeforeRenameAndReadbackUsesActualDisk() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var project = catalog.createProject(new ProjectCreationRequest("Controlled checkpoint", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 4, null));
        Path output = Files.createDirectory(temporary.resolve("controls"));
        Path checkpoint = project.rootPath().resolve(".studio/document-recovery-v1.bin");
        var reached = new AtomicBoolean();
        var priorBytes = new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var controls = new RecoveryBenchmarkControls(output, 0, "during_stage_write", (phase, generation) -> {
            assertEquals("during_stage_write", phase);
            try { assertArrayEquals(priorBytes.get(), Files.readAllBytes(checkpoint), "CURRENT must still be the prior generation"); }
            catch (Exception failure) { fail(failure); }
            reached.set(true);
        });
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(new ProjectLocalStudioStateStore(mapper),
                     setups, new LspLifecyclePort() { public void boot(ProjectReference p) {} public void shutdown(ProjectReference p) {} },
                     new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations), AutomationConnectionLifecycle.none(),
                     AgentIntegrationPreparation.unavailable(), null, null, null);
             var session = sessions.openForPlay(project)) {
            var docs = session.documents().orElseThrow();
            var recovery = docs.recovery().orElseThrow();
            controls.install(recovery);
            recovery.restore();
            var editor = docs.createDraft();
            controls.arm(List.of(editor.snapshot()), 0, new ProjectDocumentRecovery.Layout(List.of(), null), project.rootPath());
            var first = editor.replace(editor.snapshot().revision(), 0, 0, "first");
            controls.accepted(first, RecoveryBenchmarkProtocol.hash("first"), "first", System.nanoTime());
            var layout = new ProjectDocumentRecovery.Layout(List.of(new ProjectDocumentRecovery.Tab(first.id(), null,
                    first.revision(), false, 0, 0, 0, 0)), first.id());
            var capture = recovery.capture(layout);
            controls.captured(capture.generation(), layout, System.nanoTime());
            controls.beforePublish(capture.generation());
            var receipt = recovery.publish(capture);
            controls.afterPublish(capture.generation(), receipt, System.nanoTime());
            assertEquals(ProjectDocumentRecovery.State.DURABLE, receipt.state());
            priorBytes.set(Files.readAllBytes(checkpoint));
            var second = editor.replace(first.revision(), 0, first.text().length(), "second");
            controls.accepted(second, RecoveryBenchmarkProtocol.hash("second"), "second", System.nanoTime());
            layout = new ProjectDocumentRecovery.Layout(List.of(new ProjectDocumentRecovery.Tab(second.id(), null,
                    second.revision(), false, 0, 0, 0, 0)), second.id());
            capture = recovery.capture(layout);
            controls.captured(capture.generation(), layout, System.nanoTime());
            controls.beforePublish(capture.generation());
            receipt = recovery.publish(capture);
            controls.afterPublish(capture.generation(), receipt, System.nanoTime());
            assertTrue(reached.get(), "Existing BEFORE_FILE_FORCE seam must actually be reached");
            assertEquals(ProjectDocumentRecovery.State.DURABLE, receipt.state());
            controls.disarm();
        }
        Path readback = Files.createDirectory(temporary.resolve("readback"));
        RecoveryBenchmarkReadback.read(readback, project.rootPath());
        var restored = mapper.readTree(readback.resolve("readback.json").toFile());
        assertEquals("DURABLE", restored.path("status").path("state").asText());
        assertEquals(1, restored.path("restoredEditors").size());
        assertEquals("second", restored.path("restoredEditors").elements().next().path("text").asText());
    }
}
