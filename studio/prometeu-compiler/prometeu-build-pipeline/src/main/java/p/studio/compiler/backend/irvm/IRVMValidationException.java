package p.studio.compiler.backend.irvm;

import p.studio.compiler.source.diagnostics.*;
import java.util.List;
import java.util.Map;

public class IRVMValidationException extends RuntimeException {
    private final IRVMValidationErrorCode code;
    private final int functionIndex;
    private final int pc;
    private final DiagnosticContext context;
    private final List<RelatedSpan> related;

    public IRVMValidationException(
            final IRVMValidationErrorCode code,
            final String message,
            final int functionIndex,
            final int pc) {
        this(code, message, functionIndex, pc, DiagnosticContext.unknown(), List.of(), null);
    }

    private IRVMValidationException(IRVMValidationErrorCode code, String message, int functionIndex, int pc,
                                    DiagnosticContext context, List<RelatedSpan> related, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.functionIndex = functionIndex;
        this.pc = pc;
        this.context = context;
        this.related = List.copyOf(related);
    }

    public DiagnosticContext context() { return context; }
    public List<RelatedSpan> related() { return related; }

    public IRVMValidationException withParameters(Map<String, Object> parameters) {
        return enriched(context.withParameters(parameters), related);
    }

    public IRVMValidationException enriched(DiagnosticContext context, List<RelatedSpan> related) {
        return new IRVMValidationException(code, getMessage(), functionIndex, pc, context, related, this);
    }

    public IRVMValidationException at(String stage, String point, String passName) {
        var verification = context.verification();
        if (verification != null) verification = verification.at(point, passName);
        return enriched(new DiagnosticContext(stage, verification, context.attribution(), context.failureKind(),
                context.parameters(), context.enrichment()), related);
    }

    public p.studio.compiler.messages.BuildingIssue toIssue(String stage, String message) {
        var span = context.attribution().span();
        return p.studio.compiler.messages.BuildingIssue.builder().error(true).code(code.name()).phase(stage)
                .message(message).exception(this).functionIndex(functionIndex).pc(pc)
                .sourceSpan(span).fileId(span == null ? null : span.getFileId().getId())
                .start(span == null ? null : (int) Math.min(Integer.MAX_VALUE, span.getStart()))
                .end(span == null ? null : (int) Math.min(Integer.MAX_VALUE, span.getEnd()))
                .context(context.withStage(stage)).related(related).build();
    }

    public IRVMValidationErrorCode code() {
        return code;
    }

    public int functionIndex() {
        return functionIndex;
    }

    public int pc() {
        return pc;
    }
}

