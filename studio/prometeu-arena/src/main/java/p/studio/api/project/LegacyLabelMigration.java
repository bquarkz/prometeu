package p.studio.api.project;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;

/** Read-only preview; callers must obtain explicit destinations before changing catalogues. */
public final class LegacyLabelMigration {
    public record Use(
            String module,
            String behaviour,
            String field,
            String before,
            String after,
            boolean conflict) {}

    public record Row(
            String key, String locale, String text, String suggestedModule, List<Use> uses) {}

    /** A caller-selected destination and the exact legacy text that was reviewed. */
    public record Choice(
            String key,
            String locale,
            String module,
            boolean complement,
            String expectedText,
            String sourceRoot) {
        public Choice(
                String key, String locale, String module, boolean complement, String expectedText) {
            this(key, locale, module, complement, expectedText, null);
        }
    }

    private LegacyLabelMigration() {}

    public static List<Row> preview(
            Path project, String projectName, Map<String, ArenaBehaviourProvider.Schema> schemas)
            throws IOException {
        var directory = project.resolve("i18n");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
        var messages = new HashMap<String, Map<String, String>>();
        try (var files = Files.list(directory)) {
            for (var file :
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .sorted()
                            .toList()) {
                String filename = file.getFileName().toString();
                String locale =
                        Locale.forLanguageTag(
                                        filename.substring(0, filename.length() - 11)
                                                .replace('_', '-'))
                                .toLanguageTag();
                var properties = new Properties();
                try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
                for (String key : properties.stringPropertyNames()) {
                    if (RootModuleCatalog.owned(project, locale, key)) continue;
                    var values = messages.computeIfAbsent(key, ignored -> new HashMap<>());
                    if (values.putIfAbsent(locale, properties.getProperty(key)) != null)
                        throw new IllegalArgumentException(
                                "Duplicate legacy key "
                                        + key
                                        + " / "
                                        + locale
                                        + " in "
                                        + directory);
                }
            }
        }
        var rows = new ArrayList<Row>();
        for (String key : new TreeSet<>(messages.keySet())) {
            var owners = new TreeSet<String>();
            var uses = new ArrayList<FieldUse>();
            new TreeMap<>(schemas)
                    .forEach((name, schema) ->
                            new TreeMap<>(schema.fields())
                                    .forEach((field, value) -> {
                                        if (key.equals(value.labelCode())) {
                                            uses.add(
                                                    new FieldUse(
                                                            schema.module(), name, field, value));
                                            if (schema.module() != null)
                                                owners.add(schema.module());
                                        }
                                    }));
            boolean allIdentified = uses.stream().allMatch(use -> use.module != null);
            String suggestion =
                    allIdentified
                                    && owners.size() == 1
                                    && owners.first().startsWith("@" + projectName + ":")
                            ? owners.first()
                            : null;
            for (String tag : new TreeSet<>(messages.get(key).keySet())) {
                String text = messages.get(key).get(tag);
                var locale = Locale.forLanguageTag(tag);
                var changes = new ArrayList<Use>();
                for (var use : uses) {
                    var beforeLabels = new HashMap<>(messages.get(key));
                    beforeLabels.putAll(use.value.labels());
                    var afterLabels = new HashMap<>(messages.get(key));
                    afterLabels.remove(tag);
                    afterLabels.putAll(use.value.labels());
                    boolean selected = suggestion != null && suggestion.equals(use.module);
                    String existing = use.value.labels().get(tag);
                    boolean conflict = selected && existing != null && !existing.equals(text);
                    if (selected && !conflict) afterLabels.put(tag, text);
                    changes.add(
                            new Use(
                                    use.module,
                                    use.behaviour,
                                    use.field,
                                    label(use.value, beforeLabels, locale, use.field),
                                    suggestion == null
                                            ? null
                                            : label(use.value, afterLabels, locale, use.field),
                                    conflict));
                }
                rows.add(new Row(key, tag, text, suggestion, List.copyOf(changes)));
            }
        }
        return List.copyOf(rows);
    }

    private record FieldUse(
            String module, String behaviour, String field, EditorScene.IntegerField value) {}

    /** Copy selected entries to their destinations while retaining all legacy entries. */
    public static void stage(Path project, String projectName, List<Choice> choices)
            throws IOException {
        var changes = new HashMap<Path, Properties>();
        for (var choice : choices) {
            var source = legacyFile(project, choice.locale(), choice.key());
            var original = read(source);
            if (!Objects.equals(original.getProperty(choice.key()), choice.expectedText()))
                throw new IllegalStateException(
                        "Legacy translation changed: " + choice.key() + " / " + choice.locale());
            var target = destination(project, projectName, choice);
            var properties = changes.get(target);
            if (properties == null) {
                properties = Files.exists(target) ? read(target) : new Properties();
                changes.put(target, properties);
            }
            var previous = properties.getProperty(choice.key());
            if (previous != null && !previous.equals(choice.expectedText()))
                throw new IllegalStateException(
                        "Translation already exists with different text: "
                                + target
                                + " / "
                                + choice.key());
            properties.setProperty(choice.key(), choice.expectedText());
        }
        for (var entry : changes.entrySet()) write(entry.getKey(), entry.getValue());
    }

