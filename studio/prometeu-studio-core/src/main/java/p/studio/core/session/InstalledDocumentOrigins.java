package p.studio.core.session;

import java.io.IOException;
import java.nio.file.Path;
import p.vfs.api.Vfs;

/** Transitional bridge for opaque SDK IDs; remove when catalog origins are session services. */
public interface InstalledDocumentOrigins {
    Vfs installedDocumentVfs();

    Path registerInstalledDocument(String sourceId) throws IOException;

    void releaseInstalledDocument(Path path);
}
