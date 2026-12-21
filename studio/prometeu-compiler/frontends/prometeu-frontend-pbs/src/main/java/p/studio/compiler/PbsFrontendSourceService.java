package p.studio.compiler;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.FrontendBundledSources;
import p.studio.compiler.models.SourceKind;
import p.studio.compiler.pbs.linking.PbsModuleVisibilityValidator.ModuleCoordinates;
import p.studio.compiler.pbs.stdlib.InterfaceModuleLoader;
import p.studio.compiler.services.FrontendDocumentRequest;
import p.studio.compiler.services.FrontendEditorialContext;
import p.studio.compiler.services.FrontendLanguageService.BundledDocument;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.services.PbsAnimationProjection;
import p.studio.compiler.services.PbsAnimationProjection.Generated;
import p.studio.compiler.services.PbsFrontendPhaseService;
import p.studio.compiler.services.PbsFrontendPhaseService.PbsSemanticReadSurface;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.FileTableReader;
import p.studio.utilities.structures.ReadOnlyList;

final class PbsFrontendSourceService {
    public Optional<BundledDocument> bundledDocument(
            final FrontendPhaseContext phaseContext,
            final FrontendBundledSources.Family family,
            final List<String> module,
            final String member,
            final DiagnosticSink diagnostics) {
        final var namespace =
                switch (family) {
                    case SDK -> "sdk";
                    case CORE -> "core";
                };
        final var compilerPath = InterfaceModuleLoader.canonicalPath(namespace, module, member);
        final var surface =
                PbsFrontendPhaseService.semanticReadSurface(
                        phaseContext,
                        diagnostics,
                        BuildingIssueSink.empty(),
                        Optional.of(new ModuleCoordinates(namespace, ReadOnlyList.wrap(module))));
        // A module already present in the project graph reuses its canonical file id.
        for (int index = 0; index < phaseContext.fileTable.size(); index++) {
            final var file = new FileId(index);
            final var handle = phaseContext.fileTable.get(file);
            if (!handle.getCanonPath().equals(compilerPath)
                    || (surface.sourceKindByFile().get(file) != SourceKind.SDK_INTERFACE
                            && !surface.barrelsByFile().containsKey(file))) {
                continue;
            }
            final var editorial =
                    new FrontendEditorialContext(
                            editorialSyntax(surface, file),
                            surface.supplementalTopDeclsByFile()
                                    .getOrDefault(file, ReadOnlyList.empty()),
                            phaseContext.feSurfaceContext(),
                            phaseContext.fileTable,
                            surface);
            return handle.readUtf8()
                    .map(text ->
                            new BundledDocument(
                                    new FrontendSourceDocument(
                                            compilerPath,
                                            text,
                                            "bundled",
                                            handle.getRelativePath().toString(),
                                            "pbs",
                                            true,
                                            editorial),
                                    file));
        }
        return Optional.empty();
    }

    public Optional<FrontendSourceDocument> sourceDocument(
            final FrontendDocumentRequest request,
            final FrontendEditorialContext context,
            final Path path) {
        if (!(context.projectSurface() instanceof PbsSemanticReadSurface surface)
                || !(context.sourceFiles() instanceof FileTableReader files))
            return Optional.empty();
        FrontendSourceDocument projectSource = null;
        for (final var file : files.identifiers()) {
            final var syntax = editorialSyntax(surface, file);
            if (syntax == null) continue;
            final var handle = files.get(file);
            if (handle == null
                    || !handle.getCanonPath()
                            .toAbsolutePath()
                            .normalize()
                            .equals(path.toAbsolutePath().normalize())) continue;
            final var text = handle.readUtf8();
            if (text.isEmpty()) return Optional.empty();
            final boolean bundled =
                    surface.sourceKindByFile().get(file) == SourceKind.SDK_INTERFACE;
            final Path owner = surface.ownerRootByFile().get(file);
            final boolean generated =
                    path.toAbsolutePath()
                            .normalize()
                            .startsWith(Path.of("/virtual/generated/animations"));
            final boolean external =
                    generated
                            || bundled
                            || owner == null
                            || !owner.toAbsolutePath()
                                    .normalize()
                                    .equals(request.projectRoot().toAbsolutePath().normalize());
            final var source =
                    new FrontendSourceDocument(
                            path,
                            text.orElseThrow(),
                            generated
                                    ? "generated"
                                    : bundled ? "bundled" : external ? "dependency" : "project",
                            handle.getRelativePath().toString(),
                            "pbs",
                            external,
                            new FrontendEditorialContext(
                                    syntax,
                                    surface.supplementalTopDeclsByFile()
                                            .getOrDefault(file, ReadOnlyList.empty()),
                                    context.semanticContext(),
                                    files,
                                    surface),
                            generated
                                            && context.semanticContext()
                                                    instanceof FESurfaceContext animationContext
                                    ? animationContext.animations().stream()
                                            .map(PbsAnimationProjection::generate)
                                            .filter(g -> g.path().equals(path))
                                            .flatMap(g -> g.origins().stream())
                                            .toList()
                                    : List.of(),
                            generated
                                            && context.semanticContext()
                                                    instanceof FESurfaceContext animationContext
                                    ? animationContext.animations().stream()
                                            .map(PbsAnimationProjection::generate)
                                            .filter(g -> g.path().equals(path))
                                            .map(Generated::revision)
                                            .findFirst()
                                            .orElse("")
                                    : "");
            // A dependency may physically overlap a project source root. External
            // ownership wins even if another file-table entry treats it as local.
            if (external) return Optional.of(source);
            projectSource = source;
        }
        return Optional.ofNullable(projectSource);
    }

    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext) {
        if (phaseContext == null) {
            return Optional.empty();
        }
        final var semanticReadSurface =
                PbsFrontendPhaseService.semanticReadSurface(
                        phaseContext, DiagnosticSink.empty(), BuildingIssueSink.empty());
        return Optional.of(
                new FrontendEditorialContext(
                        null,
                        ReadOnlyList.empty(),
                        phaseContext.feSurfaceContext(),
                        phaseContext.fileTable,
                        semanticReadSurface));
    }

    public Optional<FrontendEditorialContext> prepareEditorialContext(
            final FrontendPhaseContext phaseContext, final FileId fileId) {
        if (phaseContext == null || fileId == null) {
            return Optional.empty();
        }
        final var semanticReadSurface =
                PbsFrontendPhaseService.semanticReadSurface(
                        phaseContext, DiagnosticSink.empty(), BuildingIssueSink.empty());
        final var ast = editorialSyntax(semanticReadSurface, fileId);
        if (ast == null) {
            return Optional.empty();
        }
        return Optional.of(
                new FrontendEditorialContext(
                        ast,
                        semanticReadSurface
                                .supplementalTopDeclsByFile()
                                .getOrDefault(fileId, ReadOnlyList.empty()),
                        phaseContext.feSurfaceContext(),
                        phaseContext.fileTable,
                        semanticReadSurface));
    }

    private static Object editorialSyntax(PbsSemanticReadSurface surface, FileId file) {
        final var ast = surface.astByFile().get(file);
        return ast == null ? surface.barrelsByFile().get(file) : ast;
    }
}
