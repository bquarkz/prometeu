package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectHighlightSource;
import p.studio.api.session.ProjectHighlightSourceRole;
import p.studio.api.session.ProjectHighlightView;

class CodeReferenceRebaseTest {
    private final ProjectDocuments.Document origin = document("origin", "original");
    private final ProjectDocuments.Document opened = document("other", "line\n");
    private final ProjectHighlightSource target = source("origin", "original", Optional.of(origin));
    private final ProjectHighlightSource closed =
            source("other", "\ufeffline\r\n", Optional.empty());

    @Test
    void acceptsOnlyTheExpectedAdmission() {
        var before = view(List.of(target, closed));
        var admitted = source("other", "line\n", Optional.of(opened));
        assertTrue(
                CodeReferenceRebase.equivalent(
                        before, view(List.of(target, admitted)), closed, opened));
        assertFalse(
                CodeReferenceRebase.equivalent(
                        before,
                        view(List.of(target, source("other", "changed", Optional.of(opened)))),
                        closed,
                        opened));
        assertFalse(
                CodeReferenceRebase.equivalent(
                        before,
                        view(List.of(source("origin", "changed", Optional.of(origin)), admitted)),
                        closed,
                        opened));
        assertFalse(
                CodeReferenceRebase.equivalent(
                        before, view(List.of(target, closed)), closed, opened));
    }

    @Test
    void successiveAdmissionsPreserveEarlierOverlaysAndRejectInterveningEdits() {
        var thirdDocument = document("third", "next\n");
        var thirdClosed = source("third", "next\n", Optional.empty());
        var firstOpened = source("other", "line\n", Optional.of(opened));
        var thirdOpened = source("third", "next\n", Optional.of(thirdDocument));
        var first = view(List.of(target, closed, thirdClosed));
        var second = view(List.of(target, firstOpened, thirdClosed));
        var third = view(List.of(target, firstOpened, thirdOpened));
        assertTrue(CodeReferenceRebase.equivalent(first, second, closed, opened));
        assertTrue(CodeReferenceRebase.equivalent(second, third, thirdClosed, thirdDocument));
        var edited =
                view(List.of(target, source("other", "changed", Optional.of(opened)), thirdOpened));
        assertFalse(CodeReferenceRebase.equivalent(second, edited, thirdClosed, thirdDocument));
    }

    private ProjectHighlightView view(List<ProjectHighlightSource> sources) {
        return new ProjectHighlightView() {
            public ProjectDocuments.Document target() {
                return origin;
            }

            public ProjectHighlightSource targetSource() {
                return target;
            }

            public List<ProjectHighlightSource> sources() {
                return sources;
            }
        };
    }

    private static ProjectDocuments.Document document(String id, String text) {
        return new ProjectDocuments.Document(
                id, id, "pbs", UUID.randomUUID(), 1, text, false, true);
    }

    private static ProjectHighlightSource source(
            String id, String text, Optional<ProjectDocuments.Document> open) {
        return new ProjectHighlightSource(
                Path.of("/", id),
                text,
                "PROJECT",
                id,
                "pbs",
                false,
                "project",
                List.of(),
                ProjectHighlightSourceRole.UNKNOWN,
                Optional.of(id),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                open);
    }
}