    /** After review, remove only entries whose original and staged values still match. */
    public static void finish(Path project, String projectName, List<Choice> choices)
            throws IOException {
        var changes = new HashMap<Path, Properties>();
        var changedLegacy = new HashSet<Path>();
        var ownership = new HashMap<Path, Properties>();
        for (var choice : choices) {
            var source = legacyFile(project, choice.locale(), choice.key());
            var original = changes.get(source);
            if (original == null) {
                original = read(source);
                changes.put(source, original);
            }
            if (!Objects.equals(original.getProperty(choice.key()), choice.expectedText()))
                throw new IllegalStateException(
                        "Legacy translation changed: " + choice.key() + " / " + choice.locale());
            var target = destination(project, projectName, choice);
            if (!Objects.equals(read(target).getProperty(choice.key()), choice.expectedText()))
                throw new IllegalStateException(
                        "Staged translation changed: " + target + " / " + choice.key());
            if (sharedRoot(project, projectName, choice)) {
                var marker =
                        project.resolve("i18n/.module-ownership")
                                .resolve(normalizedLocale(choice.locale()) + ".properties")
                                .toAbsolutePath()
                                .normalize();
                if (Files.isSymbolicLink(marker.getParent()) || Files.isSymbolicLink(marker))
                    throw new IllegalArgumentException(
                            "Symbolic link in module ownership path " + marker);
                var owners = ownership.get(marker);
                if (owners == null) {
                    owners = Files.exists(marker) ? read(marker) : new Properties();
                    ownership.put(marker, owners);
                }
                var existing = owners.getProperty(choice.key());
                if (existing != null && !existing.equals(choice.module()))
                    throw new IllegalStateException("Translation already owned by " + existing);
                owners.setProperty(choice.key(), choice.module());
            } else changedLegacy.add(source);
        }
        for (var choice : choices)
            if (sharedRoot(project, projectName, choice)) {
                var source = legacyFile(project, choice.locale(), choice.key());
                if (changedLegacy.contains(source)
                        && choices.stream()
                                .anyMatch(other ->
                                        !sharedRoot(project, projectName, other)
                                                && other.key().equals(choice.key())
                                                && normalizedLocale(other.locale())
                                                        .equals(normalizedLocale(choice.locale()))))
                    throw new IllegalArgumentException(
                            "A shared-root translation cannot also be removed from its legacy file");
            }
        for (var choice : choices)
            if (!sharedRoot(project, projectName, choice))
                changes.get(legacyFile(project, choice.locale(), choice.key()))
                        .remove(choice.key());
        for (var entry : ownership.entrySet()) write(entry.getKey(), entry.getValue());
        for (var entry : changes.entrySet())
            if (changedLegacy.contains(entry.getKey())) write(entry.getKey(), entry.getValue());
    }

    private static Path legacyFile(Path project, String tag, String key) throws IOException {
        String normalized = normalizedLocale(tag);
        var directory = project.resolve("i18n");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException(
                    "Missing or invalid legacy catalogue directory " + directory);
        Path found = null;
        try (var files = Files.list(directory)) {
            for (var file :
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .toList()) {
                String name = file.getFileName().toString();
                if (!normalizedLocale(name.substring(0, name.length() - 11)).equals(normalized))
                    continue;
                if (!read(file).containsKey(key)) continue;
                if (found != null)
                    throw new IllegalArgumentException(
                            "Duplicate legacy key in " + found + " and " + file);
                found = file;
            }
        }
        if (found == null) throw new IllegalArgumentException("Missing legacy locale " + tag);
        return found;
    }

