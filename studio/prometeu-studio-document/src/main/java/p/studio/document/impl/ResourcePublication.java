package p.studio.document.impl;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;

/** Publishes a resource transaction and captures its resulting document recovery states. */
@FunctionalInterface
public interface ResourcePublication {
    Map<DocumentKey, Optional<Draft>> publish() throws IOException;
}
