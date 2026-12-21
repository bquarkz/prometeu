package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.*;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.PbsReservedMetadataExtractor;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator;
import p.studio.compiler.pbs.parser.PbsBarrelParser;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.semantics.PbsDeclarationSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsFlowSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsLifecycleSemanticsValidator;
import p.studio.compiler.pbs.semantics.PbsRejectedTypeOccurrence;
import p.studio.compiler.pbs.semantics.PbsSourceNominalVisibility;
import p.studio.compiler.source.Span;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ModuleId;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.compiler.source.tables.NameTable;
import p.studio.utilities.structures.ReadOnlyList;

/** Adapts immutable editor sources to the compiler's semantic context builder. */
public final class PbsSnapshotSemantics {
    private PbsSnapshotSemantics() {}

    public static boolean validate(
            FrontendDiagnosticSnapshot snapshot,
            PbsAst.File current,
            FileId currentId,
            DiagnosticSink output,
            Runnable check,
            boolean analyzeFlow,
            List<String> completed) {
        var table = new ModuleTable();
        var sources = new ArrayList<PbsParsedSourceFile>();
        var sourceUnits =
                new LinkedHashMap<
                        ModuleReference, ArrayList<PbsModuleVisibilityValidator.SourceFile>>();
        var barrelUnits =
                new LinkedHashMap<
                        ModuleReference, ArrayList<PbsModuleVisibilityValidator.BarrelFile>>();
        var docs = new ArrayList<>(snapshot.sources());
        if (docs.stream().noneMatch(d -> d.path().equals(snapshot.document().path())))
            docs.add(snapshot.document());
        int nextId = 1;
        var paths = new HashSet<Path>();
        for (var doc : docs) {
            check.run();
            if (!paths.add(doc.path())) return false;
            if (doc.moduleProject() == null || doc.sourceRole() == FrontendSourceRole.UNKNOWN)
                return false;
            var ref = new ModuleReference(doc.moduleProject(), ReadOnlyList.wrap(doc.modulePath()));
            var id =
                    doc.path().equals(snapshot.document().path())
                            ? currentId
                            : new FileId(nextId++);
            var sink = DiagnosticSink.empty();
            var sdk = doc.origin().equals("SDK") || doc.origin().equals("CORE");
            if (doc.sourceRole() == FrontendSourceRole.MODULE_SURFACE) {
                var tokens = PbsLexer.lex(doc.text(), id, sink, Integer.MAX_VALUE, check);
                var ast = PbsBarrelParser.parse(tokens, id, sink, check);
                barrelUnits
                        .computeIfAbsent(ref, ignored -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.BarrelFile(id, ast));
            } else {
                var ast = current;
                if (!doc.path().equals(snapshot.document().path())) {
                    var tokens = PbsLexer.lex(doc.text(), id, sink, Integer.MAX_VALUE, check);
                    ast =
                            PbsParser.parse(
                                    tokens,
                                    id,
                                    sink,
                                    sdk
                                            ? PbsParser.ParseMode.INTERFACE_MODULE
                                            : PbsParser.ParseMode.ORDINARY,
                                    check);
                }
                sources.add(
                        new PbsParsedSourceFile(
                                id,
                                ast,
                                table.register(ref),
                                sdk ? SourceKind.SDK_INTERFACE : SourceKind.PROJECT));
                sourceUnits
                        .computeIfAbsent(ref, ignored -> new ArrayList<>())
                        .add(new PbsModuleVisibilityValidator.SourceFile(id, ast));
            }
            if (sink.hasErrors()) return false;
        }
        var refs = new LinkedHashSet<>(sourceUnits.keySet());
        refs.addAll(barrelUnits.keySet());
        var modules = new ArrayList<PbsModuleVisibilityValidator.ModuleUnit>();
        for (var ref : refs) {
            check.run();
            var barrels = barrelUnits.getOrDefault(ref, new ArrayList<>());
            modules.add(
                    new PbsModuleVisibilityValidator.ModuleUnit(
                            new PbsModuleVisibilityValidator.ModuleCoordinates(
                                    ref.project(), ref.pathSegments()),
                            ReadOnlyList.wrap(sourceUnits.getOrDefault(ref, new ArrayList<>())),
                            ReadOnlyList.wrap(barrels)));
        }
        var validator = new PbsModuleVisibilityValidator();
        var linking = DiagnosticSink.empty();
        validator.validate(ReadOnlyList.wrap(modules), new NameTable(), linking, check);
        check.run();
        completed.add("linking");
        for (var d : linking) if (d.getSpan().getFileId().equals(currentId)) output.report(d);
        if (linking.hasErrors() || !analyzeFlow || current == null) return false;
        var admitted = new HashMap<ModuleId, Set<Span>>();
        for (var module : modules) {
            check.run();
            var ref =
                    new ModuleReference(
                            module.coordinates().project(), module.coordinates().pathSegments());
            admitted.put(
                    table.register(ref),
                    validator.siblingDeclarations(module, new NameTable(), check));
        }
        var publicExports =
                PbsPublicExports.capture(ReadOnlyList.wrap(modules), table, new NameTable(), check);
        var surface = snapshot.projectSurface().orElseThrow();
        var builder =
                new PbsImportedSemanticContextService(
                        new PbsReservedMetadataExtractor(), new PbsFrontendCompiler());
        var parsed = ReadOnlyList.wrap(sources);
        var contexts = builder.build(parsed, table, admitted, publicExports, check);
        check.run();
        var semanticDiagnostics = DiagnosticSink.empty();
        var nominalDiagnostics = DiagnosticSink.empty();
        var authored = sources.stream().filter(s -> s.fileId().equals(currentId)).findFirst();
        var authoredContext = contexts.get(currentId);
        if (authored.isPresent() && authoredContext != null)
            PbsSourceNominalVisibility.validate(
                    authored.get().ast(),
                    authoredContext.supplementalTopDecls(),
                    nominalDiagnostics,
                    check);
        var composed =
                new PbsFrontendPhaseService()
                        .composeMixins(parsed, contexts, table, semanticDiagnostics, false);
        check.run();
        if (composed != parsed)
            contexts = builder.build(composed, table, admitted, publicExports, check);
        var prepared =
                new PbsGenericProgramService()
                        .prepare(composed, contexts, table, semanticDiagnostics, surface);
        check.run();
        if (semanticDiagnostics.hasErrors()) {
            for (var diagnostic : nominalDiagnostics) output.report(diagnostic);
            for (var diagnostic : semanticDiagnostics)
                if (diagnostic.getSpan().getFileId().equals(currentId)) output.report(diagnostic);
            return false;
        }
        contexts = builder.build(prepared, table, admitted, publicExports, check);
        var context = contexts.get(currentId);
        if (context == null) return false;
        var source =
                prepared.stream()
                        .filter(s -> s.fileId().equals(currentId))
                        .findFirst()
                        .orElseThrow();
        var preparedAst = source.ast();
        new PbsDeclarationSemanticsValidator(new NameTable())
                .validate(
                        preparedAst,
                        source.sourceKind(),
                        source.moduleId(),
                        context.importedGlobals(),
                        semanticDiagnostics,
                        check);
        check.run();
        new PbsFlowSemanticsValidator()
                .validate(
                        preparedAst,
                        context.supplementalTopDecls(),
                        surface,
                        semanticDiagnostics,
                        check,
                        authoredContext == null ? context.bindings() : authoredContext.bindings(),
                        PbsRejectedTypeOccurrence.from(nominalDiagnostics));
        check.run();
        new PbsLifecycleSemanticsValidator()
                .validate(preparedAst, context.supplementalTopDecls(), semanticDiagnostics, check);
        for (var diagnostic : nominalDiagnostics) output.report(diagnostic);
        for (var diagnostic : semanticDiagnostics) {
            check.run();
            if (diagnostic.getSpan().getFileId().equals(currentId)) output.report(diagnostic);
        }
        check.run();
        return true;
    }
}
