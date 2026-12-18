package p.studio.core.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import p.studio.api.project.ArenaBehaviourProvider.Schema;
import p.studio.api.project.EditorScene.IntegerField;
import p.studio.api.project.RootModuleCatalog;

/** Project-owned translations for Inspector labels, indexed by message code and locale. */
final class ProjectFieldLabels {
    static Map<String, Schema> resolve(Path project, Map<String, Schema> schemas)
            throws IOException {
        var directory = project.resolve("i18n");
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return schemas;
        var messages = new HashMap<String, Map<String, String>>();
        try (var paths = Files.list(directory)) {
            for (var path :
                    paths.filter(p ->
                                    Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                                            && p.getFileName().toString().endsWith(".properties"))
                            .sorted()
                            .toList()) {
                String filename = path.getFileName().toString();
                String tag =
                        Locale.forLanguageTag(
                                        filename.substring(
                                                        0,
                                                        filename.length() - ".properties".length())
                                                .replace('_', '-'))
                                .toLanguageTag();
                var bundle = new Properties();
                try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    bundle.load(reader);
                }
                for (var key : bundle.stringPropertyNames()) {
                    if (RootModuleCatalog.owned(project, tag, key)) continue;
                    messages.computeIfAbsent(key, ignored -> new HashMap<>())
                            .put(tag, bundle.getProperty(key));
                }
            }
        }
        var result = new LinkedHashMap<String, Schema>();
        schemas.forEach((type, schema) -> {
            var fields = new LinkedHashMap<String, IntegerField>();
            schema.fields()
                    .forEach((key, field) -> {
                        var labels = messages.get(field.labelCode());
                        if (labels == null) {
                            fields.put(key, field);
                        } else {
                            var merged = new HashMap<>(labels);
                            merged.putAll(field.labels());
                            fields.put(
                                    key,
                                    new IntegerField(
                                            merged,
                                            field.labelCode(),
                                            field.labelText(),
                                            field.minimum(),
                                            field.upperBound(),
                                            field.defaultValue(),
                                            field.stepper(),
                                            field.tips(),
                                            field.tipCode(),
                                            field.tipText()));
                        }
                    });
            result.put(
                    type,
                    new Schema(
                            schema.model(),
                            fields,
                            schema.references(),
                            schema.documentation(),
                            schema.module(),
                            schema.domain(),
                            schema.vectors()));
        });
        return Map.copyOf(result);
    }
}
