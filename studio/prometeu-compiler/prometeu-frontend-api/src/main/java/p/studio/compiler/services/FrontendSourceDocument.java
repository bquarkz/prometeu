package p.studio.compiler.services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** A compiler-known source and the semantic context for exactly that content. */
public record FrontendSourceDocument(
        Path path,
        String text,
        String origin,
        String name,
        String languageId,
        boolean readOnly,
        FrontendEditorialContext context,
        List<OriginSpan> origins,
        String generationRevision) {
    public record OriginSpan(
            int startOffset,
            int endOffset,
            Path definitionPath,
            String jsonPointer,
            String assetUuid) {
        public OriginSpan(int startOffset, int endOffset, Path path, String pointer) {
            this(startOffset, endOffset, path, pointer, null);
        }
    }

    public FrontendSourceDocument(
            Path path,
            String text,
            String origin,
            String name,
            String languageId,
            boolean readOnly,
            FrontendEditorialContext context) {
        this(path, text, origin, name, languageId, readOnly, context, List.of(), "");
    }

    public FrontendSourceDocument {
        path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(name);
        Objects.requireNonNull(languageId);
        Objects.requireNonNull(context);
        origins = List.copyOf(origins);
        generationRevision = Objects.requireNonNull(generationRevision);
    }

    public String revision() {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            (generationRevision.isEmpty()
                                                            ? text
                                                            : text + "\n" + generationRevision)
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
