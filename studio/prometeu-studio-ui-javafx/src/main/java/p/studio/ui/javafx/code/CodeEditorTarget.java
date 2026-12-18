package p.studio.ui.javafx.code;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fxmisc.richtext.CodeArea;
import p.studio.api.session.ProjectDocuments.Document;
import p.studio.api.session.ProjectLanguageService.Position;

record CodeEditorTarget(CodeArea area, Supplier<Document> document, BooleanSupplier editable) {
    boolean eligible() {
        var scene = area.getScene();
        return editable.getAsBoolean()
                && area.isEditable()
                && area.isFocused()
                && scene != null
                && scene.getWindow() != null
                && scene.getWindow().isFocused();
    }

    Revision capture() {
        if (!eligible()) return null;
        var snapshot = document.get();
        int caret = area.getCaretPosition();
        if (!snapshot.available()
                || area.getAnchor() != caret
                || !area.getText().equals(snapshot.text())
                || !characterBoundary(snapshot.text(), caret)) {
            return null;
        }
        var position = new Position(area.getCurrentParagraph(), area.getCaretColumn());
        return new Revision(
                this, snapshot, caret, position, area.getParagraphLength(position.line()));
    }

    static boolean characterBoundary(String text, int offset) {
        return offset >= 0
                && offset <= text.length()
                && (offset == 0
                        || offset == text.length()
                        || !Character.isSurrogatePair(
                                text.charAt(offset - 1), text.charAt(offset)));
    }

    record Revision(
            CodeEditorTarget target,
            Document document,
            int caret,
            Position position,
            int lineLength) {
        boolean current(CodeEditorTarget active) {
            var area = target.area();
            if (target != active
                    || !target.eligible()
                    || area.getCaretPosition() != caret
                    || area.getAnchor() != caret) {
                return false;
            }
            var latest = target.document().get();
            return latest.available()
                    && latest.revision() == document.revision()
                    && latest.binding().equals(document.binding())
                    && latest.text().equals(document.text())
                    && area.getText().equals(document.text());
        }
    }

    static final class Request {
        final Revision revision;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<CompletableFuture<?>> pending = new AtomicReference<>();

        Request(Revision revision) {
            this.revision = revision;
        }

        <T> CompletableFuture<T> submit(
                Executor executor, Function<BooleanSupplier, CompletionStage<T>> operation) {
            return CompletableFuture.supplyAsync(
                            () -> {
                                if (cancelled.get()) throw new CancellationException();
                                var future = operation.apply(cancelled::get).toCompletableFuture();
                                pending.set(future);
                                if (cancelled.get()) future.cancel(true);
                                return future;
                            },
                            executor)
                    .thenCompose(Function.identity());
        }

        void cancel() {
            cancelled.set(true);
            var future = pending.get();
            if (future != null) future.cancel(true);
        }
    }
}
