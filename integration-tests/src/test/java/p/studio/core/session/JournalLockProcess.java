package p.studio.core.session;

import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Helper process for verifying the operating-system recovery journal lock. */
public final class JournalLockProcess {
    private JournalLockProcess() {}

    public static void main(String[] args) throws Exception {
        try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
                var lock = channel.tryLock()) {
            System.out.println(lock == null ? "occupied" : "available");
        }
    }
}
