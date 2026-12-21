package p.studio.compiler.pbs;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import p.studio.AppMode;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.compiler.PbsDefinitions;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.stdlib.ResourceStdlibEnvironmentResolver;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

/** Reads declarations with the normal PBS parser. Discovering a form never runs guest code. */
public final class PbsArenaBehaviours implements ArenaBehaviourProvider {
    private record Environment(int version, AppMode target) {}

    private static final Map<Environment, Map<String, Schema>> CORE =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public String language() {
        return "pbs";
    }

    /** Build structural schemas only from the source revisions used by editorial analysis. */
    public Map<String, Schema> discoverCaptured(
            java.util.List<p.studio.compiler.services.FrontendSourceDocument> sources) {
        var modules = new TreeMap<String, Map<String, String>>();
        for (var source : sources) {
            if (!"pbs".equalsIgnoreCase(source.languageId()) || source.origin().equals("SDK"))
                continue;
            if (source.sourceRole() == p.studio.compiler.services.FrontendSourceRole.UNKNOWN)
                throw new IllegalArgumentException("Source role is unavailable: " + source.path());
            if (source.sourceRole() != p.studio.compiler.services.FrontendSourceRole.SOURCE)
                continue;
            if (source.moduleProject() == null)
                throw new IllegalArgumentException(
                        "Source module is unavailable: " + source.path());
            boolean core = source.origin().equals("CORE");
            String module =
                    "@" + source.moduleProject() + ":" + String.join("/", source.modulePath());
            var group =
                    modules.computeIfAbsent(
                            (core ? "0" : "1") + module, ignored -> new TreeMap<>());
            if (group.putIfAbsent(source.path().toString(), source.text()) != null)
                throw new IllegalArgumentException("Duplicate source: " + source.path());
        }
        var schemas = new TreeMap<String, Schema>();
        modules.forEach((key, moduleSources) ->
                collectModule(
                        moduleSources, schemas, key.substring(1), Map.of(), key.startsWith("0")));
        return Collections.unmodifiableMap(schemas);
    }

    @Override
    public Map<String, Schema> discover(Path project, int stdlib, String target) {
        return discover(project, stdlib, target, java.util.List.of());
    }

    @Override
    public Map<String, Schema> discover(
            Path project, int stdlib, String target, java.util.List<Path> dependencies) {
        return discover(
                project,
                stdlib,
                target,
                dependencies,
                PbsDefinitions.PBS.getSourceRoots().stream().map(project::resolve).toList());
    }

    @Override
    public Map<String, Schema> discover(
            Path project,
            int stdlib,
            String target,
            java.util.List<Path> dependencies,
            Map<Path, java.util.List<Path>> sourceRoots) {
        var env = new Environment(stdlib, AppMode.valueOf(target));
        var schemas = new TreeMap<>(CORE.computeIfAbsent(env, PbsArenaBehaviours::coreSchemas));
        collectProject(project, rootsFor(project, sourceRoots), schemas);
        dependencies.forEach(dependency ->
                collectProject(dependency, rootsFor(dependency, sourceRoots), schemas));
        return Collections.unmodifiableMap(applySupplements(project, schemas));
    }

    private static java.util.List<Path> rootsFor(
            Path project, Map<Path, java.util.List<Path>> sourceRoots) {
        Path normalized = project.toAbsolutePath().normalize();
        return sourceRoots.entrySet().stream()
                .filter(entry -> entry.getKey().toAbsolutePath().normalize().equals(normalized))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElseGet(() ->
                        PbsDefinitions.PBS.getSourceRoots().stream()
                                .map(project::resolve)
                                .toList());
    }

