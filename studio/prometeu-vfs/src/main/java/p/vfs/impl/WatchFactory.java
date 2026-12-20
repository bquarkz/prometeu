package p.vfs.impl;

import java.io.IOException;
import java.nio.file.WatchService;

@FunctionalInterface
interface WatchFactory {
    WatchService open() throws IOException;
}
