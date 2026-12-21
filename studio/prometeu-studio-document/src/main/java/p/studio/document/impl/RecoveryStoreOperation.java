package p.studio.document.impl;

import java.io.IOException;

interface RecoveryStoreOperation<T> {
    T run() throws IOException;
}
