package p.studio.core.appearance;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import p.studio.api.appearance.AppearanceLibrary;

/** Local, independent appearance resources. Import does not activate a resource. */
public final class FileAppearanceLibrary implements AppearanceLibrary {
    private static final long MAX_PACKAGE_BYTES = 16L * 1024 * 1024;
    private static final int MAX_FILES = 2048;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");
    private final Path root;

    public FileAppearanceLibrary(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public static FileAppearanceLibrary userLibrary() {
        return new FileAppearanceLibrary(
                Path.of(System.getProperty("user.home"), ".prometeu-studio", "appearance"));
    }

    public List<Resource> installed(Kind kind) throws IOException {
        Path directory = root.resolve(kind.name().toLowerCase(Locale.ROOT));
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        List<Resource> result = new ArrayList<>();
        try (var entries = Files.list(directory)) {
            for (Path child :
                    entries.sorted(Comparator.comparing(p -> p.getFileName().toString()))
                            .toList()) {
                if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    Resource resource = readManifest(child);
                    resource = withContents(resource);
                    if (resource.kind() == kind
                            && child.getFileName().toString().equals(resource.id()))
                        result.add(resource);
                } catch (IOException | IllegalArgumentException ignored) {
                    // A broken package must not prevent other resources from loading.
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * Installs a zip containing appearance.properties and its files; existing IDs are never
     * replaced.
     */
    public Resource importArchive(Path archive) throws IOException {
        return importArchive(archive, null);
    }

    public Resource importArchive(Path archive, Kind expectedKind) throws IOException {
        Files.createDirectories(root);
        Path staging = Files.createTempDirectory(root, ".appearance-import-");
        try {
            long total = 0;
            int files = 0;
            try (InputStream input = Files.newInputStream(archive);
                    var zip = new ZipInputStream(input)) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    String name = entry.getName();
                    if (name.isBlank() || name.contains("\\") || name.startsWith("/"))
                        throw new IOException("Invalid package path");
                    Path relative = Path.of(name).normalize();
                    if (relative.isAbsolute()
                            || relative.startsWith("..")
                            || relative.toString().isBlank())
                        throw new IOException("Invalid package path");
                    Path target = staging.resolve(relative).normalize();
                    if (!target.startsWith(staging)) throw new IOException("Invalid package path");
                    if (entry.isDirectory()) {
                        Files.createDirectories(target);
                        continue;
                    }
                    if (++files > MAX_FILES) throw new IOException("Too many package files");
                    Files.createDirectories(target.getParent());
                    try (var out =
                            Files.newOutputStream(
                                    target, java.nio.file.StandardOpenOption.CREATE_NEW)) {
                        byte[] buffer = new byte[8192];
                        for (int count; (count = zip.read(buffer)) != -1; ) {
                            total += count;
                            if (total > MAX_PACKAGE_BYTES)
                                throw new IOException("Package is too large");
                            out.write(buffer, 0, count);
                        }
                    }
                }
            }
            Resource metadata = readManifest(staging);
            if (expectedKind != null && metadata.kind() != expectedKind)
                throw new IOException("Package has the wrong appearance kind");
            metadata = withContents(metadata);
            Path kindDir = root.resolve(metadata.kind().name().toLowerCase(Locale.ROOT));
            Files.createDirectories(kindDir);
            Path target = kindDir.resolve(metadata.id());
            Files.move(staging, target);
            return withContents(readManifest(target));
        } finally {
            if (Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                try (var paths = Files.walk(staging)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
                        Files.deleteIfExists(path);
                }
            }
        }
    }

    private static Resource readManifest(Path directory) throws IOException {
        var values = new Properties();
        try (var input = Files.newInputStream(directory.resolve("appearance.properties"))) {
            values.load(input);
        }
        String id = values.getProperty("id", "").strip();
        String name = values.getProperty("name", "").strip();
        String version = values.getProperty("version", "").strip();
        if (!ID.matcher(id).matches() || name.isEmpty() || version.isEmpty())
            throw new IOException("Invalid appearance metadata");
        Kind kind;
        try {
            kind = Kind.valueOf(values.getProperty("kind", "").strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid appearance kind", ex);
        }
        if (kind == Kind.THEME) {
            String tone = values.getProperty("tone", "dark");
            if (!tone.equals("dark") && !tone.equals("light"))
                throw new IOException("Invalid theme tone");
        }
        return new Resource(
                kind,
                id,
                name,
                version,
                directory,
                values.getProperty("tone", "dark"),
                null,
                null,
                null,
                java.util.Map.of());
    }

    private static Resource withContents(Resource resource) throws IOException {
        Path dir = resource.directory();
        if (!Files.isRegularFile(dir.resolve("LICENSE.txt"), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Package license is missing");
        String fontUri = null, themeUri = null;
        byte[] fontBytes = null;
        java.util.Map<String, String> icons = java.util.Map.of();
        switch (resource.kind()) {
            case THEME -> {
                Path file = dir.resolve("theme.css");
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Theme stylesheet is missing");
                themeUri = file.toUri().toString();
            }
            case FONT -> {
                java.util.List<Path> fonts;
                try (var files = Files.walk(dir)) {
                    fonts =
                            files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                                    .filter(p ->
                                            p.getFileName()
                                                            .toString()
                                                            .toLowerCase(Locale.ROOT)
                                                            .endsWith(".ttf")
                                                    || p.getFileName()
                                                            .toString()
                                                            .toLowerCase(Locale.ROOT)
                                                            .endsWith(".otf"))
                                    .toList();
                }
                if (fonts.size() != 1)
                    throw new IOException("Package must contain exactly one font");
                try (var input = Files.newInputStream(fonts.getFirst())) {
                    java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, input);
                } catch (java.awt.FontFormatException ex) {
                    throw new IOException("Invalid font", ex);
                }
                fontUri = fonts.getFirst().toUri().toString();
                fontBytes = Files.readAllBytes(fonts.getFirst());
            }
            case ICONS -> icons = IconPaths.read(dir);
        }
        return new Resource(
                resource.kind(),
                resource.id(),
                resource.name(),
                resource.version(),
                dir,
                resource.tone(),
                fontUri,
                fontBytes,
                themeUri,
                icons);
    }
}
