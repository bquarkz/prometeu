package p.studio.document.api;

import java.io.IOException;

/** A durable publication executed while the selected document revisions are frozen. */
@FunctionalInterface
public interface CheckpointPublication {
    void publish() throws IOException;
}
