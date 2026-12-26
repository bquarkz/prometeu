package p.studio.compiler.pbs.semantics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;

/** Lexical bindings visible in a single authored source file. */
public record PbsSourceBindings(
        Map<String, List<PbsAst.TopDecl>> declarations,
        Set<String> suppressedTypeImports,
        Set<String> suppressedFunctionImports) {
    public PbsSourceBindings(Map<String, List<PbsAst.TopDecl>> declarations) {
        this(declarations, Set.of(), Set.of());
    }

    public PbsSourceBindings {
        var copy = new LinkedHashMap<String, List<PbsAst.TopDecl>>();
        declarations.forEach((name, values) -> copy.put(name, List.copyOf(values)));
        declarations = Map.copyOf(copy);
        suppressedTypeImports = Set.copyOf(suppressedTypeImports);
        suppressedFunctionImports = Set.copyOf(suppressedFunctionImports);
    }

    public static PbsSourceBindings empty() {
        return new PbsSourceBindings(Map.of());
    }

    public static void add(
            Map<String, List<PbsAst.TopDecl>> bindings, String name, PbsAst.TopDecl declaration) {
        if (name != null && !name.isBlank())
            bindings.computeIfAbsent(name, ignored -> new ArrayList<>()).add(declaration);
    }
}
