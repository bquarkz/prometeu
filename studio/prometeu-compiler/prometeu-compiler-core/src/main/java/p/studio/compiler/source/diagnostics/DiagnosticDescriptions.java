package p.studio.compiler.source.diagnostics;

import java.util.*;
import p.studio.utilities.json.DiagnosticPayloads;
import p.studio.utilities.json.ImmutableJson;

/** Owner-maintained descriptions of detector behavior. They do not infer root cause. */
public final class DiagnosticDescriptions {
    private DiagnosticDescriptions() {}

    public static Map<String, Object> describe(String check, Map<String, Object> semanticFacts) {
        boolean frontend = check.startsWith("pbs.");
        String rule =
                switch (check) {
                    case "compiler.verify.ret-stack-height" ->
                            "The stack at RET must match the function's declared result slot count.";
                    case "compiler.verify.join-stack-height" ->
                            "Incoming control-flow paths must agree on stack height at the join destination.";
                    case "compiler.verify.resource-limit" ->
                            "Producer verification must remain within its configured resource budget.";
                    case "pbs.lowering.call-resolution" ->
                            "Executable call lowering must identify an admitted callable using the actual resolution constraints.";
                    case "pbs.lowering.structured-overload" ->
                            "A structured call requires an exact signature in the owner index consulted by lowering.";
                    case "pbs.flow.call-target" ->
                            "An applied expression must resolve to a callable target in its current semantic scope.";
                    case "pbs.flow.assignment-target" ->
                            "An assignment must resolve its target binding in the current semantic scope.";
                    case "pbs.lowering.stack-shape" ->
                            "The executable body produced by frontend lowering must have a consistent stack shape.";
                    default -> null;
                };
        var facts = new LinkedHashMap<String, Object>();
        semanticFacts.forEach((name, value) -> facts.put(name, DiagnosticPayloads.fact(value)));
        if (frontend)
            for (var name : List.of("expressionTypes", "moduleIdentity", "dependencyIdentity"))
                facts.putIfAbsent(
                        name,
                        DiagnosticPayloads.missingFact(
                                "Not recorded by this detector; source identity is carried separately"));
        var semantics =
                frontend || !facts.isEmpty()
                        ? ImmutableJson.fields("availability", "partial", "facts", facts)
                        : ImmutableJson.fields("availability", "not-applicable", "facts", Map.of());
        var explanation =
                rule == null
                        ? DiagnosticPayloads.unavailableExplanation()
                        : ImmutableJson.fields(
                                "id",
                                check,
                                "summary",
                                rule,
                                "rule",
                                rule,
                                "availability",
                                "available");
        var suggested =
                rule == null
                        ? List.of()
                        : List.of(
                                ImmutableJson.fields(
                                        "id",
                                        check + ".inspect-context",
                                        "description",
                                        frontend
                                                ? "Inspect the recorded declaration, expression types and actual resolution constraints."
                                                : "Inspect the produced IR and its recorded origin at the detection point; the location does not establish cause.",
                                        "evidenceFields",
                                        frontend
                                                ? List.of("semanticContext", "origin", "facts")
                                                : List.of("facts", "origin", "related")));
        return ImmutableJson.fields(
                "checkId",
                check,
                "producer",
                ImmutableJson.fields(
                        "component",
                        frontend ? "compiler-frontend" : "compiler-backend",
                        "owner",
                        frontend ? "compiler/pbs" : "compiler",
                        "languageId",
                        frontend ? "pbs" : null),
                "explanation",
                explanation,
                "semanticContext",
                semantics,
                "suggestedChecks",
                suggested);
    }

    public static Diagnostic attach(
            Diagnostic diagnostic, String check, Map<String, Object> semantics, FailureKind kind) {
        return new Diagnostic(
                diagnostic.getSeverity(),
                diagnostic.getCode(),
                diagnostic.getPhase(),
                diagnostic.getTemplateId(),
                diagnostic.getPlaceholders(),
                diagnostic.getMessage(),
                diagnostic.getSpan(),
                diagnostic.getRelated().asList(),
                diagnostic
                        .getContext()
                        .withEnrichment(describe(check, semantics))
                        .withFailureKind(kind),
                diagnostic.getReportedPhase());
    }
}
