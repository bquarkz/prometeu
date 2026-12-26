package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.semantics.PbsEditorialCallArguments.CompletedInvocation;
import p.studio.compiler.pbs.semantics.PbsEditorialCallArguments.SignatureArguments;
import p.studio.compiler.pbs.semantics.PbsEditorialScope.ScopeState;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Kind;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.Model;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticSupport.TypeView;
import p.studio.compiler.services.FrontendSignatureCompatibility;

/** Filters expression and member completions by the expected call argument types. */
final class PbsEditorialArgumentCompletion {
    private final Model model;
    private final PbsFlowTypeOps typeOps;
    private final PbsEditorialPresentation presentation;
    private final PbsEditorialCallArguments callArguments;
    private final PbsEditorialCallCompatibility callCompatibility;
    private final Runnable check;

    PbsEditorialArgumentCompletion(
            Model model,
            PbsFlowTypeOps typeOps,
            PbsEditorialPresentation presentation,
            PbsEditorialCallArguments callArguments,
            PbsEditorialCallCompatibility callCompatibility,
            Runnable check) {
        this.model = model;
        this.typeOps = typeOps;
        this.presentation = presentation;
        this.callArguments = callArguments;
        this.callCompatibility = callCompatibility;
        this.check = check;
    }

    List<PbsEditorialCompletionCandidate> values(
            List<PbsEditorialCompletionCandidate> candidates,
            ScopeState scope,
            List<TypeView> expected,
            Function<String, PbsAst.TopDecl> declarationOf) {
        var result = new ArrayList<PbsEditorialCompletionCandidate>();
        var keywords = new ArrayList<PbsEditorialCompletionCandidate>();
        for (var candidate : candidates) {
            check.run();
            var name = candidate.label();
            if (candidate.kind() == PbsEditorialSymbolKind.FUNCTION) {
                addArgumentFunctions(result, candidate, expected, declarationOf);
                continue;
            }
            if (candidate.kind() == PbsEditorialSymbolKind.LOCAL
                    || candidate.kind() == PbsEditorialSymbolKind.PARAMETER) {
                var type = scope.scope().resolve(name);
                if (acceptsArgumentType(expected, type)) result.add(candidate);
                if (type != null
                        && type.kind() == Kind.FN
                        && acceptsArgumentType(expected, type.functionOutput())) {
                    result.add(
                            presentation.callableCompletion(
                                    name,
                                    PbsEditorialSymbolKind.FUNCTION,
                                    candidate.origin(),
                                    List.of(presentation.signatureFromFnValue(name, type))));
                }
                continue;
            }
            boolean usable =
                    switch (candidate.kind()) {
                        case KEYWORD ->
                                switch (name) {
                                    case "if", "switch", "handle" -> true;
                                    case "true", "false" ->
                                            acceptsArgumentKind(expected, Kind.BOOL);
                                    case "some", "none" ->
                                            acceptsArgumentKind(expected, Kind.OPTIONAL);
                                    case "ok", "err" ->
                                            acceptsArgumentKind(expected, Kind.RESULT);
                                    case "fn" -> acceptsArgumentKind(expected, Kind.FN);
                                    case "new" ->
                                            acceptsArgumentKind(
                                                    expected,
                                                    Kind.STRUCT,
                                                    Kind.CONTRACT,
                                                    Kind.ARRAY);
                                    default -> false;
                                };
                        case CONST -> acceptsArgumentType(expected, model.constTypes.get(name));
                        case GLOBAL ->
                                acceptsArgumentType(expected, model.globalTypes.get(name));
                        case SERVICE, HOST ->
                                acceptsArgumentType(
                                        expected, model.serviceSingletons.get(name));
                        default -> false;
                    };
            if (usable) {
                if (candidate.kind() == PbsEditorialSymbolKind.KEYWORD) keywords.add(candidate);
                else result.add(candidate);
            }
        }
        if (scope.receiverType() != null
                && acceptsArgumentType(expected, scope.receiverType())) {
            result.add(
                    new PbsEditorialCompletionCandidate(
                            "this",
                            PbsEditorialSymbolKind.KEYWORD,
                            presentation.formatType(scope.receiverType()),
                            ""));
        }
        result.addAll(keywords);
        return List.copyOf(result);
    }

