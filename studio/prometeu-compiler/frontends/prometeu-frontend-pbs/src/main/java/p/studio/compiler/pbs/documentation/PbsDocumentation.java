package p.studio.compiler.pbs.documentation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Function;
import p.studio.AppMode;
import p.studio.compiler.services.FrontendReferenceProvider;

/**
 * Loads only the build-generated PBS index and its packaged resources, never user-supplied paths.
 */
public final class PbsDocumentation implements FrontendReferenceProvider {
    private record Index(int schemaVersion, String owner, List<Entry> references) {}

    private record Entry(
            String id,
            String title,
            Kind kind,
            String resource,
            String sha256,
            Integer sdkVersion,
            String target) {}

    private record Installed(Entry entry, Reference reference) {}

    private final Function<String, InputStream> resources;
    private volatile List<Installed> installed;

    public PbsDocumentation() {
        this(PbsDocumentation.class.getClassLoader()::getResourceAsStream);
    }

    PbsDocumentation(Function<String, InputStream> resources) {
        this.resources = Objects.requireNonNull(resources);
    }

    @Override
    public List<Reference> references(int stdlibVersion, AppMode target) {
        Objects.requireNonNull(target);
        return installed().stream()
                .filter(item ->
                        item.entry().sdkVersion() == null
                                || item.entry().sdkVersion() == stdlibVersion)
                .filter(item ->
                        item.entry().target() == null
                                || item.entry().target().equals(target.name()))
                .map(Installed::reference)
                .toList();
    }

    private List<Installed> installed() {
        if (installed != null) return installed;
        synchronized (this) {
            if (installed != null) return installed;
            try {
                var index =
                        new ObjectMapper()
                                .readValue(resource("pbs-knowledge/index.json"), Index.class);
                if (index.schemaVersion() != 1
                        || !"pbs".equals(index.owner())
                        || index.references() == null)
                    throw new IOException("Invalid PBS reference index");
                var entries = new ArrayList<Installed>();
                var ids = new HashSet<String>();
                for (var entry : index.references()) {
                    if (entry.id() == null
                            || !entry.id().startsWith("pbs:")
                            || !ids.add(entry.id())
                            || entry.sdkVersion() != null && entry.sdkVersion() < 1)
                        throw new IOException("Invalid or duplicate PBS reference identity");
                    byte[] bytes = resource(entry.resource());
                    if (!HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                            .equals(entry.sha256()))
                        throw new IOException("PBS reference does not match its installed index");
                    String content =
                            StandardCharsets.UTF_8
                                    .newDecoder()
                                    .onMalformedInput(CodingErrorAction.REPORT)
                                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                                    .decode(ByteBuffer.wrap(bytes))
                                    .toString();
                    entries.add(
                            new Installed(
                                    entry,
                                    new Reference(
                                            entry.id(),
                                            entry.title(),
                                            entry.kind(),
                                            entry.sdkVersion() == null
                                                    ? null
                                                    : entry.sdkVersion().toString(),
                                            entry.sdkVersion() == null
                                                    ? "unknown"
                                                    : "installed PBS SDK major; target="
                                                            + entry.target(),
                                            content)));
                }
                installed = List.copyOf(entries);
                return installed;
            } catch (Exception failure) {
                throw new IllegalStateException(
                        "Installed PBS documentation is unavailable", failure);
            }
        }
    }

    private byte[] resource(String path) throws IOException {
        if (path == null
                || path.contains("..")
                || path.contains(":")
                || path.contains("\\")
                || !(path.startsWith("pbs-knowledge/") || path.startsWith("game/stdlib/")))
            throw new IOException("Invalid PBS reference resource");
        try (var stream = resources.apply(path)) {
            if (stream == null) throw new IOException("Missing PBS reference resource");
            byte[] bytes = stream.readNBytes(4 * 1024 * 1024 + 1);
            if (bytes.length > 4 * 1024 * 1024)
                throw new IOException("PBS reference resource is too large");
            return bytes;
        }
    }
}
