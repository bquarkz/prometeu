package p.studio.document.impl;

import java.io.IOException;

/** An effect or adoption performed while the recovery journal is locked. */
@FunctionalInterface
public interface FilePublication {
    /** Return false to retain the intent for review. */
    boolean publish() throws IOException;
}