    public Map<String, Schema> discover(
            Path project,
            int stdlib,
            String target,
            java.util.List<Path> dependencies,
            java.util.List<Path> sourceRoots) {
        var env = new Environment(stdlib, AppMode.valueOf(target));
        var schemas = new TreeMap<>(CORE.computeIfAbsent(env, PbsArenaBehaviours::coreSchemas));
        collectProject(project, sourceRoots, schemas);
        dependencies.forEach(dependency ->
                collectProject(
                        dependency,
                        PbsDefinitions.PBS.getSourceRoots().stream()
                                .map(dependency::resolve)
                                .toList(),
                        schemas));
        return Collections.unmodifiableMap(applySupplements(project, schemas));
    }

    private static void collectProject(
            Path project, java.util.List<Path> roots, Map<String, Schema> schemas) {
        String projectName = projectName(project);
        var index = readPackageIndex(project);
        var modules = new TreeMap<String, java.util.List<Path>>();
        for (var directory : roots) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
            try (var paths = Files.walk(directory)) {
                for (var file :
                        paths.filter(p ->
                                        admitted(project, directory, p)
                                                && p.toString().endsWith(".pbs")
                                                && Files.isRegularFile(
                                                        p, LinkOption.NOFOLLOW_LINKS))
                                .sorted()
                                .toList()) {
                    String path =
                            directory
                                    .relativize(file.getParent())
                                    .toString()
                                    .replace(java.io.File.separatorChar, '/');
                    modules.computeIfAbsent(path, ignored -> new java.util.ArrayList<>()).add(file);
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(
                        "Reading PBS behaviour declarations in " + directory, failure);
            }
        }
        for (var entry : modules.entrySet()) {
            try {
                var sources = new LinkedHashMap<String, String>();
                for (var file : entry.getValue())
                    sources.put(file.toString(), Files.readString(file));
                String module =
                        projectName == null ? null : "@" + projectName + ":" + entry.getKey();
                var messages = new HashMap<String, Map<String, String>>();
                var origins = new HashMap<String, Map<String, Path>>();
                if (index == null)
                    for (var root : roots) {
                        var directory = root.resolve(entry.getKey()).resolve("i18n");
                        var catalog =
                                entry.getKey().isEmpty()
                                                && root.toAbsolutePath()
                                                        .normalize()
                                                        .equals(
                                                                project.toAbsolutePath()
                                                                        .normalize())
                                        ? module == null
                                                ? Map.<String, Map<String, String>>of()
                                                : p.studio.api.project.RootModuleCatalog
                                                        .ownedResources(project, module)
                                        : readLabels(directory);
                        for (var item : catalog.entrySet())
                            for (var translated : item.getValue().entrySet()) {
                                var locales =
                                        messages.computeIfAbsent(
                                                item.getKey(), ignored -> new HashMap<>());
                                if (locales.putIfAbsent(translated.getKey(), translated.getValue())
                                        != null)
                                    throw new IllegalArgumentException(
                                            "Duplicate translation for "
                                                    + item.getKey()
                                                    + " / "
                                                    + translated.getKey()
                                                    + " in "
                                                    + origins.get(item.getKey())
                                                            .get(translated.getKey())
                                                    + " and "
                                                    + directory);
                                origins.computeIfAbsent(item.getKey(), ignored -> new HashMap<>())
                                        .put(translated.getKey(), directory);
                            }
                    }
                collectModule(
                        sources,
                        schemas,
                        module,
                        index == null ? messages : index.getOrDefault(module, Map.of()),
                        false);
            } catch (IOException failure) {
                throw new UncheckedIOException("Reading PBS module " + entry.getKey(), failure);
            }
        }
    }

    static void validateProjectResources(Path project, java.util.List<Path> roots) {
        collectProject(project, roots, new TreeMap<>());
    }

    private static boolean admitted(Path project, Path root, Path file) {
        if (!root.toAbsolutePath().normalize().equals(project.toAbsolutePath().normalize()))
            return true;
        var relative = root.relativize(file);
        return relative.toString().isEmpty()
                || !java.util.Set.of("i18n", ".git", ".workspace", ".gradle", "build")
                        .contains(relative.getName(0).toString());
    }

