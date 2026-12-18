package p.studio.compiler.pbs;

import java.util.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;

/** First-order symbolic overlap checking; never enumerates only the used applications. */
final class PbsGenericCoherence {
    private record Term(String head, List<Term> children, boolean variable) {}

    private final PbsGenericInstantiation context;

    PbsGenericCoherence(PbsGenericInstantiation context, DiagnosticSink diagnostics) {
        this.context = context;
    }

    void validate(List<PbsAst.ImplementsDecl> rules) {
        var valid = new ArrayList<PbsAst.ImplementsDecl>();
        for (var rule : rules) {
            context.budget().visit(rule.span(), 0);
            var owner = context.declaration(rule.ownerType());
            var target = context.declaration(rule.contractType());
            if (!(target instanceof PbsAst.ContractDecl contract)) {
                context.error(
                        "IMPLEMENTATION",
                        "Implementation target must resolve to a contract",
                        rule.contractType().span());
                continue;
            }
            if (!rule.typeParameters().isEmpty()) {
                var names =
                        new HashSet<>(
                                rule.typeParameters().stream()
                                        .map(PbsAst.TypeParameter::name)
                                        .toList());
                var arguments = rule.ownerType().arguments();
                var bound = new HashSet<String>();
                boolean ownerValid =
                        owner instanceof PbsAst.StructDecl s
                                && !s.typeParameters().isEmpty()
                                && s.typeParameters().size() == arguments.size();
                for (var argument : arguments)
                    ownerValid &=
                            argument.kind() == PbsAst.TypeRefKind.SIMPLE
                                    && argument.arguments().isEmpty()
                                    && names.contains(argument.name())
                                    && bound.add(argument.name());
                ownerValid &= bound.equals(names) && names.size() == rule.typeParameters().size();
                if (!ownerValid) {
                    context.error(
                            "OWNER",
                            "Generic implements must bind each parameter exactly once through a direct generic struct owner",
                            rule.ownerType().span());
                    continue;
                }
                if (!context.sameModule(rule.span(), owner.span())) {
                    context.error(
                            "OWNER_MODULE",
                            "Generic implements must belong to the module declaring its owner",
                            rule.span());
                    continue;
                }
            }
            if (contract.typeParameters().size() != rule.contractType().arguments().size()) {
                context.error(
                        "ARITY",
                        "Implementation target has incorrect contract arity",
                        rule.contractType().span());
                continue;
            }
            var bindings = new HashMap<String, PbsAst.TypeRef>();
            for (int i = 0; i < contract.typeParameters().size(); i++)
                bindings.put(
                        contract.typeParameters().get(i).name(),
                        rule.contractType().arguments().get(i));
            for (var signature : contract.signatures()) {
                var expected = PbsTypeSubstitution.substitute(signature, bindings);
                var count = rule.methods().stream().filter(m -> matches(m, expected)).count();
                if (count != 1)
                    context.error(
                            "SIGNATURE",
                            "Implementation must supply exactly one matching " + signature.name(),
                            rule.span());
            }
            if (rule.methods().size() != contract.signatures().size())
                context.error(
                        "SIGNATURE",
                        "Implementation must be complete with no extra methods",
                        rule.span());
            valid.add(rule);
        }
        for (int i = 0; i < valid.size(); i++)
            for (int j = 0; j < i; j++) {
                var left = valid.get(i);
                var right = valid.get(j);
                context.budget().visit(left.span(), 0);
                var substitutions = new HashMap<String, Term>();
                if (unify(
                                term(left.ownerType(), left, 0),
                                term(right.ownerType(), right, 0),
                                substitutions,
                                left.span(),
                                0)
                        && unify(
                                term(left.contractType(), left, 0),
                                term(right.contractType(), right, 0),
                                substitutions,
                                left.span(),
                                0))
                    context.error(
                            "OVERLAP",
                            "Overlapping implementations can produce the same concrete owner/contract pair; conflicting declaration at "
                                    + right.span(),
                            left.span());
            }
    }

    private boolean matches(PbsAst.FunctionDecl method, PbsAst.FunctionSignature expected) {
        if (!method.name().equals(expected.name())
                || method.parameters().size() != expected.parameters().size()
                || (method.returnKind() == PbsAst.ReturnKind.RESULT)
                        != (expected.returnKind() == PbsAst.ReturnKind.RESULT)
                || !context.resultKey(method.returnType())
                        .equals(context.resultKey(expected.returnType()))
                || !context.key(method.resultErrorType())
                        .equals(context.key(expected.resultErrorType()))) return false;
        for (int i = 0; i < method.parameters().size(); i++)
            if (!context.key(method.parameters().get(i).typeRef())
                    .equals(context.key(expected.parameters().get(i).typeRef()))) return false;
        return true;
    }

    private Term term(PbsAst.TypeRef type, PbsAst.ImplementsDecl rule, int depth) {
        if (type == null) return new Term("void", List.of(), false);
        context.budget().visit(type.span(), depth);
        if (type.kind() == PbsAst.TypeRefKind.GROUP) return term(type.inner(), rule, depth + 1);
        if (type.kind() == PbsAst.TypeRefKind.SIMPLE) {
            for (int i = 0; i < rule.typeParameters().size(); i++)
                if (rule.typeParameters().get(i).name().equals(type.name()))
                    return new Term(PbsContractTypes.nominal(rule) + ":" + i, List.of(), true);
        }
        var children = new ArrayList<Term>();
        for (var argument : type.arguments()) children.add(term(argument, rule, depth + 1));
        for (var field : type.fields()) children.add(term(field.typeRef(), rule, depth + 1));
        if (type.inner() != null) children.add(term(type.inner(), rule, depth + 1));
        var declaration = context.declaration(type);
        var head =
                type.kind() == PbsAst.TypeRefKind.SIMPLE
                        ? declaration == null ? type.name() : PbsContractTypes.nominal(declaration)
                        : type.kind().name();
        context.budget().store(type.span(), 32L + head.length());
        return new Term(head, List.copyOf(children), false);
    }

    private Term dereference(Term term, Map<String, Term> substitutions, Span site) {
        while (term.variable() && substitutions.containsKey(term.head())) {
            context.budget().visit(site, 0);
            term = substitutions.get(term.head());
        }
        return term;
    }

    private boolean occurs(
            String variable, Term term, Map<String, Term> substitutions, Span site, int depth) {
        context.budget().visit(site, depth);
        term = dereference(term, substitutions, site);
        if (term.variable()) return variable.equals(term.head());
        for (var child : term.children())
            if (occurs(variable, child, substitutions, site, depth + 1)) return true;
        return false;
    }

    private boolean unify(Term a, Term b, Map<String, Term> substitutions, Span site, int depth) {
        context.budget().visit(site, depth);
        a = dereference(a, substitutions, site);
        b = dereference(b, substitutions, site);
        if (a.variable() && b.variable() && a.head().equals(b.head())) return true;
        if (a.variable()) {
            if (occurs(a.head(), b, substitutions, site, depth + 1)) return false;
            substitutions.put(a.head(), b);
            return true;
        }
        if (b.variable()) return unify(b, a, substitutions, site, depth + 1);
        if (!a.head().equals(b.head()) || a.children().size() != b.children().size()) return false;
        for (int i = 0; i < a.children().size(); i++)
            if (!unify(a.children().get(i), b.children().get(i), substitutions, site, depth + 1))
                return false;
        return true;
    }
}
