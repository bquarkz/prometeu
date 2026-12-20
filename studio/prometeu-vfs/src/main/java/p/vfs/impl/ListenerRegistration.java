package p.vfs.impl;

import java.util.function.Consumer;
import p.vfs.api.VfsEvent;

final class ListenerRegistration {
    final Consumer<VfsEvent> callback;
    boolean active = true;

    ListenerRegistration(Consumer<VfsEvent> callback) {
        this.callback = callback;
    }
}
