package p.studio.compiler.pbs.lowering;

import p.studio.compiler.pbs.PbsFrontendCompiler.ImportedGlobalSurface;
import p.studio.utilities.structures.ReadOnlyList;
import java.util.*;

/** PBS-private temporary operands; all are resolved before common IR is published. */
public final class PbsImportedGlobalSlots {
    private PbsImportedGlobalSlots() {}
    public static Map<Integer, ImportedGlobalSurface> index(Set<String> ownedNames, ReadOnlyList<ImportedGlobalSurface> imports) {
        var result = new LinkedHashMap<Integer, ImportedGlobalSurface>();
        var names = new HashSet<>(ownedNames);
        for (var imported : imports) if (imported.directlyVisible() && names.add(imported.localName()))
            result.put(Integer.MAX_VALUE - result.size(), imported);
        return result;
    }
}
