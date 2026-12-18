package p.studio.ui.javafx.code;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;

/** Installed editorial catalog. Public IDs do not depend on resource paths. */
final class DocumentationEditorialCatalog {
    record Entry(String id, String title, String origin, String markdown) {}

    private static final String CATALOG = "/p/studio/ui/javafx/documentation/catalog.properties";

    private DocumentationEditorialCatalog() {}

    static List<Entry> load() throws IOException {
        var input = DocumentationEditorialCatalog.class.getResourceAsStream(CATALOG);
        if (input == null) throw new IOException("Missing documentation catalog: " + CATALOG);
        return load(input, DocumentationEditorialCatalog.class::getResourceAsStream);
    }

    static List<Entry> load(InputStream input, Function<String, InputStream> resources)
            throws IOException {
        try (input) {
            var properties = new Properties();
            properties.load(new InputStreamReader(input, StandardCharsets.UTF_8));
            var result = new ArrayList<Entry>();
            for (String id : properties.stringPropertyNames().stream().sorted().toList()) {
                var fields = properties.getProperty(id).split("\\|", -1);
                if (id.isBlank()
                        || fields.length != 3
                        || fields[0].isBlank()
                        || fields[1].isBlank()
                        || !fields[2].startsWith("/p/studio/ui/javafx/documentation/")
                        || fields[2].contains("..")) {
                    throw new IOException("Invalid documentation catalog entry: " + id);
                }
                try (var resource = resources.apply(fields[2])) {
                    if (resource == null)
                        throw new IOException("Missing documentation resource for " + id);
                    result.add(
                            new Entry(
                                    id,
                                    fields[0],
                                    fields[1],
                                    new String(resource.readAllBytes(), StandardCharsets.UTF_8)));
                }
            }
            return List.copyOf(result);
        }
    }
}
