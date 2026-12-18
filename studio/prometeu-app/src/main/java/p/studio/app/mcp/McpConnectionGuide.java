package p.studio.app.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.Optional;
import p.studio.api.automation.AgentConnectionGuide;
import p.studio.api.operation.OperationSubscription;
import p.studio.core.project.ProjectAccessRegistry;

/** Projects connection liveness and permanent setup independently of task authority. */
public final class McpConnectionGuide implements AgentConnectionGuide {
    public static final String INSTRUCTIONS =
            """
            Use the Studio tools for this open project. In an integrated Studio conversation, activity admission is owned by Studio.
            The installed Studio connector discovers the connection automatically; do not write transport scripts or copy tokens.
            Connect and list available tools. Read studio_project_context for the explicit projectRoot and consult
            studio_reference_read for the declared languages, SDK and libraries before editing as needed.
            Do not assume PBS or another language when support/documentation is missing; report the limitation.
            Call studio_control_acquire to obtain the current integrated activity taskId. Connection authentication
            does not create editing authority. If no integrated activity is active, an external client requires an
            explicit human grant in the legacy DEV interface. Use the returned taskId only for this project/activity.
            Edit saved project files with your native tools; SDK and external libraries are read-only.
            Discover language operations and required parameters in studio_language_query.inputSchema or
            studio_project_context.languageQuery. languages[].capabilities describes provider support, not
            operation names: callHierarchy maps to prepareCallHierarchy, incomingCalls and outgoingCalls;
            rename maps to prepareRename and rename. The running LSP checks effective support on each call.
            Use document URIs, not file paths, and zero-based line/character positions in UTF-16 code units.
            Begin call hierarchy with prepareCallHierarchy, then use its returned itemId in the same task/project.
            Hierarchy itemIds expire on task release/revocation. definition may return a task-owned read-only
            prometeu-source: URI; read it with readExternalSource or continue hover/definition in that task.
            Validate saved changes with studio_language_query and studio_build_start. Poll studio_operation_get.
            Supply a unique clientRequestId per intended build/advance. Recover lost responses by lookup using
            clientRequestId; do not blindly repeat frame advancement with a new ID. Cancellation acknowledgement
            is not worker termination. Use only tools/capabilities actually advertised by this running Studio.
            For headless recovery, inspect observation and currentObservation separately: the former preserves
            the original operation conclusion; later session queries cannot change its frame or native cause.
            Read nativeDetails and unavailable inspections, not diagnostic prose. Unknown completedFrames is null;
            zero completed frames does not prove an unsuccessful advance had no internal effects. Recovery actions
            describe preconditions and never execute automatically. Reset is not reboot: studio_headless_reset,
            then studio_headless_boot with the same buildId, then a new intentional studio_headless_advance.
            A memcard cartridge requires an explicit memcardChoice. Use memory_fresh for a disposable RAM-only run,
            or an explicitly selected disposable test image with memcard action create/open; never silently use,
            replace or discard the user's card. Native dirty/read-only/pending-write refusals are not success.
            For declared guest test targets, use studio_tests_targets and studio_tests_start with explicit target,
            frame/block/time limits, media and discardUnsaved policy. Poll studio_tests_get by the original
            operationId/clientRequestId; studio_tests_transcript reads bounded retained events without execution.
            Cancellation uses studio_tests_cancel and is final only after workerTerminated. Historical overflow
            alone is not unread loss; preserve gap, native and producer continuity. A native failed advance,
            including one with zero completed frames, is never automatically replayed. Inspect its original cause.
            Use disposable_create then disposable_reopen with the first runId to prove save readback in a new
            process. Commit acknowledgement alone is not readback. Recover a retained cleanup refusal with an
            explicit studio_tests_shutdown policy; do not infer consent to discard pending/unsaved data.
            Release errors retain final authority and cleanup in details.control: taskRevoked means the old task
            cannot be reused even when cleanup failed. The authenticated studio_project_context exposes current
            control/runtime observations when the connection is available; otherwise inspect Studio and start a
            fresh activity (or obtain an explicit legacy external grant). Never treat the need to inspect cleanup as permission to reuse a revoked identity.
            For asset authoring, inspect studio_assets_catalog, studio_assets_artifacts, studio_assets_inspect,
            studio_assets_dependencies and studio_assets_budget. Freeze studio_assets_revision before
            studio_assets_preview. Review changed files/hashes, producer diagnostics and affected references;
            supply every explicit rebind before studio_assets_commit with the reviewed expectedRevision.
            Resolve a lost commit response through studio_assets_result; never infer rollback from cancellation.
            For indexed whole-image work, studio_image_authoring can inspect a library image and its
            pixel revision, create and review a draft, and confirm or discard the expected draft revision.
            Supply complete indexed bitmaps and explicit frame durations; the client coordinates any
            external provider. Inspect capabilities for the current provider integration status.
            The confirmed image UUID equals the draft UUID. After a lost confirmation response, inspect
            that image UUID and the draft before deciding what happened; do not blindly repeat confirmation.
            PNG inputs inside the project require their SHA-256; external PNGs need prior human source selection.
            Scene tiles use stable artifact identities. Generated ownership is descriptive and never runs a generator.
            Budgets separate content, existing/build banks, final preloads and potential dynamic loads.
            Sound is deferred. Managed start requires matching Studio and runtime product versions.
            For visual checkpoints, studio_evidence_persist takes the ORIGINAL terminated operationId or
            sourceClientRequestId plus a publication clientRequestId. It never advances or recaptures.
            Import a project PNG with studio_evidence_import; an external path requires prior explicit human
            selection/authorization. Import does not approve a baseline. Call studio_evidence_compare with
            expectedId, actualId and parameters including explicit alpha compare/ignore; omitted tolerances
            are exact. Read the verdict, metrics, normalized ROI/masks, hashes and expected/actual/diff IDs.
            Use studio_evidence_image for direct PNG content and studio_evidence_read for bounded bytes.
            Recover a lost publication response via studio_evidence_list requestId or identical request parameters;
            never replay guest work. Evidence survives release/rebuild/reopen, but a fresh activity task is required.
            Quota refusal includes used/required/limit; deletion is explicit and reference-aware. Baseline approval
            is a human manual-control action in the DEV inspector; never promote a failed comparison automatically.
            Observe headless images/state when those tools are available, and explicitly studio_control_release
            when finished. In integrated mode, release is an acknowledgement; Studio retains editing protection
            until the prompt, tools and cleanup actually finish. On revocation stop external edits too: Studio cannot stop your native file writes.
            Existing edits are preserved. Git/review/recovery remain the developer's responsibility.
            After Studio restart, wait for a fresh integrated activity or explicit legacy external grant. The connector reconnects automatically; old task identities are invalid.
            """;
    private final LocalMcpServer server;
    private final ProjectAccessRegistry projects;
    private final ObjectMapper mapper;
    private final p.studio.api.automation.AgentIntegrationPreparation preparation;

