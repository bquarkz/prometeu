package p.studio.language.internal;

import java.util.OptionalInt;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.models.FrontendDocumentLayout;
import p.studio.language.api.IndentationLanguage;

record FrontendIndentationLanguage(FrontendDocumentLayout layout) implements IndentationLanguage {
    @Override
    public Snapshot prepare(String text, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        check.run();
        var prepared = layout.prepare(text, check);
        check.run();
        return new Prepared(prepared);
    }

    private record Prepared(FrontendDocumentLayout.Snapshot layout) implements Snapshot {
        @Override
        public OptionalInt afterOpening(int offset) {
            return layout.afterOpening(offset);
        }

        @Override
        public OptionalInt beforeClosing(int offset, String character) {
            return layout.beforeClosing(offset, character);
        }

        @Override
        public OptionalInt afterInsertingOpening(int offset, String character) {
            return layout.afterInsertingOpening(offset, character);
        }

        @Override
        public OptionalInt afterEditingLine(int lineStartOffset, String linePrefix) {
            return layout.afterEditingLine(lineStartOffset, linePrefix);
        }
    }
}
