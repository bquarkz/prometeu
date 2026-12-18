package p.studio.compiler.pbs;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import p.studio.api.project.RootModuleCatalog;

/** Publishes a directory version with PBS sources and a derived authoring resource index. */
public final class PbsProjectPackage {
    public static final String INDEX = "authoring-resources-v1.json";

    public record Entry(String module, String locale, String key, String format, String content) {}

    public record Index(int version, List<Entry> resources) {}

    private record Rooted(Path root, Path path) {}

    private PbsProjectPackage() {}

    public static void publish(Path project, Path destination) throws IOException {
        publish(project, destination, List.of(Path.of("src")));
    }

    public static void publish(Path project, Path destination, List<Path> sourceRoots)
            throws IOException {
        project = project.toAbsolutePath().normalize();
        var mapper = new ObjectMapper();
        var manifest = project.resolve("prometeu.json");
        var descriptor = mapper.readTree(manifest.toFile());
        var name = descriptor.path("name").asText("");
        if (name.isBlank())
            throw new IllegalArgumentException("Project name is required: " + manifest);
        var roots = new ArrayList<Path>();
        for (var input : sourceRoots) {
            var root =
                    (input.isAbsolute() ? input : project.resolve(input))
                            .toAbsolutePath()
                            .normalize();
            if (!root.startsWith(project)
                    || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                    || !root.toRealPath().startsWith(project.toRealPath()))
                throw new IllegalArgumentException("Invalid PBS source root: " + root);
            for (var other : roots)
                if (root.startsWith(other) || other.startsWith(root))
                    throw new IllegalArgumentException(
                            "Ambiguous source roots: " + root + " and " + other);
            roots.add(root);
        }
        if (roots.isEmpty()) throw new IllegalArgumentException("No PBS source roots");
        var entries = new ArrayList<Entry>();
        var seen = new HashMap<String, Path>();
        var files = new ArrayList<Rooted>();
        for (var root : roots)
            try (var walk = Files.walk(root)) {
                for (var path : walk.sorted().toList()) {
                    var relative = root.relativize(path);
                    if (root.equals(project)
                            && relative.getNameCount() > 0
                            && !relative.toString().isEmpty()
                            && Set.of("i18n", ".git", ".workspace", ".gradle", "build")
                                    .contains(relative.getName(0).toString())) continue;
                    files.add(new Rooted(root, path));
                }
            }
        var modules = new HashSet<Path>();
        var sourceFiles = new HashMap<Path, Path>();
        for (var file : files)
            if (Files.isRegularFile(file.path(), LinkOption.NOFOLLOW_LINKS)) {
                if (file.path().toString().endsWith(".pbs"))
                    modules.add(file.root().relativize(file.path().getParent()));
                if (file.path().toString().endsWith(".pbs")
                        || file.path().toString().endsWith(".barrel")) {
                    Path relative = file.root().relativize(file.path());
                    Path previous = sourceFiles.putIfAbsent(relative, file.path());
                    if (previous != null)
                        throw new IllegalArgumentException(
                                "Ambiguous source file " + previous + " and " + file.path());
                }
            }
        for (var rooted : files) {
            var sourceRoot = rooted.root();
            var directory = rooted.path();
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    || !directory.getFileName().toString().equals("i18n")) continue;
            var owner = directory.getParent();
            if (!modules.contains(sourceRoot.relativize(owner)))
                throw new IllegalArgumentException(
                        "No declaring PBS module for catalogue " + directory);
            String module =
                    "@"
                            + name
                            + ":"
                            + sourceRoot
                                    .relativize(owner)
                                    .toString()
                                    .replace(File.separatorChar, '/');
            try (var catalogs = Files.list(directory)) {
                for (var catalog :
                        catalogs.filter(p ->
                                        Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                                && p.toString().endsWith(".properties"))
                                .sorted()
                                .toList()) {
                    String filename = catalog.getFileName().toString();
                    String locale;
                    try {
                        locale =
                                new Locale.Builder()
                                        .setLanguageTag(
                                                filename.substring(0, filename.length() - 11)
                                                        .replace('_', '-'))
                                        .build()
                                        .toLanguageTag();
                    } catch (IllformedLocaleException failure) {
                        throw new IllegalArgumentException("Invalid locale: " + catalog, failure);
                    }
                    if (locale.equals("und"))
                        throw new IllegalArgumentException("Invalid locale: " + catalog);
                    var values =
                            new Properties() {
                                @Override
                                public synchronized Object put(Object key, Object value) {
                                    if (containsKey(key))
                                        throw new IllegalArgumentException(
                                                "Duplicate key " + key + " in " + catalog);
                                    return super.put(key, value);
                                }
                            };
                    try (var reader = Files.newBufferedReader(catalog, StandardCharsets.UTF_8)) {
                        values.load(reader);
                    }
                    for (String key : values.stringPropertyNames().stream().sorted().toList()) {
                        String identity = module + "\0" + locale + "\0" + key;
                        var previous = seen.putIfAbsent(identity, catalog);
                        if (previous != null)
                            throw new IllegalArgumentException(
                                    "Duplicate " + key + " in " + previous + " and " + catalog);
                        String value = values.getProperty(key);
                        String format = "text";
                        if (value.startsWith("@markdown:")) {
                            Path relative = Path.of(value.substring("@markdown:".length()));
                            Path document = directory.resolve(relative).normalize();
                            if (relative.isAbsolute()
                                    || !document.startsWith(directory)
                                    || !Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS))
                                throw new IllegalArgumentException(
                                        "Missing or invalid Markdown resource "
                                                + value
                                                + " in "
                                                + catalog);
                            if (!document.toRealPath().startsWith(directory.toRealPath()))
                                throw new IllegalArgumentException(
                                        "Markdown resource escapes catalogue " + document);
                            value = Files.readString(document, StandardCharsets.UTF_8);
                            format = "markdown";
                        }
                        entries.add(new Entry(module, locale, key, format, value));
                    }
                }
            }
            appendHelpers(directory, module, entries, seen);
        }
        if (roots.contains(project)) {
            String module = "@" + name + ":";
            appendHelpers(project.resolve("i18n"), module, entries, seen);
            var owned = RootModuleCatalog.ownedResources(project, module);
            for (var item : new TreeMap<>(owned).entrySet())
                for (var localized : new TreeMap<>(item.getValue()).entrySet()) {
                    String value = localized.getValue();
                    String format = "text";
                    if (value.startsWith("@markdown:")) {
                        var directory = project.resolve("i18n");
                        var relative = Path.of(value.substring("@markdown:".length()));
                        var document = directory.resolve(relative).normalize();
                        if (relative.isAbsolute()
                                || !document.startsWith(directory)
                                || !Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS)
                                || !document.toRealPath().startsWith(directory.toRealPath()))
                            throw new IllegalArgumentException(
                                    "Invalid Markdown resource " + value);
                        value = Files.readString(document, StandardCharsets.UTF_8);
                        format = "markdown";
                    }
                    entries.add(
                            new Entry(module, localized.getKey(), item.getKey(), format, value));
                }
        }
        PbsArenaBehaviours.validateProjectResources(project, roots);
        Files.createDirectory(destination);
        Files.copy(manifest, destination.resolve("prometeu.json"));
        for (var entry : new TreeMap<>(sourceFiles).entrySet()) {
            var target = destination.resolve("src").resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.copy(entry.getValue(), target);
        }
        mapper.writeValue(destination.resolve(INDEX).toFile(), new Index(1, List.copyOf(entries)));
    }

    private static void appendHelpers(
            Path directory, String module, List<Entry> entries, Map<String, Path> seen)
            throws IOException {
        var originals = directory.resolve("original");
        if (!Files.isDirectory(originals, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.list(originals)) {
            for (var file :
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".md"))
                            .sorted()
                            .toList()) {
                String name = file.getFileName().toString();
                String key = "helper." + name.substring(0, name.length() - 3);
                if (key.equals("helper."))
                    throw new IllegalArgumentException("Empty helper key in " + file);
                String identity = module + "\0und\0" + key;
                var previous = seen.putIfAbsent(identity, file);
                if (previous != null)
                    throw new IllegalArgumentException(
                            "Duplicate helper " + key + " in " + previous + " and " + file);
                entries.add(
                        new Entry(
                                module,
                                "und",
                                key,
                                "markdown",
                                Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
    }
}
