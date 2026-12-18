package p.studio.compiler.services;

import java.util.*;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsContractTypes;
import p.studio.compiler.pbs.PbsGenericInstantiation;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.utilities.structures.ReadOnlyList;

/** Instantiates once per program and emits bodies in their definition modules. */
final class PbsGenericProgramService {
    ReadOnlyList<PbsParsedSourceFile> prepare(
            ReadOnlyList<PbsParsedSourceFile> files,
            Map<FileId, PbsImportedSemanticContext> contexts,
            ModuleTable modules,
            DiagnosticSink diagnostics,
            FESurfaceContext surface) {
        if (files.stream().noneMatch(f -> PbsGenericInstantiation.needed(f.ast()))) return files;
        var sources =
                files.stream()
                        .map(f ->
                                new PbsGenericInstantiation.Source(
                                        f.ast(),
                                        contexts.getOrDefault(
                                                        f.fileId(),
                                                        PbsImportedSemanticContext.empty())
                                                .supplementalTopDecls(),
                                        f.moduleId()))
                        .toList();
        var prepared = new PbsGenericInstantiation(sources, diagnostics, surface).prepare();
        var sourceByFile = new HashMap<FileId, PbsParsedSourceFile>();
        files.forEach(f -> sourceByFile.put(f.fileId(), f));
        var output = new ArrayList<PbsParsedSourceFile>();
        for (var file : files) {
            var ast = prepared.files().get(file.fileId());
            var imports = new ArrayList<>(ast.imports().asList());
            var requested = prepared.dependencies().getOrDefault(file.fileId(), Set.of());
            var generatedImports = new HashMap<FileId, LinkedHashMap<String, String>>();
            for (var provider : prepared.files().entrySet()) {
                if (file.moduleId().equals(sourceByFile.get(provider.getKey()).moduleId()))
                    continue;
                for (var declaration : provider.getValue().topDecls()) {
                    var origin = PbsContractTypes.applicationOrigin(declaration);
                    if (origin != null && requested.contains(origin.declaration()))
                        generatedImports
                                .computeIfAbsent(
                                        provider.getKey(), ignored -> new LinkedHashMap<>())
                                .put(PbsGenericInstantiation.name(declaration), null);
                    else if (origin == null
                            && requested.stream()
                                    .anyMatch(d ->
                                            d.getClass() == declaration.getClass()
                                                    && d.span().equals(declaration.span()))
                            && PbsGenericInstantiation.name(declaration) != null)
                        generatedImports
                                .computeIfAbsent(
                                        provider.getKey(), ignored -> new LinkedHashMap<>())
                                .put(
                                        PbsGenericInstantiation.name(declaration),
                                        PbsGenericInstantiation.nominalBinding(declaration));
                }
            }
            for (var imported : generatedImports.entrySet()) {
                var provider = sourceByFile.get(imported.getKey());
                var module = modules.get(provider.moduleId());
                imports.add(
                        new PbsAst.ImportDecl(
                                ReadOnlyList.wrap(
                                        imported.getValue().entrySet().stream()
                                                .map(entry ->
                                                        new PbsAst.ImportItem(
                                                                entry.getKey(),
                                                                entry.getValue(),
                                                                ast.span()))
                                                .toList()),
                                new PbsAst.ModuleRef(
                                        module.project(), module.pathSegments(), ast.span()),
                                ast.span()));
            }
            output.add(
                    new PbsParsedSourceFile(
                            file.fileId(),
                            new PbsAst.File(ReadOnlyList.wrap(imports), ast.topDecls(), ast.span()),
                            file.moduleId(),
                            file.sourceKind()));
        }
        return ReadOnlyList.wrap(output);
    }
}
