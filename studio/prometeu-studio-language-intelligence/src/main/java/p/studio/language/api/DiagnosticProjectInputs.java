package p.studio.language.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

public interface DiagnosticProjectInputs {
    Object identity();

    Object sessionIdentity();

    AutoCloseable onClose(Runnable callback);

    Path projectRoot();

    Set<Path> files();

    Set<Path> symbolicLinks();

    byte[] read(Path relativePath) throws IOException;
}
