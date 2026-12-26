package p.studio.compiler.pbs.stdlib;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import p.studio.AppMode;
import p.studio.utilities.structures.ReadOnlyList;

public final class ResourceStdlibEnvironmentResolver implements StdlibEnvironmentResolver {
    private static final String STDLIB_ROOT = "stdlib";
    private static final String MAIN_SOURCE = "main.pbs";
    private static final String BARREL_SOURCE = "mod.barrel";

    private final ClassLoader loader;

    public ResourceStdlibEnvironmentResolver() {
        this(ResourceStdlibEnvironmentResolver.class.getClassLoader());
    }

    ResourceStdlibEnvironmentResolver(ClassLoader loader) {
        this.loader = loader;
    }

    public record ModuleLocation(
            String project,
            List<String> pathSegments,
            List<String> sourceNames,
            String barrelName,
            URL resourceRoot) {
        public ModuleLocation {
            pathSegments = List.copyOf(pathSegments);
            sourceNames = List.copyOf(sourceNames);
        }

        List<String> documentationNames(Runnable check) throws IOException {
            var prefix = new ArrayList<String>();
            prefix.add(project);
            prefix.addAll(pathSegments);
            prefix.add("i18n");
            var result = new ArrayList<String>();
            if (resourceRoot.getProtocol().equals("jar")) {
                var connection = (JarURLConnection) resourceRoot.openConnection();
                connection.setUseCaches(false);
                var base = connection.getEntryName() + "/" + String.join("/", prefix) + "/";
                try (var jar = connection.getJarFile()) {
                    var entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        check.run();
                        var entry = entries.nextElement();
                        if (entry.isDirectory() || !entry.getName().startsWith(base)) continue;
                        var name = entry.getName().substring(base.length());
                        if (validDocumentationName(name)) result.add("i18n/" + name);
                    }
                }
            } else if (resourceRoot.getProtocol().equals("file")) {
                var base = resourcePath(resourceRoot);
                for (var segment : prefix) {
                    base = base.resolve(segment);
                    if (Files.isSymbolicLink(base))
                        throw new IOException("Symbolic link in installed resource path");
                }
                if (!Files.isDirectory(base, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    return List.of();
                try (var files = Files.walk(base)) {
                    var iterator = files.iterator();
                    while (iterator.hasNext()) {
                        check.run();
                        var file = iterator.next();
                        if (Files.isSymbolicLink(file))
                            throw new IOException("Symbolic link in installed resources");
                        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            continue;
                        var name =
                                base.relativize(file)
                                        .toString()
                                        .replace(java.io.File.separatorChar, '/');
                        if (validDocumentationName(name)) result.add("i18n/" + name);
                    }
                }
            } else throw new IOException("Unsupported installed resource format");
            result.sort(String::compareTo);
            return List.copyOf(result);
        }

        private static boolean validDocumentationName(String name) {
            if (!(name.endsWith(".md") || name.endsWith(".properties"))
                    || name.startsWith("/")
                    || name.contains("\\")) return false;
            return java.util.Arrays.stream(name.split("/", -1))
                    .noneMatch(s -> s.isBlank() || s.equals(".") || s.equals(".."));
        }

        InputStream openDocumentation(String name) throws IOException {
            if (!name.startsWith("i18n/") || !validDocumentationName(name.substring(5)))
                throw new IOException("Invalid installed resource");
            if (!resourceRoot.getProtocol().equals("file")) return openMember(name);
            var root = Files.newDirectoryStream(resourcePath(resourceRoot));
            if (!(root instanceof java.nio.file.SecureDirectoryStream<Path> secure)) {
                root.close();
                throw new IOException("Secure installed resource access unavailable");
            }
            var opened = new ArrayList<java.nio.file.DirectoryStream<Path>>();
            opened.add(root);
            try {
                var segments = new ArrayList<String>();
                segments.add(project);
                segments.addAll(pathSegments);
                segments.addAll(List.of(name.split("/")));
                var current = secure;
                for (int i = 0; i < segments.size() - 1; i++) {
                    current =
                            current.newDirectoryStream(
                                    Path.of(segments.get(i)),
                                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    opened.add(current);
                }
                var channel =
                        current.newByteChannel(
                                Path.of(segments.getLast()),
                                java.util.Set.of(
                                        java.nio.file.StandardOpenOption.READ,
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS));
                return new FilterInputStream(java.nio.channels.Channels.newInputStream(channel)) {
                    @Override
                    public void close() throws IOException {
                        try {
                            super.close();
                        } finally {
                            for (int i = opened.size() - 1; i >= 0; i--) opened.get(i).close();
                        }
                    }
                };
            } catch (IOException | RuntimeException failure) {
                for (int i = opened.size() - 1; i >= 0; i--)
                    try {
                        opened.get(i).close();
                    } catch (IOException suppressed) {
                        failure.addSuppressed(suppressed);
                    }
                throw failure;
            }
        }

        InputStream openSource(String name) throws IOException {
            return openMember(name);
        }

        InputStream openBarrel() throws IOException {
            return openMember(barrelName);
        }

        private InputStream openMember(String name) throws IOException {
            final var path = new ArrayList<String>();
            path.add(project);
            path.addAll(pathSegments);
            path.add(name);
            return switch (resourceRoot.getProtocol()) {
                case "file" -> {
                    var member = resourcePath(resourceRoot);
                    for (final var segment : path) {
                        member = member.resolve(segment);
                    }
                    yield Files.newInputStream(member);
                }
                case "jar" -> openJarMember(resourceRoot, String.join("/", path));
                default ->
                        throw new IOException(
                                "Unsupported installed standard library resource format");
            };
        }
    }

    private static InputStream openJarMember(URL root, String member) throws IOException {
        final var connection = (JarURLConnection) root.openConnection();
        connection.setUseCaches(false);
        final var jar = connection.getJarFile();
        try {
            final var entry = jar.getJarEntry(connection.getEntryName() + "/" + member);
            if (entry == null || entry.isDirectory()) {
                throw new IOException("Installed standard library member is unavailable");
            }
            return new FilterInputStream(jar.getInputStream(entry)) {
                @Override
                public void close() throws IOException {
                    try (jar) {
                        super.close();
                    }
                }
            };
        } catch (IOException | RuntimeException failure) {
            try {
                jar.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static Path resourcePath(URL url) throws IOException {
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException failure) {
            throw new IOException("Invalid installed standard library resource location", failure);
        }
    }

    /** Lists installed interface pairs without loading their text. */
    public List<ModuleLocation> moduleLocations(
            int stdlibVersion, AppMode target, Runnable checkCancelled) throws IOException {
        return new ResourceStdlibEnvironment(stdlibVersion, target, loader)
                .moduleLocations(checkCancelled);
    }

    @Override
    public StdlibEnvironment resolve(final int stdlibVersion, final AppMode target) {
        return new ResourceStdlibEnvironment(stdlibVersion, target, loader);
    }

    private static final class ResourceStdlibEnvironment implements StdlibEnvironment {
        private final int stdlibVersion;
        private final AppMode target;
        private final ClassLoader loader;
        private volatile List<URL> roots;
        private final Map<URL, Map<String, List<String>>> jarSources = new HashMap<>();

        private ResourceStdlibEnvironment(int stdlibVersion, AppMode target, ClassLoader loader) {
            this.stdlibVersion = stdlibVersion;
            this.target = target;
            this.loader = loader;
        }

        private synchronized List<URL> roots() throws IOException {
            if (roots == null) {
                final var found = new ArrayList<URL>();
                if (loader != null) {
                    final var resources =
                            loader.getResources(
                                    target.exportReferenceName().toLowerCase()
                                            + "/"
                                            + STDLIB_ROOT
                                            + "/"
                                            + stdlibVersion);
                    while (resources.hasMoreElements()) found.add(resources.nextElement());
                }
                roots = List.copyOf(found);
            }
            return roots;
        }

        @Override
        public Optional<StdlibModuleSource> resolveModule(
                final String project, final ReadOnlyList<String> pathSegments) {
            try {
                final var path = new ArrayList<String>();
                path.add(project);
                path.addAll(toList(pathSegments));
                ModuleLocation location = null;
                for (final var root : roots()) {
                    if (hasModule(root, path)) {
                        location =
                                new ModuleLocation(
                                        project,
                                        toList(pathSegments),
                                        sourceNames(root, path, () -> {}),
                                        BARREL_SOURCE,
                                        root);
                        break;
                    }
                }
                if (location == null) return Optional.empty();
                final var names = location.sourceNames();
                final var sources = new ArrayList<StdlibModuleSource.SourceFile>();
                for (final var name : names) {
                    try (var stream = location.openSource(name)) {
                        sources.add(
                                new StdlibModuleSource.SourceFile(
                                        name,
                                        new String(stream.readAllBytes(), StandardCharsets.UTF_8)));
                    }
                }
                try (var barrel = location.openBarrel()) {
                    return Optional.of(
                            new StdlibModuleSource(
                                    project,
                                    pathSegments,
                                    ReadOnlyList.wrap(sources),
                                    new String(barrel.readAllBytes(), StandardCharsets.UTF_8)));
                }
            } catch (IOException ignored) {
                return Optional.empty();
            }
        }

        private static List<String> toList(ReadOnlyList<String> segments) {
            final var result = new ArrayList<String>();
            for (final var segment : segments) result.add(segment);
            return result;
        }

        @Override
        public ReadOnlyList<StdlibModuleSource> modules() {
            try {
                final var modules = new ArrayList<StdlibModuleSource>();
                for (final var location : moduleLocations(() -> {})) {
                    resolveModule(location.project(), ReadOnlyList.wrap(location.pathSegments()))
                            .ifPresent(modules::add);
                }
                return ReadOnlyList.wrap(modules);
            } catch (Exception ignored) {
                return ReadOnlyList.empty();
            }
        }

        private List<ModuleLocation> moduleLocations(Runnable checkCancelled) throws IOException {
            checkCancelled.run();
            final String root =
                    target.exportReferenceName().toLowerCase()
                            + "/"
                            + STDLIB_ROOT
                            + "/"
                            + stdlibVersion;
            final var resourceRoots = roots();
            if (resourceRoots.isEmpty()) {
                throw new IOException(
                        "Standard library resources are unavailable for "
                                + target
                                + " "
                                + stdlibVersion);
            }
            final var byPath = new LinkedHashMap<List<String>, ModuleLocation>();
            for (final var url : resourceRoots) {
                checkCancelled.run();
                final var modulePaths =
                        switch (url.getProtocol()) {
                            case "jar" -> jarModulePaths(url, root, checkCancelled);
                            case "file" -> fileModulePaths(url, checkCancelled);
                            default ->
                                    throw new IOException(
                                            "Unsupported installed standard library resource format: "
                                                    + url.getProtocol());
                        };
                for (final var path : modulePaths) {
                    checkCancelled.run();
                    if (!path.isEmpty() && !byPath.containsKey(path)) {
                        byPath.put(
                                path,
                                new ModuleLocation(
                                        path.getFirst(),
                                        path.subList(1, path.size()),
                                        sourceNames(url, path, checkCancelled),
                                        BARREL_SOURCE,
                                        url));
                    }
                }
            }
            final var locations = new ArrayList<>(byPath.values());
            locations.sort(
                    Comparator.comparing(location ->
                            location.project() + "/" + String.join("/", location.pathSegments())));
            checkCancelled.run();
            return List.copyOf(locations);
        }

        private boolean hasModule(URL root, List<String> path) throws IOException {
            if (root.getProtocol().equals("file")) {
                var directory = resourcePath(root);
                for (final var segment : path) directory = directory.resolve(segment);
                return Files.isRegularFile(directory.resolve(MAIN_SOURCE))
                        && Files.isRegularFile(directory.resolve(BARREL_SOURCE));
            }
            if (root.getProtocol().equals("jar")) {
                final var connection = (JarURLConnection) root.openConnection();
                connection.setUseCaches(false);
                final var prefix = connection.getEntryName() + "/" + String.join("/", path) + "/";
                try (var jar = connection.getJarFile()) {
                    final var main = jar.getJarEntry(prefix + MAIN_SOURCE);
                    final var barrel = jar.getJarEntry(prefix + BARREL_SOURCE);
                    return main != null
                            && !main.isDirectory()
                            && barrel != null
                            && !barrel.isDirectory();
                }
            }
            throw new IOException(
                    "Unsupported installed standard library resource format: "
                            + root.getProtocol());
        }

        private List<String> sourceNames(URL root, List<String> path, Runnable checkCancelled)
                throws IOException {
            if (root.getProtocol().equals("jar")) {
                return jarSourceNames(root, checkCancelled)
                        .getOrDefault(String.join("/", path), List.of());
            }
            if (!root.getProtocol().equals("file")) {
                throw new IOException(
                        "Unsupported installed standard library resource format: "
                                + root.getProtocol());
            }
            final var names = new ArrayList<String>();
            var directory = resourcePath(root);
            for (final var segment : path) directory = directory.resolve(segment);
            try (var entries = Files.list(directory)) {
                final var iterator = entries.iterator();
                while (iterator.hasNext()) {
                    checkCancelled.run();
                    final var entry = iterator.next();
                    if (Files.isRegularFile(entry)
                            && entry.getFileName().toString().endsWith(".pbs")) {
                        names.add(entry.getFileName().toString());
                    }
                }
            }
            return sortedNames(names);
        }

        private synchronized Map<String, List<String>> jarSourceNames(
                URL root, Runnable checkCancelled) throws IOException {
            final var cached = jarSources.get(root);
            if (cached != null) return cached;
            final var connection = (JarURLConnection) root.openConnection();
            connection.setUseCaches(false);
            final var prefix = connection.getEntryName() + "/";
            final Map<String, List<String>> namesByModule = new HashMap<>();
            try (var jar = connection.getJarFile()) {
                final var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    checkCancelled.run();
                    final var entry = entries.nextElement();
                    final var name = entry.getName();
                    if (!entry.isDirectory() && name.startsWith(prefix) && name.endsWith(".pbs")) {
                        final var relative = name.substring(prefix.length());
                        final var slash = relative.lastIndexOf('/');
                        if (slash > 0) {
                            namesByModule
                                    .computeIfAbsent(
                                            relative.substring(0, slash),
                                            ignored -> new ArrayList<>())
                                    .add(relative.substring(slash + 1));
                        }
                    }
                }
            }
            namesByModule.replaceAll((ignored, names) -> sortedNames(names));
            final var indexed = Map.copyOf(namesByModule);
            jarSources.put(root, indexed);
            return indexed;
        }

        private static List<String> sortedNames(List<String> names) {
            names.sort(
                    Comparator.comparing((String name) -> !name.equals(MAIN_SOURCE))
                            .thenComparing(name -> name));
            return List.copyOf(names);
        }

        private List<List<String>> fileModulePaths(URL url, Runnable checkCancelled)
                throws IOException {
            final var rootPath = resourcePath(url);
            final var modulePaths = new ArrayList<List<String>>();
            try (var walk = Files.walk(rootPath)) {
                final var paths = walk.iterator();
                while (paths.hasNext()) {
                    checkCancelled.run();
                    final var path = paths.next();
                    if (MAIN_SOURCE.equals(String.valueOf(path.getFileName()))
                            && Files.isRegularFile(path)
                            && Files.isRegularFile(path.getParent().resolve(BARREL_SOURCE))) {
                        modulePaths.add(segments(rootPath.relativize(path.getParent())));
                    }
                }
            }
            return modulePaths;
        }

        private List<List<String>> jarModulePaths(URL url, String root, Runnable checkCancelled)
                throws IOException {
            final var connection = (JarURLConnection) url.openConnection();
            connection.setUseCaches(false);
            final var prefix = root + "/";
            final var sourceSuffix = "/" + MAIN_SOURCE;
            final var modulePaths = new ArrayList<List<String>>();
            try (var jar = connection.getJarFile()) {
                final var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    checkCancelled.run();
                    final var entry = entries.nextElement();
                    final var name = entry.getName();
                    if (entry.isDirectory()
                            || !name.startsWith(prefix)
                            || !name.endsWith(sourceSuffix)
                            || name.length() <= prefix.length() + sourceSuffix.length()) {
                        continue;
                    }
                    final var directory =
                            name.substring(prefix.length(), name.length() - sourceSuffix.length());
                    final var barrel = jar.getJarEntry(prefix + directory + "/" + BARREL_SOURCE);
                    if (!directory.isBlank() && barrel != null && !barrel.isDirectory()) {
                        modulePaths.add(List.of(directory.split("/")));
                    }
                }
            }
            return modulePaths;
        }

        private static List<String> segments(final Path relative) {
            final ArrayList<String> segments = new ArrayList<>();
            for (final Path segment : relative) {
                segments.add(segment.toString());
            }
            return segments;
        }
    }
}
