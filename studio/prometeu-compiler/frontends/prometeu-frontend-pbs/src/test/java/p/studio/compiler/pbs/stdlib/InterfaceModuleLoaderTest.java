package p.studio.compiler.pbs.stdlib;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.diagnostics.ConsumedSources;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.utilities.structures.ReadOnlyList;

class InterfaceModuleLoaderTest {

    @Test
    void officialProviderRetainsRealSyntaxDiagnosticsAndIdentity() {
        var owner = new ProjectId(0);
        var files = new FileTable(1);
        var diagnostics = DiagnosticSink.empty();
        var source =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("fixture")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs", "fn broken( {\n"))),
                        "");
        var unit = new InterfaceModuleLoader().load(source, owner, files, diagnostics);
        var id = unit.sourceFiles().getFirst().fileId();
        assertTrue(InterfaceModuleLoader.isInterfaceSource(files.get(id)));
        var issue =
                diagnostics.stream()
                        .filter(d -> d.getSpan().getFileId().equals(id))
                        .findFirst()
                        .orElseThrow();
        assertEquals("E_PARSE_EXPECTED_TOKEN", issue.getCode());
        assertEquals(11, issue.getSpan().getStart());
        assertEquals(12, issue.getSpan().getEnd());
        var ordinary =
                new SourceHandle(
                        owner,
                        Path.of("@stdlib/sdk/fixture/main.pbs"),
                        Path.of("/tmp/app/@stdlib/sdk/fixture/main.pbs"),
                        0,
                        0,
                        ignored -> () -> new byte[0]);
        assertFalse(InterfaceModuleLoader.isInterfaceSource(ordinary));
    }

    @Test
    void shouldRegisterSyntheticStdlibFilesInFileTable() {
        final var projectTable = new ProjectTable();
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .name("app")
                                .version("1.0.0")
                                .rootPath(Path.of("/tmp/app"))
                                .sourceRoots(ReadOnlyList.wrap(List.of(Path.of("/tmp/app/src"))))
                                .build());
        final var fileTable = new FileTable(1);
        final var diagnostics = DiagnosticSink.empty();
        final var moduleSource =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "source.pbs",
                                                "declare host Gfx { fn draw() -> void; }"))),
                        "pub host Gfx;");

        final var module =
                new InterfaceModuleLoader().load(moduleSource, projectId, fileTable, diagnostics);

        assertTrue(diagnostics.isEmpty());
        assertEquals(1, module.sourceFiles().size());
        assertEquals(1, module.barrelFiles().size());
        assertFalse(module.sourceFiles().getFirst().fileId().isNone());
        assertFalse(module.barrelFiles().getFirst().fileId().isNone());
        // Capture must already exist after parsing; these assertions precede any test read.
        var consumed = ConsumedSources.capture(fileTable, 4096, 10, 16384);
        assertEquals(2, consumed.size());
        assertTrue(consumed.stream().allMatch(s -> s.kind().equals("sdk")));
        assertTrue(
                consumed.stream()
                        .anyMatch(s -> s.text().equals("declare host Gfx { fn draw() -> void; }")));
        assertTrue(fileTable.get(module.sourceFiles().getFirst().fileId()).readUtf8().isPresent());
        assertTrue(fileTable.get(module.barrelFiles().getFirst().fileId()).readUtf8().isPresent());
        assertEquals(
                "declare host Gfx { fn draw() -> void; }",
                fileTable.get(module.sourceFiles().getFirst().fileId()).readUtf8().orElseThrow());
        assertEquals(
                "pub host Gfx;",
                fileTable.get(module.barrelFiles().getFirst().fileId()).readUtf8().orElseThrow());
    }

    @Test
    void shouldLoadAssetStdlibModuleWithPublicHostBarrel() {
        final var projectTable = new ProjectTable();
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .name("app")
                                .version("1.0.0")
                                .rootPath(Path.of("/tmp/app"))
                                .sourceRoots(ReadOnlyList.wrap(List.of(Path.of("/tmp/app/src"))))
                                .build());
        final var fileTable = new FileTable(1);
        final var diagnostics = DiagnosticSink.empty();
        final var moduleSource =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("asset")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs",
                                                """
                                                declare host LowAssets {
                                                  [Host(module = "asset", name = "load", version = 1)]
                                                  [Capability(name = "asset")]
                                                  [AssetLowering(param = 0)]
                                                  fn load(addressable: Addressable, slot: int) -> (status: int, loading_handle: int);
                                                }
                                                """))),
                        "pub host LowAssets;");

        final var module =
                new InterfaceModuleLoader().load(moduleSource, projectId, fileTable, diagnostics);

        assertTrue(
                diagnostics.isEmpty(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertEquals(1, module.sourceFiles().size());
        assertEquals(1, module.barrelFiles().size());
        assertEquals(
                "pub host LowAssets;",
                fileTable.get(module.barrelFiles().getFirst().fileId()).readUtf8().orElseThrow());
    }

    @Test
    void shouldLoadComposerStdlibModuleWithPublicServiceBarrel() {
        final var projectTable = new ProjectTable();
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .name("app")
                                .version("1.0.0")
                                .rootPath(Path.of("/tmp/app"))
                                .sourceRoots(ReadOnlyList.wrap(List.of(Path.of("/tmp/app/src"))))
                                .build());
        final var fileTable = new FileTable(1);
        final var diagnostics = DiagnosticSink.empty();
        final var moduleSource =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("composer")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs",
                                                """
                                                declare host LowComposer {
                                                  [Host(module = "composer", name = "bind_tilemap_bank", version = 1)]
                                                  [Capability(name = "composer")]
                                                  fn bind_tilemap_bank(tilemap_bank_slot: int) -> int;

                                                  [Host(module = "composer", name = "unbind_tilemap_bank", version = 1)]
                                                  [Capability(name = "composer")]
                                                  fn unbind_tilemap_bank() -> int;

                                                  [Host(module = "composer", name = "emit_screen_sprite", version = 1)]
                                                  [Capability(name = "composer")]
                                                  fn emit_screen_sprite(
                                                    glyph_id: int,
                                                    palette_id: int,
                                                    x: int,
                                                    y: int,
                                                    layer: int,
                                                    bank_id: int,
                                                    flip_x: bool,
                                                    flip_y: bool,
                                                    priority: int
                                                  ) -> int;
                                                }

                                                declare service Composer {
                                                  fn bind_tilemap_bank(tilemap_bank_slot: int) -> int {
                                                    return LowComposer.bind_tilemap_bank(tilemap_bank_slot);
                                                  }

                                                  fn unbind_tilemap_bank() -> int {
                                                    return LowComposer.unbind_tilemap_bank();
                                                  }

                                                  fn emit_screen_sprite(
                                                    glyph_id: int,
                                                    palette_id: int,
                                                    x: int,
                                                    y: int,
                                                    layer: int,
                                                    bank_id: int,
                                                    flip_x: bool,
                                                    flip_y: bool,
                                                    priority: int
                                                  ) -> int {
                                                    return LowComposer.emit_screen_sprite(glyph_id, palette_id, x, y, layer, bank_id, flip_x, flip_y, priority);
                                                  }
                                                }
                                                """))),
                        """
                        mod host LowComposer;
                        pub service Composer;
                        """);

        final var module =
                new InterfaceModuleLoader().load(moduleSource, projectId, fileTable, diagnostics);

        assertTrue(
                diagnostics.isEmpty(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertEquals(1, module.sourceFiles().size());
        assertEquals(1, module.barrelFiles().size());
        assertEquals(
                """
                mod host LowComposer;
                pub service Composer;
                """
                        .strip(),
                fileTable
                        .get(module.barrelFiles().getFirst().fileId())
                        .readUtf8()
                        .orElseThrow()
                        .strip());
    }
}
