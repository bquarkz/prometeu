package p.studio.compiler.pbs;

import java.util.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.*;

/** Records observations from a detector; never resolves another symbol for reporting. */
public final class PbsDiagnosticFacts {
    private PbsDiagnosticFacts() {}

    public static String symbol(PbsAst.Expression expression) {
        if (expression instanceof PbsAst.ThisExpr) return "this";
        if (expression instanceof PbsAst.IdentifierExpr name) return name.name();
        if (expression instanceof PbsAst.MemberExpr member)
            return symbol(member.receiver()) + "." + member.memberName();
        if (expression instanceof PbsAst.CallExpr call) return symbol(call.callee()) + "()";
        if (expression instanceof PbsAst.GroupExpr group) return symbol(group.expression());
        return expression.getClass().getSimpleName();
    }

    public static DiagnosticSink error(
            DiagnosticSink sink,
            String code,
            String message,
            Span span,
            String check,
            Map<String, Object> facts,
            FailureKind kind) {
        var observed = new LinkedHashMap<>(facts);
        if (span != null && !span.isNone())
            observed.putIfAbsent("scopeFileId", span.getFileId().getId());
        return sink.report(
                DiagnosticDescriptions.attach(
                        new Diagnostic(Severity.Error, code, message, span, List.of()),
                        check,
                        observed,
                        kind));
    }
}
