package p.studio.api.assets;

import java.nio.file.Path;
import java.util.*;
import p.studio.api.values.ValueMaps;

/** Shared authoring values. Constructing these values grants no project or source access. */
public final class AssetBatches {
    private AssetBatches() {}

    public static final int CONTRACT_VERSION = 1;

    /** Includes missing inputs explicitly so creation/deletion invalidates an earlier preview. */
    public record Revision(
            int contractVersion,
            String sha256,
            Map<String, String> inputSha256,
            Set<String> absentPaths) {
        public Revision {
            version(contractVersion);
            hash(sha256);
            inputSha256 = Map.copyOf(inputSha256);
            absentPaths = Set.copyOf(absentPaths);
            inputSha256.forEach((path, digest) -> {
                relative(path);
                hash(digest);
            });
            absentPaths.forEach(AssetBatches::relative);
            if (!Collections.disjoint(inputSha256.keySet(), absentPaths))
                throw new IllegalArgumentException("An input cannot be both present and absent");
        }
    }

    /** An opaque project-bound grant issued by a human source selection, never caller assertion. */
    public record AuthorizedPng(
            String grantId, String sha256, long sizeBytes, int width, int height) {
        public AuthorizedPng {
            text(grantId);
            hash(sha256);
            if (sizeBytes <= 0 || width <= 0 || height <= 0)
                throw new IllegalArgumentException("Invalid PNG input");
        }
    }

    /**
     * Project-contained inputs use existing read authority; external bytes require an issued grant.
     */
    public record PngInput(String projectRelativePath, String externalGrantId, String sha256) {
        public PngInput {
            hash(sha256);
            if ((projectRelativePath == null) == (externalGrantId == null))
                throw new IllegalArgumentException(
                        "Choose a project input or an external source grant");
            if (projectRelativePath != null) relative(projectRelativePath);
            if (externalGrantId != null) text(externalGrantId);
        }
    }

    public sealed interface Mutation
            permits CreateBank,
                    RegisterBank,
                    ImportPng,
                    ComposeBank,
                    ComposeTilemap,
                    ComposePalettes,
                    UpdateContract,
                    BuildParticipation,
                    LibraryGlyphs,
                    RefreshLibraryGlyphs,
                    OrganizeGlyphs,
                    EditGlyphPalette,
                    DeleteGlyphPalette,
                    MoveGlyphBank,
                    DeleteGlyphBank,
                    DeleteSoundBank,
                    EditGlyphAtlas,
                    EditGlyphGroup,
                    EditGlyphProperties {
        String changeId();
    }

    public record CreateBank(
            String changeId,
            String relativeRoot,
            String name,
            AssetFamily family,
            String outputFormat,
            String outputCodec,
            boolean preload)
            implements Mutation {
        public CreateBank {
            text(changeId);
            relative(relativeRoot);
            text(name);
            Objects.requireNonNull(family);
            if (family == AssetFamily.UNKNOWN)
                throw new IllegalArgumentException("Unknown bank family");
            text(outputFormat);
            text(outputCodec);
        }
    }

    public record RegisterBank(String changeId, AssetReference bank) implements Mutation {
        public RegisterBank {
            text(changeId);
            Objects.requireNonNull(bank);
        }
    }

    public record DeleteSoundBank(String changeId, AssetReference bank) implements Mutation {
        public DeleteSoundBank {
            text(changeId);
            Objects.requireNonNull(bank);
        }
    }

    public record DeleteGlyphBank(String changeId, AssetReference bank) implements Mutation {
        public DeleteGlyphBank {
            text(changeId);
            Objects.requireNonNull(bank);
        }
    }

    public record EditGlyphGroup(
            String changeId,
            AssetReference bank,
            String group,
            List<String> expected,
            List<String> tiles,
            boolean remove)
            implements Mutation {
        public EditGlyphGroup {
            text(changeId);
            Objects.requireNonNull(bank);
            text(group);
            expected = List.copyOf(expected);
            tiles = List.copyOf(tiles);
            if (new HashSet<>(tiles).size() != tiles.size())
                throw new IllegalArgumentException("Duplicate tile");
        }
    }

