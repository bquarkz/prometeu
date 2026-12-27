package p.studio.compiler.source.diagnostics;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.tables.FileTableReader;

/** Compilation-owned capture. Callers supply their retention policy, not live paths. */
public final class ConsumedSources {
    private ConsumedSources() {}

    public record Source(
            int fileId,
            int projectId,
            String path,
            String logicalPath,
            String kind,
            String sha256,
            String text) {}

    private static String kind(SourceHandle source) {
        return switch (source.getProvenance()) {
            case SOURCE -> "source";
            case INSTALLED -> "sdk";
            case GENERATED -> "generated";
        };
    }

    public static List<Source> capture(
            FileTableReader files, int maxFileBytes, int maxFiles, long maxBytes) {
        var result = new ArrayList<Source>();
        long total = 128; // Capture identity/header metadata, in addition to each source record.
        for (var id : files.identifiers()) {
            if (result.size() >= maxFiles) throw unavailable("source count limit");
            var file = files.get(id);
            var observation =
                    file.observation(maxFileBytes)
                            .orElseThrow(() ->
                                    unavailable(
                                            "input was not captured: " + file.getRelativePath()));
            if (observation.mixedRevisions())
                throw unavailable("mixed input revisions: " + file.getRelativePath());
            byte[] bytes = observation.bytes();
            if (bytes.length > maxFileBytes)
                throw unavailable("source byte limit: " + file.getRelativePath());
            String path = file.getCanonPath().toString(),
                    logical = file.getRelativePath().toString();
            String kind = kind(file);
            // Fixed fields, both paths, hash and origin are included in the budget.
            total +=
                    bytes.length
                            + path.getBytes(StandardCharsets.UTF_8).length
                            + logical.getBytes(StandardCharsets.UTF_8).length
                            + 128L;
            if (total > maxBytes) throw unavailable("capture byte limit");
            final String text;
            try {
                text =
                        StandardCharsets.UTF_8
                                .newDecoder()
                                .decode(ByteBuffer.wrap(bytes))
                                .toString();
            } catch (CharacterCodingException invalid) {
                throw unavailable("invalid UTF-8: " + logical);
            }
            result.add(
                    new Source(
                            id.getId(),
                            file.getProjectId().getIndex(),
                            path,
                            logical,
                            kind,
                            observation.sha256(),
                            text));
        }
        return List.copyOf(result);
    }

    private static IllegalStateException unavailable(String reason) {
        return new IllegalStateException("Execution source capture unavailable: " + reason);
    }
}
