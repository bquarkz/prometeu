package p.studio.compiler.services;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsPublicExports {
    private PbsPublicExports() {}

    static Map<ModuleId, Map<String, Set<Span>>> capture(
            ReadOnlyList<PbsModuleVisibilityValidator.ModuleUnit> modules,
            ModuleTable table,
            NameTable names,
            Runnable check) {
        var bound =
                new PbsModuleVisibilityValidator().boundBarrelDeclarations(modules, names, check);
        Map<ModuleId, Map<String, Set<Span>>> result = new HashMap<>();
        for (var module : modules) {
            check.run();
            var id =
                    table.register(
                            new ModuleReference(
                                    module.coordinates().project(),
                                    module.coordinates().pathSegments()));
            var byName = result.computeIfAbsent(id, ignored -> new HashMap<>());
            for (var barrel : module.barrelFiles())
                for (var item : barrel.ast().items()) {
                    check.run();
                    var span = bound.get(item);
                    if (item.visibility() == PbsAst.Visibility.PUB && span != null)
                        byName.computeIfAbsent(item.name(), ignored -> new HashSet<>()).add(span);
                }
        }
        return result;
    }
}
