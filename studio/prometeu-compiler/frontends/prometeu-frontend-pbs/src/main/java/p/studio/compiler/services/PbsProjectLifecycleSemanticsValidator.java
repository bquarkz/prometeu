package p.studio.compiler.services;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsSemanticsErrors;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;

final class PbsProjectLifecycleSemanticsValidator {

    void validate(
            final List<PbsParsedSourceFile> parsedSourceFiles, final DiagnosticSink diagnostics) {
        validate(parsedSourceFiles, diagnostics, null);
    }

    void validate(
            final List<PbsParsedSourceFile> parsedSourceFiles,
            final DiagnosticSink diagnostics,
            final FrontendPhaseContext context) {
        final var frames = new ArrayList<PbsAst.FunctionDecl>();
        final var hooks =
                new EnumMap<PbsAst.LifecycleMarker, PbsAst.FunctionDecl>(
                        PbsAst.LifecycleMarker.class);
        final var declarations = new HashSet<String>();
        var sawExecutableSource = false;

        for (final var parsedSource : parsedSourceFiles) {
            if (parsedSource.sourceKind() == SourceKind.SDK_INTERFACE) {
                continue;
            }
            sawExecutableSource = true;
            for (final var topDecl : parsedSource.ast().topDecls()) {
                if (!(topDecl instanceof PbsAst.FunctionDecl functionDecl)) {
                    continue;
                }
                final var span = functionDecl.span();
                if (!declarations.add(
                        span.getFileId().getId() + ":" + span.getStart() + ":" + span.getEnd())) {
                    continue;
                }
                final var marker = functionDecl.lifecycleMarker();
                if (marker == PbsAst.LifecycleMarker.BEFORE_PAUSE
                        || marker == PbsAst.LifecycleMarker.BEFORE_RESUME
                        || marker == PbsAst.LifecycleMarker.MEMCARD_BOOT) {
                    final var previous = hooks.putIfAbsent(marker, functionDecl);
                    if (previous != null) {
                        Diagnostics.error(
                                diagnostics,
                                PbsSemanticsErrors.E_SEM_DUPLICATE_LIFECYCLE_ROLE.name(),
                                "Only one [%s] target is allowed per image: '%s' conflicts with '%s' (file %d, span %d..%d)"
                                        .formatted(
                                                marker.attributeName(),
                                                functionDecl.name(),
                                                previous.name(),
                                                previous.span().getFileId().getId(),
                                                previous.span().getStart(),
                                                previous.span().getEnd()),
                                span);
                    }
                }
                if (functionDecl.lifecycleMarker() == PbsAst.LifecycleMarker.FRAME) {
                    if (context != null
                            && context.entrypoint() != null
                            && !context.entrypoint()
                                    .equals(
                                            context.fileTable
                                                    .get(parsedSource.fileId())
                                                    .getCanonPath()))
                        Diagnostics.error(
                                diagnostics,
                                "E_SEM_TEST_TARGET_ENTRYPOINT",
                                "Selected test [Frame] must belong to entrypoint "
                                        + context.entrypoint(),
                                span);
                    frames.add(functionDecl);
                }
            }
        }

        if (!sawExecutableSource) {
            return;
        }
        if (frames.isEmpty()) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_MISSING_PROJECT_FRAME.name(),
                    "pbs.E_SEM_MISSING_PROJECT_FRAME",
                    Map.of(),
                    "Executable projects must declare exactly one [Frame] function",
                    parsedSourceFiles.getFirst().ast().span());
            return;
        }
        if (frames.size() <= 1) {
            return;
        }
        for (int i = 1; i < frames.size(); i++) {
            diagnostics.error(
                    PbsSemanticsErrors.E_SEM_DUPLICATE_PROJECT_FRAME.name(),
                    "pbs.E_SEM_DUPLICATE_PROJECT_FRAME",
                    Map.of(),
                    "Executable projects may declare only one [Frame] function",
                    frames.get(i).span());
        }
    }
}
