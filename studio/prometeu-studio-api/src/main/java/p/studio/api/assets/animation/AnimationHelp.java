package p.studio.api.assets.animation;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.IllformedLocaleException;
import java.util.Locale;
import java.util.Properties;
import p.animation.AnimationDiagnostic;
import p.studio.api.localization.ModuleResources;

/** Localized explanations are attached to the validator, not to the occurrence text. */
public final class AnimationHelp {
    private AnimationHelp() {}

    public static String explain(
            AnimationDiagnostic diagnostic, Locale locale, ModuleResources.Catalog supplement) {
        if (!"p.animation".equals(diagnostic.module()) || !"empty_clip".equals(diagnostic.code()))
            return "";
        var id =
                new ModuleResources.ResourceId(
                        diagnostic.module(),
                        "diagnostic.empty_clip",
                        ModuleResources.Format.MARKDOWN);
        return ModuleResources.resolve(
                id,
                locale,
                AnimationHelp::producer,
                supplement,
                "The clip has no frames. Add a frame, then validate the animation again.");
    }

    public static String explain(AnimationDiagnostic diagnostic, Locale locale, Path project) {
        return explain(diagnostic, locale, (resource, tag) -> supplement(project, resource, tag));
    }

    private static String supplement(
            Path project, ModuleResources.ResourceId resource, String locale) {
        if (!"p.animation".equals(resource.module())) return null;
        var directory = project.resolve("i18n/complements/p.animation").normalize();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            String value = null;
            Path file = null;
            try (var files = Files.list(directory)) {
                for (var candidate :
                        files.filter(p ->
                                        Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                                && p.toString().endsWith(".properties"))
                                .sorted()
                                .toList()) {
                    String name = candidate.getFileName().toString();
                    String tag;
                    try {
                        tag =
                                new Locale.Builder()
                                        .setLanguageTag(
                                                name.substring(0, name.length() - 11)
                                                        .replace('_', '-'))
                                        .build()
                                        .toLanguageTag();
                    } catch (IllformedLocaleException failure) {
                        throw new IllegalArgumentException("Invalid locale " + candidate, failure);
                    }
                    if (tag.equals("und"))
                        throw new IllegalArgumentException("Invalid locale " + candidate);
                    if (!tag.equals(locale)) continue;
                    var properties = new Properties();
                    try (var reader = Files.newBufferedReader(candidate, StandardCharsets.UTF_8)) {
                        properties.load(reader);
                    }
                    String next = properties.getProperty(resource.key());
                    if (next == null) continue;
                    if (file != null)
                        throw new IllegalArgumentException(
                                "Duplicate explanation in " + file + " and " + candidate);
                    file = candidate;
                    value = next;
                }
            }
            if (value == null) return null;
            if (!value.startsWith("@markdown:"))
                throw new IllegalArgumentException("Expected Markdown reference in " + file);
            var document = directory.resolve(value.substring("@markdown:".length())).normalize();
            if (!document.startsWith(directory)
                    || !Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS)
                    || !document.toRealPath().startsWith(directory.toRealPath()))
                throw new IllegalArgumentException("Invalid Markdown reference in " + file);
            return Files.readString(document, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading " + directory, failure);
        }
    }

    private static String producer(ModuleResources.ResourceId resource, String locale) {
        var path = "/p/animation/i18n/" + locale + ".properties";
        try (var stream = AnimationHelp.class.getResourceAsStream(path)) {
            if (stream == null) return null;
            var values = new Properties();
            values.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return values.getProperty(resource.key());
        } catch (IOException failure) {
            throw new UncheckedIOException("Reading " + path, failure);
        }
    }
}
