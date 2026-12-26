package p.studio.ui.javafx.code;

import org.fxmisc.richtext.model.PlainTextChange;

/** A single replacement between two UTF-16 snapshots. */
public record CodeTextSplice(int start, int end, String inserted) {
    public static CodeTextSplice fromChange(PlainTextChange change) {
        return new CodeTextSplice(
                change.getPosition(),
                change.getPosition() + change.getRemoved().length(),
                change.getInserted());
    }

    public static CodeTextSplice between(String before, String after) {
        int start = 0;
        int limit = Math.min(before.length(), after.length());
        while (start < limit && before.charAt(start) == after.charAt(start)) start++;
        if (start > 0
                && start < before.length()
                && start < after.length()
                && Character.isHighSurrogate(before.charAt(start - 1))
                && (Character.isLowSurrogate(before.charAt(start))
                        || Character.isLowSurrogate(after.charAt(start)))) start--;
        int end = before.length();
        int afterEnd = after.length();
        while (end > start
                && afterEnd > start
                && before.charAt(end - 1) == after.charAt(afterEnd - 1)) {
            end--;
            afterEnd--;
        }
        if (end < before.length()
                && end > start
                && Character.isLowSurrogate(before.charAt(end))
                && Character.isHighSurrogate(before.charAt(end - 1))) {
            end++;
            afterEnd++;
        }
        return new CodeTextSplice(start, end, after.substring(start, afterEnd));
    }
}
