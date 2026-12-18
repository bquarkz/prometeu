package p.animation;

/** A validation occurrence and the authoring subsystem that emitted it, when known. */
public record AnimationDiagnostic(String code, String pointer, String message, String module) {
    public AnimationDiagnostic(String code, String pointer, String message) {
        this(code, pointer, message, null);
    }
}
