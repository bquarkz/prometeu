package p.studio.compiler.pbs;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import p.assets.DataModel;
import p.studio.AppMode;
import p.studio.compiler.PBSDefinitions;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.pbs.stdlib.ResourceStdlibEnvironmentResolver;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;

public final class PbsDataModels {
    private PbsDataModels() {}

    public static List<DataModel> discover(List<Path> projects, int version, AppMode target) {
        var models = new TreeMap<String, DataModel>();
        for (var module :
                new ResourceStdlibEnvironmentResolver().resolve(version, target).modules()) {
            if ("core".equals(module.project()))
                for (var file : module.sourceFiles())
                    collect(file.source(), file.logicalPath(), models);
        }
        for (Path project : projects)
            for (String root : PBSDefinitions.PBS.getSourceRoots()) {
                Path dir = project.resolve(root);
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var files =
                        Files.find(
                                dir,
                                Integer.MAX_VALUE,
                                (path, attrs) ->
                                        attrs.isRegularFile()
                                                && path.toString().endsWith(".pbs"))) {
                    for (Path file : files.sorted().toList())
                        collect(Files.readString(file), file.toString(), models);
                } catch (IOException failure) {
                    throw new UncheckedIOException("Reading Data models in " + dir, failure);
                }
            }
        return List.copyOf(models.values());
    }

    private static void collect(String source, String location, Map<String, DataModel> models) {
        if (!source.contains("Data")) return;
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        for (var decl : ast.topDecls()) {
            if (!(decl instanceof PbsAst.RomDecl rom)
                    || rom.attributes().stream().noneMatch(a -> a.name().equals("Data"))) continue;
            if (diagnostics.hasErrors())
                throw new IllegalArgumentException(
                        location + ": " + diagnostics.iterator().next().getMessage());
            var fields =
                    rom.fields().stream()
                            .map(field ->
                                    new DataModel.Field(
                                            field.name(),
                                            field.typeRef().surface().equals("int")
                                                    ? DataModel.Kind.INTEGER
                                                    : DataModel.Kind.STRING,
                                            rom.fieldDefaults().get(field.name())))
                            .toList();
            if (models.putIfAbsent(rom.name(), new DataModel(rom.name(), fields)) != null)
                throw new IllegalArgumentException(
                        "Duplicate Data model " + rom.name() + " at " + location);
        }
    }
}
