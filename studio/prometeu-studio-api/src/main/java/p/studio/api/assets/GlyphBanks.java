package p.studio.api.assets;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.assets.AssetNamespace;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;

/** Human project authoring. Commands publish one validated transaction. */
public interface GlyphBanks extends BankRemoval {
    int ATLAS_COLUMNS = 64;
    int ATLAS_ROWS = 128;
    int ATLAS_SLOTS = ATLAS_COLUMNS * ATLAS_ROWS;

    record Bank(
            AssetReference reference,
            String name,
            Path root,
            int tileSize,
            int used,
            int capacity,
            boolean included,
            boolean preload,
            AssetStudioGlyphSpecialization specialization,
            boolean registered) {
        public Bank(
                AssetReference reference,
                String name,
                Path root,
                int tileSize,
                int used,
                int capacity,
                boolean included) {
            this(
                    reference,
                    name,
                    root,
                    tileSize,
                    used,
                    capacity,
                    included,
                    false,
                    AssetStudioGlyphSpecialization.NONE,
                    true);
        }

        public Bank {
            specialization =
                    java.util.Objects.requireNonNullElse(
                            specialization, AssetStudioGlyphSpecialization.NONE);
        }

        public String address(Path assetsRoot) {
            return AssetNamespace.GLYPH_BANK.address(assetsRoot.relativize(root).toString());
        }

        @Override
        public String toString() {
            return name + " (" + used + " / " + capacity + ")";
        }
    }

    record Composition(AssetSummary summary, String tileSize, List<String> selectedFiles) {
        public Composition {
            selectedFiles = List.copyOf(selectedFiles);
        }

        public static Composition from(AssetDetailsSnapshot details) {
            var size =
                    details.metadataFields().stream()
                            .filter(field -> field.key().equals("tile_size"))
                            .map(AssetConfigurationField::value)
                            .findFirst()
                            .orElse("16x16");
            return new Composition(
                    details.summary(),
                    size,
                    details.bankComposition().selectedFiles().stream()
                            .map(AssetBankFile::path)
                            .toList());
        }
    }

    record Tile(int width, int height, int[] argb) {}

    /** A requested published member is absent; infrastructure failures use other exceptions. */
    final class PublishedResourceMissing extends IllegalArgumentException {
        public enum Route {
            TILE,
            PALETTE
        }

        private final Route route;

        public PublishedResourceMissing(Route route, String message) {
            super(message);
            this.route = route;
        }

        public Route route() {
            return route;
        }
    }

    record Point(int x, int y) {}

    Map<String, Tile> pixels(
            Bank bank,
            List<Entry> entries,
            java.util.concurrent.Executor writer,
            Runnable checkLoad);

    /** Pixels after the packer's glyph-index and published-palette mapping. */
    default Tile publishedPixels(Bank bank, String entryId, String paletteId) {
        throw new UnsupportedOperationException("Published glyph pixels are unavailable");
    }

