package p.studio.compiler;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import p.studio.compiler.services.FrontendDocumentationContext;
import p.studio.compiler.services.FrontendDocumentationResource;

/** Resolves localized Markdown from the revision-bound frontend inputs. */
final class PbsDocumentationResources {
    private PbsDocumentationResources() {}

    enum Origin {
        INSTALLED,
        PROJECT_OR_PUBLISHED,
        SIGNATURE_OWNER
    }

    static Optional<String> find(
            FrontendDocumentationResource item,
            Optional<FrontendDocumentationContext> inputs,
            List<FrontendDocumentationContext.InstalledResource> installed,
            Origin origin,
            Locale locale,
            BooleanSupplier cancelled)
            throws IOException {
        var path = item.sourcePath().toAbsolutePath().normalize();
        var scope = inputs.flatMap(context -> context.sourceScope(path));
        var project =
                scope.filter(value -> value == FrontendDocumentationContext.SourceScope.PROJECT);
        var dependency =
                scope.filter(
                        value -> value == FrontendDocumentationContext.SourceScope.DEPENDENCIES);
        var sdk = scope.filter(value -> value == FrontendDocumentationContext.SourceScope.SDK);
        if (scope.isPresent()
                && origin != Origin.SIGNATURE_OWNER
                && (origin == Origin.INSTALLED) != sdk.isPresent())
            throw new IOException("Inconsistent captured documentation origin");
        if (sdk.isPresent() || origin == Origin.INSTALLED)
            return findInstalled(
                    installed,
                    inputs,
                    item.moduleProject(),
                    item.modulePath(),
                    item.key(),
                    locale,
                    cancelled);
        if (project.isEmpty()) {
            var admittedRoot = inputs.flatMap(context -> context.dependencyRoot(path));
            if (dependency.isPresent()
                    && admittedRoot
                            .filter(root -> path.startsWith(root.toAbsolutePath().normalize()))
                            .isEmpty()) throw new IOException("Unconfirmed dependency root");
            var indices =
                    inputs.stream()
                            .flatMap(context -> context.published().stream())
                            .filter(index -> {
                                var root = index.root().toAbsolutePath().normalize();
                                return admittedRoot
                                        .map(admitted ->
                                                root.equals(admitted.toAbsolutePath().normalize()))
                                        .orElseGet(() -> path.startsWith(root));
                            })
                            .toList();
            if (indices.size() > 1) throw new IOException("Ambiguous dependency root");
            if (!indices.isEmpty())
                return findPublished(
                        indices.getFirst().text(),
                        inputs,
                        item.moduleProject(),
                        item.modulePath(),
                        item.key(),
                        locale,
                        cancelled);
            if (dependency.isPresent())
                throw new IOException("Published dependency resources unavailable");
        }
        if (scope.isEmpty()
                && origin == Origin.SIGNATURE_OWNER
                && (item.moduleProject().equals("core") || item.moduleProject().equals("sdk")))
            return findInstalled(
                    installed,
                    inputs,
                    item.moduleProject(),
                    item.modulePath(),
                    item.key(),
                    locale,
                    cancelled);
        var root =
                inputs.map(FrontendDocumentationContext::projectRoot)
                        .map(p -> p.toAbsolutePath().normalize())
                        .orElse(null);
        if (root == null || !path.startsWith(root) || root.relativize(path).startsWith(".studio"))
            throw new IOException("Unconfirmed documentation origin");
        return find(
                        inputs.orElseThrow(),
                        path,
                        item.moduleProject(),
                        item.modulePath(),
                        item.key(),
                        locale,
                        cancelled)
                .filter(text -> !text.isBlank());
    }

