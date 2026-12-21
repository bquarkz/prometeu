package p.studio.core.session;

import java.nio.file.attribute.FileTime;

/** A bounded observation of one resource entry. */
record ProjectResourceEntry(
        String kind, Object fileKey, long size, FileTime modified, String content) {}
