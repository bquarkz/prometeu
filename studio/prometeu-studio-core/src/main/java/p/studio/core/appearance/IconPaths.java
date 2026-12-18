package p.studio.core.appearance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Parses the restricted, path-only SVG icon package format. */
final class IconPaths {
    private IconPaths() {}

    static Map<String, String> read(Path root) throws IOException {
        var result = new HashMap<String, String>();
        try (var files = Files.walk(root)) {
            for (var path :
                    files.filter(Files::isRegularFile)
                            .filter(p ->
                                    p.getFileName()
                                            .toString()
                                            .toLowerCase(Locale.ROOT)
                                            .endsWith(".svg"))
                            .sorted()
                            .toList()) {
                String filename = path.getFileName().toString();
                String key =
                        filename.substring(0, filename.length() - 4)
                                .replace('-', '_')
                                .toUpperCase(Locale.ROOT);
                if (!key.matches("[A-Z][A-Z0-9_]*") || result.containsKey(key))
                    throw new IOException("Invalid or duplicate icon name");
                result.put(key, readPath(path));
            }
        }
        if (result.isEmpty()) throw new IOException("No icons in package");
        return Map.copyOf(result);
    }

    private static String readPath(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var root = factory.newDocumentBuilder().parse(input).getDocumentElement();
            if (!"svg".equals(root.getLocalName())
                    || !"0 0 24 24".equals(root.getAttribute("viewBox")))
                throw new IOException("Icon requires a 24 x 24 viewBox");
            var nodes = root.getChildNodes();
            var result = new StringBuilder();
            for (int i = 0; i < nodes.getLength(); i++) {
                var node = nodes.item(i);
                if (node.getNodeType() != Node.ELEMENT_NODE) continue;
                if (!"path".equals(node.getLocalName()))
                    throw new IOException("Icon contains an unsupported element");
                var path = ((Element) node).getAttribute("d");
                if (path.isBlank() || !path.matches("[MmZzLlHhVvCcSsQqTtAa0-9eE+.,\\-\\s]+"))
                    throw new IOException("Invalid SVG path");
                result.append(path).append(' ');
            }
            if (result.isEmpty()) throw new IOException("Icon has no paths");
            return result.toString().strip();
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IOException("Cannot parse SVG icon", ex);
        }
    }
}
