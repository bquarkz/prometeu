package p.studio.core.project;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader.Issue;
import p.studio.api.project.ProjectSourceReader.LineEndings;

final class SourceTextTest {
    @Test
    void preservesExactViewerTextAndObservesTheOriginalBytes() throws Exception {
        record Sample(
                String raw,
                String text,
                boolean bom,
                LineEndings endings,
                boolean finalTerminator) {}
        final var samples =
                List.of(
                        new Sample("", "", false, LineEndings.NONE, false),
                        new Sample("\ufeff", "", true, LineEndings.NONE, false),
                        new Sample("abc", "abc", false, LineEndings.NONE, false),
                        new Sample("line\n", "line\n", false, LineEndings.LF, true),
                        new Sample("line\r", "line\r", false, LineEndings.CR, true),
                        new Sample("\ufeff💡\r\nline", "💡\r\nline", true, LineEndings.CRLF, false),
                        new Sample("a\r\nb\nc\r", "a\r\nb\nc\r", false, LineEndings.MIXED, true));
        for (final var sample : samples) {
            final var raw = sample.raw().getBytes(StandardCharsets.UTF_8);
            final var viewer = SourceText.readViewer(new ByteArrayInputStream(raw), () -> false);
            final var format = viewer.format();
            assertEquals(sample.text(), viewer.text());
            assertEquals(sample.bom(), format.utf8Bom());
            assertEquals(sample.endings(), format.lineEndings());
            assertEquals(sample.finalTerminator(), format.finalTerminator());
            assertEquals(raw.length, format.byteCount());
            assertEquals(
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw)),
                    format.sha256());
        }
    }

    @Test
    void classifiesInvalidEncodingAndUnsupportedControlsWithAnInclusiveByteLimit()
            throws Exception {
        assertIssue(Issue.INVALID_UTF8, new byte[] {(byte) 0xc3, 0x28});
        assertIssue(Issue.INVALID_UTF8, new byte[] {(byte) 0xff, (byte) 0xfe, 0x61, 0});
        assertIssue(Issue.UNSUPPORTED_TEXT, new byte[] {0x61, 0});
        assertIssue(Issue.UNSUPPORTED_TEXT, new byte[] {0x61, 0x0b});
        assertEquals(
                "\ta\r\nb",
                SourceText.readViewer(
                                new ByteArrayInputStream(
                                        "\ta\r\nb".getBytes(StandardCharsets.UTF_8)),
                                () -> false)
                        .text());
        final var data = new byte[4 * 1024 * 1024 + 1];
        Arrays.fill(data, (byte) 'a');
        assertEquals(
                data.length - 1,
                SourceText.readViewer(
                                new ByteArrayInputStream(data, 0, data.length - 1), () -> false)
                        .format()
                        .byteCount());
        assertIssue(Issue.TOO_LARGE, data);
    }

    @Test
    void cancelsAfterAChunkWithoutTakingOwnershipOfTheStream() {
        final var stopped = new AtomicBoolean();
        final var closed = new AtomicBoolean();
        final var stream =
                new ByteArrayInputStream(new byte[16_384]) {
                    @Override
                    public int read(byte[] bytes, int offset, int length) {
                        stopped.set(true);
                        return super.read(bytes, offset, length);
                    }

                    @Override
                    public void close() {
                        closed.set(true);
                    }
                };
        assertThrows(
                CancellationException.class, () -> SourceText.readViewer(stream, stopped::get));
        assertFalse(closed.get());
        stream.close();
        assertTrue(closed.get());
    }

    private static void assertIssue(Issue issue, byte[] raw) {
        final var failure =
                assertThrows(
                        SourceText.ReadFailure.class,
                        () -> SourceText.readViewer(new ByteArrayInputStream(raw), () -> false));
        assertEquals(issue, failure.issue());
    }
}
