package p.studio.compiler.source.diagnostics;

import java.util.LinkedHashMap;
import java.util.Map;
import p.studio.compiler.source.tables.FileTableReader;

/** Compilation-local identity only. Paths and timestamps do not establish a content revision. */
public record SourceReference(
        int fileId,
        int projectId,
        String canonicalPath,
        String relativePath,
        String sha256,
        boolean mixedRevisions) {
    public SourceReference(int fileId, int projectId, String canonicalPath, String relativePath) {
        this(fileId, projectId, canonicalPath, relativePath, null, false);
    }

    public static Map<Integer, SourceReference> snapshot(FileTableReader files) {
        if (files == null) return Map.of();
        var result = new LinkedHashMap<Integer, SourceReference>();
        for (var id : files.identifiers()) {
            var file = files.get(id);
            if (file == null) continue;
            result.put(
                    id.getId(),
                    new SourceReference(
                            id.getId(),
                            file.getProjectId().getIndex(),
                            file.getCanonPath().toString(),
                            file.getRelativePath().toString(),
                            file.observedSha256(),
                            file.mixedRevisions()));
        }
        return Map.copyOf(result);
    }
}
