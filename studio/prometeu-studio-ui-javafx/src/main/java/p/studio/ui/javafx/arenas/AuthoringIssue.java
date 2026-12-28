package p.studio.ui.javafx.arenas;

import java.nio.file.NoSuchFileException;
import p.studio.api.project.EditorScene.PrefabLink;
import p.studio.api.project.GameObjectDocument;

/** An active authoring problem; identity is independent of translated text. */
record AuthoringIssue(
        String context,
        String objectId,
        String objectName,
        String code,
        String behaviour,
        String field,
        String origin,
        String detail,
        PrefabLink prefab) {
    AuthoringIssue(
            String context,
            String objectId,
            String objectName,
            String code,
            String behaviour,
            String field,
            String origin,
            String detail) {
        this(context, objectId, objectName, code, behaviour, field, origin, detail, null);
    }

    static String documentFailure(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof NoSuchFileException) return "documentMissing";
            if (cause instanceof GameObjectDocument.InvalidDocument) return "documentInvalid";
        }
        return null;
    }

    String key() {
        return String.join(
                "\u0000",
                context,
                objectId == null ? "" : objectId,
                code,
                behaviour == null ? "" : behaviour,
                field == null ? "" : field,
                origin == null ? "" : origin);
    }
}
