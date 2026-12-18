package p.studio.api.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AssetAuthoringContractTest {
    private static final String DIGEST = "a".repeat(64);
    private static final AssetReference BANK = AssetReference.forAssetId(42);

    @Test
    void previewCanRepresentRebindRejectionAndConflictWithoutPublishing() {
        var revision = revision();
        var oldGlyph = new AssetBatches.Artifact(BANK, "original-artifact");
        var animation =
                new AssetBatches.ReferenceUse(
                        BANK, AssetBatches.ReferenceKind.animation, "walk.frames[0]", oldGlyph);
        var rebind =
                new AssetBatches.Rebind(
                        oldGlyph,
                        new AssetBatches.Artifact(BANK, "replacement-artifact"),
                        List.of(animation));
        var ownership =
                new AssetBatches.Ownership(
                        BANK, "assets/hero/atlas.png", "internal:glyph-pack", List.of(BANK), true);
        var request =
                new AssetBatches.Request(
                        revision,
                        List.of(
                                new AssetBatches.ComposeBank(
                                        "reorder", BANK, List.of("g1.png", "g0.png"))),
                        List.of(),
                        List.of(ownership));
        var nested = new ArrayList<>(List.of(0));
        var diagnostic =
                new AssetBatches.Diagnostic(
                        "packer",
                        "EXPLICIT_REBIND_REQUIRED",
                        "error",
                        "Referenced glyph reordered",
                        true,
                        "assets/hero",
                        "assets/hero/animation.json",
                        AssetFamily.GLYPH_BANK,
                        List.of(),
                        List.of(),
                        List.of(animation),
                        null,
                        null,
                        null,
                        Map.of("references", nested));
        nested.clear();
        var rejected =
                new AssetBatches.Preview(
                        "batch",
                        "preview-request",
                        revision,
                        request,
                        AssetBatches.PreviewState.rejected,
                        List.of(),
                        List.of(BANK),
                        List.of(animation),
                        List.of(ownership),
                        List.of(),
                        List.of(diagnostic));
        assertFalse(rejected.canCommit());
        assertEquals(List.of(0), rejected.diagnostics().getFirst().context().get("references"));
        assertEquals(List.of(animation), rebind.references());
        var conflict =
                new AssetBatches.Conflict(
                        "prometeu.json", DIGEST, "b".repeat(64), "Input changed externally");
        assertFalse(
                new AssetBatches.Preview(
                                "batch",
                                "preview-request",
                                revision,
                                request,
                                AssetBatches.PreviewState.conflict,
                                List.of(),
                                List.of(BANK),
                                List.of(),
                                List.of(),
                                List.of(conflict),
                                List.of())
                        .canCommit());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBatches.Preview(
                                "batch",
                                "preview-request",
                                revision,
                                request,
                                AssetBatches.PreviewState.ready,
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of(diagnostic)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBatches.ImportPng(
                                "import",
                                new AssetBatches.PngInput(null, "grant", DIGEST),
                                BANK,
                                "../outside.png"));
        assertEquals(
                "inputs/hero.png",
                new AssetBatches.PngInput("inputs/hero.png", null, DIGEST).projectRelativePath());
        assertThrows(
                IllegalArgumentException.class,
                () -> new AssetBatches.PngInput("../outside.png", null, DIGEST));
    }

    @Test
    void noOpAndRecoveredAppliedResultsRemainDistinctFromCancellationBeforeCommit() {
        var before = revision();
        var after =
                new AssetBatches.Revision(
                        1, "b".repeat(64), Map.of("prometeu.json", DIGEST), Set.of());
        var file =
                new AssetBatches.FileChange(
                        "assets/hero/g0.png", AssetBatches.FileAction.create, null, DIGEST);
        var request = new AssetBatches.Request(before, List.of(), List.of(), List.of());
        assertTrue(
                new AssetBatches.Preview(
                                "batch",
                                "preview",
                                before,
                                request,
                                AssetBatches.PreviewState.no_op,
                                List.of(),
                                List.of(BANK),
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of())
                        .canCommit());
        for (var state :
                List.of(AssetBatches.CommitState.committed, AssetBatches.CommitState.recovered)) {
            var result =
                    new AssetBatches.Result(
                            "batch",
                            "commit",
                            state,
                            before,
                            after,
                            List.of(file),
                            List.of(BANK),
                            List.of(),
                            List.of());
            assertTrue(result.applied());
            assertEquals(after, result.after());
        }
        assertTrue(
                new AssetBatches.Result(
                                "batch",
                                "commit",
                                AssetBatches.CommitState.no_op,
                                before,
                                before,
                                List.of(),
                                List.of(BANK),
                                List.of(),
                                List.of())
                        .applied());
        assertFalse(
                new AssetBatches.Result(
                                "batch",
                                "commit",
                                AssetBatches.CommitState.cancelled,
                                before,
                                before,
                                List.of(),
                                List.of(),
                                List.of(),
                                List.of())
                        .applied());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBatches.Result(
                                "batch",
                                "commit",
                                AssetBatches.CommitState.cancelled,
                                before,
                                after,
                                List.of(file),
                                List.of(BANK),
                                List.of(),
                                List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBatches.Revision(
                                1,
                                DIGEST,
                                Map.of("prometeu.json", DIGEST),
                                Set.of("prometeu.json")));
    }

    @Test
    void unknownCapacityAllowsUnqualifiedBuildButCannotStartManagedExecution() {
        var unknown =
                snapshot(
                        AssetBudgets.ProfileSelection.unknown(null, "No selected runtime/profile"),
                        17,
                        0);
        assertTrue(unknown.buildAllowed());
        assertFalse(unknown.managedExecutionAllowed());
        assertNull(unknown.pools().getFirst().limit());
        var selection =
                new AssetBudgets.ProfileSelection(
                        AssetBudgets.QualificationState.known,
                        DIGEST,
                        profile(),
                        "Exact executable qualified");
        var atLimit = snapshot(selection, 16, 1);
        assertTrue(atLimit.buildAllowed());
        assertTrue(atLimit.managedExecutionAllowed());
        assertEquals(16, atLimit.pools().getFirst().requiredSlots());
        assertTrue(atLimit.pools().getFirst().potentialExceedsKnownLimit());
        var excess = snapshot(selection, 17, 0);
        assertFalse(excess.buildAllowed());
        assertFalse(excess.managedExecutionAllowed());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBudgets.ProfileSelection(
                                AssetBudgets.QualificationState.known,
                                "b".repeat(64),
                                profile(),
                                "Changed executable"));
        var incompleteEvidence = profile().evidence().subList(0, 2);
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBudgets.Profile(
                                1,
                                "fixture",
                                "fixture",
                                DIGEST,
                                profile().limits(),
                                incompleteEvidence));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AssetBudgets.Snapshot(
                                revision(), selection, List.of(), List.of(), List.of()));
    }

    private AssetBatches.Revision revision() {
        return new AssetBatches.Revision(
                1,
                DIGEST,
                Map.of("prometeu.json", DIGEST, "assets/.prometeu/index.json", DIGEST),
                Set.of("assets/hero/new.png"));
    }

    private AssetBudgets.Profile profile() {
        var evidence =
                Arrays.stream(AssetBudgets.BankType.values())
                        .map(type ->
                                new AssetBudgets.BoundaryEvidence(
                                        type, 16, 17, "fixture/" + type + ".json", DIGEST))
                        .toList();
        return new AssetBudgets.Profile(
                1,
                "fixture-only",
                "fixture-runtime",
                DIGEST,
                Map.of(
                        AssetBudgets.BankType.glyph,
                        16,
                        AssetBudgets.BankType.sound,
                        16,
                        AssetBudgets.BankType.scene,
                        16),
                evidence);
    }

    private AssetBudgets.Snapshot snapshot(
            AssetBudgets.ProfileSelection selection, int preloads, int potential) {
        var pools =
                Arrays.stream(AssetBudgets.BankType.values())
                        .map(type -> {
                            var banks =
                                    IntStream.range(0, preloads)
                                            .mapToObj(index ->
                                                    new AssetBudgets.Bank(
                                                            AssetReference.forAssetId(index + 42),
                                                            "assets/" + type + "/bank-" + index))
                                            .toList();
                            var slots =
                                    IntStream.range(0, preloads)
                                            .mapToObj(index ->
                                                    new AssetBudgets.Preload(
                                                            banks.get(index), index, List.of()))
                                            .toList();
                            var dynamic =
                                    IntStream.range(0, potential)
                                            .mapToObj(index ->
                                                    new AssetBudgets.Bank(
                                                            AssetReference.forAssetId(1000 + index),
                                                            "assets/" + type + "/dynamic-" + index))
                                            .toList();
                            return new AssetBudgets.Pool(
                                    type,
                                    banks,
                                    banks,
                                    slots,
                                    dynamic,
                                    selection.profile() == null
                                            ? null
                                            : selection.profile().limits().get(type));
                        })
                        .toList();
        return new AssetBudgets.Snapshot(revision(), selection, List.of(), pools, List.of());
    }
}
