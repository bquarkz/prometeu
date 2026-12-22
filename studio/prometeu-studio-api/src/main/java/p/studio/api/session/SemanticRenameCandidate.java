package p.studio.api.session;

/** Opaque choice bound to the exact captured session and semantic inputs. */
public interface SemanticRenameCandidate {
    String label();

    String placeholder();
}