    private static Path destination(Path project, String projectName, Choice choice)
            throws IOException {
        if (choice.key() == null
                || choice.key().isBlank()
                || choice.expectedText() == null
                || choice.module() == null
                || !choice.module().startsWith("@")
                || !choice.module().contains(":"))
            throw new IllegalArgumentException("Invalid migration choice");
        int colon = choice.module().indexOf(':');
        String owner = choice.module().substring(1, colon);
        String modulePath = choice.module().substring(colon + 1);
        if (owner.isBlank()
                || owner.equals(".")
                || owner.equals("..")
                || owner.contains("/")
                || owner.contains("\\")
                || modulePath.contains("\\")
                || (!modulePath.isEmpty()
                        && Arrays.stream(modulePath.split("/", -1))
                                .anyMatch(part ->
                                        part.isEmpty() || part.equals(".") || part.equals(".."))))
            throw new IllegalArgumentException("Invalid module " + choice.module());
        if (!choice.complement() && !owner.equals(projectName))
            throw new IllegalArgumentException(
                    "Only the consumer's own modules may receive producer translations");
        Path sourceRoot =
                project.resolve(choice.sourceRoot() == null ? "src" : choice.sourceRoot())
                        .toAbsolutePath()
                        .normalize();
        if (!sourceRoot.startsWith(project.toAbsolutePath().normalize()))
            throw new IllegalArgumentException("Source root escapes project");
        Path directory =
                choice.complement()
                        ? project.resolve("i18n/complements").resolve(owner).resolve(modulePath)
                        : sharedRoot(project, projectName, choice)
                                ? project.resolve("i18n/.module-staging")
                                : sourceRoot.resolve(modulePath).resolve("i18n");
        Path base = project.toAbsolutePath().normalize();
        String locale = normalizedLocale(choice.locale());
        Path target = directory.resolve(locale + ".properties").toAbsolutePath().normalize();
        if (!target.startsWith(base))
            throw new IllegalArgumentException("Migration target escapes project");
        Path current = base;
        for (var part : base.relativize(target)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current))
                throw new IllegalArgumentException("Symbolic link in migration target: " + current);
        }
        if (Files.isDirectory(target.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            Path found = null;
            Path keyOwner = null;
            try (var files = Files.list(target.getParent())) {
                for (var file :
                        files.filter(p ->
                                        Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                                && p.getFileName()
                                                        .toString()
                                                        .endsWith(".properties"))
                                .sorted()
                                .toList()) {
                    String name = file.getFileName().toString();
                    if (!normalizedLocale(name.substring(0, name.length() - 11)).equals(locale))
                        continue;
                    if (found == null) found = file;
                    if (read(file).containsKey(choice.key())) {
                        if (keyOwner != null)
                            throw new IllegalArgumentException(
                                    "Duplicate destination key in " + keyOwner + " and " + file);
                        keyOwner = file;
                    }
                }
            }
            if (keyOwner != null) target = keyOwner;
            else if (found != null) target = found;
        }
        return target;
    }

    private static boolean sharedRoot(Path project, String projectName, Choice choice) {
        if (choice.complement() || !choice.module().equals("@" + projectName + ":")) return false;
        return project.resolve(choice.sourceRoot() == null ? "src" : choice.sourceRoot())
                .toAbsolutePath()
                .normalize()
                .equals(project.toAbsolutePath().normalize());
    }

    private static String normalizedLocale(String value) {
        try {
            String tag =
                    new Locale.Builder()
                            .setLanguageTag(value.replace('_', '-'))
                            .build()
                            .toLanguageTag();
            if (!tag.equals("und")) return tag;
        } catch (IllformedLocaleException ignored) {
        }
        throw new IllegalArgumentException("Invalid locale " + value);
    }

    private static Properties read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Missing catalogue " + path);
        var result = new Properties();
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            result.load(reader);
        }
        return result;
    }

    private static void write(Path path, Properties properties) throws IOException {
        Files.createDirectories(path.getParent());
        var temporary = Files.createTempFile(path.getParent(), ".i18n-", ".tmp");
        try {
            String original =
                    Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                            ? Files.readString(path, StandardCharsets.UTF_8)
                            : "";
            var output = new StringBuilder();
            var written = new HashSet<String>();
            String[] lines = original.split("(?<=\\n)", -1);
            for (int i = 0; i < lines.length; i++) {
                var block = new StringBuilder(lines[i]);
                String first = lines[i].stripLeading();
                boolean comment = first.startsWith("#") || first.startsWith("!") || first.isBlank();
                while (!comment && continued(lines[i]) && i + 1 < lines.length)
                    block.append(lines[++i]);
                var parsed = new Properties();
                parsed.load(new StringReader(block.toString()));
                if (parsed.isEmpty()) {
                    output.append(block);
                    continue;
                }
                String key = parsed.stringPropertyNames().iterator().next();
                if (!written.add(key))
                    throw new IllegalArgumentException("Duplicate key " + key + " in " + path);
                String value = properties.getProperty(key);
                if (value == null) continue;
                if (value.equals(parsed.getProperty(key))) output.append(block);
                else output.append(propertyLine(key, value));
            }
            for (String key : new TreeSet<>(properties.stringPropertyNames()))
                if (!written.contains(key)) {
                    if (!output.isEmpty() && output.charAt(output.length() - 1) != '\n')
                        output.append('\n');
                    output.append(propertyLine(key, properties.getProperty(key)));
                }
            Files.writeString(temporary, output, StandardCharsets.UTF_8);
            Files.move(
                    temporary,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static boolean continued(String line) {
        int end = line.length();
        if (end > 0 && line.charAt(end - 1) == '\n') end--;
        if (end > 0 && line.charAt(end - 1) == '\r') end--;
        int count = 0;
        while (end > 0 && line.charAt(end - 1) == '\\') {
            count++;
            end--;
        }
        return count % 2 == 1;
    }

    private static String propertyLine(String key, String value) throws IOException {
        var single = new Properties();
        single.setProperty(key, value);
        var writer = new StringWriter();
        single.store(writer, null);
        String text = writer.toString();
        return text.substring(text.indexOf('\n') + 1);
    }

    private static String label(
            EditorScene.IntegerField field,
            Map<String, String> labels,
            Locale locale,
            String fallback) {
        return new EditorScene.IntegerField(
                        labels,
                        field.labelCode(),
                        field.labelText(),
                        field.minimum(),
                        field.upperBound(),
                        field.defaultValue(),
                        field.stepper(),
                        field.tips(),
                        field.tipCode(),
                        field.tipText())
                .label(locale, fallback);
    }
}
