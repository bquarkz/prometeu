package p.vfs.impl;

import java.io.IOException;
import java.io.InputStream;

/** An opaque catalogue member, reopenable without a local filesystem path. */
public interface CatalogVfsSource {
    String id();

    InputStream open() throws IOException;
}
