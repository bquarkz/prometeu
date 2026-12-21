package p.studio.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.*;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

final class PbsFrontendDiagnosticProvider implements FrontendDiagnosticProvider {
    @Override
    public FrontendDiagnosticResult analyze(
            FrontendDiagnosticSnapshot snapshot, BooleanSupplier cancelled) {
        Runnable check =
                () -> {
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                };
        try {
            check.run();
            var document = snapshot.document();
            var id = new FileId(0);
            var byId = new java.util.HashMap<FileId, FrontendSourceDocument>();
            var byPath = new java.util.HashMap<java.nio.file.Path, FileId>();
            byId.put(id, document);
            byPath.put(document.path(), id);
            int sourceId = 1;
            for (var source : snapshot.sources()) {
                if (!byPath.containsKey(source.path())) {
                    var otherId = new FileId(sourceId++);
                    byPath.put(source.path(), otherId);
                    byId.put(otherId, source);
                }
            }
            var sink = DiagnosticSink.empty();
            var tokens = PbsLexer.lex(document.text(), id, sink, Integer.MAX_VALUE, check);
            boolean needsProjectSurface =
                    tokens.stream().anyMatch(token -> token.lexeme().equals("assets"));
            var completed = new ArrayList<String>();
            if (document.sourceRole() == FrontendSourceRole.UNKNOWN) {
                // The grammar cannot be selected until the source role is known.
            } else if (document.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                PbsBarrelParser.parse(tokens, id, sink, check);
                if (snapshot.contextComplete() && !sink.hasErrors())
                    p.studio.compiler.services.PbsSnapshotSemantics.validate(
                            snapshot, null, id, sink, check, false, completed);
            } else {
                var mode =
                        document.origin().equals("SDK") || document.origin().equals("CORE")
                                ? PbsParser.ParseMode.INTERFACE_MODULE
                                : PbsParser.ParseMode.ORDINARY;
                var ast = PbsParser.parse(tokens, id, sink, mode, check);
                if (snapshot.contextComplete() && !sink.hasErrors()) {
                    if (p.studio.compiler.services.PbsSnapshotSemantics.validate(
                            snapshot,
                            ast,
                            id,
                            sink,
                            check,
                            snapshot.projectSurface().isPresent(),
                            completed)) {
                        completed.add("static-semantics");
                    }
                }
            }
            completed.addFirst(
                    document.sourceRole() == FrontendSourceRole.UNKNOWN ? "lexical" : "syntax");
            var result = new ArrayList<FrontendDiagnostic>();
            var offsetCache =
                    new java.util.IdentityHashMap<FrontendSourceDocument, HashMap<Long, Integer>>();
            for (var diagnostic : sink) {
                check.run();
                var span = diagnostic.getSpan();
                var primary = span.isNone() ? document : byId.get(span.getFileId());
                if (primary == null) continue;
                var related = new ArrayList<FrontendDiagnosticRelated>();
                for (var item : diagnostic.getRelated()) {
                    var relatedSource =
                            item.getSpan() == null ? null : byId.get(item.getSpan().getFileId());
                    related.add(
                            new FrontendDiagnosticRelated(
                                    item.getMessage(),
                                    item.getRelation(),
                                    location(item.getSpan(), relatedSource, check, offsetCache)));
                }
                var loc = location(span, primary, check, offsetCache);
                result.add(
                        new FrontendDiagnostic(
                                loc,
                                diagnostic.getSeverity().name(),
                                diagnostic.getCode(),
                                diagnostic.getReportedPhase(),
                                diagnostic.getTemplateId(),
                                diagnostic.getPlaceholders(),
                                diagnostic.getMessage(),
                                primary.path(),
                                primary.origin(),
                                diagnostic.getCode() + ":" + span.getStart() + ":" + span.getEnd(),
                                related));
            }
            boolean barrel = document.sourceRole() == FrontendSourceRole.MODULE_SURFACE;
            boolean complete =
                    snapshot.contextComplete()
                            && completed.contains("linking")
                            && (barrel
                                    || snapshot.projectSurface().isPresent()
                                            && completed.contains("static-semantics"));
            var limitations = new ArrayList<String>();
            if (!snapshot.contextComplete()) limitations.add("source-context-incomplete");
            if (document.sourceRole() == FrontendSourceRole.UNKNOWN)
                limitations.add("source-role-unknown");
            if (!barrel && snapshot.projectSurface().isEmpty())
                limitations.add("project-surface-unavailable");
            if (!complete) limitations.add("analysis-incomplete");
            return new FrontendDiagnosticResult(
                    complete ? FrontendDiagnosticStatus.COMPLETE : FrontendDiagnosticStatus.PARTIAL,
                    result,
                    completed,
                    limitations);
        } catch (CancellationException ex) {
            return new FrontendDiagnosticResult(
                    FrontendDiagnosticStatus.CANCELLED, List.of(), List.of());
        } catch (RuntimeException ex) {
            return new FrontendDiagnosticResult(
                    FrontendDiagnosticStatus.FAILED, List.of(), List.of());
        }
    }

    static Optional<FrontendDiagnosticLocation> location(
            Span span, FrontendSourceDocument document, Runnable check) {
        return location(span, document, check, new java.util.IdentityHashMap<>());
    }

    private static Optional<FrontendDiagnosticLocation> location(
            Span span,
            FrontendSourceDocument document,
            Runnable check,
            java.util.IdentityHashMap<FrontendSourceDocument, HashMap<Long, Integer>> cache) {
        if (span == null || span.isNone() || document == null) return Optional.empty();
        var offsets = cache.get(document);
        if (offsets == null) {
            offsets = offsets(document, check);
            cache.put(document, offsets);
        }
        var start = offsets.get(span.getStart());
        var end = offsets.get(span.getEnd());
        if (start == null || end == null) return Optional.empty();
        return Optional.of(new FrontendDiagnosticLocation(document.path(), start, end));
    }

    private static HashMap<Long, Integer> offsets(FrontendSourceDocument document, Runnable check) {
        var offsets = new HashMap<Long, Integer>();
        long bytes = 0;
        var text = document.text();
        for (int i = 0; i < text.length(); ) {
            check.run();
            offsets.put(bytes, i);
            int cp = text.codePointAt(i);
            bytes += cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            i += Character.charCount(cp);
        }
        offsets.put(bytes, text.length());
        return offsets;
    }
}
