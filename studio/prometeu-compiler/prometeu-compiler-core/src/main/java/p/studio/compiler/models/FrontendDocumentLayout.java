package p.studio.compiler.models;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/** A document-only layout contribution. Offsets and columns are UTF-16. */
@FunctionalInterface
public interface FrontendDocumentLayout {
    Snapshot prepare(String text, Runnable checkCancelled);

    record Indentation(boolean tabs, int width) {
        public Indentation {
            if (width <= 0)
                throw new IllegalArgumentException("Expected a positive indentation width");
        }

        public char character() {
            return tabs ? '\t' : ' ';
        }

        public int charactersPerLevel() {
            return tabs ? 1 : width;
        }
    }

    interface Snapshot {
        /** Layout level after an opening delimiter immediately before the insertion point. */
        default OptionalInt afterOpening(int offset) {
            return OptionalInt.empty();
        }

        /** Layout level for a closing delimiter at the insertion point. */
        default OptionalInt beforeClosing(int offset, String character) {
            return OptionalInt.empty();
        }

        /** Certifies the local level after inserting one opening character into this revision. */
        default OptionalInt afterInsertingOpening(int offset, String character) {
            return OptionalInt.empty();
        }

        /**
         * Finds the level after typing an opener in an edited line. The caller must guarantee that
         * the text before the line is unchanged from the snapshot.
         */
        default OptionalInt afterEditingLine(int lineStartOffset, String linePrefix) {
            return OptionalInt.empty();
        }

        /** Replaces leading whitespace only, preserving line boundaries and source content. */
        Optional<String> format(Indentation indentation, Runnable checkCancelled);

        List<Warning> warnings(Indentation indentation, int limit, Runnable checkCancelled);
    }

    record Warning(int line, int startColumn, int endColumn, String code, String message) {}
}
