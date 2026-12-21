package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import p.assets.AssetNamespace;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetBatches.*;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectSession;
import p.studio.core.project.ArenaBankReferences;
import p.studio.core.project.ProjectSceneFiles;

final class ProjectBankRemoval implements BankRemoval {
    private final ProjectSession session;
    private final AssetAuthoringService authoring;
    private final AssetFamily family;
    private final ObjectMapper json = new ObjectMapper();

    ProjectBankRemoval(
            ProjectSession session, AssetAuthoringService authoring, AssetFamily family) {
        this.session = session;
        this.authoring = authoring;
        this.family = family;
    }

    private Path root() {
        if (session.automation().snapshot().closed())
            throw new IllegalStateException("Project closed");
        return session.projectReference().rootPath();
    }

    private AssetSummary bank(AssetReference reference) {
        Path root = root();
        return authoring.catalog(root, null).stream()
                .filter(row ->
                        row.family() == family && row.matches(reference, root.resolve("assets")))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Bank no longer exists"));
    }

    private ProjectLanguageService.AssetRelocation probe(AssetSummary bank) {
        if (bank.assetId() == null)
            throw new IllegalStateException("Register the bank before checking PBS dependencies");
        var result =
                session.language()
                        .relocateAsset(bank.assetId(), "assets.__dependency_probe__", () -> false)
                        .toCompletableFuture()
                        .join();
        if (result.status() != ProjectLanguageService.RenameStatus.READY
                || result.editors() == null) throw new IllegalStateException(result.message());
        return result;
    }

    private SortedSet<String> sourceUses(ProjectLanguageService.AssetRelocation probe) {
        var uses = new TreeSet<String>();
        probe.savedFiles().stream()
                .filter(file -> !file.edits().isEmpty())
                .forEach(file -> uses.add(file.path()));
        probe.editors().files().stream()
                .filter(file -> !file.edits().isEmpty())
                .forEach(file -> uses.add(file.path()));
        return uses;
    }

    private List<String> arenaUses(AssetSummary bank) {
        var project = root();
        var relative = project.resolve("assets").relativize(bank.root()).toString();
        var namespace = AssetNamespace.fromManifestType(family.manifestType());
        var names = new HashSet<String>();
        names.add(namespace.address(relative));
        var legacy = namespace.legacyAddress(relative);
        if (legacy != null) names.add(legacy);
        return ArenaBankReferences.find(project, bank.assetUuid(), names);
    }

    @Override
    public List<String> dependencies(AssetReference reference) {
        var bank = bank(reference);
        var uses = sourceUses(probe(bank));
        uses.addAll(arenaUses(bank));
        if (family == AssetFamily.GLYPH_BANK) {
            authoring.references(root(), null, bank.reference()).stream()
                    .filter(use -> !use.owner().equals(bank.reference()))
                    .map(this::location)
                    .forEach(uses::add);
        }
        return List.copyOf(uses);
    }

    @Override
    public void deleteBank(AssetReference reference) {
        var root = root();
        var bank = bank(reference);
        requireNoArenaUses(bank);
        var revision = authoring.revision(root, null);
        var probe = probe(bank);
        var uses = sourceUses(probe);
        if (!uses.isEmpty())
            throw new IllegalStateException("Bank is referenced in " + String.join(", ", uses));

        Mutation deletion =
                family == AssetFamily.GLYPH_BANK
                        ? new DeleteGlyphBank("delete", reference)
                        : new DeleteSoundBank("delete", reference);
        var preview =
                authoring.preview(
                        root,
                        null,
                        UUID.randomUUID().toString(),
                        new Request(revision, List.of(deletion), List.of(), List.of()));
        if (preview.state() != PreviewState.ready) {
            var reasons = new ArrayList<String>();
            preview.diagnostics().stream()
                    .filter(Diagnostic::blocking)
                    .map(Diagnostic::message)
                    .forEach(reasons::add);
            preview.affectedReferences().stream().map(this::location).forEach(reasons::add);
            preview.conflicts()
                    .forEach(conflict -> reasons.add(conflict.path() + ": " + conflict.reason()));
            throw new IllegalStateException("Cannot delete bank: " + String.join("\n", reasons));
        }
        var documents = session.documents().orElseThrow();
        var prepared = documents.prepareWorkspaceEdit(probe.editors(), () -> false);
        if (!(prepared instanceof ProjectDocuments.WorkspaceEditPreview edit))
            throw new IllegalStateException(prepared.toString());
        var result =
                documents.publishResourceEdit(
                        edit,
                        new p.studio.api.session.ResourceEditContext(
                                "Delete " + family.name(),
                                List.of(root.relativize(bank.root()).toString())),
                        () -> false,
                        () -> {
                            synchronized (ProjectSceneFiles.class) {
                                requireNoArenaUses(bank);
                                commit(root, preview, revision);
                            }
                        });
        if (!result.success()) throw new IllegalStateException(result.message());
    }

    private void requireNoArenaUses(AssetSummary bank) {
        var uses = arenaUses(bank);
        if (!uses.isEmpty())
            throw new IllegalStateException("Bank is referenced in " + String.join("\n", uses));
    }

    private void commit(Path root, Preview preview, Revision revision) {
        AssetBatches.Result committed;
        try {
            committed =
                    authoring.commit(
                            root, null, UUID.randomUUID().toString(), preview.batchId(), revision);
        } catch (RuntimeException failure) {
            try {
                committed = authoring.result(root, null, preview.batchId());
            } catch (RuntimeException unresolved) {
                failure.addSuppressed(unresolved);
                throw failure;
            }
            if (!committed.applied()) throw failure;
        }
        if (!committed.applied())
            throw new IllegalStateException("Bank deletion failed: " + committed);
    }

    String location(ReferenceUse use) {
        String location = use.location();
        if (use.kind() == ReferenceKind.scene)
            try {
                String[] parts = location.split("#", 2);
                String[] pointer = parts[1].split("/");
                int layer = Integer.parseInt(pointer[2]), cell = Integer.parseInt(pointer[4]);
                int width =
                        json.readTree(root().resolve(parts[0]).toFile())
                                .path("layers")
                                .get(layer)
                                .path("width")
                                .asInt(1);
                location =
                        parts[0]
                                + " — layer "
                                + (layer + 1)
                                + ", cell ("
                                + (cell % width)
                                + ","
                                + (cell / width)
                                + ")";
            } catch (Exception unavailable) {
                /* Keep the producer's exact recorded location. */
            }
        return location;
    }
}