    record Entry(String id, int index, String path, String sourceId, String cropId, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    record Palette(
            String id,
            String name,
            List<Long> colors,
            boolean original,
            boolean published,
            String scheme,
            List<String> artifacts) {
        public Palette {
            colors = List.copyOf(colors);
            artifacts = List.copyOf(artifacts);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    record PaletteInventory(List<Palette> palettes, int unlistedPublished) {
        public static final int CAPACITY = 64;

        public PaletteInventory {
            palettes = List.copyOf(palettes);
        }
    }

    record Usage(String entryId, String location) {
        @Override
        public String toString() {
            return location;
        }
    }

    record Details(String name, String description) {
        public Details {
            name = java.util.Objects.requireNonNull(name);
            description = java.util.Objects.requireNonNull(description);
        }
    }

    record Settings(
            AssetStudioGlyphSpecialization specialization,
            boolean preload,
            boolean included,
            boolean registered) {
        public Settings {
            specialization = java.util.Objects.requireNonNull(specialization);
        }

        public static Settings from(Bank bank) {
            return new Settings(
                    bank.specialization(), bank.preload(), bank.included(), bank.registered());
        }
    }

    List<Usage> consumers(AssetReference bank);

    List<Palette> palettes(AssetReference bank);

    default PaletteInventory paletteInventory(AssetReference bank) {
        return new PaletteInventory(palettes(bank), 0);
    }

    void savePalette(
            AssetReference bank, String id, String name, List<Long> colors, boolean published);

    default void savePalette(
            AssetReference bank,
            String id,
            String name,
            List<Long> colors,
            boolean published,
            String scheme) {
        savePalette(bank, id, name, colors, published);
    }

    default void deletePalette(AssetReference bank, Palette palette) {
        throw new UnsupportedOperationException("Palette removal is unavailable");
    }

    default void saveGroup(
            AssetReference bank,
            String group,
            List<String> expected,
            List<String> tiles,
            boolean remove) {
        throw new UnsupportedOperationException("Palette groups are unavailable");
    }

    /** Unmeasured destinations are provisional: publication verifies their exact pixel usage. */
    record Choices(
            List<Bank> destinations,
            List<Bank> uses,
            Set<String> usedCropIds,
            boolean canCreate,
            Set<AssetReference> unmeasuredDestinations) {
        public Choices(
                List<Bank> destinations,
                List<Bank> uses,
                Set<String> usedCropIds,
                boolean canCreate) {
            this(destinations, uses, usedCropIds, canCreate, Set.of());
        }

        public Choices {
            destinations = List.copyOf(destinations);
            uses = List.copyOf(uses);
            usedCropIds = Set.copyOf(usedCropIds);
            unmeasuredDestinations = Set.copyOf(unmeasuredDestinations);
        }
    }

    /** Explicit refresh observes external edits. The hierarchy may reuse the project catalog. */
    List<Bank> list();

    default List<Bank> hierarchy() {
        return list();
    }

    default BankIndex<Bank> openHierarchy(boolean refresh) {
        return BankIndex.of(refresh ? list() : hierarchy(), Bank::root);
    }

    default Choices choices(ImageLibrary.Source source, List<String> cropIds) {
        return new Choices(
                cropIds.isEmpty() ? List.of() : destinations(source.id(), cropIds),
                uses(source.id()),
                cropUses(source.id()).stream()
                        .flatMap(use -> use.cropIds().stream())
                        .collect(java.util.stream.Collectors.toSet()),
                !cropIds.isEmpty() && canCreate(source.id(), cropIds));
    }

    List<Bank> destinations(String sourceId, List<String> cropIds);

    List<Entry> entries(AssetReference bank);

    default Map<String, Integer> positions(AssetReference bank, List<Entry> entries) {
        var positions = new java.util.LinkedHashMap<String, Integer>();
        entries.forEach(entry -> positions.put(entry.id(), entry.index()));
        return Map.copyOf(positions);
    }

    default Map<String, Point> positionsPixels(AssetReference bank, List<Entry> entries) {
        throw new UnsupportedOperationException("Pixel atlas layout is unavailable");
    }

    default boolean saveAtlasPixels(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Point> expected,
            Map<String, Point> positions,
            java.util.function.Function<List<Usage>, Map<String, String>> replacements) {
        throw new UnsupportedOperationException("Pixel atlas composition is unavailable");
    }

    default void moveSlot(AssetReference bank, String entryId, int expectedSlot, int destination) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    default void savePositions(
            AssetReference bank, Map<String, Integer> expected, Map<String, Integer> positions) {
        throw new UnsupportedOperationException("Studio atlas layout is unavailable");
    }

    default void saveAtlas(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Integer> expected,
            Map<String, Integer> positions) {
        throw new UnsupportedOperationException("Atlas composition is unavailable");
    }

    /** Returns false if the user cancels the replacement choices. */
    default boolean saveAtlas(
            AssetReference bank,
            List<String> paths,
            Map<String, String> copies,
            Map<String, Integer> expected,
            Map<String, Integer> positions,
            java.util.function.Function<List<Usage>, Map<String, String>> replacements) {
        saveAtlas(bank, paths, copies, expected, positions);
        return true;
    }

    default Details details(AssetReference bank) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default void saveDetails(AssetReference bank, Details expected, Details details) {
        throw new UnsupportedOperationException("Asset details are unavailable");
    }

    default void saveProperties(
            AssetReference bank,
            Details expected,
            Details details,
            Settings expectedSettings,
            Settings settings) {
        throw new UnsupportedOperationException("Asset properties are unavailable");
    }

    default Bank createEmpty(String address, int tileSize) {
        throw new UnsupportedOperationException("Bank creation is unavailable");
    }

    default Bank createEmpty(
            String address,
            int tileSize,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        throw new UnsupportedOperationException("Bank creation is unavailable");
    }

    default boolean locked(AssetReference bank) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    default void setLocked(AssetReference bank, boolean locked) {
        throw new UnsupportedOperationException("Bank lock is unavailable");
    }

    record CropUse(String bankAddress, java.util.Set<String> cropIds) {
        public CropUse {
            cropIds = java.util.Set.copyOf(cropIds);
        }
    }

    final class CropInUse extends IllegalStateException {
        private final String bankAddress;

        public CropInUse(String bankAddress) {
            super("A crop is still used by " + bankAddress);
            this.bankAddress = bankAddress;
        }

        public String bankAddress() {
            return bankAddress;
        }
    }

    List<CropUse> cropUses(String sourceId);

    List<Bank> uses(String sourceId);

    void append(AssetReference bank, String sourceId, List<String> cropIds);

    boolean canCreate(String sourceId, List<String> cropIds);

    Bank create(String name, String sourceId, List<String> cropIds);

    default Bank create(
            String name,
            String sourceId,
            List<String> cropIds,
            p.studio.api.assets.metadata.AssetStudioGlyphSpecialization specialization) {
        throw new UnsupportedOperationException("Bank creation is unavailable");
    }

    void reorder(AssetReference bank, List<String> paths);

    void include(AssetReference bank, boolean included);

    void reimport(String sourceId);

    void confirmImport(ImageLibrary.Source imported);

    default void editImport(ImageLibrary.Source expected, ImageLibrary.Source draft) {
        confirmImport(draft);
    }

    void move(AssetReference bank, String destination);
}
