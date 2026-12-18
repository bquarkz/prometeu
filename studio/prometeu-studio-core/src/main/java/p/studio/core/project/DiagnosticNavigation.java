package p.studio.core.project;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import p.studio.api.diagnostic.DiagnosticSources.Source;
import p.studio.api.project.ProjectSourceReader;

/** Read-only navigation: admission and revision checks precede any range selection. */
public final class DiagnosticNavigation {
    private DiagnosticNavigation() {}

    public static Source read(Path root, Map<String, Object> origin) {
        try {
            if (!(origin.get("uri") instanceof String uri) || !uri.startsWith("file:"))
                return new Source("Source unavailable; no admitted physical URI", null, "", 0, 0);
            var path = Path.of(URI.create(uri)).toRealPath();
            if (!path.startsWith(root.toRealPath()) || !Files.isRegularFile(path))
                return new Source("Source unavailable outside project admission", null, "", 0, 0);
            final SourceText.Utf8 content;
            try (var input = Files.newInputStream(path)) {
                content = SourceText.readUtf8(input, () -> false);
            } catch (SourceText.ReadFailure failure) {
                if (failure.issue() == ProjectSourceReader.Issue.TOO_LARGE)
                    return new Source("Source exceeds navigation limit", null, "", 0, 0);
                throw failure;
            }
            var text = content.text();
            var digest = content.sha256();
            if (origin.get("source") instanceof Map<?, ?> identity
                    && "mixed".equals(identity.get("revisionAvailability")))
                return new Source(
                        "Mixed analysis revisions; showing current source read-only",
                        path,
                        text,
                        0,
                        0);
            if (!digest.equals(origin.get("revision")))
                return new Source(
                        origin.get("revision") == null
                                ? "Revision unavailable; showing current source read-only"
                                : "Stale diagnostic; showing changed source read-only",
                        path,
                        text,
                        0,
                        0);
            if (!(origin.get("range") instanceof Map<?, ?> range))
                return new Source("Current source; diagnostic has no range", path, text, 0, 0);
            int start = offset(text, (Map<?, ?>) range.get("start")),
                    end = offset(text, (Map<?, ?>) range.get("end"));
            if (start < 0 || end < start)
                return new Source("Current source; range unavailable", path, text, 0, 0);
            return new Source("Current source · read-only", path, text, start, end);
        } catch (Exception unavailable) {
            return new Source("Source unavailable", null, "", 0, 0);
        }
    }

    private static int offset(String text, Map<?, ?> position) {
        if (position == null
                || !(position.get("line") instanceof Number line)
                || !(position.get("character") instanceof Number character)) return -1;
        int start = 0;
        for (int i = 0; i < line.intValue(); i++) {
            start = text.indexOf('\n', start);
            if (start < 0) return -1;
            start++;
        }
        int end = text.indexOf('\n', start);
        if (end < 0) end = text.length();
        return character.intValue() < 0 || start + character.intValue() > end
                ? -1
                : start + character.intValue();
    }
}
