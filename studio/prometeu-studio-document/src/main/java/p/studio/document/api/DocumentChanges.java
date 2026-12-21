package p.studio.document.api;

import java.util.Objects;
import java.util.function.Consumer;

/** Adapts atomic snapshot observations into ordered text changes. */
final class DocumentChanges {
    private DocumentChanges() {}

    static DocumentChangeObservation observe(
            TextDocument document, Consumer<DocumentChange> listener) {
        Objects.requireNonNull(listener);
        var lock = new Object();
        var previous = new DocumentSnapshot[1];
        synchronized (lock) {
            var observation =
                    document.observeWithSnapshot(snapshot -> {
                        synchronized (lock) {
                            var old = previous[0];
                            if (old == null || snapshot.revision() < old.revision()) return;
                            if (snapshot.key().equals(old.key())
                                    && snapshot.revision() == old.revision()) return;
                            previous[0] = snapshot;
                            if (snapshot.text().equals(old.text())
                                    && snapshot.key().equals(old.key())) return;
                            boolean reset =
                                    !snapshot.key().equals(old.key())
                                            || snapshot.revision() != old.revision() + 1;
                            int start = 0;
                            int oldEnd = old.text().length();
                            int newEnd = snapshot.text().length();
                            if (!reset) {
                                while (start < oldEnd
                                        && start < newEnd
                                        && old.text().charAt(start)
                                                == snapshot.text().charAt(start)) start++;
                                if (start > 0
                                        && start < oldEnd
                                        && Character.isLowSurrogate(old.text().charAt(start)))
                                    start--;
                                while (oldEnd > start
                                        && newEnd > start
                                        && old.text().charAt(oldEnd - 1)
                                                == snapshot.text().charAt(newEnd - 1)) {
                                    oldEnd--;
                                    newEnd--;
                                }
                                if (oldEnd < old.text().length()
                                        && oldEnd > start
                                        && Character.isLowSurrogate(old.text().charAt(oldEnd))) {
                                    oldEnd++;
                                    newEnd++;
                                }
                            }
                            listener.accept(
                                    new DocumentChange(
                                            snapshot.key(),
                                            old.revision(),
                                            snapshot.revision(),
                                            start,
                                            old.text().substring(start, oldEnd),
                                            snapshot.text().substring(start, newEnd),
                                            reset));
                        }
                    });
            previous[0] = observation.snapshot();
            return new DocumentChangeObservation(
                    observation.snapshot(), observation.subscription());
        }
    }
}
