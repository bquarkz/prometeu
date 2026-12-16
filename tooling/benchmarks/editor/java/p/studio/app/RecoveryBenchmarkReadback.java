package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.project.ProjectReference;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;

/** Fresh-process backend readback of the ORIGINAL project; never copies a known checkpoint back. */
final class RecoveryBenchmarkReadback {
    static void read(Path output, Path projectRoot) throws Exception {
        var mapper = new ObjectMapper();
        Path original = projectRoot.toRealPath();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(output.resolve("catalog"), mapper, setups);
        var project = catalog.openProject(original);
        try (var operations = Executors.newSingleThreadExecutor();
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(states, setups,
                     new LspLifecyclePort() {
                         public void boot(ProjectReference ref) {}
                         public void shutdown(ProjectReference ref) {}
                     }, new ProjectAccessRegistry(), new ExecutorOperationExecutor(operations),
                     AutomationConnectionLifecycle.none(), AgentIntegrationPreparation.unavailable(), null, null, null);
             var owner = sessions.openForPlay(project)) {
            long ready = System.nanoTime();
            var startup = owner.documents().orElseThrow().recovery().orElseThrow().restore();
            long restored = System.nanoTime();
            var documents = new LinkedHashMap<String, RecoveryBenchmarkControls.Document>();
            for (var entry : startup.editors().entrySet()) {
                var doc = entry.getValue().snapshot();
                documents.put(entry.getKey(), new RecoveryBenchmarkControls.Document(doc.path(), doc.revision(),
                        RecoveryBenchmarkProtocol.hash(doc.text()), doc.text()));
            }
            var result = new LinkedHashMap<String, Object>();
            result.put("scope", "Fresh-process backend restore, not a visual reopening measurement");
            result.put("pid", ProcessHandle.current().pid());
            result.put("jvmUptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
            result.put("project", original.toString());
            result.put("backendRestoreStartNs", ready);
            result.put("backendRestoreEndNs", restored);
            result.put("backendRestoreNs", restored - ready);
            result.put("status", startup.status());
            result.put("layout", startup.layout());
            result.put("restoredEditors", documents);
            result.put("cleanHashes", startup.cleanHashes());
            mapper.writeValue(output.resolve("readback.json").toFile(), result);
            if (startup.layout() == null) throw new IllegalStateException("No readable checkpoint on interrupted disk");
        }
    }
}
