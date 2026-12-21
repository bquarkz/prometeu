package p.studio.document.impl;

import java.nio.file.Path;

/** Child process used to verify recovery lock exclusion. */
public final class RecoveryLockProcess {
    public static void main(String[] args) throws Exception {
        var store = new TransactionalRecoveryStore(Path.of(args[0]));
        System.out.println("ready");
        System.out.flush();
        System.out.println(store.fileIntents().size());
    }
}
