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
        String generationRevision,
        String moduleProject,
        List<String> modulePath,
        FrontendSourceRole sourceRole) {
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
            FrontendEditorialContext context,
            List<OriginSpan> origins,
            String generationRevision,
            String moduleProject,
            List<String> modulePath) {
        this(
                path,
                text,
                origin,
                name,
                languageId,
                readOnly,
                context,
                origins,
                generationRevision,
                moduleProject,
                modulePath,
                FrontendSourceRole.UNKNOWN);
    }

    public FrontendSourceDocument(
            Path path,
            String text,
            String origin,
            String name,
            String languageId,
            boolean readOnly,
            FrontendEditorialContext context,
            List<OriginSpan> origins,
            String generationRevision) {
        this(
                path,
                text,
                origin,
                name,
                languageId,
                readOnly,
                context,
                origins,
                generationRevision,
                null,
                List.of());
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
        modulePath = List.copyOf(modulePath);
        sourceRole = Objects.requireNonNull(sourceRole);
        if (moduleProject == null && !modulePath.isEmpty()) {
            throw new IllegalArgumentException("module path requires a project");
        }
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
