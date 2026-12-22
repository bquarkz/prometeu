package p.studio.core.project;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.api.project.ProjectSourceReader.Format;
import p.studio.api.project.ProjectSourceReader.Issue;
import p.studio.api.project.ProjectSourceReader.LineEndings;
import p.studio.api.session.ProjectDocuments.WorkspaceTextEdit;

/** Shared bounded UTF-8 reader. The caller owns the stream and source admission. */
public final class SourceText {
    public static final int MAX_BYTES = 4 * 1024 * 1024;

    private SourceText() {}

    public record Content(String text, Format format) {}

    record Utf8(String text, String sha256, int byteCount) {}

    public static final class ReadFailure extends IOException {
        private final Issue issue;

        ReadFailure(Issue issue) {
            super(issue.name());
            this.issue = issue;
        }

        public Issue issue() {
            return issue;
        }
    }

    static Utf8 readUtf8(InputStream input, BooleanSupplier cancelled) throws IOException {
        final var data = new ByteArrayOutputStream();
        final var chunk = new byte[8192];
        while (true) {
            checkCancelled(cancelled);
            final int count =
                    input.read(chunk, 0, Math.min(chunk.length, MAX_BYTES + 1 - data.size()));
            if (count < 0) {
                break;
            }
            if (data.size() + count > MAX_BYTES) {
                throw new ReadFailure(Issue.TOO_LARGE);
            }
            data.write(chunk, 0, count);
        }
        checkCancelled(cancelled);
        final var bytes = data.toByteArray();
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new ReadFailure(Issue.INVALID_UTF8);
        }
        final var sha256 = fingerprint(bytes);
        checkCancelled(cancelled);
        return new Utf8(text, sha256, bytes.length);
    }

    public static Content readViewer(InputStream input, BooleanSupplier cancelled)
            throws IOException {
        final var decoded = readUtf8(input, cancelled);
        final boolean bom = decoded.text().startsWith("\ufeff");
        final String text = bom ? decoded.text().substring(1) : decoded.text();
        boolean lf = false;
        boolean crlf = false;
        boolean cr = false;
        for (int i = 0; i < text.length(); i++) {
            if ((i & 8191) == 0) {
                checkCancelled(cancelled);
            }
            final var character = text.charAt(i);
            switch (character) {
                case '\n' -> lf = true;
                case '\r' -> {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        crlf = true;
                        i++;
                    } else {
                        cr = true;
                    }
                }
                case '\t' -> {}
                default -> {
                    if (character < 0x20) {
                        throw new ReadFailure(Issue.UNSUPPORTED_TEXT);
                    }
                }
            }
        }
        final int kinds = (lf ? 1 : 0) + (crlf ? 1 : 0) + (cr ? 1 : 0);
        final LineEndings endings =
                switch (kinds) {
                    case 0 -> LineEndings.NONE;
                    case 1 -> lf ? LineEndings.LF : crlf ? LineEndings.CRLF : LineEndings.CR;
                    default -> LineEndings.MIXED;
                };
        final boolean finalTerminator = text.endsWith("\n") || text.endsWith("\r");
        checkCancelled(cancelled);
        return new Content(
                text,
                new Format(bom, endings, finalTerminator, decoded.sha256(), decoded.byteCount()));
    }

    /** Applies ordered UTF-16 replacements within the editor's size limit. */
    public static String applyEditorReplacements(
            String text, List<WorkspaceTextEdit> edits, BooleanSupplier cancelled) {
        if (text.length() > MAX_BYTES)
            throw new IllegalArgumentException("Invalid workspace source");
        final var updated = new StringBuilder(text.length());
        int previous = 0;
        int previousStart = -1;
        for (final var edit : edits) {
            checkCancelled(cancelled);
            if (edit.start() < previous
                    || edit.start() == previousStart
                    || edit.end() < edit.start()
                    || edit.end() > text.length()
                    || splitsSurrogate(text, edit.start())
                    || splitsSurrogate(text, edit.end())
                    || edit.newText() == null
                    || edit.newText().indexOf('\r') >= 0
                    || (long) updated.length() + edit.start() - previous + edit.newText().length()
                            > MAX_BYTES) {
                throw new IllegalArgumentException("Invalid workspace replacement");
            }
            updated.append(text, previous, edit.start()).append(edit.newText());
            previousStart = edit.start();
            previous = edit.end();
        }
        if ((long) updated.length() + text.length() - previous > MAX_BYTES) {
            throw new IllegalArgumentException("Workspace replacement is too large");
        }
        updated.append(text, previous, text.length());
        final var replacement = updated.toString();
        if (replacement.equals(text))
            throw new IllegalArgumentException("Unchanged workspace replacement");
        return replacement;
    }

    private static boolean splitsSurrogate(String text, int offset) {
        return offset > 0
                && offset < text.length()
                && Character.isSurrogatePair(text.charAt(offset - 1), text.charAt(offset));
    }

    /** Checks whether the editor content can be saved using the admitted source format. */
    /** Converts viewer line endings to the editor's LF representation. */
    public static String editorText(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    public static int validateEditor(String text, Format format, BooleanSupplier cancelled)
            throws IOException {
        return encodeEditor(text, format, cancelled).length;
    }

    public static byte[] encodeEditor(String text, Format format, BooleanSupplier cancelled)
            throws IOException {
        final String separator =
                switch (format.lineEndings()) {
                    case CRLF -> "\r\n";
                    case CR -> "\r";
                    case LF, NONE -> "\n";
                    case MIXED -> throw new ReadFailure(Issue.UNSUPPORTED_TEXT);
                };
        if (!format.utf8Bom() && text.startsWith("\ufeff"))
            throw new ReadFailure(Issue.UNSUPPORTED_TEXT);
        if (text.length() > MAX_BYTES) throw new ReadFailure(Issue.TOO_LARGE);
        for (int i = 0; i < text.length(); i++) {
            if ((i & 8191) == 0) checkCancelled(cancelled);
            final var character = text.charAt(i);
            if (character < 0x20 && character != '\n' && character != '\t') {
                throw new ReadFailure(Issue.UNSUPPORTED_TEXT);
            }
        }
        final var value = (format.utf8Bom() ? "\ufeff" : "") + text.replace("\n", separator);
        final var encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
        if (encoded.remaining() > MAX_BYTES) throw new ReadFailure(Issue.TOO_LARGE);
        final var bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        checkCancelled(cancelled);
        return bytes;
    }

    static String fingerprint(byte[] bytes) {
        return HexFormat.of().formatHex(sha256(bytes));
    }

    static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