    private static Map<String, Map<String, Map<String, String>>> readPackageIndex(Path project) {
        var path = project.resolve(PbsProjectPackage.INDEX);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException("Invalid resource index " + path);
            var index = new ObjectMapper().readValue(path.toFile(), PbsProjectPackage.Index.class);
            if (index.version() != 1 || index.resources() == null)
                throw new IllegalArgumentException("Invalid resource index " + path);
            var result = new HashMap<String, Map<String, Map<String, String>>>();
            var seen = new java.util.HashSet<String>();
            for (var entry : index.resources()) {
                if (entry == null
                        || entry.module() == null
                        || entry.key() == null
                        || entry.locale() == null
                        || entry.content() == null
                        || !("text".equals(entry.format()) || "markdown".equals(entry.format())))
                    throw new IllegalArgumentException("Invalid resource entry in " + path);
                String identity = entry.module() + "\0" + entry.locale() + "\0" + entry.key();
                if (!seen.add(identity))
                    throw new IllegalArgumentException(
                            "Duplicate resource entry in " + path + ": " + identity);
                result.computeIfAbsent(entry.module(), ignored -> new HashMap<>())
                        .computeIfAbsent(entry.key(), ignored -> new HashMap<>())
                        .put(
                                entry.locale(),
                                entry.format().equals("text") ? entry.content() : "@markdown:");
            }
            return result;
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading resource index " + path, failure);
        }
    }

    private static Map<String, Schema> applySupplements(Path project, Map<String, Schema> schemas) {
        var result = new TreeMap<String, Schema>();
        var root = project.resolve("i18n").resolve("complements").normalize();
        var catalogs = new HashMap<String, Map<String, Map<String, String>>>();
        schemas.forEach((name, schema) -> {
            String module = schema.module();
            if (module == null || !module.startsWith("@") || !module.contains(":")) {
                result.put(name, schema);
                return;
            }
            int separator = module.indexOf(':');
            String producer = module.substring(1, separator);
            String path = module.substring(separator + 1);
            if (producer.isBlank()
                    || producer.equals(".")
                    || producer.equals("..")
                    || producer.contains("/")
                    || producer.contains("\\")
                    || path.contains("\\")
                    || (!path.isEmpty()
                            && java.util.Arrays.stream(path.split("/", -1))
                                    .anyMatch(part ->
                                            part.isEmpty()
                                                    || part.equals(".")
                                                    || part.equals(".."))))
                throw new IllegalArgumentException("Invalid module identity " + module);
            var directory = root.resolve(producer).resolve(path).normalize();
            if (!directory.startsWith(root) || directory.equals(root))
                throw new IllegalArgumentException("Invalid module identity " + module);
            var messages =
                    catalogs.computeIfAbsent(
                            module,
                            ignored -> {
                                try {
                                    return readLabels(directory);
                                } catch (IOException failure) {
                                    throw new UncheckedIOException("Reading " + directory, failure);
                                }
                            });
            var fields = new LinkedHashMap<String, p.studio.api.project.EditorScene.IntegerField>();
            schema.fields()
                    .forEach((key, field) -> {
                        var additions =
                                field.labelCode() == null ? null : messages.get(field.labelCode());
                        var tipAdditions =
                                field.tipCode() == null ? null : messages.get(field.tipCode());
                        requireText(additions, field.labelCode());
                        requireText(tipAdditions, field.tipCode());
                        if (additions == null && tipAdditions == null) {
                            fields.put(key, field);
                        } else {
                            var merged = new HashMap<String, String>();
                            if (additions != null) merged.putAll(additions);
                            merged.putAll(field.labels());
                            var tips = new HashMap<String, String>();
                            if (tipAdditions != null) tips.putAll(tipAdditions);
                            tips.putAll(field.tips());
                            fields.put(
                                    key,
                                    new p.studio.api.project.EditorScene.IntegerField(
                                            merged,
                                            field.labelCode(),
                                            field.labelText(),
                                            field.minimum(),
                                            field.upperBound(),
                                            field.defaultValue(),
                                            field.stepper(),
                                            tips,
                                            field.tipCode(),
                                            field.tipText()));
                        }
                    });
            result.put(
                    name,
                    new Schema(
                            schema.model(),
                            fields,
                            schema.references(),
                            schema.documentation(),
                            module,
                            schema.domain(),
                            schema.vectors()));
        });
        return result;
    }

    private static String projectName(Path project) {
        var manifest = project.resolve("prometeu.json");
        if (!Files.isRegularFile(manifest)) return null;
        try {
            String name = new ObjectMapper().readTree(manifest.toFile()).path("name").asText("");
            return name.isBlank() ? null : name;
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading project manifest " + manifest, failure);
        }
    }

    private static Map<String, Schema> coreSchemas(Environment env) {
        var schemas = new TreeMap<String, Schema>();
        var environment =
                new ResourceStdlibEnvironmentResolver().resolve(env.version(), env.target());
        for (var module : environment.modules()) {
            if ("core".equals(module.project())) {
                var sources = new LinkedHashMap<String, String>();
                for (var file : module.sourceFiles())
                    sources.put(module.pathSegments() + "/" + file.logicalPath(), file.source());
                collectModule(
                        sources,
                        schemas,
                        "@core:" + String.join("/", module.pathSegments()),
                        Map.of(),
                        true);
            }
        }
        return Map.copyOf(schemas);
    }

    private static Map<String, Map<String, String>> readLabels(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return Map.of();
        var result = new HashMap<String, Map<String, String>>();
        var origins = new HashMap<String, Map<String, Path>>();
        try (var paths = Files.list(directory)) {
            for (var path :
                    paths.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .sorted()
                            .toList()) {
                String name = path.getFileName().toString();
                String tag;
                try {
                    tag =
                            new Locale.Builder()
                                    .setLanguageTag(
                                            name.substring(
                                                            0,
                                                            name.length() - ".properties".length())
                                                    .replace('_', '-'))
                                    .build()
                                    .toLanguageTag();
                } catch (java.util.IllformedLocaleException failure) {
                    throw new IllegalArgumentException("Invalid locale in " + path, failure);
                }
                if (tag.equals("und"))
                    throw new IllegalArgumentException("Invalid locale in " + path);
                var properties =
                        new Properties() {
                            @Override
                            public synchronized Object put(Object key, Object value) {
                                if (containsKey(key))
                                    throw new IllegalArgumentException(
                                            "Duplicate translation " + key + " in " + path);
                                return super.put(key, value);
                            }
                        };
                try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
                for (String key : properties.stringPropertyNames()) {
                    var locales = result.computeIfAbsent(key, ignored -> new HashMap<>());
                    if (locales.putIfAbsent(tag, properties.getProperty(key)) != null)
                        throw new IllegalArgumentException(
                                "Duplicate translation for "
                                        + key
                                        + " / "
                                        + tag
                                        + " in "
                                        + origins.get(key).get(tag)
                                        + " and "
                                        + path);
                    origins.computeIfAbsent(key, ignored -> new HashMap<>()).put(tag, path);
                }
            }
        }
        return result;
    }

    private static void collectModule(
            Map<String, String> sources,
            Map<String, Schema> schemas,
            String module,
            Map<String, Map<String, String>> messages,
            boolean trustedStdlib) {
        if (sources.values().stream().noneMatch(source -> source.contains("Behaviour"))) return;
        var local = new TreeMap<String, Schema>();
        var documentation = new TreeMap<String, String>();
        sources.forEach((location, source) ->
                collect(source, location, local, documentation, trustedStdlib));
        local.forEach((name, schema) -> {
            var fields = new LinkedHashMap<String, p.studio.api.project.EditorScene.IntegerField>();
            schema.fields()
                    .forEach((key, field) -> {
                        var translations =
                                field.labelCode() == null ? null : messages.get(field.labelCode());
                        var tips = field.tipCode() == null ? null : messages.get(field.tipCode());
                        requireText(translations, field.labelCode());
                        requireText(tips, field.tipCode());
                        fields.put(
                                key,
                                translations == null && tips == null
                                        ? field
                                        : new p.studio.api.project.EditorScene.IntegerField(
                                                translations == null
                                                        ? field.labels()
                                                        : translations,
                                                field.labelCode(),
                                                field.labelText(),
                                                field.minimum(),
                                                field.upperBound(),
                                                field.defaultValue(),
                                                field.stepper(),
                                                tips == null ? field.tips() : tips,
                                                field.tipCode(),
                                                field.tipText()));
                    });
            var documented =
                    new Schema(
                            schema.model(),
                            fields,
                            schema.references(),
                            documentation.getOrDefault(name, ""),
                            module,
                            schema.domain(),
                            schema.vectors());
            if (schemas.putIfAbsent(name, documented) != null)
                throw new IllegalArgumentException(
                        "Duplicate behaviour " + name + " in " + sources.keySet());
        });
    }

    private static void requireText(Map<String, String> translations, String key) {
        if (translations != null
                && translations.values().stream().anyMatch(value -> value.startsWith("@markdown:")))
            throw new IllegalArgumentException("Expected text resource for " + key);
    }

    private static void collect(
            String source,
            String location,
            Map<String, Schema> schemas,
            Map<String, String> documentation,
            boolean trustedStdlib) {
        if (!source.contains("Behaviour") && !source.contains("Doc")) return;
        var diagnostics = DiagnosticSink.empty();
        var file = new FileId(0);
        var ast =
                PbsParser.parse(
                        PbsLexer.lex(source, file, diagnostics),
                        file,
                        diagnostics,
                        trustedStdlib
                                ? PbsParser.ParseMode.INTERFACE_MODULE
                                : PbsParser.ParseMode.ORDINARY);
        for (var decl : ast.topDecls()) {
            if (decl instanceof PbsAst.StructDecl struct)
                documentation.put(
                        struct.name(),
                        PbsDocumentationTextBlockNormalizer.fromAttributes(struct.attributes()));
            if (!(decl instanceof PbsAst.RomDecl rom)
                    || rom.attributes().stream()
                            .noneMatch(a ->
                                    a.name().equals("Behaviour") || a.name().equals("BehaviourUI")))
                continue;
            if (diagnostics.hasErrors())
                throw new IllegalArgumentException(
                        "Cannot read behaviour declaration in "
                                + location
                                + ": "
                                + diagnostics.iterator().next().getMessage());
            var marker = rom.attributes().getFirst();
            if (marker.arguments().size() != 1
                    || !marker.arguments().getFirst().name().equals("name")
                    || !(marker.arguments().getFirst().value()
                            instanceof PbsAst.AttributeStringValue value))
                throw new IllegalArgumentException(
                        "Expected [Behaviour(name=...)] or [BehaviourUI(name=...)] on "
                                + rom.name());
            var name = PbsSourceNames.decodeString(value.value());
            if (!PbsLexer.isIdentifierLexeme(name))
                throw new IllegalArgumentException("Invalid behaviour name on " + rom.name());
            var fields = PbsBehaviourFields.describe(rom);
            var refs = new LinkedHashMap<>(fields.references());
            refs.putAll(fields.bankFields());
            var domain =
                    marker.name().equals("BehaviourUI")
                            ? p.studio.api.project.ArenaBehaviourProvider.Domain.UI
                            : p.studio.api.project.ArenaBehaviourProvider.Domain.ARENA;
            if (schemas.putIfAbsent(
                            name,
                            new Schema(
                                    rom.name(),
                                    fields.bySerializedKey(),
                                    refs,
                                    "",
                                    "",
                                    domain,
                                    fields.vectors()))
                    != null)
                throw new IllegalArgumentException(
                        "Duplicate behaviour " + name + " at " + location);
        }
    }
}
