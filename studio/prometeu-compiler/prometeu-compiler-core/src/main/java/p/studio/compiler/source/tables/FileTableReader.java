package p.studio.compiler.source.tables;

import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.utilities.structures.ReadOnlyList;

public interface FileTableReader extends DenseTableReader<FileId, SourceHandle> {
    ReadOnlyList<FileId> getFiles(ProjectId projectId);
}
