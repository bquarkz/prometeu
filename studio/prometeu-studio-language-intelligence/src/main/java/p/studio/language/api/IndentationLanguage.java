package p.studio.language.api;

import java.util.OptionalInt;
import java.util.function.BooleanSupplier;

/** Interactive indentation for an exact document revision, with UTF-16 offsets. */
public interface IndentationLanguage {
    Snapshot prepare(String text, BooleanSupplier cancelled);

    interface Snapshot {
        OptionalInt afterOpening(int offset);

        OptionalInt beforeClosing(int offset, String character);

        OptionalInt afterInsertingOpening(int offset, String character);

        /** Checks an edited prefix whose preceding document text is unchanged. */
        default OptionalInt afterEditingLine(int lineStartOffset, String linePrefix) {
            return OptionalInt.empty();
        }
    }
}
