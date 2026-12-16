package p.studio.compiler.utilities;

import java.io.IOException;

@FunctionalInterface
public interface SourceProvider {
    byte[] read() throws IOException;
}
