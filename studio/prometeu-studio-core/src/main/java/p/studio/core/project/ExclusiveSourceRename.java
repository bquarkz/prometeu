package p.studio.core.project;

import java.io.IOException;
import java.nio.file.Path;

/** Selects the platform-specific operations missing from SecureDirectoryStream. */
final class ExclusiveSourceRename {
    private ExclusiveSourceRename() {}

    private static boolean linux() {
        return "Linux".equals(System.getProperty("os.name"));
    }

    static void requireSupported() {
        if (linux()) LinuxSourceNative.requireSupported();
        else DarwinSourceNative.requireSupported();
    }

    static void publish(
            Path parent,
            Object directoryKey,
            Path staging,
            Path destination,
            SourceRenameGuard guard)
            throws IOException {
        if (linux()) LinuxSourceNative.publish(parent, directoryKey, staging, destination, guard);
        else DarwinSourceNative.publish(parent, directoryKey, staging, destination, guard);
    }

    static void move(
            Path sourceParent,
            Object sourceKey,
            Path source,
            Path destinationParent,
            Object destinationKey,
            Path destination,
            SourceRenameGuard guard)
            throws IOException {
        if (linux())
            LinuxSourceNative.move(
                    sourceParent,
                    sourceKey,
                    source,
                    destinationParent,
                    destinationKey,
                    destination,
                    guard);
        else
            DarwinSourceNative.move(
                    sourceParent,
                    sourceKey,
                    source,
                    destinationParent,
                    destinationKey,
                    destination,
                    guard);
    }

    static void makePrivateDirectory(Path parent, Object directoryKey, String name)
            throws IOException {
        if (linux()) LinuxSourceNative.makePrivateDirectory(parent, directoryKey, name);
        else DarwinSourceNative.makePrivateDirectory(parent, directoryKey, name);
    }

    static void requireNoExtendedAcl(Path path, Object key, boolean directory) throws IOException {
        if (linux()) LinuxSourceNative.requireNoExtendedAcl(path, key);
        else DarwinSourceNative.requireNoExtendedAcl(path, key, directory);
    }

    static void requireLockAccess(Path path, Object key) throws IOException {
        if (linux()) LinuxSourceNative.requireNoExtendedAcl(path, key);
        else DarwinSourceNative.requireSupported();
    }
}
