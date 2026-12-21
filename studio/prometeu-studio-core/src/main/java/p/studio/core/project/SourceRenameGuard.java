package p.studio.core.project;

import java.io.IOException;

@FunctionalInterface
interface SourceRenameGuard {
    void verify() throws IOException;
}