    public record EditGlyphAtlas(
            String changeId,
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Integer> expected,
            Map<String, Integer> positions,
            Map<String, GlyphBanks.Point> expectedPixels,
            Map<String, GlyphBanks.Point> positionsPixels)
            implements Mutation {
        public EditGlyphAtlas(
                String changeId,
                AssetReference bank,
                List<String> paths,
                Map<String, String> copies,
                Map<String, Integer> expected,
                Map<String, Integer> positions) {
            this(changeId, bank, paths, copies, expected, positions, null, null);
        }

        public EditGlyphAtlas {
            text(changeId);
            Objects.requireNonNull(bank);
            paths = List.copyOf(paths);
            copies = Map.copyOf(copies);
            expected = expected == null ? Map.of() : Map.copyOf(expected);
            positions = positions == null ? Map.of() : Map.copyOf(positions);
            if ((expectedPixels == null) != (positionsPixels == null))
                throw new IllegalArgumentException("Both pixel layouts are required");
            if (expectedPixels != null) {
                expectedPixels = Map.copyOf(expectedPixels);
                positionsPixels = Map.copyOf(positionsPixels);
            }
            paths.forEach(AssetBatches::relative);
            copies.forEach((a, b) -> {
                relative(a);
                relative(b);
            });
            if (new HashSet<>(paths).size() != paths.size())
                throw new IllegalArgumentException("Duplicate atlas entry");
        }
    }

    /**
     * Destination is bank-relative. Append/reimport identity rules are enforced by the shared
     * service.
     */
    public record ImportPng(
            String changeId, PngInput source, AssetReference bank, String destination)
            implements Mutation {
        public ImportPng {
            text(changeId);
            Objects.requireNonNull(source);
            Objects.requireNonNull(bank);
            relative(destination);
        }
    }

    public record ComposeBank(String changeId, AssetReference bank, List<String> selectedPaths)
            implements Mutation {
        public ComposeBank {
            text(changeId);
            Objects.requireNonNull(bank);
            selectedPaths = List.copyOf(selectedPaths);
            selectedPaths.forEach(AssetBatches::relative);
            if (new HashSet<>(selectedPaths).size() != selectedPaths.size())
                throw new IllegalArgumentException("Duplicate composition input");
        }
    }

    public record SourcePatch(String path, String before, String after) {
        public SourcePatch {
            relative(path);
            Objects.requireNonNull(before);
            Objects.requireNonNull(after);
        }
    }

    public record MoveGlyphBank(
            String changeId,
            AssetReference bank,
            String destination,
            List<SourcePatch> sources,
            GlyphBanks.Details expectedDetails,
            GlyphBanks.Details details)
            implements Mutation {
        public MoveGlyphBank(
                String changeId,
                AssetReference bank,
                String destination,
                List<SourcePatch> sources) {
            this(changeId, bank, destination, sources, null, null);
        }

        public MoveGlyphBank {
            text(changeId);
            Objects.requireNonNull(bank);
            relative(destination);
            sources = List.copyOf(sources);
            if ((expectedDetails == null) != (details == null))
                throw new IllegalArgumentException("Both detail versions are required");
        }
    }

    public record EditGlyphPalette(
            String changeId,
            AssetReference bank,
            String paletteId,
            String name,
            List<Long> colors,
            boolean published,
            String schemeId)
            implements Mutation {
        public EditGlyphPalette(
                String changeId,
                AssetReference bank,
                String paletteId,
                String name,
                List<Long> colors,
                boolean published) {
            this(changeId, bank, paletteId, name, colors, published, "");
        }

        public EditGlyphPalette {
            schemeId = Objects.requireNonNullElse(schemeId, "");
            text(changeId);
            Objects.requireNonNull(bank);
            UUID.fromString(paletteId);
            text(name);
            colors = List.copyOf(colors);
            if (colors.isEmpty()
                    || colors.size() > 24
                    || colors.stream().anyMatch(c -> c < 0 || c > 0xffffffffL))
                throw new IllegalArgumentException("Expected 1..24 RGBA colors");
        }
    }

    public record DeleteGlyphPalette(
            String changeId,
            AssetReference bank,
            String paletteId,
            String schemeId,
            List<Long> expectedColors)
            implements Mutation {
        public DeleteGlyphPalette {
            text(changeId);
            Objects.requireNonNull(bank);
            text(paletteId);
            text(schemeId);
            expectedColors = List.copyOf(expectedColors);
        }
    }

