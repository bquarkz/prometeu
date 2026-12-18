package p.studio.core.assets;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import p.studio.api.assets.ImageCropLayout;
import p.studio.api.assets.ImageLibrary;
import p.studio.api.automation.ProjectAccess;

/** Library metadata is separate from asset.json and the Packer registry. */
public final class FileImageLibrary implements ImageLibrary {
    private final Path root, metadata;
    private final ProjectAccess access;
    private final ObjectMapper json = new ObjectMapper();

    public FileImageLibrary(Path project, ProjectAccess access) {
        this.root = canonical(project).resolve("assets");
        this.metadata = root.resolve(".library");
        this.access = Objects.requireNonNull(access);
    }

    private static Path canonical(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException missing) {
            var absolute = path.toAbsolutePath().normalize();
            return absolute.getParent() == null
                    ? absolute
                    : canonical(absolute.getParent()).resolve(absolute.getFileName());
        }
    }

    @FunctionalInterface
    private interface RecordReader<T> {
        T read(Path file) throws IOException;
    }

    @Override
    public synchronized List<Source> list() {
        return readRecords(this::readSource);
    }

    @Override
    public synchronized List<Entry> entries() {
        return readRecords(this::readEntry);
    }

    @Override
    public EntryIndex openEntryIndex() {
        List<String> ids;
        try (var lease = access.enterManual(root)) {
            if (!Files.exists(contained(metadata)))
                return new EntryIndex(List.of(), ignored -> List.of());
            try (var paths = Files.list(metadata)) {
                ids =
                        paths.map(path -> path.getFileName().toString())
                                .filter(name -> name.endsWith(".json"))
                                .map(name -> name.substring(0, name.length() - 5))
                                .sorted()
                                .toList();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return new EntryIndex(
                ids,
                page -> {
                    try (var lease = access.enterManual(root)) {
                        var entries = new ArrayList<Entry>(page.size());
                        for (String id : page) {
                            UUID.fromString(id);
                            entries.add(readEntry(metadata.resolve(id + ".json")));
                        }
                        return List.copyOf(entries);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                });
    }

    private <T> List<T> readRecords(RecordReader<T> reader) {
        try (var lease = access.enterManual(root)) {
            if (!Files.exists(contained(metadata))) return List.of();
            try (var files = Files.list(metadata)) {
                var result = new ArrayList<T>();
                for (var file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList())
                    result.add(reader.read(file));
                return List.copyOf(result);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Entry readEntry(Path file) throws IOException {
        return readHeader(file, false).source();
    }

    private CropIndex readHeader(Path file, boolean includeCrops) throws IOException {
        // Studio writes the bitmap last. Hand-edited records can have fields in any order.
        try (var parser = json.createParser(contained(file).toFile())) {
            if (parser.nextToken() != JsonToken.START_OBJECT)
                throw new IOException("Invalid image record: " + file);
            String id = null, path = null, displayName = null;
            boolean pathSeen = false;
            Map<String, Crop> crops = includeCrops ? null : Map.of();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.currentName();
                var token = parser.nextToken();
                if (field.equals("id") && token == JsonToken.VALUE_STRING) id = parser.getText();
                else if (field.equals("path")) {
                    pathSeen = true;
                    if (token == JsonToken.VALUE_STRING) path = parser.getText();
                    else parser.skipChildren();
                } else if (field.equals("displayName") && token == JsonToken.VALUE_STRING)
                    displayName = parser.getText();
                else if (includeCrops && field.equals("crops") && token == JsonToken.START_ARRAY) {
                    crops = new HashMap<>();
                    for (var crop : json.readValue(parser, Crop[].class)) {
                        UUID.fromString(crop.id());
                        if (crops.putIfAbsent(crop.id(), crop) != null)
                            throw new IllegalArgumentException("Repeated crop ID: " + crop.id());
                    }
                } else parser.skipChildren();
                if (id != null
                        && crops != null
                        && pathSeen
                        && (path != null || displayName != null)) {
                    checkIdentity(file, id);
                    if (path != null) validatePath(path);
                    return new CropIndex(new Entry(id, path, displayName), crops);
                }
            }
            if (id == null
                    || crops == null
                    || (path == null && (displayName == null || displayName.isBlank())))
                throw new IOException("Incomplete image metadata: " + file);
            checkIdentity(file, id);
            if (path != null) validatePath(path);
            return new CropIndex(new Entry(id, path, displayName), crops);
        }
    }

    private void checkIdentity(Path file, String id) {
        UUID.fromString(id);
        if (!file.getFileName().toString().equals(id + ".json"))
            throw new IllegalArgumentException(
                    "Image source ID differs from filename: " + file.getFileName());
    }

    @Override
    public synchronized Source get(String id) {
        return readById(id, this::readSource);
    }

    @Override
    public synchronized String bitmapRevision(String id) {
        return ImageDraftStore.bitmapRevision(get(id).bitmap());
    }

    @Override
    public synchronized CropIndex cropIndex(String id) {
        return readById(id, file -> readHeader(file, true));
    }

    private <T> T readById(String id, RecordReader<T> reader) {
        try (var lease = access.enterManual(root)) {
            UUID.fromString(id);
            return reader.read(metadata.resolve(id + ".json"));
        } catch (NoSuchFileException | FileNotFoundException missing) {
            throw new NoSuchElementException("Missing image source " + id, missing);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private Source readSource(Path file) throws IOException {
        contained(file);
        var source = json.readValue(file.toFile(), Source.class);
        checkIdentity(file, source.id());
        if (source.bitmap() == null) {
            if (source.generated() || source.path() == null)
                throw new IllegalArgumentException("Image pixels required");
            var image = png(contained(root.resolve(source.path())));
            var palette = new LinkedHashMap<Integer, Integer>();
            var rows = new ArrayList<List<Integer>>();
            for (int y = 0; y < image.getHeight(); y++) {
                var row = new ArrayList<Integer>();
                for (int x = 0; x < image.getWidth(); x++) {
                    int color = image.getRGB(x, y);
                    palette.putIfAbsent(color, palette.size());
                    row.add(palette.get(color));
                }
                rows.add(row);
            }
            source =
                    new Source(
                            source.id(),
                            "assets/" + source.path(),
                            source.width(),
                            source.height(),
                            source.tileSize(),
                            source.crops(),
                            new Recipe("png", 1, "grid", source.tileSize(), source.tileSize()),
                            new Bitmap(
                                    1,
                                    image.getWidth(),
                                    image.getHeight(),
                                    palette.keySet().stream()
                                            .map(c ->
                                                    String.format(
                                                            java.util.Locale.ROOT,
                                                            "%08X",
                                                            (c << 8) | ((c >>> 24) & 255)))
                                            .toList(),
                                    rows));
            save(source);
        }
        validate(source);
        return source;
    }

    @Override
    public synchronized Source preview(
            Path origin, String existingId, Recipe recipe, List<Crop> crops) {
        try (var lease = access.enterManual(root)) {
            var image = png(origin);
            var palette = new LinkedHashMap<Integer, Integer>();
            var rows = new ArrayList<List<Integer>>();
            for (int y = 0; y < image.getHeight(); y++) {
                var row = new ArrayList<Integer>();
                for (int x = 0; x < image.getWidth(); x++) {
                    int color = image.getRGB(x, y);
                    palette.putIfAbsent(color, palette.size());
                    row.add(palette.get(color));
                }
                rows.add(row);
            }
            var colors =
                    palette.keySet().stream()
                            .map(c ->
                                    String.format(
                                            java.util.Locale.ROOT,
                                            "%08X",
                                            (c << 8) | ((c >>> 24) & 255)))
                            .toList();
            var bitmap = new Bitmap(1, image.getWidth(), image.getHeight(), colors, rows);
            var absolute = canonical(origin);
            var project = root.getParent();
            String path =
                    absolute.startsWith(project)
                            ? project.relativize(absolute).toString().replace('\\', '/')
                            : "external/" + absolute.getFileName().toString();
            // External paths remain in a pending in-memory binding until confirmation.
            String id = existingId == null ? UUID.randomUUID().toString() : existingId;
            var next =
                    new Source(
                            id,
                            path,
                            image.getWidth(),
                            image.getHeight(),
                            recipe.cellWidth(),
                            crops,
                            recipe,
                            bitmap);
            validate(next);
            pendingOrigins.put(id, absolute);
            return next;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private final Map<String, Path> pendingOrigins = new HashMap<>();

    @Override
    public synchronized Source confirm(Source next) {
        try (var lease = access.enterManual(root)) {
            validate(next);
            ImageCropLayout.validateImport(next);
            if (next.bitmap() == null)
                throw new IllegalArgumentException("Confirmed pixels required");
            var pending = pendingOrigins.get(next.id());
            if (pending != null) writeOrigin(next.id(), pending);
            save(next);
            pendingOrigins.remove(next.id());
            return next;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public synchronized Path origin(String id) {
        try (var lease = access.enterManual(root)) {
            return resolveOrigin(get(id));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public synchronized Path origin(Source source) {
        try (var lease = access.enterManual(root)) {
            return resolveOrigin(source);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public Optional<Path> readableOrigin(Source source) {
        try {
            return Optional.of(origin(source)).filter(Files::isReadable);
        } catch (IllegalStateException unavailable) {
            return Optional.empty();
        }
    }

    private Path resolveOrigin(Source source) throws IOException {
        UUID.fromString(source.id());
        if (source.generated())
            throw new IllegalStateException("Generated images have no source file");
        validatePath(source.path());
        var binding = contained(metadata.resolve("local").resolve(source.id() + ".origin"));
        if (Files.exists(binding)) return Path.of(Files.readString(binding));
        if (source.path().startsWith("external/"))
            throw new IllegalStateException("Original unavailable; locate the source file");
        return root.getParent().resolve(source.path()).normalize();
    }

    private void writeOrigin(String id, Path origin) throws IOException {
        var local = contained(metadata.resolve("local"));
        Files.createDirectories(local);
        Files.writeString(local.resolve(".gitignore"), "*\n");
        boolean internal = origin.startsWith(root.getParent());
        // Relative locations travel with the project; absolute external locations stay ignored.
        if (!internal)
            Files.writeString(contained(local.resolve(id + ".origin")), origin.toString());
        else Files.deleteIfExists(contained(local.resolve(id + ".origin")));
    }

    @Override
    public synchronized void relocate(String id, Path origin) {
        try (var lease = access.enterManual(root)) {
            var old = get(id);
            if (old.generated())
                throw new IllegalStateException("Generated images have no source file");
            var absolute = canonical(origin);
            png(absolute);
            String path =
                    absolute.startsWith(root.getParent())
                            ? root.getParent().relativize(absolute).toString().replace('\\', '/')
                            : "external/" + absolute.getFileName().toString();
            writeOrigin(id, absolute);
            save(
                    new Source(
                            id,
                            path,
                            old.width(),
                            old.height(),
                            old.tileSize(),
                            old.crops(),
                            old.recipe(),
                            old.bitmap()));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public synchronized Source importPng(Path source, int tileSize) {
        try (var lease = access.enterManual(root)) {
            if (list().stream()
                    .filter(s -> !s.generated())
                    .anyMatch(s -> origin(s).equals(canonical(source))))
                throw new IllegalArgumentException("Image is already in the library");
            return confirm(
                    preview(
                            source,
                            null,
                            new Recipe("png", 1, "grid", tileSize, tileSize),
                            List.of()));
        }
    }

    @Override
    public synchronized Source saveCrops(String id, List<Crop> crops) {
        var old = get(id);
        var stable =
                crops.stream()
                        .map(c ->
                                old.crops().stream()
                                        .filter(o ->
                                                o.column() == c.column()
                                                        && o.row() == c.row()
                                                        && o.width() == c.width()
                                                        && o.height() == c.height())
                                        .findFirst()
                                        .orElse(c))
                        .toList();
        return confirm(
                new Source(
                        id,
                        old.path(),
                        old.width(),
                        old.height(),
                        old.tileSize(),
                        stable,
                        old.recipe(),
                        old.bitmap(),
                        old.displayName(),
                        old.provenance(),
                        old.sequence()));
    }

    @Override
    public synchronized Source reimport(String id) {
        var old = get(id);
        var next = preview(origin(old), id, old.recipe(), old.crops());
        if (next.width() != old.width() || next.height() != old.height())
            throw new IllegalArgumentException("Image dimensions changed; crop review is required");
        return confirm(next);
    }

    private void save(Source source) throws IOException {
        validate(source);
        contained(metadata);
        Files.createDirectories(metadata);
        var target = contained(metadata.resolve(source.id() + ".json"));
        var temporary = Files.createTempFile(metadata, "image-", ".tmp");
        try {
            // Header fields precede potentially large bitmap and sequence payloads so
            // catalog and bank-label reads need not traverse image pixels.
            try (var writer =
                    json.getFactory()
                            .createGenerator(
                                    temporary.toFile(),
                                    com.fasterxml.jackson.core.JsonEncoding.UTF8)) {
                writer.setCodec(json);
                writer.useDefaultPrettyPrinter();
                writer.writeStartObject();
                writer.writeStringField("id", source.id());
                if (source.displayName() != null)
                    writer.writeStringField("displayName", source.displayName());
                if (source.path() != null) writer.writeStringField("path", source.path());
                else writer.writeNullField("path");
                writer.writeObjectField("crops", source.crops());
                writer.writeNumberField("width", source.width());
                writer.writeNumberField("height", source.height());
                writer.writeNumberField("tileSize", source.tileSize());
                writer.writeObjectField("recipe", source.recipe());
                writer.writeObjectField("provenance", source.provenance());
                writer.writeObjectField("sequence", source.sequence());
                writer.writeObjectField("bitmap", source.bitmap());
                writer.writeEndObject();
            }
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void validatePath(String path) {
        if (path.isBlank()
                || Path.of(path).isAbsolute()
                || !root.getParent().resolve(path).normalize().startsWith(root.getParent()))
            throw new IllegalArgumentException("Relative source path required");
    }

    private void validate(Source s) throws IOException {
        UUID.fromString(s.id());
        if (s.generated()) {
            if (s.path() != null
                    || s.displayName() == null
                    || s.displayName().isBlank()
                    || s.bitmap() == null
                    || s.provenance().producer() == null
                    || s.provenance().producer().isBlank()
                    || s.provenance().version() == null
                    || s.provenance().version().isBlank()
                    || (s.provenance().sourceId() == null)
                            != (s.provenance().sourceRevision() == null))
                throw new IllegalArgumentException("Invalid generated image provenance");
            if (s.provenance().sourceId() != null) UUID.fromString(s.provenance().sourceId());
        } else validatePath(s.path());
        if (s.sequence() != null) {
            if (!s.generated())
                throw new IllegalArgumentException("Only generated images may carry a sequence");
            var composition = s.sequence().composition();
            var frames = ImageCompositionRenderer.render(composition);
            if (composition.width() != s.width()
                    || composition.height() != s.height()
                    || !frames.equals(s.sequence().frames())
                    || !frames.getFirst().equals(s.bitmap()))
                throw new IllegalArgumentException(
                        "Sequence frames do not match the confirmed composition");
        }
        if (s.width() <= 0
                || s.height() <= 0
                || s.tileSize() <= 0
                || (long) s.width() * s.height() > 16_777_216)
            throw new IllegalArgumentException("Invalid image dimensions (maximum 16M pixels)");
        if (s.recipe() != null
                && (!s.recipe().importer().equals("png")
                        || s.recipe().version() != 1
                        || !List.of("grid", "free").contains(s.recipe().mode())
                        || s.recipe().cellWidth() <= 0
                        || s.recipe().cellHeight() <= 0))
            throw new IllegalArgumentException("Unsupported import recipe");
        if (s.recipe() != null
                && s.recipe().mode().equals("grid")
                && (s.width() % s.recipe().cellWidth() != 0
                        || s.height() % s.recipe().cellHeight() != 0))
            throw new IllegalArgumentException("Cell dimensions must divide image");
        if (s.bitmap() != null) {
            var b = s.bitmap();
            if (b.schemaVersion() != 1
                    || b.width() != s.width()
                    || b.height() != s.height()
                    || b.rgba8888().isEmpty()
                    || b.rows().size() != b.height())
                throw new IllegalArgumentException("Invalid bitmap");
            for (String color : b.rgba8888())
                if (!color.matches("[0-9A-F]{8}"))
                    throw new IllegalArgumentException("Invalid RGBA color");
            for (var row : b.rows())
                if (row.size() != b.width()
                        || row.stream()
                                .anyMatch(i -> i == null || i < 0 || i >= b.rgba8888().size()))
                    throw new IllegalArgumentException("Invalid pixel row");
        }
        var ids = new HashSet<String>();
        var cells = new HashSet<String>();
        for (var crop : s.crops()) {
            UUID.fromString(crop.id());
            if (!ids.add(crop.id())
                    || !cells.add(crop.column() + ":" + crop.row())
                    || crop.column() < 0
                    || crop.row() < 0
                    || crop.width() < 0
                    || crop.height() < 0
                    || (crop.width() == 0) != (crop.height() == 0)
                    || crop.x(s.tileSize()) > s.width() - crop.w(s.tileSize())
                    || crop.y(s.tileSize()) > s.height() - crop.h(s.tileSize()))
                throw new IllegalArgumentException("Invalid or repeated crop");
        }
    }

    private Path contained(Path path) throws IOException {
        path = path.toAbsolutePath().normalize();
        if (!path.startsWith(root)) throw new IllegalArgumentException("Path outside assets");
        for (Path p = path; p != null && p.startsWith(root); p = p.getParent())
            if (Files.isSymbolicLink(p))
                throw new IllegalArgumentException("Linked asset paths are not supported");
        return path;
    }

    private static BufferedImage png(Path path) throws IOException {
        return png(Files.readAllBytes(path));
    }

    private static BufferedImage png(byte[] bytes) throws IOException {
        if (bytes.length < 8
                || !Arrays.equals(
                        Arrays.copyOf(bytes, 8),
                        new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10}))
            throw new IllegalArgumentException("PNG image required");
        try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Unreadable PNG");
            var reader = readers.next();
            try {
                reader.setInput(input);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 16_777_216)
                    throw new IllegalArgumentException("Image exceeds 16M pixels");
            } finally {
                reader.dispose();
            }
        }
        var image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) throw new IllegalArgumentException("Unreadable PNG");
        return image;
    }
}
