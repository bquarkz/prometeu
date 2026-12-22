package p.studio.api.assets;

import java.util.List;
import p.studio.api.session.ProjectDocuments;

public record AssetSourceRelocation(
        AssetSourceStatus status,
        String message,
        ProjectDocuments.WorkspaceEdit editors,
        List<ProjectDocuments.WorkspaceFileEdit> savedFiles) {
    public AssetSourceRelocation {
        savedFiles = List.copyOf(savedFiles);
    }
}
