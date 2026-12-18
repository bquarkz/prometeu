package p.studio.core.assets;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import p.studio.api.assets.*;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.core.project.ProjectAccessRegistry;

/**
 * One admitted service for local human and current-task callers. Persistence owns durable dedup.
 */
public final class DefaultAssetAuthoringService implements AssetAuthoringService {
    private final ProjectAccessRegistry projects;
    private final ProjectCatalog catalog;
    private final AssetBatchWorkspace workspace;
    private final OperationExecutor executor;

    private record Key(Path root, String task, String operation, String request) {}

    private record Pending(Object parameters, CompletableFuture<Object> result) {}

    private final Map<Key, Pending> requests = new ConcurrentHashMap<>();

    public DefaultAssetAuthoringService(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            AssetBatchWorkspace workspace,
            OperationExecutor executor) {
        this.projects = projects;
        this.catalog = catalog;
        this.workspace = workspace;
        this.executor = executor;
    }

    private AutomationSession authorize(Path root, String task) {
        var session = projects.requireAutomation(projects.requireOpenRoot(root));
        var snapshot = session.snapshot();
        if (snapshot.closed()) throw new ControlDeniedException(ControlResult.Status.CLOSED);
        if (task != null
                && (snapshot.state() != ControlState.AGENT_WORKING
                        || snapshot.task() == null
                        || !task.equals(snapshot.task().value())))
            throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
        return session;
    }

    private ProjectReference project(Path root, String task) {
        authorize(root, task);
        return catalog.openProject(root);
    }

    @Override
    public List<AssetSummary> catalog(Path root, String task) {
        return workspace.catalog(project(root, task));
    }

    @Override
    public List<AssetBatches.ArtifactInfo> artifacts(Path root, String task, AssetReference bank) {
        return workspace.artifacts(project(root, task), bank);
    }

    @Override
    public List<AssetBatches.ArtifactInfo> previewArtifacts(
            Path root, String task, String batch, AssetReference bank) {
        return workspace.previewArtifacts(project(root, task), batch, bank);
    }

    @Override
    public AssetDetailsSnapshot inspect(Path root, String task, AssetReference bank) {
        return workspace.inspect(project(root, task), bank);
    }

    @Override
    public BankIndex<GlyphBanks.Composition> openGlyphBankIndex(Path root, String task) {
        var index = workspace.openGlyphBankIndex(project(root, task));
        return new BankIndex<>(
                index.roots(),
                paths -> {
                    authorize(root, task);
                    return index.reader().apply(paths);
                });
    }

    @Override
    public List<GlyphBanks.Composition> glyphBankCompositions(Path root, String task) {
        return workspace.glyphBankCompositions(project(root, task));
    }

    @Override
    public List<AssetDetailsSnapshot> inspectGlyphBanks(Path root, String task) {
        return workspace.inspectGlyphBanks(project(root, task));
    }

    @Override
    public void moveStudioGlyph(
            Path root, AssetReference bank, String id, int expected, int destination) {
        mutate(
                root,
                null,
                () -> {
                    workspace.moveStudioGlyph(
                            catalog.openProject(root), bank, id, expected, destination);
                    return Boolean.TRUE;
                });
    }

    @Override
    public boolean saveImageRecipe(
            Path root,
            ImageLibrary.Source expected,
            ImageLibrary.Source draft,
            Runnable confirmImage) {
        return mutate(
                root,
                null,
                () ->
                        workspace.saveImageRecipe(
                                catalog.openProject(root), expected, draft, confirmImage));
    }

    @Override
    public boolean publishGlyphComposition(Path root, AssetBatches.Mutation edit) {
        return mutate(
                root,
                null,
                () -> workspace.publishGlyphComposition(catalog.openProject(root), edit));
    }

    @Override
    public boolean appendAtlasCopies(Path root, AssetBatches.EditGlyphAtlas edit) {
        return mutate(
                root, null, () -> workspace.appendAtlasCopies(catalog.openProject(root), edit));
    }

    @Override
    public Map<String, GlyphBanks.Point> studioGlyphPixels(Path root, AssetReference bank) {
        return mutate(
                root, null, () -> workspace.studioGlyphPixels(catalog.openProject(root), bank));
    }

    @Override
    public void saveStudioGlyphLayout(
            Path root,
            AssetReference bank,
            Map<String, Integer> expected,
            Map<String, Integer> positions) {
        var baseline = Map.copyOf(expected);
        var draft = Map.copyOf(positions);
        mutate(
                root,
                null,
                () -> {
                    workspace.saveStudioGlyphLayout(
                            catalog.openProject(root), bank, baseline, draft);
                    return Boolean.TRUE;
                });
    }

    @Override
    public GlyphBanks.Details glyphDetails(Path root, AssetReference bank) {
        return workspace.glyphDetails(project(root, null), bank);
    }

    @Override
    public boolean renameGlyphBank(
            Path root,
            Path expectedRoot,
            AssetBatches.MoveGlyphBank move,
            AssetBatches.EditGlyphProperties properties) {
        return mutate(
                root,
                null,
                () ->
                        workspace.renameGlyphBank(
                                catalog.openProject(root), expectedRoot, move, properties));
    }

    @Override
    public boolean saveGlyphProperties(Path root, AssetBatches.EditGlyphProperties edit) {
        return mutate(
                root, null, () -> workspace.saveGlyphProperties(catalog.openProject(root), edit));
    }

