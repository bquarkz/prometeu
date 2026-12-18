package p.studio.core.runtime;

/** Normal Stop was refused to preserve pending/unsaved game data. The connection stays alive. */
public final class RuntimeStopRefusedException extends RuntimeException {
    public RuntimeStopRefusedException(String message) {
        super(message);
    }
}