    public McpConnectionGuide(
            LocalMcpServer server, ProjectAccessRegistry projects, ObjectMapper mapper) {
        this(
                server,
                projects,
                mapper,
                new StudioAgentPreparation(
                        p.studio.app.install.ManagedStudioInstallation.defaultRoot(), mapper));
    }

    public McpConnectionGuide(
            LocalMcpServer server,
            ProjectAccessRegistry projects,
            ObjectMapper mapper,
            p.studio.api.automation.AgentIntegrationPreparation preparation) {
        this.server = server;
        this.projects = projects;
        this.mapper = mapper;
        this.preparation = preparation;
    }

    @Override
    public boolean supportsPreparation() {
        return true;
    }

    @Override
    public Optional<String> endpoint() {
        try {
            return Optional.of(server.connection().endpoint().toString());
        } catch (IllegalStateException unavailable) {
            return Optional.empty();
        }
    }

    @Override
    public String configuration(Path root) {
        Path canonical = projects.requireOpenRoot(root);
        return "Run the installed Studio in mcp --project mode for "
                + canonical
                + "\n"
                + INSTRUCTIONS;
    }

    @Override
    public p.studio.api.automation.AgentIntegrationPreparation.Result prepare(Path root) {
        return preparation.prepare(projects.requireOpenRoot(root));
    }

    @Override
    public p.studio.api.automation.AgentIntegrationPreparation.Result preparationStatus(Path root) {
        return preparation.status(projects.requireOpenRoot(root));
    }

    @Override
    public State state(Path root) {
        try {
            Path canonical = projects.requireOpenRoot(root);
            if (!server.isRunning()) return State.UNAVAILABLE;
            if (server.connected(canonical)) return State.CONNECTED;
            var control = projects.requireAutomation(canonical).snapshot().state();
            return control == p.studio.api.automation.ControlState.AGENT_WORKING
                    ? State.RECONNECTING
                    : State.WAITING_FOR_ACCESS;
        } catch (RuntimeException unavailable) {
            return State.UNAVAILABLE;
        }
    }

    @Override
    public OperationSubscription subscribe(Runnable changed) {
        return server.onConnectionChanged(changed);
    }
}
