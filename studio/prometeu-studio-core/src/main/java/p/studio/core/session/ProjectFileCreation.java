package p.studio.core.session;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ResourceEditDescription;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalRecoveryStore;

/** Exclusive creation with a durable unresolved intent before publication. */
final class ProjectFileCreation {
    private final DefaultDocumentSession documents;
    private final TransactionalRecoveryStore recovery;
    private final ProjectSourceFileReader files;

    ProjectFileCreation(
            DefaultDocumentSession documents,
            TransactionalRecoveryStore recovery,
            ProjectSourceFileReader files) {
        this.documents = documents;
        this.recovery = recovery;
        this.files = files;
    }

    synchronized ProjectDocuments.FileResult create(
            String path, String text, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean())
            return result(
                    ProjectDocuments.SaveStatus.CANCELLED,
                    path,
                    "",
                    ProjectDocuments.FileEffect.NONE);
        try {
            var id = files.newSourceId(path);
            var result = new ProjectDocuments.FileResult[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (documents.hasOpen(new DocumentKey("project", Path.of(path)))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        if (!recovery.fileIntents().isEmpty()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        files.prepareDestination(path, cancelled);
                        if (cancelled.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CANCELLED,
                                            path,
                                            id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        var published = new ProjectSourceFileReader.Creation[1];
                        try {
                            recovery.publishFileIntent(
                                    ("create\n" + path).getBytes(StandardCharsets.UTF_8),
                                    () -> {
                                        published[0] =
                                                files.createForMutation(path, text, cancelled);
                                        return true;
                                    });
                            result[0] =
                                    new ProjectDocuments.FileResult(
                                            ProjectDocuments.SaveStatus.SAVED,
                                            "",
                                            ProjectDocuments.FileEffect.CREATED,
                                            path,
                                            id,
                                            Optional.of(
                                                    new ProjectFileCreationUndo(
                                                            this, path, id, published[0])));
                        } catch (IOException | RuntimeException failure) {
                            boolean effect =
                                    published[0] != null
                                            || failure
                                                            instanceof
                                                            ProjectSourceFileReader.WriteFailure
                                                                    write
                                                    && write.creation() != null;
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            path,
                                            id,
                                            effect
                                                    ? ProjectDocuments.FileEffect.CREATED
                                                    : ProjectDocuments.FileEffect.NONE);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.STALE,
                            path,
                            id,
                            ProjectDocuments.FileEffect.NONE)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED, path, "", ProjectDocuments.FileEffect.NONE);
        }
    }

    synchronized ProjectDocuments.FileResult undo(
            ProjectDocuments.FileUndo token,
            BooleanSupplier noOpenBindings,
            BooleanSupplier cancelled) {
        if (!(token instanceof ProjectFileCreationUndo undo) || undo.owner != this || undo.used)
            return result(
                    ProjectDocuments.SaveStatus.STALE, "", "", ProjectDocuments.FileEffect.NONE);
        try {
            var result = new ProjectDocuments.FileResult[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (cancelled.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CANCELLED,
                                            undo.path,
                                            undo.id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        if (!noOpenBindings.getAsBoolean()) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            undo.path,
                                            undo.id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        if (documents.hasOpen(new DocumentKey("project", Path.of(undo.path)))) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.BUSY,
                                            undo.path,
                                            undo.id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        var original = files.observeForDelete(undo.path, "text", cancelled);
                        if (!undo.creation.matches(original)) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.CONFLICT,
                                            undo.path,
                                            undo.id,
                                            ProjectDocuments.FileEffect.NONE);
                            return;
                        }
                        var removal = new ProjectSourceFileReader.Removal[1];
                        try {
                            boolean verified =
                                    recovery.publishFileIntent(
                                            ("undo-create\n" + undo.path)
                                                    .getBytes(StandardCharsets.UTF_8),
                                            () -> {
                                                removal[0] = files.delete(original, cancelled);
                                                undo.used = true;
                                                return removal[0]
                                                        == ProjectSourceFileReader.Removal.REMOVED;
                                            });
                            if (verified) {
                                result[0] =
                                        result(
                                                ProjectDocuments.SaveStatus.SAVED,
                                                undo.path,
                                                undo.id,
                                                ProjectDocuments.FileEffect.DELETED);
                            } else {
                                result[0] =
                                        result(
                                                ProjectDocuments.SaveStatus.UNCERTAIN,
                                                undo.path,
                                                undo.id,
                                                ProjectDocuments.FileEffect.DELETED);
                            }
                        } catch (IOException | RuntimeException failure) {
                            result[0] =
                                    result(
                                            ProjectDocuments.SaveStatus.UNCERTAIN,
                                            undo.path,
                                            undo.id,
                                            removal[0] == null
                                                    ? ProjectDocuments.FileEffect.NONE
                                                    : ProjectDocuments.FileEffect.DELETED);
                        }
                    });
            return result[0] == null
                    ? result(
                            ProjectDocuments.SaveStatus.STALE,
                            undo.path,
                            undo.id,
                            ProjectDocuments.FileEffect.NONE)
                    : result[0];
        } catch (IOException | RuntimeException failure) {
            return result(
                    ProjectDocuments.SaveStatus.FAILED,
                    undo.path,
                    undo.id,
                    ProjectDocuments.FileEffect.NONE);
        }
    }

    synchronized List<ProjectDocuments.FileIntentReview> review(BooleanSupplier cancelled)
            throws IOException {
        var reviews = new ArrayList<ProjectDocuments.FileIntentReview>();
        for (var entry : recovery.fileIntents().entrySet()) {
            if (cancelled.getAsBoolean()) throw new IOException("Review cancelled");
            var raw = entry.getValue();
            var resource = resourceReview(entry.getKey(), raw, cancelled);
            if (resource != null) {
                reviews.add(resource);
                continue;
            }
            var value = new String(raw, StandardCharsets.UTF_8);
            if (!Arrays.equals(value.getBytes(StandardCharsets.UTF_8), raw))
                throw new IOException("Invalid file intent encoding");
            int separator = value.indexOf('\n');
            if (separator <= 0) throw new IOException("Invalid file intent");
            var operation = value.substring(0, separator);
            var path = value.substring(separator + 1);
            String destination = null;
            if (operation.equals("move")) {
                var parts = path.split("\n", -1);
                if (parts.length != 2) throw new IOException("Invalid move intent");
                try {
                    path = decodeMovePath(parts[0]);
                    destination = decodeMovePath(parts[1]);
                } catch (IllegalArgumentException failure) {
                    throw new IOException("Invalid move intent", failure);
                }
            }
            if (!operation.equals("create")
                    && !operation.equals("undo-create")
                    && !operation.equals("delete")
                    && !operation.equals("restore")
                    && !operation.equals("move")) throw new IOException("Unknown file intent");
            var read = files.read(path, "text", cancelled);
            ProjectSourceFileReader.LocalSource observed = null;
            ProjectSourceFileReader.VacantDestination vacant = null;
            if (read instanceof Snapshot) observed = files.observeForEdit(path, "text", cancelled);
            else vacant = files.prepareDestination(path, cancelled);
            ProjectSourceFileReader.LocalSource destinationObserved = null;
            ProjectSourceFileReader.VacantDestination destinationVacant = null;
            if (destination != null) {
                var target = files.read(destination, "text", cancelled);
                if (target instanceof Snapshot)
                    destinationObserved = files.observeForEdit(destination, "text", cancelled);
                else destinationVacant = files.prepareDestination(destination, cancelled);
            }
            reviews.add(
                    new ProjectFileIntentReview(
                            this,
                            entry.getKey(),
                            operation,
                            path,
                            entry.getValue(),
                            observed,
                            vacant,
                            destination,
                            destinationObserved,
                            destinationVacant));
        }
        return List.copyOf(reviews);
    }

    private ProjectResourceIntentReview resourceReview(
            UUID id, byte[] raw, BooleanSupplier cancelled) throws IOException {
        for (var stage : List.of("resource-prepared", "resource-adopt")) {
            var prefix = (stage + "\n").getBytes(StandardCharsets.UTF_8);
            if (raw.length < prefix.length
                    || !Arrays.equals(Arrays.copyOf(raw, prefix.length), prefix)) continue;
            var description =
                    ResourceEditDescription.decode(
                            Arrays.copyOfRange(raw, prefix.length, raw.length));
            var before = recovery.snapshot();
            var observation = new ProjectResourceObserver(files).observe(description, cancelled);
            var after = recovery.snapshot();
            if (before.revision() != after.revision()
                    || !Arrays.equals(before.layout(), after.layout()))
                throw new IOException("Resource recovery changed during review");
            return new ProjectResourceIntentReview(
                    id, stage, description, observation, before.revision(), before.layout());
        }
        return null;
    }

    private static String decodeMovePath(String encoded) throws IOException {
        var bytes = Base64.getDecoder().decode(encoded);
        var decoded = new String(bytes, StandardCharsets.UTF_8);
        if (!Arrays.equals(bytes, decoded.getBytes(StandardCharsets.UTF_8)))
            throw new IOException("Invalid move path encoding");
        return decoded;
    }

    synchronized boolean resolve(
            ProjectDocuments.FileIntentReview input, BooleanSupplier cancelled) {
        if (!(input instanceof ProjectFileIntentReview review) || review.owner() != this)
            return false;
        // Move review must reconcile both endpoints and the document identity atomically.
        if (review.operation().equals("move")) return false;
        try {
            var accepted = new boolean[1];
            documents.checkpoint(
                    Map.of(),
                    () -> {
                        if (cancelled.getAsBoolean()
                                || documents.hasOpen(
                                        new DocumentKey("project", Path.of(review.path())))) return;
                        if (!Arrays.equals(
                                recovery.fileIntents().get(review.id()), review.intent())) return;
                        if (review.observed() != null) {
                            var now = files.observeForEdit(review.path(), "text", cancelled);
                            if (!ProjectSourceFileReader.sameBaseline(review.observed(), now))
                                return;
                        } else if (!review.vacant()
                                .equals(files.prepareDestination(review.path(), cancelled))) return;
                        if (review.destination() != null) {
                            if (documents.hasOpen(
                                    new DocumentKey("project", Path.of(review.destination()))))
                                return;
                            if (review.destinationObserved() != null) {
                                var now =
                                        files.observeForEdit(
                                                review.destination(), "text", cancelled);
                                if (!ProjectSourceFileReader.sameBaseline(
                                        review.destinationObserved(), now)) return;
                            } else if (!review.destinationVacant()
                                    .equals(
                                            files.prepareDestination(
                                                    review.destination(), cancelled))) return;
                        }
                        recovery.completeFileIntent(review.id());
                        accepted[0] = true;
                    });
            return accepted[0];
        } catch (IOException | RuntimeException failure) {
            return false;
        }
    }

    private static ProjectDocuments.FileResult result(
            ProjectDocuments.SaveStatus status,
            String path,
            String id,
            ProjectDocuments.FileEffect effect) {
        return new ProjectDocuments.FileResult(
                status, status.name(), effect, path, id, Optional.empty());
    }
}
