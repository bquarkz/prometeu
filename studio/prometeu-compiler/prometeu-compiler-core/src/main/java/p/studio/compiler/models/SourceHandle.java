package p.studio.compiler.models;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import org.apache.commons.io.FilenameUtils;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.utilities.SourceProvider;
import p.studio.compiler.utilities.SourceProviderFactory;

@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class SourceHandle {
    public enum Provenance {
        SOURCE,
        INSTALLED,
        GENERATED
    }

    @Getter private final ProjectId projectId;
    @Getter private final Path relativePath;
    @EqualsAndHashCode.Include @Getter private final Path canonPath;
    @Getter private final String filename;
    @Getter private final String extension;
    @Getter private final long size;
    @Getter private final long lastModified;
    @EqualsAndHashCode.Include @Getter private final Provenance provenance;
    private final SourceProvider provider;
    private volatile String observedSha256;
    private volatile boolean mixedRevisions;
    private volatile byte[] observedBytes;

    public SourceHandle(
            final ProjectId projectId,
            final Path relativePath,
            final Path canonPath,
            final long size,
            final long lastModified,
            final SourceProviderFactory factory) {
        this(projectId, relativePath, canonPath, size, lastModified, factory, Provenance.SOURCE);
    }

    public SourceHandle(
            final ProjectId projectId,
            final Path relativePath,
            final Path canonPath,
            final long size,
            final long lastModified,
            final SourceProviderFactory factory,
            final Provenance provenance) {
        this.projectId = projectId;
        this.provenance = Objects.requireNonNull(provenance);
        this.relativePath = relativePath;
        this.canonPath = canonPath;
        this.filename = canonPath.getFileName().toString();
        this.extension = FilenameUtils.getExtension(this.filename);
        this.size = size;
        this.lastModified = lastModified;
        this.provider = factory.create(canonPath);
    }

    public Optional<byte[]> readBytes() {
        try {
            var bytes = provider.read();
            if (bytes != null) observe(bytes);
            return Optional.ofNullable(bytes);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private synchronized void observe(byte[] bytes) {
        final String digest;
        try {
            digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        if (observedSha256 != null && !observedSha256.equals(digest)) mixedRevisions = true;
        observedSha256 = digest;
        observedBytes = bytes.clone();
    }

    public String observedSha256() {
        return observedSha256;
    }

    public boolean mixedRevisions() {
        return mixedRevisions;
    }

    /** A coherent copy of already consumed input; never invokes the provider. */
    public synchronized Optional<Observation> observation(int maxBytes) {
        if (observedBytes != null && observedBytes.length > maxBytes)
            throw new IllegalStateException(
                    "Execution source capture unavailable: source byte limit: " + relativePath);
        return observedBytes == null
                ? Optional.empty()
                : Optional.of(new Observation(observedSha256, mixedRevisions, observedBytes));
    }

    public record Observation(String sha256, boolean mixedRevisions, byte[] bytes) {
        public Observation {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    /** Already consumed bytes only; this accessor never invokes the provider. */
    public Optional<String> observedText() {
        var bytes = observedBytes;
        if (bytes == null) return Optional.empty();
        try {
            return Optional.of(
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException invalidUtf8) {
            return Optional.empty();
        }
    }

    public Optional<String> readUtf8() {
        return readBytes().map(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }

    @Override
    public String toString() {
        return "SourceHandle{ %s, %s, %sKb, mod: %s }"
                .formatted(
                        projectId,
                        relativePath,
                        size / 1024,
                        LocalDateTime.ofInstant(
                                Instant.ofEpochMilli(lastModified), ZoneId.systemDefault()));
    }
}
