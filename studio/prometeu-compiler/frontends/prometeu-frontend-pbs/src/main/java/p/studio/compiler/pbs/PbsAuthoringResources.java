package p.studio.compiler.pbs;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import p.studio.api.localization.ModuleResources;
import p.studio.compiler.services.FrontendAuthoringResources;

/** PBS source and published resources exposed through the language-neutral lookup. */
public final class PbsAuthoringResources implements FrontendAuthoringResources {
    private final Path project;
    private final List<Path> producers;
    private final int stdlib;
    private final java.util.Map<Path, List<Path>> sourceRoots;

    public PbsAuthoringResources(Path project, List<Path> dependencies, int stdlib) {
        this(project, dependencies, stdlib, java.util.Map.of());
    }

    public PbsAuthoringResources(
            Path project,
            List<Path> dependencies,
            int stdlib,
            java.util.Map<Path, List<Path>> sourceRoots) {
        this.project = project.toAbsolutePath().normalize();
        var roots = new ArrayList<Path>();
        roots.add(this.project);
        roots.addAll(dependencies);
        this.producers = List.copyOf(roots);
        this.stdlib = stdlib;
        this.sourceRoots = java.util.Map.copyOf(sourceRoots);
    }

    @Override
    public String resolve(ModuleResources.ResourceId resource, Locale locale, String original) {
        return ModuleResources.resolve(
                resource, locale, this::producer, this::supplement, original);
    }

