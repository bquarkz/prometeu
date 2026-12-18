package p.studio.compiler.source.diagnostics;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.json.DiagnosticPayloads;
import p.studio.utilities.json.ImmutableJson;

/** Projects recorded compiler facts. No live source reads, language inference or transport DTOs. */
public final class CompilerDiagnosticProjection {
    private CompilerDiagnosticProjection() {}

    public static List<Map<String, Object>> issues(
            List<BuildingIssue> issues,
            Map<Integer, SourceReference> sources,
            Map<Integer, String> text,
            Path root,
            String analysisId) {
        var result = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < issues.size(); i++)
            result.add(issue(issues.get(i), sources, text, root, analysisId + ":" + i));
        return List.copyOf(result);
    }

    public static Map<Integer, String> capturedText(FileTableReader files) {
        var result = new LinkedHashMap<Integer, String>();
        if (files != null)
            for (var id : files.identifiers())
                files.get(id).observedText().ifPresent(value -> result.put(id.getId(), value));
        return Map.copyOf(result);
    }

    public static List<Map<String, Object>> inputs(
            Map<Integer, SourceReference> sources, Path root) {
        return sources.values().stream()
                .sorted(Comparator.comparingInt(SourceReference::fileId))
                .filter(source -> source.sha256() != null)
                .map(source -> source(source, root))
                .toList();
    }

    public static Map<String, Object> issue(
            BuildingIssue issue,
            Map<Integer, SourceReference> sources,
            Map<Integer, String> texts,
            Path root,
            String id) {
        var result =
                new LinkedHashMap<>(
                        DiagnosticPayloads.issue(
                                issue.getCode() == null ? "COMPILER_DIAGNOSTIC" : issue.getCode(),
                                issue.getSeverity().name().toUpperCase(Locale.ROOT),
                                Objects.requireNonNullElse(
                                        issue.getMessage(), "Compiler diagnostic")));
        var context = issue.getContext();
        result.put("issueId", id);
        result.put("codeOrigin", issue.getCode() == null ? "studio-adapter" : "producer");
        result.put("templateId", issue.getTemplateId());
        result.put("templateParameters", issue.getPlaceholders());
        result.put("phase", issue.getPhase());
        result.put("stageId", context.stageId());
        result.put("failureKind", context.failureKind().id());
        result.put("facts", context.parameters());
        result.putAll(context.enrichment());
        if (!context.enrichment().containsKey("producer"))
            result.put(
                    "producer",
                    ImmutableJson.fields(
                            "component", "compiler", "owner", "compiler", "languageId", null));
        Span primary = issue.getSourceSpan();
        if ((primary == null || primary.isNone())
                && issue.getFileId() != null
                && issue.getFileId() >= 0
                && issue.getStart() != null
                && issue.getEnd() != null) {
            primary = new Span(new FileId(issue.getFileId()), issue.getStart(), issue.getEnd());
        }
        var origin = new LinkedHashMap<>(origin(primary, sources, texts, root));
        var attribution = context.attribution();
        origin.put(
                "attribution",
                ImmutableJson.fields(
                        "originKind",
                        attribution.originKind(),
                        "locationKind",
                        attribution.locationKind(),
                        "role",
                        attribution.role(),
                        "absenceReason",
                        attribution.absenceReason()));
        var v = context.verification();
        origin.put(
                "verification",
                v == null
                        ? null
                        : ImmutableJson.fields(
                                "functionIndex",
                                v.functionIndex(),
                                "pc",
                                v.pc(),
                                "functionName",
                                v.functionName(),
                                "moduleName",
                                v.moduleName(),
                                "pcSpace",
                                v.pcSpace(),
                                "pcUnit",
                                v.pcUnit(),
                                "validationPoint",
                                v.validationPoint(),
                                "passName",
                                v.passName(),
                                "stageId",
                                context.stageId()));
        result.put("origin", ImmutableJson.object(origin));
        result.put(
                "related",
                issue.getRelated().stream()
                        .map(related ->
                                ImmutableJson.fields(
                                        "relation",
                                        related.getRelation(),
                                        "role",
                                        related.getRole(),
                                        "message",
                                        related.getMessage(),
                                        "origin",
                                        origin(related.getSpan(), sources, texts, root)))
                        .toList());
        return ImmutableJson.object(result);
    }

    public static Map<String, Object> source(SourceReference source, Path root) {
        var path = Path.of(source.canonicalPath()).toAbsolutePath().normalize();
        boolean local = root != null && path.startsWith(root.toAbsolutePath().normalize());
        return ImmutableJson.fields(
                "fileId",
                source.fileId(),
                "projectId",
                source.projectId(),
                "inputKind",
                "source",
                "observationScope",
                "compiler",
                "uri",
                local ? path.toUri().toString() : null,
                "relativePath",
                source.relativePath(),
                "originScope",
                local ? "project" : "external",
                "sha256",
                source.sha256(),
                "revisionAvailability",
                source.sha256() == null
                        ? "not-recorded"
                        : source.mixedRevisions() ? "mixed" : "available",
                "readOnly",
                !local);
    }

    private static Map<String, Object> origin(
            Span span,
            Map<Integer, SourceReference> sources,
            Map<Integer, String> texts,
            Path root) {
        if (span == null || span.isNone())
            return ImmutableJson.fields(
                    "uri",
                    null,
                    "fileId",
                    null,
                    "span",
                    null,
                    "range",
                    null,
                    "revision",
                    null,
                    "availability",
                    "unavailable");
        int file = span.getFileId().getId();
        var source = sources.get(file);
        var reference = source == null ? Map.<String, Object>of() : source(source, root);
        var text = texts.get(file);
        Map<String, Object> range = null;
        if (source != null
                && !source.mixedRevisions()
                && text != null
                && span.getStart() >= 0
                && span.getEnd() >= span.getStart()
                && span.getEnd() <= text.getBytes(StandardCharsets.UTF_8).length) {
            var start = position(text, span.getStart());
            var end = position(text, span.getEnd());
            if (start != null && end != null)
                range = ImmutableJson.fields("start", start, "end", end, "unit", "utf16");
        }
        return ImmutableJson.fields(
                "uri",
                reference.get("uri"),
                "fileId",
                file,
                "span",
                ImmutableJson.fields(
                        "start", span.getStart(), "end", span.getEnd(), "unit", "utf8-byte"),
                "range",
                range,
                "revision",
                source == null ? null : source.sha256(),
                "source",
                reference,
                "availability",
                source == null ? "partial" : "available");
    }

    private static Map<String, Object> position(String text, long target) {
        long bytes = 0;
        int line = 0, character = 0;
        for (int i = 0; i < text.length() && bytes < target; ) {
            int cp = text.codePointAt(i), width = Character.charCount(cp);
            int encoded = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + encoded > target) break;
            bytes += encoded;
            i += width;
            if (cp == '\n' || cp == '\r' && (i == text.length() || text.charAt(i) != '\n')) {
                line++;
                character = 0;
            } else if (cp != '\r') {
                character += width;
            }
        }
        return bytes == target ? ImmutableJson.fields("line", line, "character", character) : null;
    }
}
