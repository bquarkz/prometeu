package p.vfs.impl;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** Loads the current catalogue indexed by unique relative presentation paths. */
@FunctionalInterface
public interface CatalogVfsLoader {
    Map<Path, CatalogVfsSource> load() throws IOException;
}
