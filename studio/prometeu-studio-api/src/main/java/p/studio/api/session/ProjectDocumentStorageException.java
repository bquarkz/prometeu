package p.studio.api.session;

/** A project cannot safely start its document recovery storage. */
public final class ProjectDocumentStorageException extends IllegalStateException {
    private final boolean unsupportedPlatform;

    public ProjectDocumentStorageException(
            String message, boolean unsupportedPlatform, Throwable cause) {
        super(message, cause);
        this.unsupportedPlatform = unsupportedPlatform;
    }

    public boolean unsupportedPlatform() {
        return unsupportedPlatform;
    }
}