    @Override
    public void saveGlyphDetails(
            Path root,
            AssetReference bank,
            GlyphBanks.Details expected,
            GlyphBanks.Details details) {
        mutate(
                root,
                null,
                () -> {
                    workspace.saveGlyphDetails(catalog.openProject(root), bank, expected, details);
                    return Boolean.TRUE;
                });
    }

    @Override
    public boolean glyphBankLocked(Path root, AssetReference bank) {
        return workspace.glyphBankLocked(project(root, null), bank);
    }

    @Override
    public void setGlyphBankLocked(Path root, AssetReference bank, boolean locked) {
        mutate(
                root,
                null,
                () -> {
                    workspace.setGlyphBankLocked(catalog.openProject(root), bank, locked);
                    return Boolean.TRUE;
                });
    }

    @Override
    public List<AssetBatches.ReferenceUse> references(Path root, String task, AssetReference bank) {
        return workspace.references(project(root, task), bank);
    }

    @Override
    public AssetBatches.Revision revision(Path root, String task) {
        return workspace.revision(project(root, task));
    }

    @Override
    public List<AssetBatches.Ownership> dependencies(Path root, String task, AssetReference asset) {
        return workspace.dependencies(project(root, task), asset);
    }

    @Override
    public AssetBudgets.Snapshot budget(Path root, String task) {
        return workspace.budget(project(root, task));
    }

    @Override
    public AssetBatches.Preview preview(Path root, String task, String batch) {
        return workspace.preview(project(root, task), task, batch);
    }

    @Override
    public AssetBatches.Result result(Path root, String task, String batch) {
        return workspace.result(project(root, task), task, batch);
    }

    @Override
    public AssetBatches.AuthorizedPng authorizePng(Path root, Path source) {
        return mutate(root, null, () -> workspace.authorize(catalog.openProject(root), source));
    }

    @Override
    public AssetBatches.Preview preview(
            Path root, String task, String request, AssetBatches.Request changes) {
        request(request);
        return deduplicate(
                root,
                task,
                "preview",
                request,
                changes,
                () ->
                        mutate(
                                root,
                                task,
                                () ->
                                        workspace.preview(
                                                catalog.openProject(root),
                                                task,
                                                request,
                                                changes)));
    }

    @Override
    public AssetBatches.Result commit(
            Path root, String task, String request, String batch, AssetBatches.Revision revision) {
        request(request);
        return deduplicate(
                root,
                task,
                "commit",
                request,
                List.of(batch, revision),
                () ->
                        mutate(
                                root,
                                task,
                                () ->
                                        workspace.commit(
                                                catalog.openProject(root),
                                                task,
                                                request,
                                                batch,
                                                revision)));
    }

    @SuppressWarnings("unchecked")
    private <T> T deduplicate(
            Path root,
            String task,
            String operation,
            String request,
            Object parameters,
            Callable<T> work) {
        authorize(root, task);
        var key = new Key(projects.requireOpenRoot(root), task, operation, request);
        var candidate = new Pending(parameters, new CompletableFuture<>());
        var existing = requests.putIfAbsent(key, candidate);
        if (existing != null) {
            if (!existing.parameters().equals(parameters))
                throw new AutomationException(
                        AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                        "Asset request parameters changed");
            return (T) existing.result().join();
        }
        try {
            T value = work.call();
            candidate.result().complete(value);
            return value;
        } catch (RuntimeException failure) {
            candidate.result().completeExceptionally(failure);
            requests.remove(key, candidate);
            throw failure;
        } catch (Exception failure) {
            candidate.result().completeExceptionally(failure);
            requests.remove(key, candidate);
            throw new IllegalStateException(failure);
        }
    }

    private <T> T mutate(Path root, String task, Callable<T> work) {
        var session = authorize(root, task);
        var value = new java.util.concurrent.atomic.AtomicReference<T>();
        OperationHandle<?> handle;
        ManualLease lease = null;
        synchronized (session) {
            authorize(root, task);
            if (task == null) lease = projects.enterManual(root);
            try {
                Callable<AutomationOutcome> action =
                        () -> {
                            value.set(work.call());
                            return new AutomationOutcome(
                                    AutomationOutcome.Kind.SUCCEEDED, 0, 0, List.of(), null);
                        };
                handle =
                        task == null
                                ? executor.submit("Asset authoring", action)
                                : session.submit(
                                        session.snapshot().task(), "Asset authoring", action);
                if (lease != null) lease.onProjectClose(handle::cancel);
            } catch (RuntimeException failure) {
                if (lease != null) lease.close();
                throw failure;
            }
        }
        boolean interrupted = false;
        try {
            var terminated = handle.termination().toCompletableFuture();
            while (true)
                try {
                    terminated.get();
                    break;
                } catch (InterruptedException stop) {
                    interrupted = true;
                    handle.cancel();
                }
            handle.completion().toCompletableFuture().join();
            if (value.get() == null)
                throw new CancellationException("Asset operation did not publish a result");
            return value.get();
        } catch (ExecutionException | CompletionException failure) {
            if (value.get() instanceof AssetBatches.Result result && result.applied())
                return value.get();
            Throwable cause = failure.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null)
                cause = cause.getCause();
            if (cause instanceof RuntimeException domain) throw domain;
            throw new IllegalStateException("Asset operation failed", cause);
        } finally {
            if (lease != null) lease.close();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void request(String request) {
        if (request == null || request.isBlank() || request.length() > 256)
            throw new IllegalArgumentException("Bounded requestId required");
    }
}
