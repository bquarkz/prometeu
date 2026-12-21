package p.studio.api.session;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

/** Read-only project inputs bound to an observed VFS revision. */
public interface ProjectAnalysisInputs {
    Object identity();

    Object sessionIdentity();

    AutoCloseable onClose(Runnable callback);

    Path projectRoot();

    Set<Path> files();

    Set<Path> symbolicLinks();

    byte[] read(Path relativePath) throws IOException;
}
