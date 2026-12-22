package p.studio.core.session;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import p.studio.api.session.ProjectAnalysisInputs;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightContext;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightView;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.language.api.DeclarationSnapshot;
import p.studio.language.api.DiagnosticProjectInputs;
import p.studio.language.api.HighlightSnapshot;
import p.studio.language.api.HighlightSource;
import p.studio.language.api.HighlightSourceRole;
import p.studio.language.api.RenameSnapshot;

/** A language snapshot and the session-owned token that validates its inputs. */
record ProjectRenameCapture(ProjectHighlightView view, RenameSnapshot snapshot) {
    static Optional<ProjectRenameCapture> capture(
            ProjectHighlightContext context,
            ProjectDocuments.Document document,
            Position position,
            BooleanSupplier cancelled) {
        var captured = context.capture(document, cancelled);
        if (captured.isEmpty() || cancelled.getAsBoolean()) return Optional.empty();
        var view = captured.orElseThrow();
        if (!view.target().equals(document) || !context.isCurrent(view)) return Optional.empty();
        var target = source(view.targetSource());
        var offset = offset(target.text(), position);
        if (offset < 0) return Optional.empty();
        var sources =
                new HighlightSnapshot(
                        target,
                        view.sources().stream().map(ProjectRenameCapture::source).toList(),
                        UUID.randomUUID().toString());
        var snapshot =
                new RenameSnapshot(
                        new DeclarationSnapshot(sources, offset, view.availability().complete()),
                        view.projectInputs().map(ProjectRenameCapture::inputs));
        return cancelled.getAsBoolean() || !context.isCurrent(view)
                ? Optional.empty()
                : Optional.of(new ProjectRenameCapture(view, snapshot));
    }

    static int offset(String text, Position position) {
        if (position.line() < 0 || position.character() < 0) return -1;
        int start = 0;
        for (int line = 0; line < position.line(); line++) {
            int end = text.indexOf('\n', start);
            if (end < 0) return -1;
            start = end + 1;
        }
        int end = text.indexOf('\n', start);
        if (end < 0) end = text.length();
        if (end > start && text.charAt(end - 1) == '\r') end--;
        if (position.character() > end - start) return -1;
        int result = start + position.character();
        if (result > start
                && result < end
                && Character.isHighSurrogate(text.charAt(result - 1))
                && Character.isLowSurrogate(text.charAt(result))) return -1;
        return result;
    }

    static int editorOffset(String text, int offset) {
        int result = 0;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
                continue;
            result++;
        }
        return result;
    }

    private static HighlightSource source(ProjectHighlightSource source) {
        return new HighlightSource(
                source.path(),
                source.text(),
                source.origin(),
                source.name(),
                source.languageId(),
                source.readOnly(),
                source.moduleProject(),
                source.modulePath(),
                HighlightSourceRole.valueOf(source.role().name()));
    }

    private static DiagnosticProjectInputs inputs(ProjectAnalysisInputs input) {
        return new DiagnosticProjectInputs() {
            public Object identity() {
                return input.identity();
            }

            public Object sessionIdentity() {
                return input.sessionIdentity();
            }

            public AutoCloseable onClose(Runnable callback) {
                return input.onClose(callback);
            }

            public Path projectRoot() {
                return input.projectRoot();
            }

            public Set<Path> files() {
                return input.files();
            }

            public Set<Path> symbolicLinks() {
                return input.symbolicLinks();
            }

            public byte[] read(Path path) throws IOException {
                return input.read(path);
            }
        };
    }
}
