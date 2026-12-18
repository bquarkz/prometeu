package p.studio.core.assets.schema;

import java.util.*;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialArtifactBinding;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialMetadata;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchemaStatus;
import p.studio.api.assets.schema.AssetColorSchemaRules;
import p.studio.api.assets.schema.AssetColorSchemaSession;
import p.studio.api.assets.schema.AssetColorSchemaState;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public final class DefaultAssetColorSchemaSession implements AssetColorSchemaSession {
    private final AssetColorSchemaRules rules;
    private AssetWorkspaceAssetDetails details;
    private AssetStudioGlyphMaterialMetadata localMaterialMetadata;
    private AssetColorSchemaDraft source;
    private AssetColorSchemaDraft draft;
    private boolean editing;

    public DefaultAssetColorSchemaSession(AssetColorSchemaRules rules) {
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    public void replaceDetails(AssetWorkspaceAssetDetails details) {
        this.details = details;
        this.localMaterialMetadata = details == null ? null : details.glyphMaterialMetadata();
        if (!ready()) {
            source = null;
            draft = null;
            editing = false;
            return;
        }
        selectSchema(defaultSchemaId());
    }

    public void replaceMaterialMetadata(AssetStudioGlyphMaterialMetadata metadata) {
        this.localMaterialMetadata = Objects.requireNonNull(metadata, "metadata");
        if (ready() && !editing) {
            final String selected = draft == null ? null : draft.schemaId();
            selectSchema(findSchema(selected).isPresent() ? selected : defaultSchemaId());
        }
    }

    public boolean ready() {
        return details != null && details.summary().assetFamily() == AssetFamily.GLYPH_BANK;
    }

    @Override
    public void beginEdit() {
        if (ready()) {
            source = AssetColorSchemaDraft.noSelection();
            draft = source;
            editing = true;
        }
    }

    @Override
    public void apply() {
        if (draft != null) {
            source = draft;
            editing = false;
        }
    }

    @Override
    public void reset() {
        if (source != null) {
            draft = source;
        }
    }

    @Override
    public void cancel() {
        reset();
        editing = false;
    }

    @Override
    public void selectSchema(String schemaId) {
        if (!ready()) {
            return;
        }
        final AssetColorSchemaDraft selected =
                schemaId == null ? AssetColorSchemaDraft.noSelection() : sourceDraft(schemaId);
        if (editing) {
            draft = selected.asUpdateDraft(rules);
        } else {
            source = selected;
            draft = selected;
        }
    }

    @Override
    public void createSchema() {
        if (ready() && editing) {
            draft = sourceDraft(nextSchemaId()).asUpdateDraft(rules);
        }
    }

    @Override
    public void markSelectedSchemaForRemoval() {
        if (!editing || draft == null) {
            return;
        }
        draft =
                draft.existingSchema()
                        ? draft.markForRemoval()
                        : AssetColorSchemaDraft.noSelection();
    }

    @Override
    public void moveToAssigned(List<AssetWorkspaceBankCompositionFile> files) {
        if (editing && draft != null) {
            draft = draft.moveToAssigned(files, rules);
        }
    }

    @Override
    public void moveToAvailable(List<AssetWorkspaceBankCompositionFile> files) {
        if (editing && draft != null) {
            draft = draft.moveToAvailable(files, rules);
        }
    }

    @Override
    public void moveAssignedUp(int index) {
        if (editing && draft != null) {
            draft = draft.moveAssignedUp(index, rules);
        }
    }

    @Override
    public void moveAssignedDown(int index) {
        if (editing && draft != null) {
            draft = draft.moveAssignedDown(index, rules);
        }
    }

    @Override
    public AssetColorSchemaState state() {
        if (draft == null) {
            return new AssetColorSchemaState(
                    false, false, null, false, false, List.of(), List.of(), List.of());
        }
        return new AssetColorSchemaState(
                editing,
                !Objects.equals(source, draft),
                draft.schemaId(),
                draft.existingSchema(),
                draft.removeRequested(),
                draft.availableTiles(),
                draft.assignedTiles(),
                draft.orderedColors(rules));
    }

    public AssetStudioGlyphMaterialMetadata metadata() {
        if (!ready() || localMaterialMetadata == null) {
            return new AssetStudioGlyphMaterialMetadata(List.of(), List.of(), null);
        }
        return localMaterialMetadata;
    }

    public List<AssetStudioGlyphMaterialSchema> schemas() {
        return metadata().schemas();
    }

    public List<AssetWorkspaceBankCompositionFile> selectedTiles() {
        if (!ready()) {
            return List.of();
        }
        return details.bankComposition().selectedFiles().stream()
                .filter(rules::supportsSchemaAuthoring)
                .filter(file -> rules.artifactId(file) != null)
                .toList();
    }

    public List<AssetWorkspaceBankCompositionFile> availableTilesForCreate() {
        final Set<String> reservedArtifactIds = new HashSet<>();
        for (AssetStudioGlyphMaterialSchema schema : schemas()) {
            schema.artifactBindings()
                    .forEach(binding -> reservedArtifactIds.add(binding.artifactId()));
        }
        return selectedTiles().stream()
                .filter(file -> !reservedArtifactIds.contains(rules.artifactId(file)))
                .toList();
    }

    public List<AssetWorkspaceBankCompositionFile> availableTilesForEdit(String schemaId) {
        final AssetStudioGlyphMaterialSchema schema = findSchema(schemaId).orElse(null);
        if (schema == null) {
            return availableTilesForCreate();
        }
        final Set<String> current =
                schema.artifactBindings().stream()
                        .map(AssetStudioGlyphMaterialArtifactBinding::artifactId)
                        .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        final Set<String> reservedElsewhere = new HashSet<>();
        for (AssetStudioGlyphMaterialSchema candidate : schemas()) {
            if (candidate.schemaId().equals(schemaId)) {
                continue;
            }
            candidate
                    .artifactBindings()
                    .forEach(binding -> reservedElsewhere.add(binding.artifactId()));
        }
        return selectedTiles().stream()
                .filter(file ->
                        current.contains(rules.artifactId(file))
                                || !reservedElsewhere.contains(rules.artifactId(file)))
                .toList();
    }

    public boolean canRemove(String schemaId) {
        return metadata().palettes().stream()
                .noneMatch(palette -> palette.schemaId().equals(schemaId));
    }

    public Optional<AssetStudioGlyphMaterialSchema> findSchema(String schemaId) {
        return schemas().stream().filter(schema -> schema.schemaId().equals(schemaId)).findFirst();
    }

    public AssetStudioGlyphMaterialMetadata upsertSchema(
            String schemaId,
            List<AssetWorkspaceBankCompositionFile> assignedTiles,
            List<String> orderedColors) {
        final AssetStudioGlyphMaterialMetadata current = metadata();
        final AssetStudioGlyphMaterialSchema existing = current.findSchema(schemaId).orElse(null);
        final AssetStudioGlyphMaterialSchema next =
                buildSchema(schemaId, existing, assignedTiles, orderedColors);
        final List<AssetStudioGlyphMaterialSchema> schemas = new ArrayList<>();
        boolean replaced = false;
        for (AssetStudioGlyphMaterialSchema schema : current.schemas()) {
            if (schema.schemaId().equals(schemaId)) {
                schemas.add(next);
                replaced = true;
            } else {
                schemas.add(schema);
            }
        }
        if (!replaced) {
            schemas.add(next);
        }
        schemas.sort(
                Comparator.comparing(
                        AssetStudioGlyphMaterialSchema::schemaId, String.CASE_INSENSITIVE_ORDER));
        return new AssetStudioGlyphMaterialMetadata(
                schemas, current.palettes(), current.supportFile());
    }

    public AssetStudioGlyphMaterialMetadata removeSchema(String schemaId) {
        if (!canRemove(schemaId)) {
            throw new IllegalStateException("Schema is still referenced by one or more palettes.");
        }
        final AssetStudioGlyphMaterialMetadata current = metadata();
        final List<AssetStudioGlyphMaterialSchema> schemas =
                current.schemas().stream()
                        .filter(schema -> !schema.schemaId().equals(schemaId))
                        .toList();
        return new AssetStudioGlyphMaterialMetadata(
                schemas, current.palettes(), current.supportFile());
    }

    public String nextSchemaId() {
        int next = 1;
        final Set<String> ids =
                schemas().stream()
                        .map(AssetStudioGlyphMaterialSchema::schemaId)
                        .collect(java.util.stream.Collectors.toSet());
        while (ids.contains("schema-" + next)) {
            next += 1;
        }
        return "schema-" + next;
    }

    public int unassignedTileCount() {
        return availableTilesForCreate().size();
    }

    private AssetColorSchemaDraft sourceDraft(String schemaId) {
        final AssetStudioGlyphMaterialSchema schema = findSchema(schemaId).orElse(null);
        final List<AssetWorkspaceBankCompositionFile> selectableTiles =
                schema == null
                        ? availableTilesForCreate()
                        : availableTilesForEdit(schema.schemaId());
        final Set<String> assignedArtifactIds =
                schema == null
                        ? Set.of()
                        : schema.artifactBindings().stream()
                                .map(AssetStudioGlyphMaterialArtifactBinding::artifactId)
                                .collect(
                                        java.util.stream.Collectors.toCollection(
                                                LinkedHashSet::new));
        final List<AssetWorkspaceBankCompositionFile> assignedTiles =
                selectableTiles.stream()
                        .filter(file -> assignedArtifactIds.contains(rules.artifactId(file)))
                        .toList();
        final List<AssetWorkspaceBankCompositionFile> availableTiles =
                selectableTiles.stream()
                        .filter(file -> !assignedArtifactIds.contains(rules.artifactId(file)))
                        .toList();
        final List<String> preferredColors =
                schema == null
                        ? List.of()
                        : schema.materialIndices().entrySet().stream()
                                .sorted(Map.Entry.comparingByKey())
                                .map(Map.Entry::getValue)
                                .toList();
        return new AssetColorSchemaDraft(
                schemaId,
                schema != null,
                false,
                availableTiles,
                assignedTiles,
                preferredColors,
                schema == null);
    }

    private String defaultSchemaId() {
        return schemas().stream()
                .map(AssetStudioGlyphMaterialSchema::schemaId)
                .findFirst()
                .orElse(null);
    }

    private AssetStudioGlyphMaterialSchema buildSchema(
            String schemaId,
            AssetStudioGlyphMaterialSchema existing,
            List<AssetWorkspaceBankCompositionFile> assignedTiles,
            List<String> orderedColors) {
        final Map<Integer, String> materialIndices = new LinkedHashMap<>();
        for (int index = 0; index < orderedColors.size(); index += 1) {
            materialIndices.put(index, normalizeHtmlColor(orderedColors.get(index)));
        }
        final List<AssetStudioGlyphMaterialArtifactBinding> bindings =
                assignedTiles.stream()
                        .map(file ->
                                new AssetStudioGlyphMaterialArtifactBinding(
                                        rules.artifactId(file), rules.fingerprint(file)))
                        .toList();
        final boolean unchanged =
                existing != null
                        && existing.materialIndices().equals(materialIndices)
                        && existing.artifactBindings().equals(bindings);
        final int version =
                existing == null ? 1 : unchanged ? existing.version() : existing.version() + 1;
        final AssetStudioGlyphMaterialSchemaStatus status =
                existing == null || !unchanged
                        ? AssetStudioGlyphMaterialSchemaStatus.OK
                        : existing.status();
        return new AssetStudioGlyphMaterialSchema(
                schemaId, status, version, materialIndices, bindings);
    }

    private static String normalizeHtmlColor(String color) {
        return Objects.requireNonNull(color, "color").trim().toUpperCase();
    }
}