    private static Optional<String> findPublished(
            String json,
            Optional<FrontendDocumentationContext> inputs,
            String owner,
            List<String> module,
            String key,
            Locale locale,
            BooleanSupplier cancelled)
            throws IOException {
        requireSegment(owner);
        for (var segment : module) requireSegment(segment);
        var root = new ObjectMapper().readTree(json);
        if (root == null
                || root.path("version").asInt(-1) != 1
                || !root.path("resources").isArray())
            throw new IOException("Invalid resource index");
        String moduleId = "@" + owner + ":" + String.join("/", module);
        for (var tag :
                Stream.of(locale.toLanguageTag(), locale.getLanguage())
                        .filter(value -> !value.isBlank())
                        .distinct()
                        .toList()) {
            String found = null;
            for (var item : root.path("resources")) {
                if (cancelled.getAsBoolean()) throw new IOException("cancelled");
                if (!moduleId.equals(item.path("module").asText())
                        || !tag.equals(item.path("locale").asText())
                        || !key.equals(item.path("key").asText())) continue;
                if (found != null
                        || !"markdown".equals(item.path("format").asText())
                        || !item.path("content").isTextual())
                    throw new IOException("Invalid or duplicate resource");
                found = item.path("content").asText();
            }
            if (found != null && !found.isBlank()) return Optional.of(found);
            if (inputs.isPresent()) {
                var complement = Path.of("i18n", "complements", owner);
                for (var segment : module) {
                    if (segment.equals(".")
                            || segment.equals("..")
                            || Path.of(segment).getNameCount() != 1)
                        throw new IOException("Invalid module");
                    complement = complement.resolve(segment);
                }
                var value = findInDirectory(inputs.get(), complement, key, tag, cancelled);
                if (value.filter(text -> !text.isBlank()).isPresent()) return value;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> findInstalled(
            List<FrontendDocumentationContext.InstalledResource> resources,
            Optional<FrontendDocumentationContext> inputs,
            String owner,
            List<String> module,
            String key,
            Locale locale,
            BooleanSupplier cancelled)
            throws IOException {
        requireSegment(owner);
        for (var segment : module) requireSegment(segment);
        var matching =
                resources.stream()
                        .filter(r ->
                                r.moduleProject().equals(owner) && r.modulePath().equals(module))
                        .toList();
        for (var tag :
                Stream.of(locale.toLanguageTag(), locale.getLanguage())
                        .filter(value -> !value.isBlank())
                        .distinct()
                        .toList()) {
            String translated = null;
            for (var property : matching) {
                var name = property.name();
                if (!name.startsWith("i18n/")
                        || name.substring(5).contains("/")
                        || !name.endsWith(".properties")) continue;
                var language =
                        name.substring(5, name.length() - ".properties".length()).replace('_', '-');
                if (!Locale.forLanguageTag(language).toLanguageTag().equalsIgnoreCase(tag))
                    continue;
                if (cancelled.getAsBoolean()) throw new IOException("cancelled");
                var properties =
                        new Properties() {
                            @Override
                            public synchronized Object put(Object k, Object v) {
                                if (containsKey(k))
                                    throw new IllegalArgumentException("Duplicate property");
                                return super.put(k, v);
                            }
                        };
                properties.load(new StringReader(property.text()));
                var value = properties.getProperty(key);
                if (value == null) continue;
                if (translated != null || !value.startsWith("@markdown:"))
                    throw new IOException("Invalid or duplicate resource");
                var relative = Path.of(value.substring("@markdown:".length()));
                var path = Path.of("i18n").resolve(relative).normalize();
                if (relative.isAbsolute() || !path.startsWith("i18n"))
                    throw new IOException("Invalid resource path");
                var matches =
                        matching.stream()
                                .filter(r -> r.name().equals(path.toString().replace('\\', '/')))
                                .toList();
                if (matches.size() != 1)
                    throw new IOException("Missing or ambiguous installed resource");
                translated = matches.getFirst().text();
            }
            if (translated != null && !translated.isBlank()) return Optional.of(translated);
            if (inputs.isPresent()) {
                var complement = Path.of("i18n", "complements", owner);
                for (var segment : module) {
                    if (segment.equals(".")
                            || segment.equals("..")
                            || Path.of(segment).getNameCount() != 1)
                        throw new IOException("Invalid module");
                    complement = complement.resolve(segment);
                }
                var value = findInDirectory(inputs.get(), complement, key, tag, cancelled);
                if (value.filter(text -> !text.isBlank()).isPresent()) return value;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> find(
            FrontendDocumentationContext inputs,
            Path sourcePath,
            String moduleProject,
            List<String> modulePath,
            String key,
            Locale locale,
            BooleanSupplier cancelled)
            throws IOException {
        var root = inputs.projectRoot().toAbsolutePath().normalize();
        var source = sourcePath.toAbsolutePath().normalize();
        var sourceDirectory = root.relativize(source.getParent()).normalize();
        var module = Path.of("");
        for (var segment : modulePath) {
            var part = Path.of(segment);
            if (part.isAbsolute()
                    || part.getNameCount() != 1
                    || segment.equals("..")
                    || segment.equals(".")) throw new IOException("Invalid module");
            module = module.resolve(part);
        }
        if (!modulePath.isEmpty() && !sourceDirectory.endsWith(module))
            throw new IOException("Unconfirmed module directory");
        var owner = Path.of(moduleProject);
        if (owner.isAbsolute()
                || owner.getNameCount() != 1
                || moduleProject.equals("..")
                || moduleProject.equals(".")) throw new IOException("Invalid module owner");
        var producer = sourceDirectory.resolve("i18n").normalize();
        var supplement = Path.of("i18n", "complements").resolve(owner).resolve(module).normalize();
        for (var tag :
                Stream.of(locale.toLanguageTag(), locale.getLanguage())
                        .filter(value -> !value.isBlank())
                        .distinct()
                        .toList()) {
            for (var directory : List.of(producer, supplement)) {
                var value = findInDirectory(inputs, directory, key, tag, cancelled);
                if (value.filter(text -> !text.isBlank()).isPresent()) return value;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> findInDirectory(
            FrontendDocumentationContext inputs,
            Path directory,
            String key,
            String tag,
            BooleanSupplier cancelled)
            throws IOException {
        String value = null;
        for (var property :
                inputs.files().stream()
                        .filter(path ->
                                path.getParent() != null
                                        && path.getParent().equals(directory)
                                        && path.toString().endsWith(".properties"))
                        .sorted()
                        .toList()) {
            if (cancelled.getAsBoolean()) throw new IOException("cancelled");
            String filename = property.getFileName().toString();
            String name =
                    filename.substring(0, filename.length() - ".properties".length())
                            .replace('_', '-');
            if (!Locale.forLanguageTag(name).toLanguageTag().equalsIgnoreCase(tag)) continue;
            if (inputs.symbolicLinks().stream().anyMatch(property::startsWith))
                throw new IOException("Symbolic link in resource path");
            var properties =
                    new Properties() {
                        @Override
                        public synchronized Object put(Object k, Object v) {
                            if (containsKey(k))
                                throw new IllegalArgumentException("Duplicate property");
                            return super.put(k, v);
                        }
                    };
            properties.load(new StringReader(decode(inputs.read(property))));
            var found = properties.getProperty(key);
            if (found == null) continue;
            if (value != null) throw new IOException("Duplicate resource");
            value = found;
        }
        if (value == null) return Optional.empty();
        if (!value.startsWith("@markdown:")) throw new IOException("Expected Markdown reference");
        var relative = Path.of(value.substring("@markdown:".length()));
        var path = directory.resolve(relative).normalize();
        if (relative.isAbsolute()
                || !path.startsWith(directory)
                || !inputs.files().contains(path)
                || inputs.symbolicLinks().stream().anyMatch(path::startsWith))
            throw new IOException("Invalid Markdown reference");
        return Optional.of(decode(inputs.read(path)));
    }

    private static void requireSegment(String segment) throws IOException {
        var path = Path.of(segment);
        if (segment.isBlank()
                || segment.equals(".")
                || segment.equals("..")
                || path.isAbsolute()
                || path.getNameCount() != 1) throw new IOException("Invalid module segment");
    }

    private static String decode(byte[] bytes) throws IOException {
        if (bytes.length > 1024 * 1024) throw new IOException("Documentation resource too large");
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new IOException("Invalid UTF-8", failure);
        }
    }
}