    List<PbsEditorialCompletionCandidate> members(
            List<PbsEditorialCompletionCandidate> members,
            TypeView receiver,
            List<TypeView> expected,
            CompletedInvocation invocation,
            BiFunction<SignatureArguments, List<PbsEditorialSignature>, List<TypeView>> argumentTypes) {
        if (expected.isEmpty()) return members;
        var struct = receiver.kind() == Kind.STRUCT ? model.structInfo(receiver) : null;
        var arguments = invocation == null ? null : callArguments.readCompleted(invocation);
        var result = new ArrayList<PbsEditorialCompletionCandidate>();
        for (var member : members) {
            check.run();
            if (member.kind() == PbsEditorialSymbolKind.METHOD
                    && !member.signatures().isEmpty()) {
                var values =
                        arguments == null
                                ? List.<TypeView>of()
                                : argumentTypes.apply(arguments, member.signatures());
                var matching =
                        member.signatures().stream()
                                .filter(signature ->
                                        acceptsArgumentType(expected, signature.returnType()))
                                .filter(signature ->
                                        arguments == null
                                                || callCompatibility.compare(
                                                                signature, arguments, values, false)
                                                        != FrontendSignatureCompatibility
                                                                .INCOMPATIBLE)
                                .toList();
                if (!matching.isEmpty())
                    result.add(
                            presentation.callableCompletion(
                                    member.label(), member.kind(), member.origin(), matching));
                continue;
            }
            if (invocation != null) {
                result.add(member);
                continue;
            }
            TypeView type = null;
            if (member.kind() == PbsEditorialSymbolKind.FIELD && struct != null) {
                var field = struct.fields().get(member.label());
                if (field != null) type = field.type();
            } else if (member.kind() == PbsEditorialSymbolKind.CONST) {
                type = model.constTypes.get(receiver.name() + "." + member.label());
            }
            if (acceptsArgumentType(expected, type)) result.add(member);
        }
        return List.copyOf(result);
    }

    private void addArgumentFunctions(
            List<PbsEditorialCompletionCandidate> result,
            PbsEditorialCompletionCandidate candidate,
            List<TypeView> expected,
            Function<String, PbsAst.TopDecl> declarationOf) {
        if (expected.isEmpty()) {
            result.add(candidate);
            return;
        }
        var name = candidate.label();
        var declarations =
                model.sourceBindings == null
                        ? List.of(declarationOf.apply(name))
                        : model.sourceBindings.declarations().getOrDefault(name, List.of());
        var invocations = new ArrayList<PbsEditorialSignature>();
        var references = new ArrayList<PbsEditorialSignature>();
        for (var declaration : declarations) {
            check.run();
            if (!(declaration instanceof PbsAst.FunctionDecl function)) continue;
            var signature = presentation.signaturesForTopDecl(function).getFirst();
            var type =
                    typeOps.callableReturnType(
                            function.returnKind(),
                            function.returnType(),
                            function.resultErrorType(),
                            model);
            if (acceptsArgumentType(expected, type)) invocations.add(signature);
            var reference = TypeView.function("Fn", signature.parameterTypes(), type);
            if (expected.stream()
                    .anyMatch(expectedType ->
                            expectedType.kind() == Kind.FN
                                    && typeOps.compatible(reference, expectedType)))
                references.add(signature);
        }
        if (!invocations.isEmpty()) {
            result.add(
                    presentation.callableCompletion(
                            name,
                            PbsEditorialSymbolKind.FUNCTION,
                            candidate.origin(),
                            invocations));
        }
        if (references.size() == 1) {
            result.add(
                    presentation.callableCompletion(
                            name,
                            PbsEditorialSymbolKind.CALLBACK,
                            candidate.origin(),
                            references));
        }
    }

    private boolean acceptsArgumentType(List<TypeView> expected, TypeView actual) {
        return expected.isEmpty()
                || actual == null
                || expected.stream().anyMatch(type -> typeOps.compatible(actual, type));
    }

    private boolean acceptsArgumentKind(List<TypeView> expected, Kind... kinds) {
        return expected.isEmpty()
                || expected.stream().anyMatch(type -> List.of(kinds).contains(type.kind()));
    }
}
