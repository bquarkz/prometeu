package p.packer.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Stream;
import p.packer.PackerWorkspacePaths;
import p.packer.PackerWorkspaceService;
import p.packer.dtos.PackerDiagnosticDTO;
import p.packer.dtos.PackerPackSummaryAssetDTO;
import p.packer.dtos.PackerPackSummaryDTO;
import p.packer.dtos.PackerPackValidationAssetDTO;
import p.packer.events.PackerEventKind;
import p.packer.events.PackerEventSink;
import p.packer.events.PackerProgress;
import p.packer.messages.*;
import p.packer.messages.assets.*;
import p.packer.messages.assets.PublishedBankOrder;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;
import p.packer.models.*;
import p.packer.repositories.FileSystemPackerCacheRepository;
import p.packer.repositories.PackerAssetWalker;
import p.packer.repositories.PackerContractFingerprint;
import p.packer.repositories.PackerRuntimeAssetMaterializer;
import p.packer.repositories.PackerRuntimeRegistry;

public final class FileSystemPackerWorkspaceService implements PackerWorkspaceService {
    private static final int GLYPH_BANK_MAX_PALETTE_COUNT = 64;
    private static final int GLYPH_BANK_COLORS_PER_PALETTE = 24;
    private static final int GLYPH_BANK_RGBA8888_BYTES_PER_COLOR = 4;
    private static final String SCENE_BANK_SUPPORT_FILE = "scene-bank.studio.json";
    private static final String SCENE_PACK_REQUEST_FILE =
            p.packer.messages.assets.SceneLayerBank.REQUEST_FILE;

    private final ObjectMapper mapper;
    private final PackerWorkspaceFoundation workspaceFoundation;
    private final PackerAssetDeclarationParser declarationParser;

    private record ManifestHeader(
            long size,
            java.nio.file.attribute.FileTime modified,
            Object fileKey,
            AssetFamilyCatalog family) {
        boolean matches(java.nio.file.attribute.BasicFileAttributes attrs) {
            return size == attrs.size()
                    && modified.equals(attrs.lastModifiedTime())
                    && Objects.equals(fileKey, attrs.fileKey());
        }
    }

    private final Map<Path, Map<Path, ManifestHeader>> bankHeaders =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final PackerAssetDetailsService detailsService;
    private final PackerAssetActionReadService actionReadService;
    private final PackerRuntimePatchService runtimePatchService;
    private final PackerRuntimeRegistry runtimeRegistry;
    private final FileSystemPackerCacheRepository cacheRepository;
    private final PackerProjectWriteCoordinator writeCoordinator;
    private final PackerEventSink eventSink;
    private final PackerGlyphMaterialSupport glyphMaterialSupport;