    public record LibraryGlyphs(
            String changeId, AssetReference bank, String sourceId, List<String> cropIds)
            implements Mutation {
        public LibraryGlyphs {
            text(changeId);
            Objects.requireNonNull(bank);
            UUID.fromString(sourceId);
            cropIds = List.copyOf(cropIds);
            if (cropIds.isEmpty() || new HashSet<>(cropIds).size() != cropIds.size())
                throw new IllegalArgumentException("Select unique crops");
            cropIds.forEach(UUID::fromString);
        }
    }

    public record RefreshLibraryGlyphs(
            String changeId, String sourceId, ImageLibrary.Source imported) implements Mutation {
        public RefreshLibraryGlyphs(String changeId, String sourceId) {
            this(changeId, sourceId, null);
        }

        public RefreshLibraryGlyphs {
            text(changeId);
            UUID.fromString(sourceId);
            if (imported != null && !sourceId.equals(imported.id()))
                throw new IllegalArgumentException("Import source identity mismatch");
        }
    }

    public record OrganizeGlyphs(String changeId, AssetReference bank, List<String> paths)
            implements Mutation {
        public OrganizeGlyphs {
            text(changeId);
            Objects.requireNonNull(bank);
            paths = List.copyOf(paths);
            paths.forEach(AssetBatches::relative);
        }
    }

    public record Palette(int index, List<Long> rgba8888) {
        public Palette {
            rgba8888 = List.copyOf(rgba8888);
            if (index < 0
                    || rgba8888.isEmpty()
                    || rgba8888.size() > 24
                    || rgba8888.stream().anyMatch(color -> color < 0 || color > 0xffff_ffffL))
                throw new IllegalArgumentException("Expected a palette of 1..24 RGBA8888 colors");
        }
    }

    public record ComposePalettes(String changeId, AssetReference bank, List<Palette> palettes)
            implements Mutation {
        public ComposePalettes {
            text(changeId);
            Objects.requireNonNull(bank);
            palettes = List.copyOf(palettes);
            if (palettes.isEmpty()
                    || palettes.size() > 64
                    || palettes.stream().map(Palette::index).distinct().count() != palettes.size())
                throw new IllegalArgumentException("Expected unique explicit palettes");
        }
    }

    public record SceneLayer(
            boolean active,
            AssetReference glyphBank,
            int tileSize,
            float parallaxFactorX,
            float parallaxFactorY,
            int width,
            int height,
            List<SceneTile> tiles) {
        public SceneLayer {
            if (active) Objects.requireNonNull(glyphBank);
            tiles = List.copyOf(tiles);
            if (width <= 0
                    || height <= 0
                    || (long) width * height != tiles.size()
                    || tileSize < 0
                    || !Float.isFinite(parallaxFactorX)
                    || parallaxFactorX < 0
                    || !Float.isFinite(parallaxFactorY)
                    || parallaxFactorY < 0)
                throw new IllegalArgumentException("Invalid scene layer");
        }
    }

    /**
     * Callers name stable artifacts; only the shared packer adapter resolves native glyph indices.
     */
    public record SceneTile(
            boolean active,
            Artifact artifact,
            Integer paletteId,
            boolean flipX,
            boolean flipY,
            String paletteRef) {
        public SceneTile(
                boolean active, Artifact artifact, int paletteId, boolean flipX, boolean flipY) {
            this(active, artifact, paletteId, flipX, flipY, null);
        }

        public SceneTile {
            if (active) Objects.requireNonNull(artifact);
            if ((paletteId == null) == (paletteRef == null))
                throw new IllegalArgumentException("Choose one palette slot or identity");
            if (paletteId != null && paletteId < 0)
                throw new IllegalArgumentException("Negative palette slot");
            if (paletteRef != null) {
                text(paletteRef);
                if (!active)
                    throw new IllegalArgumentException(
                            "An explicit palette requires an active cell");
            }
        }
    }

    public record ArtifactInfo(
            Artifact identity,
            int glyphIndex,
            String fingerprint,
            String sourcePath,
            int width,
            int height) {
        public ArtifactInfo {
            Objects.requireNonNull(identity);
            hash(fingerprint);
            text(sourcePath);
            if (glyphIndex < 0 || width < 1 || height < 1)
                throw new IllegalArgumentException("Invalid artifact geometry");
        }
    }

    public record ComposeTilemap(String changeId, AssetReference bank, List<SceneLayer> layers)
            implements Mutation {
        public ComposeTilemap {
            text(changeId);
            Objects.requireNonNull(bank);
            layers = List.copyOf(layers);
            if (layers.size() != 4)
                throw new IllegalArgumentException("Scene composition requires four layers");
        }
    }

