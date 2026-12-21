package p.studio.api.session;

/** Initial document and cancellation of its atomic text change subscription. */
public record ProjectTextObservation(ProjectDocuments.Document snapshot, Runnable unsubscribe) {}
