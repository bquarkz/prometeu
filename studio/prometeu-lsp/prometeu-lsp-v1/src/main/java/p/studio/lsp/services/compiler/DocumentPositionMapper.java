package p.studio.lsp.services.compiler;

import java.util.Arrays;
import java.util.Objects;
import p.studio.lsp.messages.DocumentPosition;

final class DocumentPositionMapper {
    private final String text;
    private final int[] characterStarts;
    private final int[] byteStarts;
    private final int byteLength;
    private final Runnable checkCancelled;
    private int indexedLine = -1;
    private int indexedCharacter;
    private int indexedByte;

    DocumentPositionMapper(final String text) {
        this(text, () -> {});
    }

    DocumentPositionMapper(final String text, Runnable checkCancelled) {
        this.text = Objects.requireNonNull(text, "text");
        this.checkCancelled = checkCancelled;
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (i % 4096 == 0) checkCancelled.run();
            if (text.charAt(i) == '\n' || text.charAt(i) == '\r' && !crlfAt(i)) {
                lines++;
            }
        }
        characterStarts = new int[lines];
        byteStarts = new int[lines];
        int byteOffset = 0;
        int line = 0;
        int nextCheck = 0;
        for (int i = 0; i < text.length(); ) {
            if (i >= nextCheck) {
                checkCancelled.run();
                nextCheck = i + 4096;
            }
            final int point = text.codePointAt(i);
            final int width = crlfAt(i) ? 2 : Character.charCount(point);
            byteOffset += crlfAt(i) ? 2 : utf8Length(point);
            i += width;
            if (point == '\r' || point == '\n') {
                characterStarts[++line] = i;
                byteStarts[line] = byteOffset;
            }
        }
        byteLength = byteOffset;
    }

    DocumentPosition positionOf(final Integer byteOffset) {
        if (byteOffset == null || byteOffset <= 0 || text.isEmpty()) {
            return new DocumentPosition(0, 0);
        }
        final int target = Math.min(byteOffset, byteLength);
        final int exact = Arrays.binarySearch(byteStarts, target);
        final int line = exact >= 0 ? exact : -exact - 2;
        final int start = characterStarts[line];
        final int end = start + lineLength(line);
        int utf8Offset = byteStarts[line];
        int index = start;
        if (line == indexedLine && target >= indexedByte) {
            utf8Offset = indexedByte;
            index = indexedCharacter;
        }
        int nextCheck = index + 4096;
        while (index < end && utf8Offset < target) {
            if (index >= nextCheck) {
                checkCancelled.run();
                nextCheck = index + 4096;
            }
            final int codePoint = text.codePointAt(index);
            final int utf8Width = utf8Length(codePoint);
            if (utf8Offset + utf8Width > target) {
                break;
            }
            utf8Offset += utf8Width;
            index += Character.charCount(codePoint);
        }
        indexedLine = line;
        indexedCharacter = index;
        indexedByte = utf8Offset;
        return new DocumentPosition(line, index - start);
    }

    int byteOffsetOf(final int line, final int character) {
        if (line < 0 || line >= characterStarts.length) {
            return byteLength;
        }
        final int start = characterStarts[line];
        final int target = start + Math.min(character, lineLength(line));
        int utf8Offset = byteStarts[line];
        for (int index = start; index < target; ) {
            final int codePoint = text.codePointAt(index);
            final int utf16Width = Character.charCount(codePoint);
            if (index + utf16Width > target) {
                break;
            }
            utf8Offset += utf8Length(codePoint);
            index += utf16Width;
        }
        return utf8Offset;
    }

    boolean contains(int line, int character) {
        if (line < 0
                || line >= characterStarts.length
                || character < 0
                || character > lineLength(line)) {
            return false;
        }
        final int index = characterStarts[line] + character;
        return character == 0
                || character == lineLength(line)
                || !Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index));
    }

    int lineLength(int line) {
        final int start = characterStarts[line];
        if (line + 1 == characterStarts.length) {
            return text.length() - start;
        }
        final int next = characterStarts[line + 1];
        return next - start - (next - start >= 2 && crlfAt(next - 2) ? 2 : 1);
    }

    private boolean crlfAt(int index) {
        return text.charAt(index) == '\r'
                && index + 1 < text.length()
                && text.charAt(index + 1) == '\n';
    }

    private static int utf8Length(final int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return 3;
        }
        return 4;
    }
}
