package p.studio.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.services.PbsImportEdge;
import p.studio.compiler.services.PbsImportIndex;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.FileId;

record PbsHighlightDependencyIndex(
        Map<List<String>, Map<String, ArrayList<PbsAst.TopDecl>>> indexes,
        Map<FileId, List<String>> owners) {
    static PbsHighlightDependencyIndex build(
            List<PbsModuleVisibilityValidator.ModuleUnit> units,
            Map<PbsAst.BarrelItem, Span> bound,
            Map<List<String>, Map<String, List<String>>> importBindings,
            Map<List<String>, Set<String>> ambiguousNames,
            Runnable check) {
        var indexes = new HashMap<List<String>, Map<String, ArrayList<PbsAst.TopDecl>>>();
        var owners = new HashMap<FileId, List<String>>();
        var edges = new ArrayList<PbsImportEdge<List<String>>>();
        for (var unit : units) {
            check.run();
            var key = new ArrayList<String>();
            key.add(unit.coordinates().project());
            key.addAll(unit.coordinates().pathSegments().asList());
            var index = new HashMap<String, ArrayList<PbsAst.TopDecl>>();
            indexes.put(key, index);
            for (var file : unit.sourceFiles()) {
                check.run();
                owners.put(file.fileId(), key);
                for (var d : file.ast().topDecls()) {
                    check.run();
                    var name =
                            switch (d) {
                                case PbsAst.BuiltinTypeDecl x -> x.name();
                                case PbsAst.StructDecl x -> x.name();
                                case PbsAst.RomDecl x -> x.name();
                                case PbsAst.ContractDecl x -> x.name();
                                case PbsAst.HostDecl x -> x.name();
                                case PbsAst.ServiceDecl x -> x.name();
                                case PbsAst.EnumDecl x -> x.name();
                                case PbsAst.ErrorDecl x -> x.name();
                                case PbsAst.FunctionDecl x -> x.name();
                                default -> null;
                            };
                    if (name != null)
                        index.computeIfAbsent(name, ignored -> new ArrayList<>()).add(d);
                }
                for (var imp : file.ast().imports()) {
                    check.run();
                    if (imp.moduleRef() == null || imp.moduleRef().project() == null) continue;
                    var target = new ArrayList<String>();
                    target.add(imp.moduleRef().project());
                    target.addAll(imp.moduleRef().pathSegments().asList());
                    for (var item : imp.items()) {
                        check.run();
                        edges.add(
                                new PbsImportEdge<>(
                                        key,
                                        target,
                                        item.name(),
                                        item.alias() == null ? item.name() : item.alias()));
                    }
                }
            }
        }
        var exports = new HashMap<List<String>, Map<String, ArrayList<Span>>>();
        for (var unit : units) {
            check.run();
            if (unit.barrelFiles().size() != 1) continue;
            var key = new ArrayList<String>();
            key.add(unit.coordinates().project());
            key.addAll(unit.coordinates().pathSegments().asList());
            var names = exports.computeIfAbsent(key, ignored -> new HashMap<>());
            for (var item : unit.barrelFiles().getFirst().ast().items()) {
                check.run();
                if (item.visibility() == PbsAst.Visibility.PUB && bound.containsKey(item))
                    names.computeIfAbsent(item.name(), ignored -> new ArrayList<>())
                            .add(bound.get(item));
            }
        }
        PbsImportIndex.propagate(
                indexes,
                edges,
                (edge, d) -> {
                    check.run();
                    if (PbsHighlightImports.ambiguous(
                            edge.target(),
                            edge.importedName(),
                            importBindings,
                            ambiguousNames,
                            new HashSet<>(),
                            check)) return false;
                    if (ambiguousNames
                            .getOrDefault(edge.source(), Set.of())
                            .contains(edge.localName())) return false;
                    var matches =
                            exports.getOrDefault(edge.target(), Map.of())
                                    .getOrDefault(edge.importedName(), new ArrayList<>());
                    return matches.size() == 1 && matches.getFirst().equals(d.span());
                },
                check);
        return new PbsHighlightDependencyIndex(indexes, owners);
    }
}