    public record UpdateContract(
            String changeId,
            AssetReference bank,
            boolean preload,
            String outputCodec,
            Map<String, String> codecFields,
            Map<String, String> metadataFields)
            implements Mutation {
        public UpdateContract {
            text(changeId);
            Objects.requireNonNull(bank);
            text(outputCodec);
            codecFields = Map.copyOf(codecFields);
            metadataFields = Map.copyOf(metadataFields);
        }
    }

    public record BuildParticipation(String changeId, AssetReference bank, boolean included)
            implements Mutation {
        public BuildParticipation {
            text(changeId);
            Objects.requireNonNull(bank);
        }
    }

    public record EditGlyphProperties(
            String changeId,
            AssetReference bank,
            GlyphBanks.Details expected,
            GlyphBanks.Details details,
            GlyphBanks.Settings expectedSettings,
            GlyphBanks.Settings settings)
            implements Mutation {
        public EditGlyphProperties {
            text(changeId);
            Objects.requireNonNull(bank);
            Objects.requireNonNull(expected);
            Objects.requireNonNull(details);
            Objects.requireNonNull(expectedSettings);
            Objects.requireNonNull(settings);
        }
    }

    /**
     * Existing opaque bank-local artifact identity, distinct from glyph indices and runtime slots.
     */
    public record Artifact(AssetReference bank, String artifactId) {
        public Artifact {
            Objects.requireNonNull(bank);
            text(artifactId);
        }
    }

    public enum ReferenceKind {
        animation,
        scene,
        metadata
    }

    public record ReferenceUse(
            AssetReference owner, ReferenceKind kind, String location, Artifact target) {
        public ReferenceUse {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(kind);
            text(location);
            Objects.requireNonNull(target);
        }
    }

    /**
     * Explicit references to update and replacement target; no inferred animation/metadata repair.
     */
    public record Rebind(Artifact from, Artifact to, List<ReferenceUse> references) {
        public Rebind {
            Objects.requireNonNull(from);
            Objects.requireNonNull(to);
            references = List.copyOf(references);
            if (references.isEmpty()
                    || references.stream().anyMatch(reference -> !reference.target().equals(from)))
                throw new IllegalArgumentException(
                        "Rebind must name affected references to its source");
        }
    }

    /** Descriptive producer metadata does not execute the producer or regenerate dependents. */
    public record Ownership(
            AssetReference owner,
            String outputPath,
            String producer,
            List<AssetReference> dependencies,
            boolean stale) {
        public Ownership {
            Objects.requireNonNull(owner);
            relative(outputPath);
            text(producer);
            dependencies = List.copyOf(dependencies);
            if (new HashSet<>(dependencies).size() != dependencies.size())
                throw new IllegalArgumentException("Duplicate dependency");
        }
    }

    public record Request(
            Revision expectedRevision,
            List<Mutation> mutations,
            List<Rebind> rebinds,
            List<Ownership> ownership) {
        public Request {
            Objects.requireNonNull(expectedRevision);
            mutations = List.copyOf(mutations);
            rebinds = List.copyOf(rebinds);
            ownership = List.copyOf(ownership);
            if (mutations.stream().map(Mutation::changeId).distinct().count() != mutations.size())
                throw new IllegalArgumentException("Duplicate change ID");
        }
    }

    public enum FileAction {
        create,
        replace,
        delete
    }

    public record FileChange(
            String path, FileAction action, String beforeSha256, String afterSha256) {
        public FileChange {
            relative(path);
            Objects.requireNonNull(action);
            if (beforeSha256 != null) hash(beforeSha256);
            if (afterSha256 != null) hash(afterSha256);
            if (action == FileAction.create && (beforeSha256 != null || afterSha256 == null)
                    || action == FileAction.replace && (beforeSha256 == null || afterSha256 == null)
                    || action == FileAction.delete && (beforeSha256 == null || afterSha256 != null))
                throw new IllegalArgumentException(
                        "File action does not match its before/after bytes");
        }
    }

    public record Conflict(
            String path, String expectedSha256, String observedSha256, String reason) {
        public Conflict {
            relative(path);
            text(reason);
            if (expectedSha256 != null) hash(expectedSha256);
            if (observedSha256 != null) hash(observedSha256);
        }
    }

