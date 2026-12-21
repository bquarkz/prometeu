package p.studio.core.session;

record ProjectPendingNoMove(
        ProjectFileIntentReview review,
        long revision,
        byte[] layout,
        ProjectDocumentBinding binding) {}
