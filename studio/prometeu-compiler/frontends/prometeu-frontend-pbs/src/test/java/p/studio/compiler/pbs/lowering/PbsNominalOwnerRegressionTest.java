package p.studio.compiler.pbs.lowering;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.*;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.services.PbsFrontendPhaseService;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.tables.*;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.structures.ReadOnlyList;

class PbsNominalOwnerRegressionTest {
    @TempDir Path temporary;

    @Test
    void declarationScopeAndSyntheticReceiverHaveDistinctResolutionEvidence() throws Exception {
        var json = new ObjectMapper();
        var reports = new ArrayList<Map<String, Object>>();
        var cases =
                json.readTree(getClass().getResourceAsStream("/production-regressions/cases.json"))
                        .path("cases");
        for (var example : cases) {
            String id = example.path("id").asText();
            if (!Set.of("F4-distinct", "F4-same-no-dependency", "F4-same-dependency", "F4-rename-a")
                    .contains(id)) continue;
            var root = Files.createDirectory(temporary.resolve(id)).toRealPath();
            var projects = new ProjectTable();
            var files = new FileTable(1);
            var project =
                    projects.register(
                            ProjectDescriptor.builder()
                                    .rootPath(root)
                                    .name("caseapp")
                                    .version("1")
                                    .sourceRoots(ReadOnlyList.from(root.resolve("src")))
                                    .build());
            var entries = example.path("files").fields();
            FileId main = null;
            while (entries.hasNext()) {
                var entry = entries.next();
                var path = root.resolve(entry.getKey());
                Files.createDirectories(path.getParent());
                Files.writeString(path, entry.getValue().asText());
                if (entry.getKey().endsWith(".pbs") || entry.getKey().endsWith(".barrel")) {
                    var file =
                            files.register(
                                    new SourceHandle(
                                            project,
                                            root.relativize(path),
                                            path,
                                            Files.size(path),
                                            0,
                                            SourceProviderFactory.filesystem()));
                    if (entry.getKey().equals("src/a/main.pbs")) main = file;
                }
            }
            assertNotNull(main);
            var context =
                    new FrontendPhaseContext(
                            projects,
                            files,
                            new BuildStack(ReadOnlyList.from(project)),
                            1,
                            AppMode.Game);
            var supplemental =
                    PbsFrontendPhaseService.importedSupplementalTopDeclsByFile(
                                    context, DiagnosticSink.empty(), BuildingIssueSink.empty())
                            .get(main);
            var diagnostics = DiagnosticSink.empty();
            var ast =
                    PbsParser.parse(
                            PbsLexer.lex(
                                    files.get(main).readUtf8().orElseThrow(), main, diagnostics),
                            main,
                            diagnostics);
            var types = new PbsRuntimeTypes(ast, supplemental, Map.of());
            var global =
                    (PbsAst.GlobalDecl)
                            ast.topDecls().stream()
                                    .filter(d -> d instanceof PbsAst.GlobalDecl)
                                    .findFirst()
                                    .orElseThrow();
            var declaration = types.contractTypes.declaration(global.explicitType());
            assertNotNull(declaration);
            var flattened = types.structs.get(global.explicitType().name());
            assertNotNull(flattened);
            assertEquals(declaration.span(), types.struct(global.explicitType()).span());
            assertEquals(
                    types.key(global.explicitType()),
                    types.key(PbsRuntimeTypes.type(global.explicitType().name())));
            reports.add(
                    Map.of(
                            "case",
                            id,
                            "source",
                            root.relativize(
                                            files.get(declaration.span().getFileId())
                                                    .getCanonPath())
                                    .toString(),
                            "flatOwnerSource",
                            root.relativize(files.get(flattened.span().getFileId()).getCanonPath())
                                    .toString(),
                            "declaredReceiverKey",
                            types.key(global.explicitType()),
                            "syntheticReceiverKey",
                            types.key(PbsRuntimeTypes.type(global.explicitType().name())),
                            "flatOwnerMatches",
                            declaration.span().equals(flattened.span())));
        }
        var directory = Path.of("build/production-regressions");
        Files.createDirectories(directory);
        json.writerWithDefaultPrettyPrinter()
                .writeValue(
                        Files.createTempFile(directory, "nominal-trace-", ".json").toFile(),
                        reports);
    }
}
