package p.studio.document.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/** Dispatches only to implementations that can verify private storage. */
final class PrivateStorage {
    private PrivateStorage() {}

    static void verify(Path path, Object key, boolean directory) throws IOException {
        switch (System.getProperty("os.name")) {
            case "Mac OS X" -> DarwinPrivateAcl.requireNone(path, key, directory);
            case "Linux" -> LinuxPrivateStorage.verify(path, key, directory);
            default -> throw new IOException("Private storage verification unavailable");
        }
    }

    static InputStream read(Path path, Object key) throws IOException {
        return switch (System.getProperty("os.name")) {
            case "Mac OS X" -> new DarwinVerifiedInputStream(path, key);
            case "Linux" -> LinuxPrivateStorage.read(path, key);
            default -> throw new IOException("Private storage reads unavailable");
        };
    }

    static void createDirectory(Path parent, String name) throws IOException {
        switch (System.getProperty("os.name")) {
            case "Mac OS X" -> DarwinPrivateDirectory.create(parent, name);
            case "Linux" -> LinuxPrivateStorage.create(parent, name);
            default -> throw new IOException("Private directory creation unavailable");
        }
    }
}
