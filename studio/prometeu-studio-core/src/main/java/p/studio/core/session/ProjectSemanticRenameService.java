package p.studio.core.session;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import p.studio.api.session.*;
import p.studio.api.session.ProjectDocuments.*;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.language.api.*;

/** Session-scoped rename analysis, bound to the captured source view. */
final class ProjectSemanticRenameService implements ProjectSemanticRename {
    private final java.util.Set<WorkspaceEditPreview> previews =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private final List<ProjectRenameHistoryEntry> commands = new ArrayList<>();
    private int cursor;
    private boolean historyUnsafe;
    private final ProjectHighlightContext context;
    private final ProjectDocuments documents;
    private final Function<String, Optional<RenameLanguage>> languages;

    ProjectSemanticRenameService(
            ProjectHighlightContext context,
            ProjectDocuments documents,
            Function<String, Optional<RenameLanguage>> languages) {
        this.context = context;
        this.documents = documents;
        this.languages = languages;
    }

    public SemanticRenameIdentification identify(
            Document document, Position position, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean())
            return identification(SemanticRenameStatus.CANCELLED, "Cancelled");
        var capture = ProjectRenameCapture.capture(context, document, position, cancelled);
        if (capture.isEmpty())
            return identification(
                    cancelled.getAsBoolean()
                            ? SemanticRenameStatus.CANCELLED
                            : SemanticRenameStatus.STALE,
                    "Source view unavailable");
        var view = capture.orElseThrow().view();
        var language = languages.apply(view.targetSource().languageId());
        if (language.isEmpty())
            return identification(SemanticRenameStatus.UNAVAILABLE, "Rename unavailable");
        var result = language.orElseThrow().identify(capture.orElseThrow().snapshot(), cancelled);
        if (cancelled.getAsBoolean())
            return identification(SemanticRenameStatus.CANCELLED, "Cancelled");
        if (!context.isCurrent(view))
            return identification(SemanticRenameStatus.STALE, "Source view changed");
        if (result.status() != RenameStatus.COMPLETE
                && result.status() != RenameStatus.CHOICE_REQUIRED)
            return identification(status(result.status()), result.status().name());
        var candidates = new ArrayList<SemanticRenameCandidate>();
        for (var target : result.candidates()) {
            var source =
                    view.sources().stream()
                            .filter(s -> s.path().equals(target.sourceKey()))
                            .findFirst();
            if (source.isEmpty() || target.endUtf16() > source.orElseThrow().text().length())
                return identification(SemanticRenameStatus.FAILED, "Invalid declaration");
            candidates.add(
                    new ProjectRenameCandidate(
                            this,
                            capture.orElseThrow(),
                            language.orElseThrow(),
                            target,
                            source.orElseThrow()
                                    .text()
                                    .substring(target.startUtf16(), target.endUtf16())));
        }
        return new SemanticRenameIdentification(
                candidates.isEmpty() ? SemanticRenameStatus.NO_SYMBOL : SemanticRenameStatus.READY,
                "",
                candidates,
                result.occurrenceStart(),
                result.occurrenceEnd());
    }

    public SemanticRenameReview analyze(
            SemanticRenameCandidate selected, String newName, BooleanSupplier cancelled) {
        if (!(selected instanceof ProjectRenameCandidate candidate) || candidate.owner() != this)
            return review(SemanticRenameStatus.STALE, "Candidate expired");
        var view = candidate.capture().view();
        if (cancelled.getAsBoolean()) return review(SemanticRenameStatus.CANCELLED, "Cancelled");
        if (!context.isCurrent(view))
            return review(SemanticRenameStatus.STALE, "Source view changed");
        var result =
                candidate
                        .language()
                        .analyze(
                                candidate.capture().snapshot(),
                                candidate.target(),
                                newName,
                                cancelled);
        if (cancelled.getAsBoolean()) return review(SemanticRenameStatus.CANCELLED, "Cancelled");
        if (!context.isCurrent(view))
            return review(SemanticRenameStatus.STALE, "Source view changed");
        if (result.status() != RenameStatus.COMPLETE)
            return review(status(result.status()), String.join("\n", result.conflicts()));
        var edits = new LinkedHashMap<ProjectHighlightSource, List<WorkspaceTextEdit>>();
        for (var edit : result.edits()) {
            var source =
                    view.sources().stream()
                            .filter(s -> s.path().equals(edit.sourceKey()))
                            .findFirst();
            if (source.isEmpty()) return review(SemanticRenameStatus.FAILED, "Unknown source");
            var s = source.orElseThrow();
            if (s.readOnly()) return review(SemanticRenameStatus.READ_ONLY, "Read-only source");
            if (!s.origin().equals("PROJECT")
                    || edit.startUtf16() < 0
                    || edit.endUtf16() < edit.startUtf16()
                    || edit.endUtf16() > s.text().length()
                    || !s.text()
                            .substring(edit.startUtf16(), edit.endUtf16())
                            .equals(edit.expectedText()))
                return review(SemanticRenameStatus.FAILED, "Invalid edit");
            edits.computeIfAbsent(s, ignored -> new ArrayList<>())
                    .add(
                            new WorkspaceTextEdit(
                                    ProjectRenameCapture.editorOffset(s.text(), edit.startUtf16()),
                                    ProjectRenameCapture.editorOffset(s.text(), edit.endUtf16()),
                                    edit.replacementText()));
        }
        var files = new ArrayList<WorkspaceFileEdit>();
        if (!(view instanceof ProjectHighlightCapturedView captured))
            return review(SemanticRenameStatus.INCOMPLETE, "Workspace inventory unavailable");
        if (!(documents instanceof ProjectDocumentAdapter adapter))
            return review(SemanticRenameStatus.INCOMPLETE, "Workspace inventory unavailable");
        var open = adapter.languageDocuments();
        var saved = new ArrayList<WorkspaceFileEdit>();
        for (var entry : edits.entrySet()) {
            var s = entry.getKey();
            var sorted =
                    entry.getValue().stream()
                            .sorted(java.util.Comparator.comparingInt(WorkspaceTextEdit::start))
                            .toList();
            int end = -1;
            for (var edit : sorted) {
                if (edit.start() < end)
                    return review(SemanticRenameStatus.FAILED, "Overlapping edits");
                end = edit.end();
            }
            var inputs = view.projectInputs();
            if (inputs.isEmpty()
                    || !s.path()
                            .startsWith(
                                    inputs.orElseThrow()
                                            .projectRoot()
                                            .toAbsolutePath()
                                            .normalize()))
                return review(SemanticRenameStatus.INCOMPLETE, "Source outside project");
            var relative =
                    inputs.orElseThrow()
                            .projectRoot()
                            .toAbsolutePath()
                            .normalize()
                            .relativize(s.path())
                            .toString();
            var file =
                    new WorkspaceFileEdit(
                            relative,
                            p.studio.core.project.SourceText.editorText(s.text()),
                            sorted);
            files.add(file);
            if (s.openDocument().isEmpty()) saved.add(file);
        }
        var prepared =
                documents.prepareWorkspaceEdit(
                        new WorkspaceEdit(
                                open, files, saved, c -> context.isCurrentOnDisk(view, c)),
                        cancelled);
        if (cancelled.getAsBoolean()) return review(SemanticRenameStatus.CANCELLED, "Cancelled");
        if (prepared instanceof WorkspaceEditPreview preview && context.isCurrent(view)) {
            synchronized (previews) {
                previews.add(preview);
            }
            return new SemanticRenameReview(SemanticRenameStatus.READY, "", preview);
        }
        return review(
                SemanticRenameStatus.STALE,
                prepared instanceof WorkspaceEditProblem problem
                        ? problem.message()
                        : "Source view changed");
    }

    private static SemanticRenameStatus status(RenameStatus status) {
        return switch (status) {
            case COMPLETE, CHOICE_REQUIRED -> SemanticRenameStatus.READY;
            default -> SemanticRenameStatus.valueOf(status.name());
        };
    }

    private static SemanticRenameIdentification identification(SemanticRenameStatus s, String m) {
        return new SemanticRenameIdentification(s, m, List.of());
    }

    private static SemanticRenameReview review(SemanticRenameStatus s, String m) {
        return new SemanticRenameReview(s, m, null);
    }

    private WorkspaceEditResult unavailable() {
        return new WorkspaceEditResult(
                WorkspaceEditStatus.UNSUPPORTED, "Rename publication unavailable", List.of());
    }

    public synchronized WorkspaceEditResult apply(
            WorkspaceEditPreview preview, BooleanSupplier cancelled) {
        synchronized (previews) {
            if (!previews.remove(preview))
                return new WorkspaceEditResult(
                        WorkspaceEditStatus.STALE, "Preview expired", List.of());
        }
        if (!(documents instanceof ProjectDocumentAdapter adapter)) return unavailable();
        var publication = adapter.publishSemanticRename(preview, cancelled);
        if (publication.command() != null) {
            commands.subList(cursor, commands.size()).clear();
            var linked = new java.util.HashSet<String>();
            for (var item : publication.command().entries()) {
                for (int i = cursor - 1; i >= 0; i--) {
                    var prior =
                            commands.get(i).current().entries().stream()
                                    .filter(e -> e.path().equals(item.path()))
                                    .findFirst();
                    if (prior.isEmpty()) continue;
                    var previous = prior.orElseThrow();
                    if (previous.editor() == item.editor()
                            && p.studio.core.project.ProjectSourceFileReader.sameBaseline(
                                    previous.afterFile(), item.beforeFile())
                            && java.util.Objects.equals(
                                    previous.afterDocument(), item.beforeDocument()))
                        linked.add(item.path());
                    break;
                }
            }
            commands.add(
                    new ProjectRenameHistoryEntry(
                            publication.command(),
                            publication.command(),
                            java.util.Set.copyOf(linked)));
            cursor++;
            historyUnsafe = false;
        }
        return publication.result();
    }

    private ProjectRenameHistoryEntry command(boolean redo) {
        int index = redo ? cursor : cursor - 1;
        return index < 0 || index >= commands.size() ? null : commands.get(index);
    }

    public synchronized SemanticRenameHistoryAction historyAction(Document document, boolean redo) {
        var entry = command(redo);
        if (entry == null) return SemanticRenameHistoryAction.NATIVE;
        for (var item : entry.current().entries()) {
            var after = item.afterDocument();
            if (after != null && after.sourceId().equals(document.sourceId()))
                return historyUnsafe
                        ? SemanticRenameHistoryAction.BLOCKED
                        : document.text().equals(after.text())
                                ? SemanticRenameHistoryAction.SHARED
                                : SemanticRenameHistoryAction.NATIVE;
        }
        return SemanticRenameHistoryAction.NATIVE;
    }

    public synchronized Optional<SemanticRenameHistory> history(boolean redo) {
        var entry = command(redo);
        if (entry == null) return Optional.empty();
        return Optional.of(
                new SemanticRenameHistory(
                        entry.original().id().toString(),
                        entry.current().entries().stream()
                                .filter(item -> item.editor() != null)
                                .map(item -> item.editor().snapshot())
                                .toList()));
    }

    private WorkspaceEditResult replay(boolean redo, BooleanSupplier cancelled) {
        var entry = command(redo);
        if (entry == null
                || !(documents instanceof ProjectDocumentAdapter adapter)
                || historyUnsafe) return unavailable();
        var publication =
                adapter.replaySemanticRename(entry.original(), entry.current(), redo, cancelled);
        if (publication.command() != null) {
            int index = redo ? cursor : cursor - 1;
            commands.set(
                    index,
                    new ProjectRenameHistoryEntry(
                            entry.original(), publication.command(), entry.linked()));
            cursor += redo ? 1 : -1;
            var pending = new java.util.HashSet<String>();
            publication.command().entries().forEach(item -> pending.add(item.path()));
            if (!redo) pending.retainAll(entry.linked());
            for (int adjacent = redo ? cursor : cursor - 1;
                    adjacent >= 0 && adjacent < commands.size() && !pending.isEmpty();
                    adjacent += redo ? 1 : -1)
                rebase(adjacent, publication.command(), pending, redo);
        } else if (publication.result().status() == WorkspaceEditStatus.UNCERTAIN)
            historyUnsafe = true;
        return publication.result();
    }

    private void rebase(
            int index,
            ProjectRenameCommand published,
            java.util.Set<String> pending,
            boolean redo) {
        var neighbour = commands.get(index);
        var rebased = new ArrayList<ProjectRenameCommandEntry>();
        for (var old : neighbour.current().entries()) {
            if (!pending.remove(old.path())) {
                rebased.add(old);
                continue;
            }
            if (redo && !neighbour.linked().contains(old.path())) {
                rebased.add(old);
                continue;
            }
            var replacement =
                    published.entries().stream()
                            .filter(item -> item.path().equals(old.path()))
                            .filter(item -> item.editor() == old.editor())
                            .filter(item ->
                                    item.afterFile()
                                            .snapshot()
                                            .text()
                                            .equals(old.afterFile().snapshot().text()))
                            .filter(item ->
                                    old.afterDocument() == null
                                            || item.afterDocument() != null
                                                    && item.afterDocument()
                                                            .sourceId()
                                                            .equals(old.afterDocument().sourceId())
                                                    && item.afterDocument()
                                                            .text()
                                                            .equals(old.afterDocument().text()))
                            .findFirst();
            if (replacement.isPresent()) {
                var item = replacement.orElseThrow();
                rebased.add(
                        new ProjectRenameCommandEntry(
                                old.path(),
                                old.beforeFile(),
                                item.afterFile(),
                                old.editor(),
                                old.beforeDocument(),
                                item.afterDocument()));
            } else rebased.add(old);
        }
        commands.set(
                index,
                new ProjectRenameHistoryEntry(
                        neighbour.original(),
                        new ProjectRenameCommand(neighbour.current().id(), rebased),
                        neighbour.linked()));
    }

    public synchronized WorkspaceEditResult undo(BooleanSupplier cancelled) {
        return replay(false, cancelled);
    }

    public synchronized WorkspaceEditResult redo(BooleanSupplier cancelled) {
        return replay(true, cancelled);
    }
}
