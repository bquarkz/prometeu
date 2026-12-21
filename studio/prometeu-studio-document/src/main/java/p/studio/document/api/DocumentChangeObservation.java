package p.studio.document.api;

/** Initial state and its atomically installed change subscription. */
public record DocumentChangeObservation(
        DocumentSnapshot snapshot, DocumentSubscription subscription) {}
