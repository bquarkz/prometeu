package p.vfs.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import p.vfs.api.VfsEvent;
import p.vfs.api.VfsSubscription;

/** Ordered caller-drained delivery; state changes use the owning VFS monitor. */
final class CatalogVfsEvents {
    private final Object monitor;
    private final Set<Consumer<VfsEvent>> listeners = new HashSet<>();
    private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
    private boolean closed;
    private boolean delivering;

    CatalogVfsEvents(Object monitor) {
        this.monitor = monitor;
    }

    VfsSubscription register(Consumer<VfsEvent> listener) {
        Consumer<VfsEvent> registration = listener::accept;
        listeners.add(registration);
        return () -> {
            synchronized (monitor) {
                listeners.remove(registration);
            }
        };
    }

    void enqueue(VfsEvent event) {
        var targets = new ArrayList<>(listeners);
        pending.add(() -> {
            for (var listener : targets) {
                synchronized (monitor) {
                    if (closed || !listeners.contains(listener)) continue;
                }
                try {
                    listener.accept(event);
                } catch (RuntimeException ignored) {
                }
            }
        });
    }

    void deliver() {
        synchronized (monitor) {
            if (delivering || closed) return;
            delivering = true;
        }
        try {
            while (true) {
                Runnable event;
                synchronized (monitor) {
                    event = pending.poll();
                    if (event == null || closed) {
                        delivering = false;
                        return;
                    }
                }
                event.run();
            }
        } catch (Error error) {
            synchronized (monitor) {
                delivering = false;
            }
            throw error;
        }
    }

    void close() {
        closed = true;
        listeners.clear();
        pending.clear();
    }
}