    public FileSystemPackerWorkspaceService(
            ObjectMapper mapper,
            PackerWorkspaceFoundation workspaceFoundation,
            PackerAssetDetailsService detailsService,
            PackerAssetActionReadService actionReadService,
            PackerRuntimePatchService runtimePatchService,
            PackerRuntimeRegistry runtimeRegistry,
            FileSystemPackerCacheRepository cacheRepository,
            PackerProjectWriteCoordinator writeCoordinator,
            PackerEventSink eventSink) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.workspaceFoundation =
                Objects.requireNonNull(workspaceFoundation, "workspaceFoundation");
        this.declarationParser = new PackerAssetDeclarationParser(mapper);
        this.detailsService = Objects.requireNonNull(detailsService, "detailsService");
        this.actionReadService = Objects.requireNonNull(actionReadService, "actionReadService");
        this.runtimePatchService =
                Objects.requireNonNull(runtimePatchService, "runtimePatchService");
        this.runtimeRegistry = Objects.requireNonNull(runtimeRegistry, "runtimeRegistry");
        this.cacheRepository = Objects.requireNonNull(cacheRepository, "cacheRepository");
        this.writeCoordinator = Objects.requireNonNull(writeCoordinator, "writeCoordinator");
        this.eventSink = Objects.requireNonNull(eventSink, "eventSink");
        this.glyphMaterialSupport = new PackerGlyphMaterialSupport(mapper);
    }

    private final java.util.Map<Path, Long> publicationEpochs =
            new java.util.concurrent.ConcurrentHashMap<>();

    private PackerRuntimeSnapshot cachedSnapshot(PackerProjectContext project) {
        long epoch = PackerFilePublication.epoch(project.rootPath());
        Long previous = publicationEpochs.put(project.rootPath(), epoch);
        return previous != null && previous != epoch
                ? runtimeRegistry.refresh(project).snapshot()
                : runtimeRegistry.getOrLoad(project).snapshot();
    }

    @Override
    public <T> T withProject(PackerProjectContext project, java.util.concurrent.Callable<T> work) {
        return writeCoordinator.execute(project, work);
    }

    @Override
    public void publishWorkspaceFiles(PublishWorkspaceFilesRequest request) {
        withProject(
                request.project(),
                () -> {
                    PackerFilePublication.publish(request);
                    runtimeRegistry.dispose(request.project());
                    return null;
                });
    }

    @Override
    public p.packer.dtos.PackerPackPlanDTO planPackWorkspace(PackerProjectContext project) {
        return withProject(
                project,
                () -> {
                    var snapshot =
                            createFrozenPackingSnapshot(
                                    runtimeRegistry.refresh(project).snapshot());
                    var published = captureSceneBanks(snapshot);
                    var banks = new ArrayList<p.packer.dtos.PackerPackPlanDTO.Bank>();
                    var diagnostics = new ArrayList<PackerDiagnosticDTO>();
                    for (var asset : snapshot.assets()) {
                        var declaration = asset.parsedDeclaration().declaration();
                        if (declaration == null) {
                            if (asset.registryEntry()
                                    .map(PackerRegistryEntry::includedInBuild)
                                    .orElse(false))
                                diagnostics.addAll(
                                        PackerReadMessageMapper.toDiagnosticDTOs(
                                                asset.parsedDeclaration().diagnostics()));
                            else
                                diagnostics.add(
                                        new PackerDiagnosticDTO(
                                                PackerDiagnosticSeverity.WARNING,
                                                PackerDiagnosticCategory.STRUCTURAL,
                                                "Excluded asset has no valid bank type; typed residency counts omit it.",
                                                asset.manifestPath(),
                                                false,
                                                "ASSET_BUDGET_TYPE_UNAVAILABLE",
                                                Map.of(
                                                        "assetRoot",
                                                        asset.assetRoot().toString(),
                                                        "included",
                                                        false)));
                            continue;
                        }
                        if (declaration.assetFamily() == AssetFamilyCatalog.ROM) continue;
                        var dependencies = new java.util.TreeSet<Integer>();
                        for (var file : asset.walkProjection().buildCandidateFiles())
                            if (file.metadata().get("scenePackRequest")
                                    instanceof ScenePackRequest scene)
                                for (var layer : scene.publishedLayerBanks()) {
                                    int assetId = published.assetId(layer);
                                    // An unresolved UUID already has a layer-specific blocking
                                    // diagnostic.
                                    if (assetId != 0) dependencies.add(assetId);
                                }
                        var entry = asset.registryEntry();
                        String type =
                                switch (declaration.assetFamily()) {
                                    case GLYPH_BANK -> "GLYPH";
                                    case SCENE_BANK -> "TILEMAP";
                                    case SOUND_BANK -> "SOUNDS";
                                    case MUSIC_BANK -> "MUSIC";
                                    default -> "UNKNOWN";
                                };
                        String reference =
                                entry.map(e -> AssetReference.forAssetId(e.assetId()).value())
                                        .orElseGet(() ->
                                                AssetReference.forRelativeAssetRoot(
                                                                PackerWorkspacePaths
                                                                        .relativeAssetRoot(
                                                                                project,
                                                                                asset.assetRoot()))
                                                        .value());
                        banks.add(
                                new p.packer.dtos.PackerPackPlanDTO.Bank(
                                        entry.map(PackerRegistryEntry::assetId).orElse(null),
                                        reference,
                                        asset.assetRoot(),
                                        type,
                                        entry.map(PackerRegistryEntry::includedInBuild)
                                                .orElse(false),
                                        isEffectivelyIncludedInPackSet(asset),
                                        declaration.artifacts().size(),
                                        declaration.outputMetadata(),
                                        List.copyOf(dependencies),
                                        soundDecodedBytes(asset)));
                    }
                    var inputs = capturePackInputs(snapshot, published);
                    for (var input : inputs)
                        diagnostics.addAll(toPackValidationAssetDTO(input, null).diagnostics());
                    if (diagnostics.stream().anyMatch(PackerDiagnosticDTO::blocking))
                        return new p.packer.dtos.PackerPackPlanDTO(banks, List.of(), diagnostics);
                    // Inputs are already ordered by asset ID, exactly as publication orders them.
                    // Preload slots are independent per runtime bank type.
                    var nextSlot = new HashMap<String, Integer>();
                    var preload = new ArrayList<p.packer.dtos.PackerPackPlanDTO.Preload>();
                    for (var input : inputs) {
                        var asset = input.asset();
                        var declaration = asset.parsedDeclaration().declaration();
                        if (!declaration.preloadEnabled()) continue;
                        String type =
                                switch (declaration.assetFamily()) {
                                    case GLYPH_BANK -> "GLYPH";
                                    case SCENE_BANK -> "TILEMAP";
                                    case SOUND_BANK -> "SOUNDS";
                                    case MUSIC_BANK -> "MUSIC";
                                    default ->
                                            throw new IllegalStateException(
                                                    "Unsupported pack output family for current implementation.");
                                };
                        int slot = nextSlot.getOrDefault(type, 0);
                        nextSlot.put(type, slot + 1);
                        preload.add(
                                new p.packer.dtos.PackerPackPlanDTO.Preload(
                                        asset.registryEntry().orElseThrow().assetId(), slot, type));
                    }
                    return new p.packer.dtos.PackerPackPlanDTO(banks, preload, diagnostics);
                });
    }

    @Override
    public InitWorkspaceResult initWorkspace(InitWorkspaceRequest request) {
        return withProject(request.project(), () -> initWorkspaceInLane(request));
    }

    private InitWorkspaceResult initWorkspaceInLane(InitWorkspaceRequest request) {
        final InitWorkspaceResult result = workspaceFoundation.initWorkspace(request);
        runtimeRegistry.refresh(Objects.requireNonNull(request, "request").project());
        return result;
    }

    @Override
    public ListAssetsResult listAssets(ListAssetsRequest request) {
        return withProject(request.project(), () -> listAssetsInLane(request));
    }

    @Override
    public List<SoundDestination> soundBankHeaders(PackerProjectContext project) {
        return withProject(
                project,
                () -> {
                    var result = new ArrayList<SoundDestination>();
                    var cached = bankHeaders.getOrDefault(project.rootPath(), Map.of());
                    for (var entry : workspaceFoundation.loadRegistry(project).assets()) {
                        var file =
                                PackerFilePublication.contained(
                                        project.rootPath(),
                                        "assets/" + entry.root() + "/asset.json");
                        if (!Files.isRegularFile(file)) continue;
                        var header = cached.get(file);
                        var family =
                                header != null
                                                && header.matches(
                                                        Files.readAttributes(
                                                                file,
                                                                java.nio.file.attribute
                                                                        .BasicFileAttributes.class))
                                        ? header.family()
                                        : declarationParser.readFamily(file);
                        if (family == AssetFamilyCatalog.SOUND_BANK) {
                            var doc = mapper.readTree(file.toFile());
                            result.add(
                                    new SoundDestination(
                                            entry.assetUuid(),
                                            entry.root(),
                                            entry.includedInBuild(),
                                            doc.at("/preload/enabled").asBoolean(),
                                            false));
                        }
                    }
                    return List.copyOf(result);
                });
    }

    @Override
    public SoundContents soundContents(PackerProjectContext project, String uuid) {
        return withProject(
                project,
                () ->
                        new SoundBankComposition(project, mapper, workspaceFoundation)
                                .contents(uuid));
    }

    @Override
    public SoundBankChoices soundBankChoices(PackerProjectContext project, String sourceId) {
        return withProject(
                project,
                () ->
                        new SoundBankComposition(project, mapper, workspaceFoundation)
                                .choices(sourceId));
    }

    @Override
    public void reorderSoundSamples(
            PackerProjectContext project,
            String uuid,
            List<String> expectedOrder,
            List<String> order) {
        withProject(
                project,
                () -> {
                    var edits =
                            new SoundBankComposition(project, mapper, workspaceFoundation)
                                    .reorder(uuid, expectedOrder, order);
                    if (!edits.isEmpty())
                        publishWorkspaceFiles(
                                new PublishWorkspaceFilesRequest(
                                        project, UUID.randomUUID().toString(), edits));
                    return null;
                });
    }

    @Override
    public void setSoundSampleIncluded(
            PackerProjectContext project, String uuid, String sampleId, boolean included) {
        withProject(
                project,
                () -> {
                    var edits =
                            new SoundBankComposition(project, mapper, workspaceFoundation)
                                    .setIncluded(uuid, sampleId, included);
                    if (!edits.isEmpty())
                        publishWorkspaceFiles(
                                new PublishWorkspaceFilesRequest(
                                        project, UUID.randomUUID().toString(), edits));
                    return null;
                });
    }

    @Override
    public void appendSoundSample(PackerProjectContext project, String uuid, String sourceId) {
        withProject(
                project,
                () -> {
                    var edits =
                            new SoundBankComposition(project, mapper, workspaceFoundation)
                                    .append(uuid, sourceId);
                    if (!edits.isEmpty())
                        publishWorkspaceFiles(
                                new PublishWorkspaceFilesRequest(
                                        project, UUID.randomUUID().toString(), edits));
                    return null;
                });
    }

    @Override
    public List<RomEntry> romEntries(PackerProjectContext project) {
        return withProject(
                project,
                () -> {
                    var result = new ArrayList<RomEntry>();
                    for (var entry : workspaceFoundation.loadRegistry(project).assets()) {
                        var file =
                                PackerFilePublication.contained(
                                        project.rootPath(),
                                        "assets/" + entry.root() + "/asset.json");
                        if (declarationParser.readFamily(file) == AssetFamilyCatalog.ROM)
                            result.add(
                                    new RomEntry(
                                            entry.assetId(),
                                            entry.assetUuid(),
                                            entry.root(),
                                            declarationParser.literalRomModel(file)));
                    }
                    return List.copyOf(result);
                });
    }

    @Override
    public RomEntry createRom(
            PackerProjectContext project, String folder, String model, Map<String, Object> values) {
        return withProject(
                project,
                () -> {
                    if (!folder.startsWith("data/")
                            || !java.util.Arrays.stream(folder.split("/", -1))
                                    .allMatch(p.packer.messages.assets.BankMemberName::valid))
                        throw new IllegalArgumentException("Invalid Data address: " + folder);
                    var root =
                            PackerFilePublication.contained(project.rootPath(), "assets/" + folder);
                    var index = PackerWorkspacePaths.registryPath(project);
                    var previous =
                            Files.exists(index)
                                    ? PackerFilePublication.hash(Files.readAllBytes(index))
                                    : null;
                    var registry = workspaceFoundation.loadRegistry(project);
                    String address = p.assets.AssetNamespace.ROM.address(folder);
                    for (var existing : registry.assets()) {
                        if (!p.assets.AssetNamespace.overlaps(
                                address, p.assets.AssetNamespace.ROM.address(existing.root())))
                            continue;
                        var file =
                                PackerFilePublication.contained(
                                        project.rootPath(),
                                        "assets/" + existing.root() + "/asset.json");
                        if (declarationParser.readFamily(file) == AssetFamilyCatalog.ROM)
                            throw new IllegalArgumentException(
                                    "Data address already in use: " + address);
                    }
                    var entry = workspaceFoundation.allocateIdentity(project, registry, root);
                    var document =
                            mapper.createObjectNode()
                                    .put("schema_version", 1)
                                    .put("type", "rom")
                                    .put("asset_uuid", entry.assetUuid())
                                    .put("name", root.getFileName().toString())
                                    .put("model", model);
                    document.set("values", mapper.valueToTree(values));
                    var edits =
                            List.of(
                                    new PublishWorkspaceFilesRequest.Edit(
                                            "assets/" + folder + "/asset.json",
                                            null,
                                            mapper.writerWithDefaultPrettyPrinter()
                                                    .writeValueAsBytes(document)),
                                    new PublishWorkspaceFilesRequest.Edit(
                                            "assets/.prometeu/index.json",
                                            previous,
                                            workspaceFoundation.registryBytes(
                                                    workspaceFoundation.appendAllocatedEntry(
                                                            registry, entry))));
                    publishWorkspaceFiles(
                            new PublishWorkspaceFilesRequest(
                                    project, UUID.randomUUID().toString(), edits));
                    return new RomEntry(entry.assetId(), entry.assetUuid(), entry.root(), model);
                });
    }

    @Override
    public void createSoundBank(
            PackerProjectContext project, String relativeRoot, String sourceId) {
        withProject(
                project,
                () -> {
                    var edits =
                            new SoundBankComposition(project, mapper, workspaceFoundation)
                                    .create(relativeRoot, sourceId);
                    publishWorkspaceFiles(
                            new PublishWorkspaceFilesRequest(
                                    project, UUID.randomUUID().toString(), edits));
                    return null;
                });
    }

    @Override
    public GlyphBankIndex openGlyphBankIndex(PackerProjectContext project) {
        return withProject(
                project,
                () -> {
                    var assets = PackerWorkspacePaths.assetsRoot(project);
                    if (!Files.isDirectory(assets))
                        return new GlyphBankIndex(List.of(), ignored -> List.of());
                    var registered = new HashMap<Path, PackerRegistryEntry>();
                    for (var entry : workspaceFoundation.loadRegistry(project).assets())
                        registered.put(
                                PackerWorkspacePaths.assetRoot(project, entry.root()), entry);
                    var previous = bankHeaders.getOrDefault(project.rootPath(), Map.of());
                    var headers = new HashMap<Path, ManifestHeader>();
                    List<Path> roots;
                    try (var manifests =
                            Files.find(
                                    assets,
                                    Integer.MAX_VALUE,
                                    (file, attrs) -> {
                                        if (!attrs.isRegularFile()
                                                || !file.getFileName()
                                                        .toString()
                                                        .equals("asset.json")) return false;
                                        var header = previous.get(file);
                                        if (header == null || !header.matches(attrs)) {
                                            var family = declarationParser.readFamily(file);
                                            header =
                                                    new ManifestHeader(
                                                            attrs.size(),
                                                            attrs.lastModifiedTime(),
                                                            attrs.fileKey(),
                                                            family);
                                        }
                                        headers.put(file, header);
                                        return header.family() == AssetFamilyCatalog.GLYPH_BANK;
                                    })) {
                        roots =
                                manifests
                                        .map(Path::getParent)
                                        .sorted(
                                                Comparator.comparing(
                                                                Path::toString,
                                                                String.CASE_INSENSITIVE_ORDER)
                                                        .thenComparing(Comparator.naturalOrder()))
                                        .toList();
                    }
                    bankHeaders.put(project.rootPath(), headers);
                    var candidates = Set.copyOf(roots);
                    return new GlyphBankIndex(
                            roots,
                            page ->
                                    withProject(
                                            project,
                                            () -> {
                                                if (!candidates.containsAll(page))
                                                    throw new IllegalArgumentException(
                                                            "Unknown bank root");
                                                var result =
                                                        new ArrayList<
                                                                p.packer.dtos
                                                                        .PackerGlyphBankCompositionDTO>();
                                                for (var root : page) {
                                                    var manifest = root.resolve("asset.json");
                                                    if (!Files.isRegularFile(manifest)
                                                            || !manifest.toRealPath()
                                                                    .startsWith(
                                                                            assets.toRealPath()))
                                                        continue;
                                                    var parsed = declarationParser.parse(manifest);
                                                    var declaration = parsed.declaration();
                                                    if (declaration == null
                                                            || declaration.assetFamily()
                                                                    != AssetFamilyCatalog
                                                                            .GLYPH_BANK) continue;
                                                    var summary =
                                                            buildSummary(
                                                                    project,
                                                                    root,
                                                                    registered.get(root),
                                                                    parsed);
                                                    var files =
                                                            declaration.artifacts().stream()
                                                                    .sorted(
                                                                            Comparator.comparingInt(
                                                                                    PackerAssetArtifactSelection
                                                                                            ::index))
                                                                    .map(
                                                                            PackerAssetArtifactSelection
                                                                                    ::file)
                                                                    .filter(file ->
                                                                            Files.isRegularFile(
                                                                                    root.resolve(
                                                                                            file)))
                                                                    .toList();
                                                    result.add(
                                                            new p.packer.dtos
                                                                    .PackerGlyphBankCompositionDTO(
                                                                    PackerReadMessageMapper
                                                                            .toAssetSummaryDTO(
                                                                                    summary),
                                                                    declaration
                                                                            .outputMetadata()
                                                                            .getOrDefault(
                                                                                    "tile_size",
                                                                                    "16x16"),
                                                                    files));
                                                }
                                                return List.copyOf(result);
                                            }));
                });
    }

    @Override
    public List<p.packer.dtos.PackerGlyphBankCompositionDTO> listGlyphBankCompositions(
            PackerProjectContext project) {
        return withProject(
                project,
                () -> {
                    var index = openGlyphBankIndex(project);
                    return index.reader().apply(index.roots());
                });
    }

    @Override
    public void updateGlyphBankSettings(UpdateGlyphBankSettingsRequest request) {
        var project = request.project();
        withProject(
                project,
                () -> {
                    var edits = prepareGlyphBankSettings(request);
                    if (!edits.isEmpty()) {
                        PackerFilePublication.publish(
                                new PublishWorkspaceFilesRequest(
                                        project, UUID.randomUUID().toString(), edits));
                        runtimeRegistry.dispose(project);
                    }
                    return null;
                });
    }

    @Override
    public List<PublishWorkspaceFilesRequest.Edit> prepareGlyphBankSettings(
            UpdateGlyphBankSettingsRequest request) {
        var project = request.project();
        return withProject(
                project,
                () -> {
                    Path bank = resolveGlyphBankRoot(project, request.bank());
                    if (PackerAssetActionReadService.studioLocked(bank))
                        throw new IllegalStateException("Bank is locked");
                    Path manifest = bank.resolve("asset.json");
                    var parsed = new PackerAssetDeclarationParser(mapper).parse(manifest);
                    var declaration = parsed.declaration();
                    var registry = workspaceFoundation.loadRegistry(project);
                    var registered =
                            workspaceFoundation.lookup().findByRoot(project, registry, bank);
                    if (registered.isPresent() != request.expectedRegistered()
                            || registered.map(PackerRegistryEntry::includedInBuild).orElse(false)
                                    != request.expectedIncluded()
                            || declaration.preloadEnabled() != request.expectedPreload())
                        throw new IllegalStateException("Bank settings changed; reopen the editor");
                    if (request.included() && registered.isEmpty())
                        throw new IllegalArgumentException("Bank must be registered");

                    var edits = new ArrayList<PublishWorkspaceFilesRequest.Edit>();
                    for (var edit : request.sidecars()) {
                        var file = project.rootPath().resolve(edit.path()).normalize();
                        if (!bank.equals(file.getParent())
                                || !Set.of("studio.asset.json", "asset-details.studio.json")
                                        .contains(file.getFileName().toString()))
                            throw new IllegalArgumentException("Invalid glyph bank metadata path");
                        edits.add(edit);
                    }
                    if (request.updateSpecialization()
                            && declaration.outputMetadata().containsKey("specialization")
                            && !Objects.equals(
                                    declaration.outputMetadata().get("specialization"),
                                    request.specialization()))
                        throw new IllegalArgumentException(
                                "Glyph specialization is immutable once selected");
                    if (request.preload() != declaration.preloadEnabled()
                            || request.updateSpecialization()) {
                        if (!declaration.outputFormat().supports(declaration.outputCodec()))
                            throw new IllegalArgumentException("Unsupported bank output codec");
                        byte[] before = Files.readAllBytes(manifest);
                        var document = (ObjectNode) mapper.readTree(before);
                        ((ObjectNode) document.get("preload")).put("enabled", request.preload());
                        if (request.updateSpecialization()) {
                            var metadata =
                                    (ObjectNode)
                                            ((ObjectNode) document.get("output")).with("metadata");
                            if (request.specialization() == null) metadata.remove("specialization");
                            else if (Set.of("sprite", "ui", "tilemap")
                                    .contains(request.specialization()))
                                metadata.put("specialization", request.specialization());
                            else throw new IllegalArgumentException("Invalid glyph specialization");
                        }
                        edits.add(metadataEdit(project, manifest, before, document));
                    }
                    if (request.included()
                            && !edits.isEmpty()
                            && !declaration.artifacts().isEmpty()) {
                        validateSelectedGlyphs(bank, manifest, registered, parsed);
                    }
                    if (request.included() != request.expectedIncluded()) {
                        var registryPath = PackerWorkspacePaths.registryPath(project);
                        byte[] before = Files.readAllBytes(registryPath);
                        var document = (ObjectNode) mapper.readTree(before);
                        int id = registered.orElseThrow().assetId();
                        for (var entry : document.withArray("assets"))
                            if (entry.path("asset_id").asInt() == id)
                                ((ObjectNode) entry).put("included_in_build", request.included());
                        edits.add(metadataEdit(project, registryPath, before, document));
                    }
                    return List.copyOf(edits);
                });
    }

    private void validateSelectedGlyphs(
            Path bank,
            Path manifest,
            Optional<PackerRegistryEntry> registered,
            PackerAssetDeclarationParseResult parsed) {
        var selectedFiles =
                parsed.declaration().artifacts().stream()
                        .map(artifact -> bank.resolve(artifact.file()))
                        .collect(java.util.stream.Collectors.toSet());
        var materializer =
                new PackerRuntimeAssetMaterializer(
                        new PackerAssetWalker(mapper, selectedFiles::contains));
        var asset =
                materializer
                        .materialize(bank, manifest, registered, parsed, Optional.empty())
                        .runtimeAsset();
        var validation =
                toPackValidationAssetDTO(asset, glyphMaterialSupport.capture(asset), List.of());
        if (validation.blocked())
            throw new IllegalStateException("Invalid glyph bank: " + validation.diagnostics());
    }

    @Override
    public PublishWorkspaceFilesRequest.Edit prepareGlyphCopyManifest(
            ApplyBankCompositionRequest request, Map<String, String> fingerprints) {
        var project = request.project();
        return withProject(
                project,
                () -> {
                    Path bank = resolveGlyphBankRoot(project, request.assetReference());
                    Path file = bank.resolve("asset.json");
                    var registry =
                            workspaceFoundation
                                    .lookup()
                                    .findByRoot(
                                            project,
                                            workspaceFoundation.loadRegistry(project),
                                            bank);
                    if (registry.filter(PackerRegistryEntry::includedInBuild).isPresent())
                        validateSelectedGlyphs(
                                bank,
                                file,
                                registry,
                                new PackerAssetDeclarationParser(mapper).parse(file));

                    byte[] original = Files.readAllBytes(file);
                    var manifest = (ObjectNode) mapper.readTree(original);
                    var artifacts = manifest.withArray("artifacts");
                    var files = request.selectedFiles();
                    int first = artifacts.size();
                    if (files.size() != first + fingerprints.size()
                            || new HashSet<>(files).size() != files.size()
                            || !fingerprints
                                    .keySet()
                                    .equals(new HashSet<>(files.subList(first, files.size()))))
                        throw new IllegalArgumentException("Expected appended copies");
                    for (int i = 0; i < first; i++)
                        if (!files.get(i).equals(artifacts.get(i).path("file").asText()))
                            throw new IllegalStateException("Bank composition changed");
                    var allocation =
                            manifest.path("schema_version").asInt() == 2
                                    ? GlyphSlotAllocation.read(manifest)
                                    : null;
                    for (int i = first; i < files.size(); i++) {
                        String path = files.get(i);
                        if (!isTrustedRelativePath(path))
                            throw new IllegalArgumentException("Invalid tile path");
                        String id = newArtifactId(path, allocation);
                        artifacts
                                .addObject()
                                .put("artifact_id", id)
                                .put("file", path)
                                .put("index", allocation == null ? i : allocation.index(id))
                                .put("fingerprint", fingerprints.get(path));
                    }
                    if (allocation != null) allocation.writeTo(manifest);
                    return metadataEdit(project, file, original, manifest);
                });
    }

    @Override
    public PublishWorkspaceFilesRequest.Edit prepareGlyphPaletteManifest(
            ApplyPaletteOverhaulingRequest request) {
        return withProject(
                request.project(),
                () -> {
                    Path bank = resolveGlyphBankRoot(request.project(), request.assetReference());
                    Path file = bank.resolve("asset.json");
                    byte[] original = Files.readAllBytes(file);
                    var manifest = (ObjectNode) mapper.readTree(original);
                    patchManifestPipelinePalettes(manifest, request);
                    return metadataEdit(request.project(), file, original, manifest);
                });
    }

    @Override
    public PublishWorkspaceFilesRequest.Edit prepareGlyphGroupManifest(
            ApplyPaletteOverhaulingRequest request) {
        var project = request.project();
        return withProject(
                project,
                () -> {
                    Path bank = resolveGlyphBankRoot(project, request.assetReference());
                    Path file = bank.resolve("asset.json");
                    byte[] original = Files.readAllBytes(file);
                    var manifest = (ObjectNode) mapper.readTree(original);
                    if (manifest.path("schema_version").asInt() != 2
                            || !request.retiredPaletteIds().isEmpty())
                        throw new IllegalArgumentException(
                                "Expected stable palettes without retirements");
                    var selected = new HashSet<String>();
                    for (var row : request.selectedPalettes()) {
                        var colors = integerList(row.get("rgba8888"));
                        if (!(row.get("palette_id") instanceof String id)
                                || !selected.add(id)
                                || colors.isEmpty()
                                || colors.size() > 24)
                            throw new IllegalArgumentException("Invalid group palette");
                    }
                    for (var row : manifest.path("output").path("pipeline").path("palettes"))
                        if (!selected.contains(row.path("palette_id").asText()))
                            throw new IllegalArgumentException("Missing active palette");

                    var registry =
                            workspaceFoundation
                                    .lookup()
                                    .findByRoot(
                                            project,
                                            workspaceFoundation.loadRegistry(project),
                                            bank);
                    if (registry.filter(PackerRegistryEntry::includedInBuild).isPresent())
                        validateSelectedGlyphs(
                                bank,
                                file,
                                registry,
                                new PackerAssetDeclarationParser(mapper).parse(file));
                    patchManifestPipelinePalettes(manifest, request);
                    return metadataEdit(project, file, original, manifest);
                });
    }

    private static String newArtifactId(String path, GlyphSlotAllocation allocation) {
        String id =
                "art-"
                        + UUID.nameUUIDFromBytes(
                                        path.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                                .toString()
                                .replace("-", "");
        return allocation == null ? id : allocation.add(id);
    }

    private PublishWorkspaceFilesRequest.Edit metadataEdit(
            PackerProjectContext project, Path file, byte[] before, ObjectNode document)
            throws Exception {
        return new PublishWorkspaceFilesRequest.Edit(
                project.rootPath().relativize(file).toString().replace('\\', '/'),
                PackerFilePublication.hash(before),
                mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(document));
    }

    @Override
    public Path resolveGlyphBankRoot(PackerProjectContext project, AssetReference reference) {
        return withProject(
                project,
                () -> {
                    var registry = workspaceFoundation.loadRegistry(project);
                    Path assets = PackerWorkspacePaths.assetsRoot(project);
                    Path root;
                    if (reference.isAssetIdReference()) {
                        final int id;
                        try {
                            id = Integer.parseInt(reference.rawValue());
                        } catch (NumberFormatException invalid) {
                            throw new NoSuchElementException("Unknown glyph bank");
                        }
                        if (id <= 0 || !reference.equals(AssetReference.forAssetId(id)))
                            throw new NoSuchElementException("Unknown glyph bank");
                        var entry =
                                registry.assets().stream()
                                        .filter(a -> a.assetId() == id)
                                        .findFirst()
                                        .orElseThrow(() ->
                                                new NoSuchElementException("Unknown glyph bank"));
                        root = PackerWorkspacePaths.assetRoot(project, entry.root());
                    } else if (reference.isAssetUuidReference()) {
                        var entry =
                                registry.assets().stream()
                                        .filter(a -> a.assetUuid().equals(reference.rawValue()))
                                        .findFirst()
                                        .orElseThrow(() ->
                                                new NoSuchElementException(
                                                        "Unknown glyph bank "
                                                                + reference.rawValue()));
                        root = PackerWorkspacePaths.assetRoot(project, entry.root());
                    } else if (reference.isAssetRootReference()) {
                        root = PackerWorkspacePaths.assetRoot(project, reference.rawValue());
                        if (registry.assets().stream()
                                .anyMatch(a ->
                                        PackerWorkspacePaths.assetRoot(project, a.root())
                                                .equals(root)))
                            throw new NoSuchElementException("Unknown glyph bank");
                    } else throw new NoSuchElementException("Unknown glyph bank");
                    if (!root.startsWith(assets) || root.equals(assets))
                        throw new IllegalArgumentException("Asset path escapes project");
                    if (reference.isAssetRootReference()
                            && !reference
                                    .rawValue()
                                    .equals(PackerWorkspacePaths.relativeAssetRoot(project, root)))
                        throw new NoSuchElementException("Unknown glyph bank");
                    Path cursor = project.rootPath().toAbsolutePath().normalize();
                    for (Path part : cursor.relativize(root.resolve("asset.json"))) {
                        cursor = cursor.resolve(part);
                        if (Files.isSymbolicLink(cursor))
                            throw new IllegalArgumentException(
                                    "Asset path contains a symbolic link");
                    }
                    var declaration =
                            new PackerAssetDeclarationParser(mapper)
                                    .parse(root.resolve("asset.json"));
                    if (!declaration.valid()
                            || declaration.declaration().assetFamily()
                                    != AssetFamilyCatalog.GLYPH_BANK)
                        throw new NoSuchElementException("Unknown glyph bank");
                    if (reference.isAssetUuidReference()
                            && !reference.rawValue().equals(declaration.declaration().assetUuid()))
                        throw new NoSuchElementException("Glyph bank identity mismatch at " + root);
                    return root;
                });
    }

    private ListAssetsResult listAssetsInLane(ListAssetsRequest request) {
        final var project = Objects.requireNonNull(request, "request").project();
        final var snapshot =
                request.deepSync()
                        ? writeCoordinator.execute(
                                project, () -> refreshAfterArtifactIdentityBackfill(project))
                        : request.refreshReadOnly()
                                ? runtimeRegistry.refresh(project).snapshot()
                                : cachedSnapshot(project);
        final var events = new PackerOperationEventEmitter(project, eventSink);
        final var registry = snapshot.registry();
        final Map<Path, PackerRegistryEntry> registryByRoot = new HashMap<>();
        for (final var entry : registry.assets()) {
            registryByRoot.put(PackerWorkspacePaths.assetRoot(project, entry.root()), entry);
        }

        final List<PackerAssetSummary> assets = new ArrayList<>();
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        final Set<Path> discoveredRoots = new HashSet<>();

        final List<PackerRuntimeAsset> runtimeAssets = snapshot.assets();
        final int total = runtimeAssets.size();
        for (int index = 0; index < runtimeAssets.size(); index += 1) {
            final var runtimeAsset = runtimeAssets.get(index);
            final var assetRoot = runtimeAsset.assetRoot();
            final var assetManifestPath = runtimeAsset.manifestPath();
            discoveredRoots.add(assetRoot);
            final var registryEntry = registryByRoot.get(assetRoot);
            final var parsed = runtimeAsset.parsedDeclaration();
            diagnostics.addAll(parsed.diagnostics());
            diagnostics.addAll(runtimeAsset.walkDiagnostics());
            diagnostics.addAll(
                    identityMismatchDiagnostics(registryEntry, parsed, assetManifestPath));
            final var summary = buildSummary(project, assetRoot, registryEntry, parsed);
            assets.add(summary);
            events.emit(
                    PackerEventKind.ASSET_DISCOVERED,
                    "Discovered asset: " + summary.identity().assetName(),
                    new PackerProgress((index + 1) / (double) total, false),
                    List.of(summary.identity().assetName()));
        }

        for (final var entry : registry.assets()) {
            final var registeredRoot = PackerWorkspacePaths.assetRoot(project, entry.root());
            if (!discoveredRoots.contains(registeredRoot)) {
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.ERROR,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "Registered asset root is missing asset.json: " + entry.root(),
                                registeredRoot.resolve("asset.json"),
                                true));
            }
        }

        assets.sort(
                Comparator.comparing(
                                (PackerAssetSummary asset) ->
                                        asset.identity().assetRoot().toString(),
                                String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(
                                summary -> summary.identity().assetName(),
                                String.CASE_INSENSITIVE_ORDER));
        final var status =
                diagnostics.stream().anyMatch(PackerDiagnostic::blocking)
                        ? PackerOperationStatus.PARTIAL
                        : PackerOperationStatus.SUCCESS;
        if (!diagnostics.isEmpty()) {
            events.emit(
                    PackerEventKind.DIAGNOSTICS_UPDATED,
                    "Asset scan diagnostics updated.",
                    List.of());
        }
        return new ListAssetsResult(
                status,
                "Packer asset snapshot ready.",
                PackerReadMessageMapper.toAssetSummaryDTOs(assets),
                PackerReadMessageMapper.toDiagnosticDTOs(diagnostics));
    }

    @Override
    public p.packer.dtos.PackerGlyphBankLayoutDTO getGlyphBankLayout(
            GetGlyphBankLayoutRequest request) {
        return withGlyphBankLayout(request, java.util.function.Function.identity());
    }

    @Override
    public <T> T withGlyphBankLayout(
            GetGlyphBankLayoutRequest request,
            java.util.function.Function<p.packer.dtos.PackerGlyphBankLayoutDTO, T> work) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(work);
        return writeCoordinator.execute(
                request.project(), () -> work.apply(readGlyphBankLayout(request, true)));
    }

    @Override
    public p.packer.dtos.PackerGlyphBankLayoutDTO getGlyphBankLayoutFromSnapshot(
            GetGlyphBankLayoutRequest request) {
        Objects.requireNonNull(request);
        return withProject(request.project(), () -> readGlyphBankLayout(request, false));
    }

    private p.packer.dtos.PackerGlyphBankLayoutDTO readGlyphBankLayout(
            GetGlyphBankLayoutRequest request, boolean refresh) {
        // Refresh observes external composition/content changes without backfilling identities.
        var snapshot =
                refresh
                        ? runtimeRegistry.refresh(request.project()).snapshot()
                        : cachedSnapshot(request.project());
        var matching =
                snapshot.assets().stream()
                        .filter(a ->
                                a.registryEntry().isPresent()
                                        && request.assetUuid()
                                                .toString()
                                                .equals(a.registryEntry().get().assetUuid()))
                        .toList();
        if (matching.size() != 1)
            throw new IllegalArgumentException("Bank UUID must identify one registered asset");
        var asset = matching.getFirst();
        var parsed = asset.parsedDeclaration();
        if (!parsed.valid() || parsed.declaration().assetFamily() != AssetFamilyCatalog.GLYPH_BANK)
            throw new IllegalArgumentException(
                    "Registered asset is not a valid glyph bank: " + parsed.diagnostics());
        var declaration = parsed.declaration();
        if (!request.assetUuid().toString().equals(declaration.assetUuid()))
            throw new IllegalArgumentException("Bank UUID mismatch");
        if (asset.walkDiagnostics().stream().anyMatch(PackerDiagnostic::blocking))
            throw new IllegalArgumentException("Bank composition is invalid");
        var glyphMaterial = glyphMaterialSupport.capture(asset);
        var materialDiagnostics = glyphMaterial.diagnostics();
        if (materialDiagnostics.stream().anyMatch(PackerDiagnostic::blocking))
            throw new IllegalArgumentException(
                    "Bank material bindings are invalid: " + materialDiagnostics);
        var files = new HashMap<String, PackerRuntimeWalkFile>();
        asset.walkProjection().buildCandidateFiles().forEach(f -> files.put(f.relativePath(), f));
        var ids = new HashSet<String>();
        var indices = new HashSet<Integer>();
        var glyphs = new ArrayList<p.packer.dtos.PackerGlyphBankLayoutDTO.Glyph>();
        var revision = new StringBuilder(request.assetUuid().toString());
        var material = declaredPaletteIndexByRgba(declaration);
        var schemes = glyphMaterial.colorIndicesByArtifact();
        var slots = PublishedBankSlots.from(declaration);
        for (var artifact :
                declaration.artifacts().stream()
                        .sorted(Comparator.comparingInt(PackerAssetArtifactSelection::index))
                        .toList()) {
            var file = files.get(artifact.file());
            if (artifact.artifactId() == null
                    || !ids.add(artifact.artifactId())
                    || !indices.add(artifact.index())
                    || file == null
                    || file.fingerprint() == null
                    || file.diagnostics().stream().anyMatch(PackerDiagnostic::blocking))
                throw new IllegalArgumentException("Missing, removed or duplicate glyph identity");
            if (!(file.metadata().get("tile") instanceof PackerTileIndexedV1 tile))
                throw new IllegalArgumentException("Missing glyph pixels");
            byte[] pixels =
                    remapTilePaletteIndices(
                            tile,
                            file.metadata().get("palette"),
                            artifact.file(),
                            schemes.getOrDefault(artifact.artifactId(), material));
            glyphs.add(
                    new p.packer.dtos.PackerGlyphBankLayoutDTO.Glyph(
                            artifact.artifactId(),
                            slots.glyphs().get(artifact.index()),
                            artifact.index(),
                            file.fingerprint(),
                            asset.assetRoot().resolve(artifact.file()),
                            tile.width(),
                            tile.height(),
                            pixels));
            revision.append('\n')
                    .append(artifact.artifactId())
                    .append(':')
                    .append(artifact.index())
                    .append(':')
                    .append(file.fingerprint());
        }
        byte[] palettes = emitGlyphBankPalettes(slots.paletteRows());
        revision.append('\n').append(HexFormat.of().formatHex(palettes));
        final String hash;
        try {
            hash =
                    HexFormat.of()
                            .formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    revision.toString()
                                                            .getBytes(
                                                                    java.nio.charset
                                                                            .StandardCharsets
                                                                            .UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        return new p.packer.dtos.PackerGlyphBankLayoutDTO(
                request.assetUuid(), hash, asset.assetRoot(), glyphs, palettes);
    }

    @Override
    public GetAssetDetailsResult getAssetDetails(GetAssetDetailsRequest request) {
        final GetAssetDetailsRequest safeRequest = Objects.requireNonNull(request, "request");
        return writeCoordinator.execute(
                safeRequest.project(),
                () -> {
                    if (safeRequest.initializeIdentity())
                        backfillLoadedArtifactIdentity(safeRequest.project());
                    else runtimeRegistry.refresh(safeRequest.project());
                    return detailsService.getAssetDetails(safeRequest);
                });
    }

    @Override
    public GetAssetDetailsResult getAssetDetailsFromSnapshot(GetAssetDetailsRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.initializeIdentity())
            throw new IllegalArgumentException("Snapshot reads cannot initialize identities");
        return withProject(
                request.project(),
                () -> {
                    cachedSnapshot(request.project());
                    return detailsService.getAssetDetails(request);
                });
    }

    @Override
    public GetAssetActionsResult getAssetActions(GetAssetActionsRequest request) {
        return withProject(request.project(), () -> getAssetActionsInLane(request));
    }

    private GetAssetActionsResult getAssetActionsInLane(GetAssetActionsRequest request) {
        cachedSnapshot(request.project());
        return actionReadService.getAssetActions(request);
    }

    @Override
    public PackWorkspaceSummaryResult getPackWorkspaceSummary(PackWorkspaceSummaryRequest request) {
        return withProject(request.project(), () -> getPackWorkspaceSummaryInLane(request));
    }

    private PackWorkspaceSummaryResult getPackWorkspaceSummaryInLane(
            PackWorkspaceSummaryRequest request) {
        final PackerProjectContext project = Objects.requireNonNull(request, "request").project();
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final List<PackerPackSummaryAssetDTO> assets =
                snapshot.assets().stream()
                        .filter(this::isEffectivelyIncludedInPackSet)
                        .sorted(
                                Comparator.comparingInt(runtimeAsset ->
                                        runtimeAsset.registryEntry().get().assetId()))
                        .map(this::toPackSummaryAssetDTO)
                        .toList();
        return new PackWorkspaceSummaryResult(
                PackerOperationStatus.SUCCESS,
                "Pack summary resolved from runtime snapshot.",
                new PackerPackSummaryDTO(assets.size(), assets));
    }

    @Override
    public ValidatePackWorkspaceResult validatePackWorkspace(ValidatePackWorkspaceRequest request) {
        final PackerProjectContext project = Objects.requireNonNull(request, "request").project();
        final List<PackInput> inputs =
                writeCoordinator.execute(
                        project,
                        () -> capturePackInputs(refreshAfterArtifactIdentityBackfill(project)));
        final List<PackerPackValidationAssetDTO> blockedAssets =
                inputs.stream()
                        .map(input ->
                                toPackValidationAssetDTO(input, request.soundDecodedByteLimit()))
                        .filter(PackerPackValidationAssetDTO::blocked)
                        .toList();
        final PackerOperationStatus status =
                blockedAssets.isEmpty()
                        ? PackerOperationStatus.SUCCESS
                        : PackerOperationStatus.PARTIAL;
        final String summary =
                blockedAssets.isEmpty()
                        ? "Pack validation completed without blocking diagnostics."
                        : "Pack validation found blocking diagnostics in "
                                + blockedAssets.size()
                                + " included assets.";
        return new ValidatePackWorkspaceResult(status, summary, blockedAssets);
    }

    @Override
    public CreateAssetResult createAsset(CreateAssetRequest request) {
        final CreateAssetRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        final PackerOperationEventEmitter events =
                new PackerOperationEventEmitter(project, eventSink);

        return writeCoordinator.execute(project, () -> createAssetInWriteLane(safeRequest, events));
    }

    @Override
    public RegisterAssetResult registerAsset(RegisterAssetRequest request) {
        final RegisterAssetRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        final PackerOperationEventEmitter events =
                new PackerOperationEventEmitter(project, eventSink);
        return writeCoordinator.execute(
                project, () -> registerAssetInWriteLane(safeRequest, events));
    }

    @Override
    public MoveAssetResult moveAsset(MoveAssetRequest request) {
        final MoveAssetRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        final PackerOperationEventEmitter events =
                new PackerOperationEventEmitter(project, eventSink);
        return writeCoordinator.execute(project, () -> moveAssetInWriteLane(safeRequest, events));
    }

    @Override
    public DeleteAssetResult deleteAsset(DeleteAssetRequest request) {
        final DeleteAssetRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        final PackerOperationEventEmitter events =
                new PackerOperationEventEmitter(project, eventSink);
        return writeCoordinator.execute(project, () -> deleteAssetInWriteLane(safeRequest, events));
    }

    @Override
    public UpdateAssetBuildParticipationResult updateAssetBuildParticipation(
            UpdateAssetBuildParticipationRequest request) {
        final UpdateAssetBuildParticipationRequest safeRequest =
                Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        final PackerOperationEventEmitter events =
                new PackerOperationEventEmitter(project, eventSink);
        return writeCoordinator.execute(
                project, () -> updateAssetBuildParticipationInWriteLane(safeRequest, events));
    }

    private CreateAssetResult createAssetInWriteLane(
            CreateAssetRequest request, PackerOperationEventEmitter events) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));

        final String relativeAssetRoot = normalizeRelativeAssetRoot(request.assetRoot());
        if (relativeAssetRoot == null) {
            return failureResult(
                    events,
                    "Asset root must stay inside assets/ and use a non-blank relative path.",
                    null,
                    null,
                    List.of());
        }

        if (request.assetFamily() == AssetFamilyCatalog.UNKNOWN) {
            return failureResult(events, "Asset type is required.", null, null, List.of());
        }
        if (request.outputFormat() == OutputFormatCatalog.UNKNOWN) {
            return failureResult(events, "Output format is required.", null, null, List.of());
        }
        if (request.outputFormat().assetFamily() != request.assetFamily()) {
            return failureResult(
                    events,
                    "Output format is not supported for the selected asset type.",
                    null,
                    null,
                    List.of(request.assetName()));
        }
        if (!request.outputFormat().supports(request.outputCodec())) {
            return failureResult(
                    events,
                    "Output codec is not supported for the selected output format.",
                    null,
                    null,
                    List.of(request.assetName()));
        }

        final Path assetRoot = PackerWorkspacePaths.assetRoot(project, relativeAssetRoot);
        if (!assetRoot.startsWith(PackerWorkspacePaths.assetsRoot(project))) {
            return failureResult(
                    events, "Asset root must stay inside assets/.", null, null, List.of());
        }

        final Path manifestPath = assetRoot.resolve("asset.json");
        try {
            final PackerRegistryState registry = workspaceFoundation.loadRegistry(project);
            final boolean rootAlreadyRegistered =
                    registry.assets().stream()
                            .map(entry -> PackerWorkspacePaths.assetRoot(project, entry.root()))
                            .anyMatch(assetRoot::equals);
            if (rootAlreadyRegistered) {
                return failureResult(
                        events,
                        "Asset root is already registered.",
                        assetRoot,
                        manifestPath,
                        List.of(relativeAssetRoot));
            }

            if (Files.isRegularFile(manifestPath)) {
                return failureResult(
                        events,
                        "Asset root already contains asset.json.",
                        assetRoot,
                        manifestPath,
                        List.of(relativeAssetRoot));
            }
            if (Files.isDirectory(assetRoot)) {
                try (Stream<Path> children = Files.list(assetRoot)) {
                    if (children.findAny().isPresent()) {
                        return failureResult(
                                events,
                                "Asset root already exists and is not empty.",
                                assetRoot,
                                manifestPath,
                                List.of(relativeAssetRoot));
                    }
                }
            }

            final PackerRegistryEntry entry =
                    workspaceFoundation.allocateIdentity(project, registry, assetRoot);
            Files.createDirectories(assetRoot);
            writeManifest(manifestPath, request, entry.assetUuid());
            writeStudioSupportFiles(assetRoot, request);
            final PackerRegistryState updated =
                    workspaceFoundation.appendAllocatedEntry(registry, entry);
            workspaceFoundation.saveRegistry(project, updated);
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (snapshot, generation) ->
                                    runtimePatchService.afterCreateAsset(
                                            snapshot,
                                            generation,
                                            updated,
                                            entry,
                                            assetRoot,
                                            manifestPath));
            saveRuntimeCache(project, runtime.snapshot());
            final CreateAssetResult result =
                    new CreateAssetResult(
                            PackerOperationStatus.SUCCESS,
                            "Asset created: " + relativeAssetRoot,
                            AssetReference.forAssetId(entry.assetId()),
                            assetRoot,
                            manifestPath);
            events.emit(
                    PackerEventKind.ACTION_APPLIED, result.summary(), List.of(relativeAssetRoot));
            return result;
        } catch (IOException exception) {
            return failureResult(
                    events,
                    "Unable to create asset: " + exception.getMessage(),
                    assetRoot,
                    manifestPath,
                    List.of(relativeAssetRoot));
        }
    }

    private RegisterAssetResult registerAssetInWriteLane(
            RegisterAssetRequest request, PackerOperationEventEmitter events) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerRegisterAssetEvaluation evaluation =
                actionReadService.evaluateRegister(snapshot, project, request.assetReference());
        final Path assetRoot = evaluation.resolved().assetRoot();
        final Path manifestPath = assetRoot.resolve("asset.json");
        final String relativeAssetRoot = relativeAssetRoot(project, assetRoot);
        if (!evaluation.canRegister()) {
            final String summary =
                    Objects.requireNonNullElse(evaluation.reason(), "Asset cannot be registered.");
            return registerFailureResult(
                    events, summary, assetRoot, manifestPath, List.of(relativeAssetRoot));
        }

        final var declaration =
                evaluation
                        .resolved()
                        .runtimeAsset()
                        .orElseThrow()
                        .parsedDeclaration()
                        .declaration();
        try {
            final PackerRegistryState registry = workspaceFoundation.loadRegistry(project);
            final PackerRegistryEntry entry =
                    workspaceFoundation.registerExistingAsset(
                            project, registry, assetRoot, declaration.assetUuid());
            final PackerRegistryState updated =
                    workspaceFoundation.appendAllocatedEntry(registry, entry);
            workspaceFoundation.saveRegistry(project, updated);
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterRegisterAsset(
                                            currentSnapshot,
                                            generation,
                                            updated,
                                            entry,
                                            assetRoot));
            saveRuntimeCache(project, runtime.snapshot());
            final RegisterAssetResult result =
                    new RegisterAssetResult(
                            PackerOperationStatus.SUCCESS,
                            "Asset registered: " + relativeAssetRoot,
                            AssetReference.forAssetId(entry.assetId()),
                            assetRoot,
                            manifestPath);
            events.emit(
                    PackerEventKind.ACTION_APPLIED, result.summary(), List.of(relativeAssetRoot));
            return result;
        } catch (RuntimeException exception) {
            return registerFailureResult(
                    events,
                    "Unable to register asset: " + exception.getMessage(),
                    assetRoot,
                    manifestPath,
                    List.of(relativeAssetRoot));
        }
    }

    private DeleteAssetResult deleteAssetInWriteLane(
            DeleteAssetRequest request, PackerOperationEventEmitter events) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerDeleteAssetEvaluation evaluation =
                actionReadService.evaluateDelete(snapshot, project, request.assetReference());
        final Path assetRoot = evaluation.resolved().assetRoot();
        final Path manifestPath = assetRoot.resolve("asset.json");
        final String relativeAssetRoot = relativeAssetRoot(project, assetRoot);
        if (!evaluation.canDelete()) {
            final String summary =
                    Objects.requireNonNullElse(evaluation.reason(), "Asset cannot be deleted.");
            return deleteFailureResult(
                    events, summary, assetRoot, manifestPath, List.of(relativeAssetRoot));
        }

        try {
            final PackerRegistryState registry = workspaceFoundation.loadRegistry(project);
            final PackerRegistryState updatedRegistry =
                    removeRegistryEntry(
                            registry, evaluation.resolved().registryEntry().orElse(null));
            Files.deleteIfExists(manifestPath);
            if (!updatedRegistry.equals(registry)) {
                workspaceFoundation.saveRegistry(project, updatedRegistry);
            }
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterDeleteAsset(
                                            currentSnapshot,
                                            generation,
                                            updatedRegistry,
                                            assetRoot));
            saveRuntimeCache(project, runtime.snapshot());
            final DeleteAssetResult result =
                    new DeleteAssetResult(
                            PackerOperationStatus.SUCCESS,
                            "Asset deleted: " + relativeAssetRoot,
                            assetRoot,
                            manifestPath);
            events.emit(
                    PackerEventKind.ACTION_APPLIED, result.summary(), List.of(relativeAssetRoot));
            return result;
        } catch (IOException exception) {
            return deleteFailureResult(
                    events,
                    "Unable to delete asset: " + exception.getMessage(),
                    assetRoot,
                    manifestPath,
                    List.of(relativeAssetRoot));
        }
    }

    private UpdateAssetBuildParticipationResult updateAssetBuildParticipationInWriteLane(
            UpdateAssetBuildParticipationRequest request, PackerOperationEventEmitter events) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerDeleteAssetEvaluation evaluation =
                actionReadService.evaluateDelete(snapshot, project, request.assetReference());
        final Path assetRoot = evaluation.resolved().assetRoot();
        final String relativeAssetRoot = relativeAssetRoot(project, assetRoot);
        if (evaluation.resolved().registryEntry().isEmpty()) {
            return new UpdateAssetBuildParticipationResult(
                    PackerOperationStatus.FAILED,
                    "Asset must be registered before changing build participation.",
                    null);
        }
        if (!evaluation.canDelete()) {
            return new UpdateAssetBuildParticipationResult(
                    PackerOperationStatus.FAILED,
                    Objects.requireNonNullElse(
                            evaluation.reason(), "Asset build participation cannot be updated."),
                    null);
        }

        try {
            if (request.includedInBuild() && !sceneBankCanEnterBuild(assetRoot)) {
                return new UpdateAssetBuildParticipationResult(
                        PackerOperationStatus.FAILED,
                        "Scene Bank must enable at least one layer before entering the build.",
                        null);
            }
            final PackerRegistryEntry currentEntry =
                    evaluation.resolved().registryEntry().orElseThrow();
            final PackerRegistryEntry updatedEntry =
                    new PackerRegistryEntry(
                            currentEntry.assetId(),
                            currentEntry.assetUuid(),
                            currentEntry.root(),
                            request.includedInBuild());
            final PackerRegistryState registry = workspaceFoundation.loadRegistry(project);
            final PackerRegistryState updatedRegistry =
                    replaceRegistryEntryRoot(registry, updatedEntry);
            workspaceFoundation.saveRegistry(project, updatedRegistry);
            runtimeRegistry.update(
                    project,
                    (currentSnapshot, generation) ->
                            new PackerRuntimeSnapshot(
                                    generation,
                                    updatedRegistry,
                                    currentSnapshot.assets(),
                                    currentSnapshot.cacheState()));
            final UpdateAssetBuildParticipationResult result =
                    new UpdateAssetBuildParticipationResult(
                            PackerOperationStatus.SUCCESS,
                            (request.includedInBuild() ? "Included" : "Excluded")
                                    + " asset in build: "
                                    + relativeAssetRoot,
                            AssetReference.forAssetId(updatedEntry.assetId()));
            events.emit(
                    PackerEventKind.ACTION_APPLIED, result.summary(), List.of(relativeAssetRoot));
            return result;
        } catch (RuntimeException exception) {
            return new UpdateAssetBuildParticipationResult(
                    PackerOperationStatus.FAILED,
                    "Unable to update asset build participation: " + exception.getMessage(),
                    null);
        }
    }

    private MoveAssetResult moveAssetInWriteLane(
            MoveAssetRequest request, PackerOperationEventEmitter events) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerMoveAssetEvaluation evaluation =
                actionReadService.evaluateMove(
                        snapshot, project, request.assetReference(), request.targetRoot());
        if (!evaluation.canMove()) {
            return moveFailureResult(
                    events,
                    Objects.requireNonNullElse(evaluation.reason(), "Asset cannot be moved."),
                    evaluation.resolved().assetRoot(),
                    evaluation.resolved().assetRoot().resolve("asset.json"),
                    List.of(relativeAssetRoot(project, evaluation.resolved().assetRoot())));
        }

        final Path sourceRoot = evaluation.resolved().assetRoot();
        final Path targetRoot = evaluation.targetRoot().orElseThrow();
        final Path targetManifestPath = evaluation.targetManifestPath().orElseThrow();
        final String sourceRelativeRoot = relativeAssetRoot(project, sourceRoot);
        final String targetRelativeRoot = evaluation.targetRelativeRoot().orElseThrow();
        try {
            Files.createDirectories(targetRoot.getParent());
            Files.move(sourceRoot, targetRoot);

            final PackerRegistryState registry = workspaceFoundation.loadRegistry(project);
            final Optional<PackerRegistryEntry> updatedEntry =
                    evaluation
                            .resolved()
                            .registryEntry()
                            .map(entry ->
                                    new PackerRegistryEntry(
                                            entry.assetId(),
                                            entry.assetUuid(),
                                            targetRelativeRoot,
                                            entry.includedInBuild()));
            final PackerRegistryState updatedRegistry =
                    updatedEntry
                            .map(entry -> replaceRegistryEntryRoot(registry, entry))
                            .orElse(registry);
            if (!updatedRegistry.equals(registry)) {
                workspaceFoundation.saveRegistry(project, updatedRegistry);
            }
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterMoveAsset(
                                            currentSnapshot,
                                            generation,
                                            updatedRegistry,
                                            updatedEntry,
                                            sourceRoot,
                                            targetRoot,
                                            targetManifestPath));
            saveRuntimeCache(project, runtime.snapshot());
            final AssetReference canonicalReference =
                    updatedEntry
                            .map(packerRegistryEntry ->
                                    AssetReference.forAssetId(packerRegistryEntry.assetId()))
                            .orElseGet(
                                    () -> AssetReference.forRelativeAssetRoot(targetRelativeRoot));
            final MoveAssetResult result =
                    new MoveAssetResult(
                            PackerOperationStatus.SUCCESS,
                            "Asset moved: " + sourceRelativeRoot + " -> " + targetRelativeRoot,
                            canonicalReference,
                            targetRoot,
                            targetManifestPath);
            events.emit(
                    PackerEventKind.ACTION_APPLIED,
                    result.summary(),
                    List.of(sourceRelativeRoot, targetRelativeRoot));
            return result;
        } catch (IOException exception) {
            return moveFailureResult(
                    events,
                    "Unable to move asset: " + exception.getMessage(),
                    sourceRoot,
                    sourceRoot.resolve("asset.json"),
                    List.of(sourceRelativeRoot, targetRelativeRoot));
        }
    }

    private CreateAssetResult failureResult(
            PackerOperationEventEmitter events,
            String summary,
            Path assetRoot,
            Path manifestPath,
            List<String> affectedAssets) {
        final CreateAssetResult result =
                new CreateAssetResult(
                        PackerOperationStatus.FAILED, summary, null, assetRoot, manifestPath);
        events.emit(PackerEventKind.ACTION_FAILED, result.summary(), affectedAssets);
        return result;
    }

    private RegisterAssetResult registerFailureResult(
            PackerOperationEventEmitter events,
            String summary,
            Path assetRoot,
            Path manifestPath,
            List<String> affectedAssets) {
        final RegisterAssetResult result =
                new RegisterAssetResult(
                        PackerOperationStatus.FAILED, summary, null, assetRoot, manifestPath);
        events.emit(PackerEventKind.ACTION_FAILED, result.summary(), affectedAssets);
        return result;
    }

    private DeleteAssetResult deleteFailureResult(
            PackerOperationEventEmitter events,
            String summary,
            Path assetRoot,
            Path manifestPath,
            List<String> affectedAssets) {
        final DeleteAssetResult result =
                new DeleteAssetResult(
                        PackerOperationStatus.FAILED, summary, assetRoot, manifestPath);
        events.emit(PackerEventKind.ACTION_FAILED, result.summary(), affectedAssets);
        return result;
    }

    private MoveAssetResult moveFailureResult(
            PackerOperationEventEmitter events,
            String summary,
            Path assetRoot,
            Path manifestPath,
            List<String> affectedAssets) {
        final MoveAssetResult result =
                new MoveAssetResult(
                        PackerOperationStatus.FAILED, summary, null, assetRoot, manifestPath);
        events.emit(PackerEventKind.ACTION_FAILED, result.summary(), affectedAssets);
        return result;
    }

    private void writeManifest(Path manifestPath, CreateAssetRequest request, String assetUuid)
            throws IOException {
        final Map<String, Object> manifest = new LinkedHashMap<>();
        boolean glyph = request.assetFamily() == AssetFamilyCatalog.GLYPH_BANK;
        manifest.put("schema_version", glyph ? 2 : 1);
        manifest.put("asset_uuid", assetUuid);
        manifest.put("name", request.assetName());
        manifest.put("type", request.assetFamily().manifestType());
        var output = new LinkedHashMap<String, Object>();
        output.put("format", request.outputFormat().manifestValue());
        output.put("codec", request.outputCodec().manifestValue());
        output.put("pipeline", Map.of());
        if (glyph) {
            output.put("metadata", Map.of("tile_size", "16x16"));
            manifest.put("glyph_slots", List.of());
            manifest.put("palette_slots", List.of());
            manifest.put("artifacts", List.of());
        }
        manifest.put("output", output);
        manifest.put("preload", Map.of("enabled", request.preloadEnabled()));
        mapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
    }

    private void writeStudioSupportFiles(Path assetRoot, CreateAssetRequest request)
            throws IOException {
        if (request.assetFamily() != AssetFamilyCatalog.SCENE_BANK) {
            return;
        }
        final Map<String, Object> supportFile = new LinkedHashMap<>();
        supportFile.put("schema_version", 1);
        supportFile.put("map_width", 16);
        supportFile.put("map_height", 16);
        supportFile.put("layer_count", 4);
        final List<Map<String, Object>> layers = new ArrayList<>();
        for (int index = 1; index <= 4; index += 1) {
            layers.add(
                    Map.of(
                            "index",
                            index,
                            "enabled",
                            false,
                            "name",
                            "Layer " + index,
                            "width",
                            16,
                            "height",
                            16,
                            "tilemap",
                            "scene.tmx",
                            "tileset_asset_root",
                            "",
                            "parallax_factor_x",
                            1.0,
                            "parallax_factor_y",
                            1.0,
                            "default_palette_id",
                            0));
        }
        supportFile.put("layers", layers);
        mapper.writerWithDefaultPrettyPrinter()
                .writeValue(assetRoot.resolve(SCENE_BANK_SUPPORT_FILE).toFile(), supportFile);
    }

    private boolean sceneBankCanEnterBuild(Path assetRoot) {
        final Path supportFilePath = assetRoot.resolve(SCENE_BANK_SUPPORT_FILE);
        if (!Files.isRegularFile(supportFilePath)) {
            return true;
        }
        try {
            final JsonNode root = mapper.readTree(supportFilePath.toFile());
            if (!(root instanceof ObjectNode objectNode)) {
                return false;
            }
            final JsonNode layersNode = objectNode.get("layers");
            if (!(layersNode instanceof ArrayNode layers)) {
                return false;
            }
            for (JsonNode layer : layers) {
                if (layer.path("enabled").asBoolean(false)) {
                    return true;
                }
            }
            return false;
        } catch (IOException exception) {
            return false;
        }
    }

    private String normalizeRelativeAssetRoot(String candidate) {
        final String raw = Objects.requireNonNullElse(candidate, "").trim().replace('\\', '/');
        if (raw.isBlank()) {
            return null;
        }
        final Path normalized = Path.of(raw).normalize();
        if (normalized.isAbsolute() || normalized.startsWith("..")) {
            return null;
        }
        final String value = normalized.toString().replace('\\', '/');
        return value.isBlank() ? null : value;
    }

    private PackerAssetSummary buildSummary(
            PackerProjectContext project,
            Path assetRoot,
            PackerRegistryEntry registryEntry,
            PackerAssetDeclarationParseResult parsed) {
        final String assetName =
                parsed.declaration() != null
                        ? parsed.declaration().name()
                        : assetRoot.getFileName().toString();
        final AssetFamilyCatalog assetFamily =
                parsed.declaration() != null
                        ? parsed.declaration().assetFamily()
                        : AssetFamilyCatalog.UNKNOWN;
        final boolean preload =
                parsed.declaration() != null && parsed.declaration().preloadEnabled();
        final boolean hasDiagnostics = !parsed.diagnostics().isEmpty();
        final PackerAssetState state =
                registryEntry == null ? PackerAssetState.UNREGISTERED : PackerAssetState.REGISTERED;
        final PackerBuildParticipation buildParticipation =
                state == PackerAssetState.REGISTERED
                        ? (registryEntry.includedInBuild()
                                ? PackerBuildParticipation.INCLUDED
                                : PackerBuildParticipation.EXCLUDED)
                        : PackerBuildParticipation.EXCLUDED;
        return new PackerAssetSummary(
                assetReferenceFor(project, assetRoot, registryEntry),
                new PackerAssetIdentity(
                        registryEntry == null ? null : registryEntry.assetId(),
                        registryEntry == null
                                ? parsed.declaration() == null
                                        ? null
                                        : parsed.declaration().assetUuid()
                                : registryEntry.assetUuid(),
                        assetName,
                        assetRoot),
                state,
                buildParticipation,
                assetFamily,
                preload,
                hasDiagnostics);
    }

    private List<PackerDiagnostic> identityMismatchDiagnostics(
            PackerRegistryEntry registryEntry,
            PackerAssetDeclarationParseResult parsed,
            Path manifestPath) {
        if (registryEntry == null
                || parsed.declaration() == null
                || registryEntry.assetUuid().equals(parsed.declaration().assetUuid())) {
            return List.of();
        }
        return List.of(
                new PackerDiagnostic(
                        PackerDiagnosticSeverity.ERROR,
                        PackerDiagnosticCategory.STRUCTURAL,
                        "Field 'asset_uuid' does not match the registered asset identity.",
                        manifestPath,
                        true));
    }

    private AssetReference assetReferenceFor(
            PackerProjectContext project, Path assetRoot, PackerRegistryEntry registryEntry) {
        if (registryEntry != null) {
            return AssetReference.forAssetId(registryEntry.assetId());
        }
        return AssetReference.forRelativeAssetRoot(
                PackerWorkspacePaths.assetsRoot(project)
                        .relativize(assetRoot.toAbsolutePath().normalize())
                        .toString()
                        .replace('\\', '/'));
    }

    private String relativeAssetRoot(PackerProjectContext project, Path assetRoot) {
        return PackerWorkspacePaths.relativeAssetRoot(project, assetRoot).replace('\\', '/');
    }

    private PackerPackSummaryAssetDTO toPackSummaryAssetDTO(PackerRuntimeAsset runtimeAsset) {
        final PackerRegistryEntry registryEntry =
                runtimeAsset
                        .registryEntry()
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "pack summary asset must be registered"));
        final PackerAssetDeclarationParseResult parsed = runtimeAsset.parsedDeclaration();
        final PackerAssetDeclaration declaration = parsed.declaration();
        final String assetName =
                declaration != null
                        ? declaration.name()
                        : runtimeAsset.assetRoot().getFileName().toString();
        final AssetFamilyCatalog assetFamily =
                declaration != null ? declaration.assetFamily() : AssetFamilyCatalog.UNKNOWN;
        return new PackerPackSummaryAssetDTO(
                registryEntry.assetId(),
                assetName,
                assetFamily,
                declaration != null ? declaration.artifacts().size() : 0,
                declaration != null ? declaration.outputFormat() : OutputFormatCatalog.UNKNOWN,
                declaration != null ? declaration.outputMetadata() : Map.of(),
                declaration != null
                        ? PackerReadMessageMapper.normalizeMetadata(
                                declaration.outputPipelineMetadata())
                        : Map.of(),
                0L);
    }

    private record PackInput(
            PackerRuntimeAsset asset,
            PackerGlyphMaterialSupport.Snapshot material,
            List<PackerDiagnostic> sceneDiagnostics,
            PublishedSceneBanks published) {}

    /** One build-local numbering shared by the sheet, palettes, scenes and tooling. */
    private record PublishedBankSlots(
            Map<Integer, Integer> glyphs,
            Map<String, Integer> glyphIds,
            Map<Integer, Integer> palettes,
            Map<String, Integer> paletteIds,
            List<JsonNode> paletteRows) {
        static PublishedBankSlots from(PackerAssetDeclaration declaration) {
            var glyphs =
                    PublishedBankOrder.from(
                            declaration.artifacts(),
                            PackerAssetArtifactSelection::index,
                            PackerAssetArtifactSelection::artifactId);
            var rows = declaration.outputPipelineMetadata().get("palettes");
            var palettes =
                    PublishedBankOrder.<JsonNode>from(
                            rows == null ? List.of() : rows,
                            row -> row.path("index").asInt(),
                            row -> row.path("palette_id").textValue());
            return new PublishedBankSlots(
                    glyphs.bySlot(),
                    glyphs.byId(),
                    palettes.bySlot(),
                    palettes.byId(),
                    palettes.rows());
        }
    }

    private record PublishedSceneBanks(
            Map<String, Integer> idsByUuid,
            Map<Integer, PublishedBankSlots> slots,
            Map<Integer, String> specializations,
            Map<Integer, String> tileSizes) {
        int assetId(p.packer.messages.assets.SceneLayerBank layer) {
            return layer.uuid() == null ? layer.assetId() : idsByUuid.getOrDefault(layer.uuid(), 0);
        }

        int assetId(ScenePackLayerRequest layer) {
            return layer.glyphBankUuid() == null
                    ? layer.glyphAssetId()
                    : idsByUuid.getOrDefault(layer.glyphBankUuid(), 0);
        }
    }

    private PublishedSceneBanks captureSceneBanks(PackerRuntimeSnapshot snapshot) {
        Map<Integer, PublishedBankSlots> slots = new HashMap<>();
        Map<String, Integer> idsByUuid = new HashMap<>();
        Map<Integer, String> specializations = new HashMap<>();
        Map<Integer, String> tileSizes = new HashMap<>();
        for (var bank : snapshot.assets()) {
            var declaration = bank.parsedDeclaration().declaration();
            if (bank.registryEntry().isEmpty()
                    || declaration == null
                    || declaration.assetFamily() != AssetFamilyCatalog.GLYPH_BANK) continue;
            var entry = bank.registryEntry().get();
            specializations.put(
                    entry.assetId(),
                    declaration.outputMetadata().getOrDefault("specialization", ""));
            tileSizes.put(
                    entry.assetId(), declaration.outputMetadata().getOrDefault("tile_size", ""));
            if (isEffectivelyIncludedInPackSet(bank)
                    && declaration.assetUuid().equals(entry.assetUuid()))
                idsByUuid.put(entry.assetUuid(), entry.assetId());
            slots.put(
                    entry.assetId(),
                    isEffectivelyIncludedInPackSet(bank)
                            ? PublishedBankSlots.from(declaration)
                            : new PublishedBankSlots(
                                    Map.of(), Map.of(), Map.of(), Map.of(), List.of()));
        }
        return new PublishedSceneBanks(
                Map.copyOf(idsByUuid),
                Map.copyOf(slots),
                Map.copyOf(specializations),
                Map.copyOf(tileSizes));
    }

    private List<PackInput> capturePackInputs(PackerRuntimeSnapshot snapshot) {
        return capturePackInputs(snapshot, captureSceneBanks(snapshot));
    }

    private List<PackInput> capturePackInputs(
            PackerRuntimeSnapshot snapshot, PublishedSceneBanks published) {
        return snapshot.assets().stream()
                .filter(this::isEffectivelyIncludedInPackSet)
                .sorted(
                        Comparator.comparingInt(
                                asset -> asset.registryEntry().orElseThrow().assetId()))
                .map(asset ->
                        new PackInput(
                                asset,
                                glyphMaterialSupport.capture(asset),
                                sceneSlotDiagnostics(asset, published),
                                published))
                .toList();
    }

    private List<PackerDiagnostic> sceneSlotDiagnostics(
            PackerRuntimeAsset asset, PublishedSceneBanks published) {
        var declaration = asset.parsedDeclaration().declaration();
        if (declaration == null || declaration.assetFamily() != AssetFamilyCatalog.SCENE_BANK)
            return List.of();
        var diagnostics = new ArrayList<PackerDiagnostic>();
        for (var file : asset.walkProjection().buildCandidateFiles()) {
            if (!(file.metadata().get("scenePackRequest") instanceof ScenePackRequest scene))
                continue;
            var path = asset.assetRoot().resolve(file.relativePath());
            for (int layerIndex = 0; layerIndex < scene.layers().size(); layerIndex++) {
                var layer = scene.layers().get(layerIndex);
                if (!layer.active()) continue;
                int assetId = published.assetId(layer);
                if (layer.glyphBankUuid() != null && assetId == 0) {
                    int number = layerIndex + 1;
                    diagnostics.add(
                            new PackerDiagnostic(
                                    PackerDiagnosticSeverity.ERROR,
                                    PackerDiagnosticCategory.STRUCTURAL,
                                    "Scene %s, layer %d requires unavailable glyph bank %s."
                                            .formatted(
                                                    declaration.name(),
                                                    number,
                                                    layer.glyphBankUuid()),
                                    path,
                                    true,
                                    "SCENE_BANK_UNAVAILABLE",
                                    Map.of("bankUuid", layer.glyphBankUuid(), "layer", number)));
                    continue;
                }
                if (published.slots().containsKey(assetId)) {
                    if (!"tilemap".equals(published.specializations().get(assetId))) {
                        diagnostics.add(
                                new PackerDiagnostic(
                                        PackerDiagnosticSeverity.ERROR,
                                        PackerDiagnosticCategory.STRUCTURAL,
                                        "Scene layers require a tilemap glyph bank.",
                                        path,
                                        true,
                                        "SCENE_BANK_SPECIALIZATION",
                                        Map.of("assetId", assetId)));
                    } else if (!(layer.tileSize() + "x" + layer.tileSize())
                            .equals(published.tileSizes().get(assetId))) {
                        diagnostics.add(
                                new PackerDiagnostic(
                                        PackerDiagnosticSeverity.ERROR,
                                        PackerDiagnosticCategory.STRUCTURAL,
                                        "Scene layer tile size must match its glyph bank.",
                                        path,
                                        true,
                                        "SCENE_BANK_TILE_SIZE",
                                        Map.of("assetId", assetId)));
                    }
                }
                var available = published.slots().get(assetId);
                for (int cell = 0; cell < layer.tiles().size(); cell++) {
                    var tile = layer.tiles().get(cell);
                    if (!tile.active()) continue;
                    if (tile.paletteRef() != null
                            && (available == null
                                    || !available.paletteIds().containsKey(tile.paletteRef()))) {
                        diagnostics.add(
                                unavailableSceneIdentity(
                                        path,
                                        layer,
                                        assetId,
                                        layerIndex + 1,
                                        cell,
                                        "palette",
                                        "paletteRef",
                                        tile.paletteRef(),
                                        "SCENE_PALETTE_UNAVAILABLE"));
                        break;
                    }
                    if (tile.artifactId() != null
                            && (available == null
                                    || !available.glyphIds().containsKey(tile.artifactId()))) {
                        diagnostics.add(
                                unavailableSceneIdentity(
                                        path,
                                        layer,
                                        assetId,
                                        layerIndex + 1,
                                        cell,
                                        "glyph",
                                        "artifactId",
                                        tile.artifactId(),
                                        "SCENE_GLYPH_UNAVAILABLE"));
                        break;
                    }
                    if (available == null) continue;
                    if (tile.artifactId() == null
                            && !available.glyphs().containsKey(tile.glyphId())) {
                        diagnostics.add(
                                unavailableSceneSlot(
                                        path,
                                        layer,
                                        assetId,
                                        layerIndex + 1,
                                        cell,
                                        "glyph",
                                        tile.glyphId(),
                                        "SCENE_GLYPH_UNAVAILABLE"));
                        break;
                    }
                    if (tile.paletteRef() == null
                            && !available.palettes().containsKey(tile.paletteId())) {
                        diagnostics.add(
                                unavailableSceneSlot(
                                        path,
                                        layer,
                                        assetId,
                                        layerIndex + 1,
                                        cell,
                                        "palette",
                                        tile.paletteId(),
                                        "SCENE_PALETTE_UNAVAILABLE"));
                        break;
                    }
                }
            }
        }
        return diagnostics;
    }

    private PackerDiagnostic unavailableSceneIdentity(
            Path path,
            ScenePackLayerRequest layer,
            int assetId,
            int layerNumber,
            int cell,
            String kind,
            String field,
            String id,
            String code) {
        String message =
                "Layer %d, cell (%d,%d) uses unpublished %s %s in bank %d."
                        .formatted(
                                layerNumber,
                                cell % layer.width(),
                                cell / layer.width(),
                                kind,
                                id,
                                assetId);
        return new PackerDiagnostic(
                PackerDiagnosticSeverity.ERROR,
                PackerDiagnosticCategory.STRUCTURAL,
                message,
                path,
                true,
                code,
                Map.of(field, id, "assetId", assetId, "layer", layerNumber, "cell", cell));
    }

    private PackerDiagnostic unavailableSceneSlot(
            Path path,
            ScenePackLayerRequest layer,
            int assetId,
            int layerNumber,
            int cell,
            String kind,
            int slot,
            String code) {
        String message =
                "Layer %d, cell (%d,%d) uses unavailable %s %d in bank %d."
                        .formatted(
                                layerNumber,
                                cell % layer.width(),
                                cell / layer.width(),
                                kind,
                                slot,
                                assetId);
        return new PackerDiagnostic(
                PackerDiagnosticSeverity.ERROR,
                PackerDiagnosticCategory.STRUCTURAL,
                message,
                path,
                true,
                code,
                Map.of(kind + "Id", slot, "assetId", assetId, "layer", layerNumber, "cell", cell));
    }

    private static Long soundDecodedBytes(PackerRuntimeAsset asset) {
        var declaration = asset.parsedDeclaration().declaration();
        if (declaration == null || declaration.assetFamily() != AssetFamilyCatalog.SOUND_BANK)
            return null;
        for (var file : asset.walkProjection().buildCandidateFiles())
            if (file.metadata().get("audio_decoded_size") instanceof Number bytes)
                return bytes.longValue();
        return null;
    }

    private PackerPackValidationAssetDTO toPackValidationAssetDTO(
            PackInput input, Long soundLimit) {
        var asset = input.asset();
        var declaration = asset.parsedDeclaration().declaration();
        var diagnostics = new ArrayList<>(input.sceneDiagnostics());
        Long bytes = soundLimit == null ? null : soundDecodedBytes(asset);
        if (bytes != null && bytes > soundLimit) {
            diagnostics.add(
                    new PackerDiagnostic(
                            PackerDiagnosticSeverity.ERROR,
                            PackerDiagnosticCategory.STRUCTURAL,
                            asset.assetRoot().getFileName()
                                    + " uses "
                                    + bytes
                                    + " decoded bytes (limit "
                                    + soundLimit
                                    + ").",
                            asset.manifestPath(),
                            true,
                            "SOUND_BANK_SIZE_EXCEEDED",
                            Map.of(
                                    "used",
                                    bytes,
                                    "limit",
                                    soundLimit,
                                    "family",
                                    "SOUND_BANK",
                                    "assetRoot",
                                    asset.assetRoot().toString())));
        }
        if (declaration != null && declaration.assetFamily() == AssetFamilyCatalog.GLYPH_BANK) {
            if (!Set.of("sprite", "ui", "tilemap")
                    .contains(declaration.outputMetadata().getOrDefault("specialization", "")))
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.ERROR,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "Choose glyph bank specialization (sprite, ui or tilemap) before publishing.",
                                asset.manifestPath(),
                                true,
                                "GLYPH_SPECIALIZATION_REQUIRED",
                                Map.of("family", "GLYPH_BANK")));
            var specialization = declaration.outputMetadata().getOrDefault("specialization", "");
            var byPath = new HashMap<String, PackerRuntimeWalkFile>();
            asset.walkProjection()
                    .buildCandidateFiles()
                    .forEach(file -> byPath.put(file.relativePath(), file));
            long pixelCount = 0;
            int expectedTileSize = 0;
            if ("tilemap".equals(specialization)) {
                try {
                    expectedTileSize = parseTileSize(declaration.outputMetadata().get("tile_size"));
                } catch (IllegalStateException ignored) {
                }
            }
            for (var glyph : declaration.artifacts()) {
                var file = byPath.get(glyph.file());
                if (glyph.index() < 0)
                    diagnostics.add(
                            new PackerDiagnostic(
                                    PackerDiagnosticSeverity.ERROR,
                                    PackerDiagnosticCategory.STRUCTURAL,
                                    "Glyph authoring ID must be non-negative.",
                                    asset.manifestPath(),
                                    true));
                if (file != null
                        && file.metadata().get("tile") instanceof PackerTileIndexedV1 tile) {
                    pixelCount += (long) tile.width() * tile.height();
                    if ("tilemap".equals(specialization)
                            && (expectedTileSize == 0
                                    || tile.width() != expectedTileSize
                                    || tile.height() != expectedTileSize))
                        diagnostics.add(
                                new PackerDiagnostic(
                                        PackerDiagnosticSeverity.ERROR,
                                        PackerDiagnosticCategory.STRUCTURAL,
                                        "Tilemap glyph dimensions must match tile_size.",
                                        asset.assetRoot().resolve(glyph.file()),
                                        true));
                }
            }
            if (pixelCount > 262144)
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.ERROR,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "Glyph pixel budget exceeded (262144).",
                                asset.manifestPath(),
                                true));
            if (!input.material().hasGroups())
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.ERROR,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "An included glyph bank needs at least one palette group.",
                                asset.assetRoot().resolve("glyph-material.json"),
                                true,
                                "GLYPH_GROUP_REQUIRED",
                                Map.of("family", "GLYPH_BANK")));
            var palettes = declaration.outputPipelineMetadata().get("palettes");
            if (declaration.artifacts().isEmpty()
                    && (palettes == null || !palettes.isArray() || palettes.isEmpty()))
                diagnostics.add(
                        new PackerDiagnostic(
                                PackerDiagnosticSeverity.ERROR,
                                PackerDiagnosticCategory.STRUCTURAL,
                                "An included glyph bank needs at least one published palette.",
                                asset.manifestPath(),
                                true,
                                "GLYPH_PALETTE_REQUIRED",
                                Map.of("family", "GLYPH_BANK")));
        }
        return toPackValidationAssetDTO(asset, input.material(), diagnostics);
    }

    private PackerPackValidationAssetDTO toPackValidationAssetDTO(
            PackerRuntimeAsset runtimeAsset,
            PackerGlyphMaterialSupport.Snapshot material,
            List<PackerDiagnostic> sceneDiagnostics) {
        final PackerRegistryEntry registryEntry =
                runtimeAsset
                        .registryEntry()
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "pack validation asset must be registered"));
        final PackerAssetDeclarationParseResult parsed = runtimeAsset.parsedDeclaration();
        final PackerAssetDeclaration declaration = parsed.declaration();
        final String assetName =
                declaration != null
                        ? declaration.name()
                        : runtimeAsset.assetRoot().getFileName().toString();
        final List<PackerDiagnostic> blockingDiagnostics =
                Stream.of(
                                parsed.diagnostics(),
                                runtimeAsset.walkDiagnostics(),
                                collectPackRelevantWalkFileDiagnostics(runtimeAsset),
                                material.diagnostics(),
                                sceneDiagnostics,
                                packExecutionSupportDiagnostics(
                                        parsed.declaration(), runtimeAsset.manifestPath()),
                                identityMismatchDiagnostics(
                                        registryEntry, parsed, runtimeAsset.manifestPath()))
                        .flatMap(Collection::stream)
                        .filter(PackerDiagnostic::blocking)
                        .toList();
        return new PackerPackValidationAssetDTO(
                registryEntry.assetId(),
                assetName,
                runtimeAsset.assetRoot(),
                0L,
                PackerReadMessageMapper.toDiagnosticDTOs(blockingDiagnostics));
    }

    private List<PackerDiagnostic> collectPackRelevantWalkFileDiagnostics(
            PackerRuntimeAsset runtimeAsset) {
        final List<PackerDiagnostic> diagnostics = new ArrayList<>();
        final Set<String> selectedPaths =
                runtimeAsset.parsedDeclaration().declaration() == null
                        ? Set.of()
                        : runtimeAsset.parsedDeclaration().declaration().artifacts().stream()
                                .map(PackerAssetArtifactSelection::file)
                                .collect(java.util.stream.Collectors.toSet());
        for (PackerRuntimeWalkFile file : runtimeAsset.walkProjection().buildCandidateFiles()) {
            if (!selectedPaths.isEmpty() && !selectedPaths.contains(file.relativePath())) {
                continue;
            }
            diagnostics.addAll(file.diagnostics());
        }
        return diagnostics;
    }

    private List<PackerDiagnostic> packExecutionSupportDiagnostics(
            PackerAssetDeclaration declaration, Path manifestPath) {
        if (declaration == null) {
            return List.of();
        }
        if (declaration.assetFamily() == AssetFamilyCatalog.GLYPH_BANK
                || declaration.assetFamily() == AssetFamilyCatalog.SCENE_BANK
                || declaration.assetFamily() == AssetFamilyCatalog.SOUND_BANK
                || declaration.assetFamily() == AssetFamilyCatalog.MUSIC_BANK) {
            return List.of();
        }
        return List.of(
                new PackerDiagnostic(
                        PackerDiagnosticSeverity.ERROR,
                        PackerDiagnosticCategory.STRUCTURAL,
                        "Pack execution is not implemented yet for asset family "
                                + declaration.assetFamily().manifestType()
                                + ".",
                        manifestPath,
                        true));
    }

    private void saveRuntimeCache(PackerProjectContext project, PackerRuntimeSnapshot snapshot) {
        cacheRepository.save(project, snapshot.cacheState());
    }

    private PackerRuntimeSnapshot refreshAfterArtifactIdentityBackfill(
            PackerProjectContext project) {
        final PackerRuntimeSnapshot snapshot = runtimeRegistry.refresh(project).snapshot();
        return backfillArtifactIdentity(snapshot)
                ? runtimeRegistry.refresh(project).snapshot()
                : snapshot;
    }

    private PackerRuntimeSnapshot backfillLoadedArtifactIdentity(PackerProjectContext project) {
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        return backfillArtifactIdentity(snapshot)
                ? runtimeRegistry.refresh(project).snapshot()
                : snapshot;
    }

    private boolean backfillArtifactIdentity(PackerRuntimeSnapshot snapshot) {
        boolean changed = false;
        for (PackerRuntimeAsset runtimeAsset : snapshot.assets()) {
            try {
                changed = backfillArtifactIdentity(runtimeAsset) || changed;
            } catch (IOException exception) {
                throw new IllegalStateException(
                        "Unable to update artifact fingerprints for " + runtimeAsset.manifestPath(),
                        exception);
            }
        }
        return changed;
    }

    private boolean backfillArtifactIdentity(PackerRuntimeAsset runtimeAsset) throws IOException {
        if (runtimeAsset.parsedDeclaration().declaration() == null
                || runtimeAsset.parsedDeclaration().declaration().artifacts().isEmpty()) {
            return false;
        }
        final Path manifestPath = runtimeAsset.manifestPath();
        if (!Files.isRegularFile(manifestPath)) {
            return false;
        }
        final JsonNode rawManifest = mapper.readTree(manifestPath.toFile());
        if (!(rawManifest instanceof ObjectNode manifest)
                || !(manifest.path("artifacts") instanceof ArrayNode artifactsNode)) {
            return false;
        }

        final Map<String, PackerRuntimeWalkFile> walkFilesByPath = new LinkedHashMap<>();
        runtimeAsset
                .walkProjection()
                .buildCandidateFiles()
                .forEach(file -> walkFilesByPath.put(file.relativePath(), file));
        final Set<String> artifactIds = new HashSet<>();
        for (JsonNode artifactNode : artifactsNode) {
            if (artifactNode.isObject()) {
                final String artifactId = artifactNode.path("artifact_id").asText("").trim();
                if (!artifactId.isBlank()) {
                    artifactIds.add(artifactId);
                }
            }
        }

        boolean changed = false;
        for (JsonNode artifactNode : artifactsNode) {
            if (!(artifactNode instanceof ObjectNode artifactObject)) {
                continue;
            }
            final String file = artifactObject.path("file").asText("").trim();
            if (file.isBlank()) {
                continue;
            }
            if (artifactObject.path("artifact_id").asText("").isBlank()) {
                artifactObject.put("artifact_id", nextArtifactId(artifactIds));
                changed = true;
            }
            final String fingerprint =
                    Optional.ofNullable(walkFilesByPath.get(file))
                            .map(PackerRuntimeWalkFile::fingerprint)
                            .orElse(null);
            if (fingerprint != null
                    && !fingerprint.isBlank()
                    && !fingerprint.equals(artifactObject.path("fingerprint").asText(null))) {
                artifactObject.put("fingerprint", fingerprint);
                changed = true;
            }
        }
        if (changed) {
            mapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
        }
        return changed;
    }

    private PackerRuntimeSnapshot createFrozenPackingSnapshot(PackerRuntimeSnapshot snapshot) {
        final PackerRuntimeAssetMaterializer materializer =
                new PackerRuntimeAssetMaterializer(new PackerAssetWalker(mapper));
        final List<PackerRuntimeAsset> assets =
                snapshot.assets().stream()
                        .map(asset -> rematerializeForPacking(snapshot, asset, materializer))
                        .toList();
        return new PackerRuntimeSnapshot(
                snapshot.generation(), snapshot.registry(), assets, snapshot.cacheState());
    }

    private PackerRuntimeAsset rematerializeForPacking(
            PackerRuntimeSnapshot snapshot,
            PackerRuntimeAsset asset,
            PackerRuntimeAssetMaterializer materializer) {
        if (!isEffectivelyIncludedInPackSet(asset) || !asset.parsedDeclaration().valid()) {
            return asset;
        }
        return materializer
                .materialize(
                        asset.assetRoot(),
                        asset.manifestPath(),
                        asset.registryEntry(),
                        asset.parsedDeclaration(),
                        asset.registryEntry()
                                .flatMap(entry -> snapshot.cacheState().findAsset(entry.assetId())),
                        PackerRuntimeMaterializationConfig.packingBuild())
                .runtimeAsset();
    }

    private boolean isEffectivelyIncludedInPackSet(PackerRuntimeAsset runtimeAsset) {
        if (runtimeAsset.registryEntry().isEmpty()
                || !runtimeAsset.registryEntry().get().includedInBuild()) {
            return false;
        }
        final PackerAssetDeclaration declaration = runtimeAsset.parsedDeclaration().declaration();
        if (declaration == null) {
            return true;
        }
        if (declaration.assetFamily() == AssetFamilyCatalog.ROM)
            return false; // Emitted in the program ROM section.
        if (declaration.assetFamily() == AssetFamilyCatalog.SCENE_BANK
                || declaration.assetFamily() == AssetFamilyCatalog.GLYPH_BANK) {
            return true;
        }
        return !declaration.artifacts().isEmpty();
    }

    private Map<Integer, Integer> declaredPaletteIndexByRgba(PackerAssetDeclaration declaration) {
        final JsonNode palettesNode = declaration.outputPipelineMetadata().get("palettes");
        if (!(palettesNode instanceof ArrayNode palettesArray) || palettesArray.isEmpty()) {
            throw new IllegalStateException(
                    "Glyph packing requires at least one declared pipeline palette.");
        }
        final JsonNode paletteNode = palettesArray.get(0).path("palette").path("rgba8888");
        if (!paletteNode.isArray() || paletteNode.isEmpty()) {
            throw new IllegalStateException(
                    "Glyph packing requires rgba8888 entries in the declared pipeline palette.");
        }
        final LinkedHashMap<Integer, Integer> mapping = new LinkedHashMap<>();
        for (int index = 0; index < paletteNode.size(); index += 1) {
            final JsonNode colorNode = paletteNode.get(index);
            if (!colorNode.canConvertToInt()) {
                throw new IllegalStateException(
                        "Declared pipeline palette contains a non-integer rgba8888 entry.");
            }
            mapping.put(colorNode.intValue(), index);
        }
        return Map.copyOf(mapping);
    }

    private byte[] emitGlyphBankPalettes(List<JsonNode> rows) {
        final byte[] bytes = new byte[glyphBankPaletteBytes(rows.size())];
        for (int paletteIndex = 0; paletteIndex < rows.size(); paletteIndex++) {
            var rgbaNode = rows.get(paletteIndex).path("palette").path("rgba8888");
            for (int colorIndex = 0;
                    colorIndex < Math.min(GLYPH_BANK_COLORS_PER_PALETTE, rgbaNode.size());
                    colorIndex += 1) {
                final int rgba = rgbaNode.get(colorIndex).asInt(0);
                final int baseOffset =
                        ((paletteIndex * GLYPH_BANK_COLORS_PER_PALETTE) + colorIndex)
                                * GLYPH_BANK_RGBA8888_BYTES_PER_COLOR;
                bytes[baseOffset] = (byte) ((rgba >>> 24) & 0xFF);
                bytes[baseOffset + 1] = (byte) ((rgba >>> 16) & 0xFF);
                bytes[baseOffset + 2] = (byte) ((rgba >>> 8) & 0xFF);
                bytes[baseOffset + 3] = (byte) (rgba & 0xFF);
            }
        }
        return bytes;
    }

    private int glyphBankPaletteBytes(int paletteCount) {
        if (paletteCount < 1 || paletteCount > GLYPH_BANK_MAX_PALETTE_COUNT) {
            throw new IllegalStateException(
                    "Glyph packing requires palette_count in 1..="
                            + GLYPH_BANK_MAX_PALETTE_COUNT
                            + ".");
        }
        return paletteCount * GLYPH_BANK_COLORS_PER_PALETTE * GLYPH_BANK_RGBA8888_BYTES_PER_COLOR;
    }

    private byte[] remapTilePaletteIndices(
            PackerTileIndexedV1 tile,
            Object paletteMetadata,
            String artifactFile,
            Map<Integer, Integer> declaredPaletteIndexByRgba) {
        final int[] rgba8888 = paletteColors(paletteMetadata);
        if (rgba8888.length == 0) {
            throw new IllegalStateException(
                    "Selected tile artifact is missing palette metadata required for palette remapping: "
                            + artifactFile);
        }
        final byte[] remapped = Arrays.copyOf(tile.paletteIndices(), tile.paletteIndices().length);
        for (int index = 0; index < remapped.length; index += 1) {
            final int paletteIndex = Byte.toUnsignedInt(remapped[index]);
            if (paletteIndex >= rgba8888.length) {
                throw new IllegalStateException(
                        "Tile palette index exceeds discovered palette size for artifact: "
                                + artifactFile);
            }
            final int rgba = rgba8888[paletteIndex];
            final Integer materialIndex = declaredPaletteIndexByRgba.get(rgba);
            if (materialIndex == null || materialIndex < 0 || materialIndex > 23) {
                throw new IllegalStateException(
                        "Unable to resolve canonical palette index for artifact color in "
                                + artifactFile);
            }
            remapped[index] = materialIndex.byteValue();
        }
        return remapped;
    }

    private int[] paletteColors(Object paletteMetadata) {
        if (paletteMetadata instanceof PackerPaletteV1 palette) {
            return palette.rgba8888();
        }
        if (!(paletteMetadata instanceof Map<?, ?> map)) {
            return new int[0];
        }
        final Object colors = map.get("rgba8888");
        if (!(colors instanceof List<?> list)) {
            return new int[0];
        }
        final int[] values = new int[list.size()];
        for (int index = 0; index < list.size(); index += 1) {
            final Object color = list.get(index);
            if (!(color instanceof Number number)) {
                return new int[0];
            }
            values[index] = number.intValue();
        }
        return values;
    }

    private int parseTileSize(String value) {
        return switch (Objects.requireNonNullElse(value, "")) {
            case "8x8" -> 8;
            case "16x16" -> 16;
            case "32x32" -> 32;
            case "64x64" -> 64;
            case "128x128" -> 128;
            default ->
                    throw new IllegalStateException(
                            "Unsupported tile_size for tile-bank packing: " + value);
        };
    }

    private PackerRegistryState removeRegistryEntry(
            PackerRegistryState registry, PackerRegistryEntry entry) {
        if (entry == null) {
            return registry;
        }
        final List<PackerRegistryEntry> updatedEntries =
                registry.assets().stream()
                        .filter(candidate -> candidate.assetId() != entry.assetId())
                        .toList();
        return registry.withAssets(updatedEntries, registry.nextAssetId());
    }

    private PackerRegistryState replaceRegistryEntryRoot(
            PackerRegistryState registry, PackerRegistryEntry updatedEntry) {
        final List<PackerRegistryEntry> updatedEntries =
                registry.assets().stream()
                        .map(candidate ->
                                candidate.assetId() == updatedEntry.assetId()
                                        ? updatedEntry
                                        : candidate)
                        .toList();
        return registry.withAssets(updatedEntries, registry.nextAssetId());
    }

    @Override
    public UpdateAssetContractResponse updateAssetContract(
            final UpdateAssetContractRequest request) {
        final UpdateAssetContractRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        return writeCoordinator.execute(project, () -> updateAssetContractInWriteLane(safeRequest));
    }

    @Override
    public ApplyBankCompositionResponse applyBankComposition(
            final ApplyBankCompositionRequest request) {
        final ApplyBankCompositionRequest safeRequest = Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        return writeCoordinator.execute(
                project, () -> applyBankCompositionInWriteLane(safeRequest));
    }

    @Override
    public ApplyPaletteOverhaulingResponse applyPaletteOverhauling(
            final ApplyPaletteOverhaulingRequest request) {
        final ApplyPaletteOverhaulingRequest safeRequest =
                Objects.requireNonNull(request, "request");
        final PackerProjectContext project = safeRequest.project();
        return writeCoordinator.execute(
                project, () -> applyPaletteOverhaulingInWriteLane(safeRequest));
    }

    private UpdateAssetContractResponse updateAssetContractInWriteLane(
            UpdateAssetContractRequest request) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerDeleteAssetEvaluation evaluation =
                actionReadService.evaluateDelete(snapshot, project, request.assetReference());
        if (!evaluation.canDelete()) {
            return new UpdateAssetContractResponse(
                    false,
                    Objects.requireNonNullElse(
                            evaluation.reason(), "Asset contract cannot be updated."));
        }
        if (request.outputCodec() == OutputCodecCatalog.UNKNOWN) {
            return new UpdateAssetContractResponse(false, "Output codec is required.");
        }

        final Path assetRoot = evaluation.resolved().assetRoot();
        final Path manifestPath = assetRoot.resolve("asset.json");
        if (!Files.isRegularFile(manifestPath)) {
            return new UpdateAssetContractResponse(
                    false, "asset.json was not found for the requested asset root.");
        }

        final ObjectNode manifest;
        try {
            final JsonNode rawManifest = mapper.readTree(manifestPath.toFile());
            if (!(rawManifest instanceof ObjectNode objectNode)) {
                return new UpdateAssetContractResponse(
                        false, "asset.json must contain a JSON object at the root.");
            }
            manifest = objectNode;
        } catch (IOException exception) {
            return new UpdateAssetContractResponse(
                    false, "Unable to read asset manifest: " + exception.getMessage());
        }

        final OutputFormatCatalog outputFormat = resolveManifestOutputFormat(manifest);
        if (outputFormat == OutputFormatCatalog.UNKNOWN) {
            return new UpdateAssetContractResponse(
                    false, "Output format is missing or invalid in asset.json.");
        }
        if (!outputFormat.supports(request.outputCodec())) {
            return new UpdateAssetContractResponse(
                    false, "Output codec is not supported for the selected output format.");
        }

        try {
            var oldSpecialization =
                    manifest.path("output").path("metadata").path("specialization").asText("");
            var requestedSpecialization =
                    request.metadataFieldValues().getOrDefault("specialization", "");
            if ("glyph_bank".equals(manifest.path("type").asText())
                    && !oldSpecialization.isBlank()
                    && !oldSpecialization.equals(requestedSpecialization))
                return new UpdateAssetContractResponse(
                        false, "Glyph specialization is immutable once selected.");
            if (!requestedSpecialization.isBlank()
                    && !Set.of("sprite", "ui", "tilemap").contains(requestedSpecialization))
                return new UpdateAssetContractResponse(false, "Invalid glyph specialization.");
            final String previousContractFingerprint = contractFingerprint(manifest);
            patchManifestContract(manifest, request);
            if (!Objects.equals(previousContractFingerprint, contractFingerprint(manifest))) {
                clearManifestBankComposition(manifest);
            }
            if (manifest.path("schema_version").asInt() == 2) GlyphSlotAllocation.read(manifest);
            mapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterUpdateAssetContract(
                                            currentSnapshot,
                                            generation,
                                            assetRoot,
                                            manifestPath,
                                            evaluation.resolved().registryEntry()));
            saveRuntimeCache(project, runtime.snapshot());
            return new UpdateAssetContractResponse(true, null);
        } catch (IOException exception) {
            return new UpdateAssetContractResponse(
                    false, "Unable to update asset contract: " + exception.getMessage());
        } catch (RuntimeException exception) {
            return new UpdateAssetContractResponse(
                    false, "Unable to update runtime snapshot: " + exception.getMessage());
        }
    }

    private ApplyBankCompositionResponse applyBankCompositionInWriteLane(
            ApplyBankCompositionRequest request) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerDeleteAssetEvaluation evaluation =
                actionReadService.evaluateDelete(snapshot, project, request.assetReference());
        if (!evaluation.canDelete()) {
            return new ApplyBankCompositionResponse(
                    false,
                    Objects.requireNonNullElse(
                            evaluation.reason(), "Asset bank composition cannot be updated."));
        }

        final Path assetRoot = evaluation.resolved().assetRoot();
        final Path manifestPath = assetRoot.resolve("asset.json");
        if (!Files.isRegularFile(manifestPath)) {
            return new ApplyBankCompositionResponse(
                    false, "asset.json was not found for the requested asset root.");
        }

        final ObjectNode manifest;
        try {
            final JsonNode rawManifest = mapper.readTree(manifestPath.toFile());
            if (!(rawManifest instanceof ObjectNode objectNode)) {
                return new ApplyBankCompositionResponse(
                        false, "asset.json must contain a JSON object at the root.");
            }
            manifest = objectNode;
        } catch (IOException exception) {
            return new ApplyBankCompositionResponse(
                    false, "Unable to read asset manifest: " + exception.getMessage());
        }

        try {
            patchManifestArtifacts(manifest, request, evaluation.resolved().runtimeAsset());
            Path temporary = Files.createTempFile(assetRoot, ".asset-publish-", ".tmp");
            try {
                mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), manifest);
                if (Files.getFileAttributeView(
                                manifestPath, java.nio.file.attribute.PosixFileAttributeView.class)
                        != null) {
                    Files.setPosixFilePermissions(
                            temporary, Files.getPosixFilePermissions(manifestPath));
                }
                Files.move(
                        temporary,
                        manifestPath,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterUpdateAssetContract(
                                            currentSnapshot,
                                            generation,
                                            assetRoot,
                                            manifestPath,
                                            evaluation.resolved().registryEntry()));
            saveRuntimeCache(project, runtime.snapshot());
            return new ApplyBankCompositionResponse(true, null);
        } catch (IOException exception) {
            return new ApplyBankCompositionResponse(
                    false, "Unable to update asset bank composition: " + exception.getMessage());
        } catch (RuntimeException exception) {
            return new ApplyBankCompositionResponse(
                    false, "Unable to update runtime snapshot: " + exception.getMessage());
        }
    }

    private ApplyPaletteOverhaulingResponse applyPaletteOverhaulingInWriteLane(
            ApplyPaletteOverhaulingRequest request) {
        final PackerProjectContext project = request.project();
        workspaceFoundation.initWorkspace(new InitWorkspaceRequest(project));
        final PackerRuntimeSnapshot snapshot = cachedSnapshot(project);
        final PackerDeleteAssetEvaluation evaluation =
                actionReadService.evaluateDelete(snapshot, project, request.assetReference());
        if (!evaluation.canDelete()) {
            return new ApplyPaletteOverhaulingResponse(
                    false,
                    Objects.requireNonNullElse(
                            evaluation.reason(), "Asset palette overhauling cannot be updated."));
        }

        final Path assetRoot = evaluation.resolved().assetRoot();
        final Path manifestPath = assetRoot.resolve("asset.json");
        if (!Files.isRegularFile(manifestPath)) {
            return new ApplyPaletteOverhaulingResponse(
                    false, "asset.json was not found for the requested asset root.");
        }

        final ObjectNode manifest;
        try {
            final JsonNode rawManifest = mapper.readTree(manifestPath.toFile());
            if (!(rawManifest instanceof ObjectNode objectNode)) {
                return new ApplyPaletteOverhaulingResponse(
                        false, "asset.json must contain a JSON object at the root.");
            }
            manifest = objectNode;
        } catch (IOException exception) {
            return new ApplyPaletteOverhaulingResponse(
                    false, "Unable to read asset manifest: " + exception.getMessage());
        }

        try {
            patchManifestPipelinePalettes(manifest, request);
            mapper.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
            final var runtime =
                    runtimeRegistry.update(
                            project,
                            (currentSnapshot, generation) ->
                                    runtimePatchService.afterUpdateAssetContract(
                                            currentSnapshot,
                                            generation,
                                            assetRoot,
                                            manifestPath,
                                            evaluation.resolved().registryEntry()));
            saveRuntimeCache(project, runtime.snapshot());
            return new ApplyPaletteOverhaulingResponse(true, null);
        } catch (IOException exception) {
            return new ApplyPaletteOverhaulingResponse(
                    false, "Unable to update asset palette overhauling: " + exception.getMessage());
        } catch (RuntimeException exception) {
            return new ApplyPaletteOverhaulingResponse(
                    false, "Unable to update runtime snapshot: " + exception.getMessage());
        }
    }

    private OutputFormatCatalog resolveManifestOutputFormat(ObjectNode manifest) {
        final JsonNode outputNode = manifest.get("output");
        if (!(outputNode instanceof ObjectNode outputObject)) {
            return OutputFormatCatalog.UNKNOWN;
        }
        final JsonNode formatNode = outputObject.get("format");
        if (formatNode == null || !formatNode.isTextual()) {
            return OutputFormatCatalog.UNKNOWN;
        }
        return OutputFormatCatalog.fromManifestValue(formatNode.asText());
    }

    private void patchManifestContract(ObjectNode manifest, UpdateAssetContractRequest request) {
        final ObjectNode preloadNode = mutableObject(manifest, "preload");
        preloadNode.put("enabled", request.preloadEnabled());

        final ObjectNode outputNode = mutableObject(manifest, "output");
        outputNode.put("codec", request.outputCodec().manifestValue());

        final ObjectNode codecConfigurationNode = mutableObject(outputNode, "codec_configuration");
        codecConfigurationNode.removeAll();
        final String selectedCodecPrefix = request.outputCodec().name() + ":";
        request.codecFieldValues()
                .forEach((fieldKey, fieldValue) -> {
                    if (fieldKey == null
                            || fieldKey.isBlank()
                            || !fieldKey.startsWith(selectedCodecPrefix)) {
                        return;
                    }
                    final String normalizedFieldKey =
                            fieldKey.substring(selectedCodecPrefix.length()).trim();
                    if (normalizedFieldKey.isBlank()) {
                        return;
                    }
                    codecConfigurationNode.put(
                            normalizedFieldKey, Objects.requireNonNullElse(fieldValue, ""));
                });

        final ObjectNode metadataNode = mutableObject(outputNode, "metadata");
        metadataNode.removeAll();
        request.metadataFieldValues().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    if (entry.getKey() == null || entry.getKey().isBlank()) {
                        return;
                    }
                    metadataNode.put(
                            entry.getKey().trim(),
                            Objects.requireNonNullElse(entry.getValue(), ""));
                });
    }

    private void patchManifestArtifacts(
            ObjectNode manifest,
            ApplyBankCompositionRequest request,
            Optional<PackerRuntimeAsset> runtimeAsset) {
        manifest.remove("inputs");

        final Map<String, ExistingArtifactEntry> existingArtifactsByFile =
                existingArtifactsByFile(manifest.path("artifacts"));
        final Map<String, PackerRuntimeWalkFile> walkFilesByPath = new LinkedHashMap<>();
        runtimeAsset.ifPresent(asset ->
                asset.walkProjection()
                        .buildCandidateFiles()
                        .forEach(file -> walkFilesByPath.put(file.relativePath(), file)));
        var allocation =
                manifest.path("schema_version").asInt() == 2
                        ? GlyphSlotAllocation.read(manifest)
                        : null;
        final var selectedPaths = new HashSet<String>();
        final var artifactsNode = manifest.putArray("artifacts");
        for (int index = 0; index < request.selectedFiles().size(); index += 1) {
            final String file =
                    Objects.requireNonNullElse(request.selectedFiles().get(index), "").trim();
            if (file.isBlank() || !isTrustedRelativePath(file)) {
                throw new IllegalArgumentException(
                        "Selected artifact file paths must stay inside the asset root.");
            }
            final ExistingArtifactEntry existing = existingArtifactsByFile.get(file);
            final var artifactNode = artifactsNode.addObject();
            // Bank-local allocation is repeatable across amended previews. Published identities
            // always win; retrying an uncommitted composition cannot invent another target.
            if (!selectedPaths.add(file))
                throw new IllegalArgumentException("Duplicate selected artifact: " + file);
            String artifactId = existing == null ? null : existing.artifactId();
            if (artifactId == null) {
                artifactId = newArtifactId(file, allocation);
            }
            artifactNode.put("artifact_id", artifactId);
            artifactNode.put("file", file);
            artifactNode.put("index", allocation == null ? index : allocation.index(artifactId));
            final String fingerprint =
                    Optional.ofNullable(walkFilesByPath.get(file))
                            .map(PackerRuntimeWalkFile::fingerprint)
                            .orElse(existing == null ? null : existing.fingerprint());
            if (fingerprint != null && !fingerprint.isBlank()) {
                artifactNode.put("fingerprint", fingerprint);
            }
        }
        if (allocation != null) allocation.writeTo(manifest);
    }

    private Map<String, ExistingArtifactEntry> existingArtifactsByFile(JsonNode artifactsNode) {
        if (!(artifactsNode instanceof ArrayNode artifactsArray)) {
            return Map.of();
        }
        final Map<String, ExistingArtifactEntry> existing = new LinkedHashMap<>();
        for (JsonNode entry : artifactsArray) {
            if (!entry.isObject()) {
                continue;
            }
            final String file = entry.path("file").asText("").trim();
            if (file.isBlank()) {
                continue;
            }
            existing.put(
                    file,
                    new ExistingArtifactEntry(
                            blankToNull(entry.path("artifact_id").asText(null)),
                            blankToNull(entry.path("fingerprint").asText(null))));
        }
        return Map.copyOf(existing);
    }

    private String nextArtifactId() {
        return "art-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private String nextArtifactId(Set<String> existingArtifactIds) {
        String artifactId = nextArtifactId();
        while (existingArtifactIds.contains(artifactId)) {
            artifactId = nextArtifactId();
        }
        existingArtifactIds.add(artifactId);
        return artifactId;
    }

    private String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        final String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private record ExistingArtifactEntry(String artifactId, String fingerprint) {}

    private void patchManifestPipelinePalettes(
            ObjectNode manifest, ApplyPaletteOverhaulingRequest request) {
        if (request.selectedPalettes().size() > PaletteSlotAllocation.CAPACITY)
            throw new IllegalArgumentException("A glyph bank can publish at most 64 palettes");
        final ObjectNode outputNode = mutableObject(manifest, "output");
        final ObjectNode pipelineNode = mutableObject(outputNode, "pipeline");
        final boolean stable = manifest.path("schema_version").asInt() == 2;
        final var slots = stable ? PaletteSlotAllocation.read(manifest) : null;
        if (stable) slots.retire(request.retiredPaletteIds());
        else if (!request.retiredPaletteIds().isEmpty())
            throw new IllegalArgumentException("Retirement requires schema version 2");
        final ArrayNode palettesNode = pipelineNode.putArray("palettes");
        for (int paletteOrder = 0;
                paletteOrder < request.selectedPalettes().size();
                paletteOrder += 1) {
            final Map<String, Object> palette = request.selectedPalettes().get(paletteOrder);
            final List<Integer> rgba8888 = integerList(palette.get("rgba8888"));
            if (rgba8888.isEmpty()) {
                throw new IllegalArgumentException(
                        "Each selected palette must contain rgba8888 entries.");
            }
            final ObjectNode paletteNode = palettesNode.addObject();
            if (stable) {
                String id = slots.identity(palette);
                if (request.retiredPaletteIds().contains(id))
                    throw new IllegalArgumentException("Cannot publish a retired palette");
                paletteNode.put("palette_id", id);
                paletteNode.put("index", slots.allocate(id));
            } else {
                paletteNode.put("index", paletteIndex(palette, paletteOrder));
            }
            final ObjectNode payloadNode = paletteNode.putObject("palette");
            final ArrayNode rgbaNode = payloadNode.putArray("rgba8888");
            rgba8888.forEach(rgbaNode::add);
        }
        if (stable) {
            List<JsonNode> ordered = new ArrayList<>();
            palettesNode.forEach(ordered::add);
            ordered.sort(Comparator.comparingInt(row -> row.path("index").asInt()));
            palettesNode.removeAll().addAll(ordered);
            slots.write(manifest);
            PaletteSlotAllocation.read(manifest);
        }
    }

    private int paletteIndex(Map<String, Object> palette, int fallbackIndex) {
        final Object rawIndex = palette.get("index");
        if (rawIndex instanceof Number number && number.intValue() >= 0) {
            return number.intValue();
        }
        return fallbackIndex;
    }

    private List<Integer> integerList(Object value) {
        if (!(value instanceof Iterable<?> iterable)) {
            return List.of();
        }
        final List<Integer> numbers = new ArrayList<>();
        for (Object item : iterable) {
            if (!(item instanceof Number number)) {
                return List.of();
            }
            numbers.add(number.intValue());
        }
        return List.copyOf(numbers);
    }

    private String contractFingerprint(ObjectNode manifest) {
        final JsonNode outputNode = manifest.path("output");
        if (!(outputNode instanceof ObjectNode outputObject)) {
            return PackerContractFingerprint.metadataFingerprint(Map.of());
        }
        final JsonNode metadataNode = outputObject.path("metadata");
        if (!(metadataNode instanceof ObjectNode metadataObject)) {
            return PackerContractFingerprint.metadataFingerprint(Map.of());
        }
        final Map<String, String> metadata = new LinkedHashMap<>();
        metadataObject
                .fields()
                .forEachRemaining(entry -> {
                    if (entry.getKey() == null
                            || entry.getKey().isBlank()
                            || entry.getKey().equals("specialization")) {
                        return;
                    }
                    final JsonNode valueNode = entry.getValue();
                    if (valueNode == null || valueNode.isContainerNode()) {
                        return;
                    }
                    metadata.put(
                            entry.getKey().trim(), valueNode.isNull() ? "" : valueNode.asText(""));
                });
        return PackerContractFingerprint.metadataFingerprint(metadata);
    }

    private void clearManifestBankComposition(ObjectNode manifest) {
        manifest.remove("inputs");
        manifest.putArray("artifacts");
    }

    private boolean isTrustedRelativePath(String value) {
        final Path path = Path.of(value).normalize();
        return !path.isAbsolute() && !path.startsWith("..");
    }

    private ObjectNode mutableObject(ObjectNode parent, String fieldName) {
        final JsonNode current = parent.get(fieldName);
        if (current instanceof ObjectNode objectNode) {
            return objectNode;
        }
        final ObjectNode created = mapper.createObjectNode();
        parent.set(fieldName, created);
        return created;
    }
}