    @Override
    public List<ModuleResources.Helper> helpers() {
        var result = new java.util.TreeMap<String, ModuleResources.Helper>();
        try {
            for (var owner : producers) {
                String name =
                        new ObjectMapper()
                                .readTree(owner.resolve("prometeu.json").toFile())
                                .path("name")
                                .asText();
                var index = owner.resolve(PbsProjectPackage.INDEX);
                if (Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)) {
                    var document =
                            new ObjectMapper()
                                    .readValue(index.toFile(), PbsProjectPackage.Index.class);
                    if (document.version() != 1 || document.resources() == null)
                        throw new IllegalArgumentException("Invalid index " + index);
                    for (var item : document.resources())
                        if ("und".equals(item.locale())
                                && "markdown".equals(item.format())
                                && item.key().startsWith("helper."))
                            addHelper(result, item.module(), item.key(), item.content());
                    continue;
                }
                var roots =
                        sourceRoots.entrySet().stream()
                                .filter(entry ->
                                        entry.getKey()
                                                .toAbsolutePath()
                                                .normalize()
                                                .equals(owner.toAbsolutePath().normalize()))
                                .map(java.util.Map.Entry::getValue)
                                .findFirst()
                                .orElseGet(() -> List.of(owner.resolve("src")));
                var modulePaths = new java.util.HashSet<String>();
                for (var root : roots)
                    if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                        try (var files = Files.walk(root)) {
                            for (var file :
                                    files.filter(p ->
                                                    helperDirectoryAdmitted(owner, root, p)
                                                            && Files.isRegularFile(
                                                                    p, LinkOption.NOFOLLOW_LINKS)
                                                            && p.toString().endsWith(".pbs"))
                                            .toList())
                                modulePaths.add(
                                        root.relativize(file.getParent())
                                                .toString()
                                                .replace(java.io.File.separatorChar, '/'));
                        }
                    }
                for (var root : roots) {
                    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) continue;
                    try (var walk = Files.walk(root)) {
                        for (var directory :
                                walk.filter(p ->
                                                helperDirectoryAdmitted(owner, root, p)
                                                        && Files.isDirectory(
                                                                p, LinkOption.NOFOLLOW_LINKS)
                                                        && p.getFileName()
                                                                .toString()
                                                                .equals("i18n"))
                                        .sorted()
                                        .toList()) {
                            var originals = directory.resolve("original");
                            if (!Files.isDirectory(originals, LinkOption.NOFOLLOW_LINKS)) continue;
                            String modulePath =
                                    root.relativize(directory.getParent())
                                            .toString()
                                            .replace(java.io.File.separatorChar, '/');
                            if (!modulePaths.contains(modulePath))
                                throw new IllegalArgumentException(
                                        "No declaring PBS module for helper directory "
                                                + originals);
                            try (var files = Files.list(originals)) {
                                for (var file :
                                        files.filter(p ->
                                                        Files.isRegularFile(
                                                                        p,
                                                                        LinkOption.NOFOLLOW_LINKS)
                                                                && p.toString().endsWith(".md"))
                                                .sorted()
                                                .toList()) {
                                    String filename = file.getFileName().toString();
                                    addHelper(
                                            result,
                                            "@" + name + ":" + modulePath,
                                            "helper."
                                                    + filename.substring(0, filename.length() - 3),
                                            Files.readString(file, StandardCharsets.UTF_8));
                                }
                            }
                        }
                    }
                }
            }
            var environment =
                    new p.studio.compiler.pbs.stdlib.ResourceStdlibEnvironmentResolver()
                            .resolve(stdlib, p.studio.AppMode.Game);
            for (var module : environment.modules()) {
                String path = String.join("/", module.pathSegments());
                String base =
                        "/game/stdlib/"
                                + stdlib
                                + "/"
                                + module.project()
                                + "/"
                                + (path.isEmpty() ? "" : path + "/")
                                + "i18n/original/";
                for (var entry : bundledOriginals(base).entrySet())
                    addHelper(
                            result,
                            "@" + module.project() + ":" + path,
                            "helper." + entry.getKey(),
                            entry.getValue());
            }
            return List.copyOf(result.values());
        } catch (IOException failure) {
            throw new UncheckedIOException("Listing PBS helpers", failure);
        }
    }

    private static boolean helperDirectoryAdmitted(Path owner, Path root, Path path) {
        if (!root.toAbsolutePath().normalize().equals(owner.toAbsolutePath().normalize()))
            return true;
        var relative = root.relativize(path);
        if (relative.toString().isEmpty()) return true;
        String first = relative.getName(0).toString();
        if (first.equals("i18n")) return relative.getNameCount() == 1;
        return !java.util.Set.of(".git", ".workspace", ".gradle", "build").contains(first);
    }

    private static void addHelper(
            java.util.Map<String, ModuleResources.Helper> result,
            String module,
            String key,
            String original) {
        var id = new ModuleResources.ResourceId(module, key, ModuleResources.Format.MARKDOWN);
        if (result.putIfAbsent(module + "\0" + key, new ModuleResources.Helper(id, original))
                != null)
            throw new IllegalArgumentException("Duplicate helper " + module + " / " + key);
    }

    private java.util.Map<String, String> bundledOriginals(String base) throws IOException {
        var url = getClass().getResource(base);
        if (url == null) return java.util.Map.of();
        var names = new java.util.TreeSet<String>();
        if (url.getProtocol().equals("file")) {
            try {
                try (var files = Files.list(Path.of(url.toURI()))) {
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.toString().endsWith(".md"))
                            .forEach(p -> names.add(p.getFileName().toString()));
                }
            } catch (java.net.URISyntaxException failure) {
                throw new IOException("Invalid bundled helper path", failure);
            }
        } else if (url.getProtocol().equals("jar")) {
            var connection = (java.net.JarURLConnection) url.openConnection();
            connection.setUseCaches(false);
            try (var jar = connection.getJarFile()) {
                String prefix = connection.getEntryName();
                if (!prefix.endsWith("/")) prefix += "/";
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.startsWith(prefix)
                            && name.endsWith(".md")
                            && !name.substring(prefix.length()).contains("/"))
                        names.add(name.substring(prefix.length()));
                }
            }
        }
        var result = new java.util.TreeMap<String, String>();
        for (String name : names)
            try (var input = getClass().getResourceAsStream(base + name)) {
                if (input == null) throw new IOException("Missing bundled helper " + base + name);
                result.put(
                        name.substring(0, name.length() - 3),
                        new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        return result;
    }

    private String producer(ModuleResources.ResourceId resource, String locale) {
        var parts = module(resource.module());
        if (parts[0].equals("core") || parts[0].equals("sdk"))
            return bundled(parts, resource, locale);
        Path match = null;
        try {
            for (var root : producers) {
                var name =
                        new ObjectMapper()
                                .readTree(root.resolve("prometeu.json").toFile())
                                .path("name")
                                .asText();
                if (!name.equals(parts[0])) continue;
                if (match != null) throw new IllegalArgumentException("Ambiguous producer " + name);
                match = root;
            }
            if (match == null) return null;
            var index = match.resolve(PbsProjectPackage.INDEX);
            if (Files.exists(index, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS))
                    throw new IllegalArgumentException("Invalid index " + index);
                var document =
                        new ObjectMapper().readValue(index.toFile(), PbsProjectPackage.Index.class);
                if (document.version() != 1 || document.resources() == null)
                    throw new IllegalArgumentException("Invalid index " + index);
                String found = null;
                for (var item : document.resources()) {
                    if (!resource.module().equals(item.module())
                            || !locale.equals(item.locale())
                            || !resource.key().equals(item.key())) continue;
                    if (!format(resource.format()).equals(item.format()) || item.content() == null)
                        throw new IllegalArgumentException("Invalid resource format in " + index);
                    if (found != null)
                        throw new IllegalArgumentException("Duplicate resource in " + index);
                    found = item.content();
                }
                return found;
            }
            final Path owner = match;
            var roots =
                    sourceRoots.entrySet().stream()
                            .filter(entry ->
                                    entry.getKey()
                                            .toAbsolutePath()
                                            .normalize()
                                            .equals(owner.toAbsolutePath().normalize()))
                            .map(java.util.Map.Entry::getValue)
                            .findFirst()
                            .orElseGet(() -> List.of(owner.resolve("src")));
            String found = null;
            Path origin = null;
            for (var root : roots) {
                var directory = root.resolve(parts[1]).resolve("i18n");
                if (parts[1].isEmpty()
                        && root.toAbsolutePath()
                                .normalize()
                                .equals(owner.toAbsolutePath().normalize())
                        && !resource.module()
                                .equals(
                                        p.studio.api.project.RootModuleCatalog.ownership(
                                                        owner, locale)
                                                .getProperty(resource.key()))) continue;
                var value = fileResource(directory, resource, locale);
                if (value == null) continue;
                if (found != null)
                    throw new IllegalArgumentException(
                            "Duplicate resource in " + origin + " and " + directory);
                found = value;
                origin = directory;
            }
            return found;
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading PBS authoring resources", failure);
        }
    }

    private String supplement(ModuleResources.ResourceId resource, String locale) {
        var parts = module(resource.module());
        try {
            return fileResource(
                    project.resolve("i18n/complements").resolve(parts[0]).resolve(parts[1]),
                    resource,
                    locale);
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading authoring complement", failure);
        }
    }

    private static String fileResource(
            Path directory, ModuleResources.ResourceId resource, String locale) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        var candidates = new ArrayList<Path>();
        try (var files = Files.list(directory)) {
            for (var candidate :
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .sorted()
                            .toList()) {
                String name = candidate.getFileName().toString();
                String tag;
                try {
                    tag =
                            new Locale.Builder()
                                    .setLanguageTag(
                                            name.substring(0, name.length() - 11).replace('_', '-'))
                                    .build()
                                    .toLanguageTag();
                } catch (java.util.IllformedLocaleException failure) {
                    throw new IllegalArgumentException("Invalid locale " + candidate, failure);
                }
                if (tag.equals("und"))
                    throw new IllegalArgumentException("Invalid locale " + candidate);
                if (!tag.equals(locale)) continue;
                candidates.add(candidate);
            }
        }
        String value = null;
        Path file = null;
        for (var candidate : candidates) {
            var values =
                    new Properties() {
                        @Override
                        public synchronized Object put(Object key, Object next) {
                            if (containsKey(key))
                                throw new IllegalArgumentException(
                                        "Duplicate key " + key + " in " + candidate);
                            return super.put(key, next);
                        }
                    };
            try (var reader = Files.newBufferedReader(candidate, StandardCharsets.UTF_8)) {
                values.load(reader);
            }
            var next = values.getProperty(resource.key());
            if (next == null) continue;
            if (file != null)
                throw new IllegalArgumentException(
                        "Duplicate key " + resource.key() + " in " + file + " and " + candidate);
            file = candidate;
            value = next;
        }
        if (value == null) return null;
        if (!value.startsWith("@markdown:")) {
            if (resource.format() != ModuleResources.Format.TEXT)
                throw new IllegalArgumentException("Expected Markdown reference in " + file);
            return value;
        }
        if (resource.format() != ModuleResources.Format.MARKDOWN)
            throw new IllegalArgumentException("Expected text in " + file);
        var relative = Path.of(value.substring("@markdown:".length()));
        var document = directory.resolve(relative).normalize();
        if (relative.isAbsolute()
                || !document.startsWith(directory.normalize())
                || !Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS)
                || !document.toRealPath().startsWith(directory.toRealPath()))
            throw new IllegalArgumentException("Invalid Markdown reference in " + file);
        return Files.readString(document, StandardCharsets.UTF_8);
    }

    private String bundled(String[] parts, ModuleResources.ResourceId resource, String locale) {
        String base =
                "/game/stdlib/"
                        + stdlib
                        + "/"
                        + parts[0]
                        + "/"
                        + (parts[1].isEmpty() ? "" : parts[1] + "/")
                        + "i18n/";
        try (var stream = getClass().getResourceAsStream(base + locale + ".properties")) {
            if (stream == null) return null;
            var values = new Properties();
            values.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            String value = values.getProperty(resource.key());
            if (value == null) return null;
            if (!value.startsWith("@markdown:")) {
                if (resource.format() != ModuleResources.Format.TEXT)
                    throw new IllegalArgumentException("Expected Markdown in " + base);
                return value;
            }
            String document = value.substring("@markdown:".length());
            if (resource.format() != ModuleResources.Format.MARKDOWN
                    || document.isBlank()
                    || document.contains("..")
                    || document.startsWith("/"))
                throw new IllegalArgumentException("Invalid bundled Markdown in " + base);
            try (var content = getClass().getResourceAsStream(base + document)) {
                if (content == null)
                    throw new IllegalArgumentException(
                            "Missing bundled Markdown " + base + document);
                return new String(content.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading " + base, failure);
        }
    }

    private static String[] module(String value) {
        int colon = value.indexOf(':');
        if (!value.startsWith("@") || colon < 2)
            throw new IllegalArgumentException("Invalid PBS module " + value);
        String owner = value.substring(1, colon), path = value.substring(colon + 1);
        if (owner.contains("/")
                || owner.contains("\\")
                || owner.equals(".")
                || owner.equals("..")
                || path.contains("\\")
                || (!path.isEmpty()
                        && java.util.Arrays.stream(path.split("/", -1))
                                .anyMatch(part ->
                                        part.isEmpty() || part.equals(".") || part.equals(".."))))
            throw new IllegalArgumentException("Invalid PBS module " + value);
        return new String[] {owner, path};
    }

    private static String format(ModuleResources.Format format) {
        return format == ModuleResources.Format.MARKDOWN ? "markdown" : "text";
    }
}