    /** Nullable facts stay unavailable; producer facts are not reconstructed from prose. */
    public record Diagnostic(
            String producer,
            String code,
            String severity,
            String message,
            boolean blocking,
            String assetRoot,
            String path,
            AssetFamily family,
            List<Integer> missingIndices,
            List<Integer> duplicateIndices,
            List<ReferenceUse> references,
            Long used,
            Long required,
            Long limit,
            Map<String, Object> context) {
        public Diagnostic {
            text(producer);
            text(code);
            text(severity);
            Objects.requireNonNull(message);
            missingIndices = List.copyOf(missingIndices);
            duplicateIndices = List.copyOf(duplicateIndices);
            references = List.copyOf(references);
            context = ValueMaps.object(context);
            for (Integer index : missingIndices) nonNegative(index.longValue());
            for (Integer index : duplicateIndices) nonNegative(index.longValue());
            nonNegative(used);
            nonNegative(required);
            nonNegative(limit);
        }
    }

    public enum PreviewState {
        ready,
        no_op,
        conflict,
        rejected
    }

    public record Preview(
            String batchId,
            String requestId,
            Revision revision,
            Request request,
            PreviewState state,
            List<FileChange> files,
            List<AssetReference> assets,
            List<ReferenceUse> affectedReferences,
            List<Ownership> ownership,
            List<Conflict> conflicts,
            List<Diagnostic> diagnostics) {
        public Preview {
            text(batchId);
            text(requestId);
            Objects.requireNonNull(revision);
            Objects.requireNonNull(request);
            Objects.requireNonNull(state);
            files = List.copyOf(files);
            assets = List.copyOf(assets);
            affectedReferences = List.copyOf(affectedReferences);
            ownership = List.copyOf(ownership);
            conflicts = List.copyOf(conflicts);
            diagnostics = List.copyOf(diagnostics);
            if (!revision.equals(request.expectedRevision()))
                throw new IllegalArgumentException("Preview revision mismatch");
            if ((state == PreviewState.ready || state == PreviewState.no_op)
                    && (!conflicts.isEmpty()
                            || diagnostics.stream().anyMatch(Diagnostic::blocking)))
                throw new IllegalArgumentException("Blocked preview cannot be ready");
            if (state == PreviewState.no_op && !files.isEmpty())
                throw new IllegalArgumentException("No-op cannot change files");
        }

        public boolean canCommit() {
            return state == PreviewState.ready || state == PreviewState.no_op;
        }
    }

    public enum CommitState {
        committed,
        recovered,
        no_op,
        conflict,
        rejected,
        cancelled
    }

    public record Result(
            String batchId,
            String requestId,
            CommitState state,
            Revision before,
            Revision after,
            List<FileChange> files,
            List<AssetReference> assets,
            List<Conflict> conflicts,
            List<Diagnostic> diagnostics) {
        public Result {
            text(batchId);
            text(requestId);
            Objects.requireNonNull(state);
            Objects.requireNonNull(before);
            Objects.requireNonNull(after);
            files = List.copyOf(files);
            assets = List.copyOf(assets);
            conflicts = List.copyOf(conflicts);
            diagnostics = List.copyOf(diagnostics);
            boolean applied =
                    state == CommitState.committed
                            || state == CommitState.recovered
                            || state == CommitState.no_op;
            if (applied
                    && (!conflicts.isEmpty()
                            || diagnostics.stream().anyMatch(Diagnostic::blocking)))
                throw new IllegalArgumentException("Blocked batch cannot be applied");
            if ((!applied || state == CommitState.no_op)
                    && (!before.equals(after) || !files.isEmpty()))
                throw new IllegalArgumentException(
                        "Unapplied/no-op batch cannot change published state");
        }

        public boolean applied() {
            return state == CommitState.committed
                    || state == CommitState.recovered
                    || state == CommitState.no_op;
        }
    }

    private static void version(int value) {
        if (value != CONTRACT_VERSION)
            throw new IllegalArgumentException("Unsupported asset batch contract");
    }

    private static void hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Expected SHA-256");
    }

    private static void text(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Expected nonblank value");
    }

    private static void nonNegative(Long value) {
        if (value != null && value < 0) throw new IllegalArgumentException("Negative fact");
    }

    private static void relative(String value) {
        text(value);
        Path path = Path.of(value);
        if (path.isAbsolute()
                || path.normalize().startsWith("..")
                || value.equals(".")
                || value.contains("\\")
                || !path.normalize().toString().equals(value))
            throw new IllegalArgumentException("Expected normalized relative path");
    }
}
