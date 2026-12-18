package p.studio.api.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Explicit ownership for a source-root catalogue that shares the legacy physical location. */
public final class RootModuleCatalog {
    private RootModuleCatalog() {}

    public static boolean owned(Path project, String locale, String key) throws IOException {
        return ownership(project, locale).containsKey(key);
    }

    public static Properties ownership(Path project, String locale) throws IOException {
        String normalized;
        try {
            normalized =
                    new Locale.Builder()
                            .setLanguageTag(locale.replace('_', '-'))
                            .build()
                            .toLanguageTag();
        } catch (IllformedLocaleException failure) {
            throw new IllegalArgumentException("Invalid ownership locale " + locale, failure);
        }
        if (normalized.equals("und"))
            throw new IllegalArgumentException("Invalid ownership locale " + locale);
        var directory = project.resolve("i18n/.module-ownership");
        if (Files.isSymbolicLink(project.resolve("i18n")) || Files.isSymbolicLink(directory))
            throw new IllegalArgumentException(
                    "Symbolic link in module ownership path " + directory);
        var path = directory.resolve(normalized + ".properties");
        if (Files.isSymbolicLink(path))
            throw new IllegalArgumentException("Symbolic link in module ownership path " + path);
        var values = new Properties();
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                values.load(reader);
            }
        for (String key : values.stringPropertyNames()) {
            String owner = values.getProperty(key);
            if (owner == null
                    || !owner.startsWith("@")
                    || !owner.endsWith(":")
                    || owner.length() < 3)
                throw new IllegalArgumentException(
                        "Invalid root module ownership for " + key + " in " + path);
        }
        return values;
    }

    public static Map<String, Map<String, String>> ownedResources(Path project, String module)
            throws IOException {
        var directory = project.resolve("i18n");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return Map.of();
        var result = new HashMap<String, Map<String, String>>();
        try (var files = Files.list(directory)) {
            for (var file :
                    files.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .sorted()
                            .toList()) {
                String name = file.getFileName().toString();
                String tag;
                try {
                    tag =
                            new Locale.Builder()
                                    .setLanguageTag(
                                            name.substring(0, name.length() - 11).replace('_', '-'))
                                    .build()
                                    .toLanguageTag();
                } catch (IllformedLocaleException failure) {
                    throw new IllegalArgumentException("Invalid locale " + file, failure);
                }
                if (tag.equals("und")) throw new IllegalArgumentException("Invalid locale " + file);
                var owners = ownership(project, tag);
                var values = new Properties();
                try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    values.load(reader);
                }
                for (String key : values.stringPropertyNames())
                    if (module.equals(owners.getProperty(key))) {
                        var localized = result.computeIfAbsent(key, ignored -> new HashMap<>());
                        if (localized.putIfAbsent(tag, values.getProperty(key)) != null)
                            throw new IllegalArgumentException(
                                    "Duplicate owned translation " + key + " / " + tag);
                    }
            }
        }
        return result;
    }
}
