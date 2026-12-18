package p.studio.compiler.services;

import java.util.*;
import p.studio.compiler.models.*;
import p.studio.compiler.pbs.PbsFrontendCompiler.ImportedGlobalSurface;
import p.studio.compiler.pbs.lowering.PbsImportedGlobalSlots;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.utilities.structures.ReadOnlyList;

/**
 * Resolves PBS-private symbolic global references before publishing common IR. No storage is
 * cloned.
 */
final class PbsGlobalReferenceLinker {
    private record Key(FileId file, String name) {}

    static IRBackend resolve(
            IRBackend backend, Map<FileId, ReadOnlyList<ImportedGlobalSurface>> imports) {
        if (imports.values().stream()
                .noneMatch(
                        values -> values.stream().anyMatch(ImportedGlobalSurface::directlyVisible)))
            return backend;
        var globals = new HashMap<Key, IRGlobal>();
        for (var global : backend.getGlobals())
            globals.put(new Key(global.fileId(), global.name()), global);
        var functions = new ArrayList<IRBackendExecutableFunction>();
        for (var function : backend.getExecutableFunctions()) {
            var ownedNames = new HashSet<String>();
            for (var global : backend.getGlobals())
                if (global.fileId().equals(function.fileId())) ownedNames.add(global.name());
            var importedSlots =
                    PbsImportedGlobalSlots.index(
                            ownedNames,
                            imports.getOrDefault(function.fileId(), ReadOnlyList.empty()));
            if (importedSlots.isEmpty()) {
                functions.add(function);
                continue;
            }
            var instructions = new ArrayList<IRBackendExecutableFunction.Instruction>();
            for (var instruction : function.instructions()) {
                if ((instruction.kind() == IRBackendExecutableFunction.InstructionKind.GET_GLOBAL
                                || instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.SET_GLOBAL)
                        && importedSlots.containsKey(instruction.expectedArgSlots())) {
                    var imported = importedSlots.get(instruction.expectedArgSlots());
                    var global =
                            Objects.requireNonNull(
                                    globals.get(
                                            new Key(
                                                    imported.span().getFileId(),
                                                    imported.globalName())),
                                    "Visible PBS global binding has no defining storage");
                    instruction =
                            new IRBackendExecutableFunction.Instruction(
                                    instruction.kind(),
                                    ModuleId.none(),
                                    "",
                                    null,
                                    null,
                                    null,
                                    instruction.label(),
                                    instruction.targetLabel(),
                                    global.slot(),
                                    instruction.expectedRetSlots(),
                                    instruction.span(),
                                    instruction.registryInstruction());
                }
                instructions.add(instruction);
            }
            functions.add(
                    new IRBackendExecutableFunction(
                            function.fileId(),
                            function.moduleId(),
                            function.callableName(),
                            function.callableId(),
                            function.sourceStart(),
                            function.sourceEnd(),
                            function.paramSlots(),
                            function.localSlots(),
                            function.returnSlots(),
                            function.maxStackSlots(),
                            ReadOnlyList.wrap(instructions),
                            function.span(),
                            function.metadata(),
                            function.semanticFacts()));
        }
        return IRBackend.builder()
                .entryPointCallableName(backend.getEntryPointCallableName())
                .entryPointModuleId(backend.getEntryPointModuleId())
                .functions(backend.getFunctions())
                .syntheticFunctions(backend.getSyntheticFunctions())
                .globals(backend.getGlobals())
                .executableFunctions(ReadOnlyList.wrap(functions))
                .modulePool(backend.getModulePool())
                .callableSignatures(backend.getCallableSignatures())
                .intrinsicPool(backend.getIntrinsicPool())
                .reservedMetadata(backend.getReservedMetadata())
                .registry(backend.getRegistry())
                .romAssets(backend.getRomAssets())
                .lifecycleDeclaration(backend.getLifecycleDeclaration())
                .build();
    }
}
