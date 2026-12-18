package p.studio.compiler.source.diagnostics;

/** Evidence supplied by the detecting boundary, never inferred from message text. */
public enum FailureKind {
    PROGRAM_REJECTION("program-rejection"),
    INTERNAL_FAILURE("internal-failure"),
    VERIFICATION_LIMIT("verification-limit"),
    INFRASTRUCTURE_FAILURE("infrastructure-failure"),
    UNKNOWN("unknown");

    private final String id;

    FailureKind(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }
}
