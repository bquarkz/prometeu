package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class PbsMixinModulesTest {
    @TempDir Path root;

    private void project(String parent, String frameBody) throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"yard","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var tool = Files.createDirectories(root.resolve("src/tool"));
        Files.writeString(tool.resolve("mod.barrel"), "pub struct PulseTool;");
        Files.writeString(
                tool.resolve("types.pbs"),
                parent
                        + """
                        declare mixin Tool extends Base;
                        declare struct PulseTool with Tool { ctor make() {} }
                        """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { PulseTool as Pulse } from @yard:tool;
                [Frame] fn frame() -> void {
                """
                        + frameBody
                        + "\n}");
    }

    private void build() {
        var config = new BuilderPipelineConfig(false, root.toString());
        RustBackendPipeline.create()
                .compile(BuilderPipelineContext.fromConfig(config), LogAggregator.empty());
    }

    @Test
    void rejectsBothConstructorsEvenAcrossAliasesAndIntermediateMixins() throws Exception {
        project(
                "import { Behaviour as Base } from @core:scene/arena;\n",
                "let a = new Pulse(); let b = new Pulse.make();");
        var error = assertThrows(BuildException.class, this::build);
        assertEquals(
                2,
                error.getDiagnostics().stream()
                        .filter(d -> d.getCode().equals("E_SEM_BEHAVIOUR_CONSTRUCTION"))
                        .count(),
                error.getDiagnostics().stream()
                        .map(d -> d.getCode() + " " + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void rejectsManagedUIConstructionThroughAliasAndIntermediateMixin() throws Exception {
        project(
                "import { BehaviourUI as Base } from @core:scene/ui;\n",
                "let a = new Pulse(); let b = new Pulse.make();");
        var error = assertThrows(BuildException.class, this::build);
        assertEquals(
                2,
                error.getDiagnostics().stream()
                        .filter(d -> d.getCode().equals("E_SEM_BEHAVIOUR_CONSTRUCTION"))
                        .count(),
                error.getDiagnostics().stream()
                        .map(d -> d.getCode() + " " + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void uiInternalCapabilitiesCannotBeImportedForgedOrPassedAsNone() throws Exception {
        project("import { Behaviour as Base } from @core:scene/arena;\n", "");
        var source = root.resolve("src/main.pbs");
        Files.writeString(
                source,
                "import { GameObjectUI } from @core:scene/ui; fn probe(owner: GameObjectUI) { let active = owner.visible(); } [Frame] fn frame() -> void {}");
        try {
            build();
        } catch (BuildException error) {
            fail(
                    error.getDiagnostics().stream()
                            .map(d -> d.getCode() + " " + d.getMessage())
                            .toList()
                            .toString());
        }
        var attacks =
                List.of(
                        "import { UIKey } from @core:scene/ui; [Frame] fn frame() -> void { let key = new UIKey(); }",
                        "import { GameObjectUI } from @core:scene/ui; fn attack(owner: GameObjectUI) { owner.retire(none); } [Frame] fn frame() -> void {}",
                        "import { GameObjectUI } from @core:scene/ui; fn attack(owner: GameObjectUI) { let x = owner.slot(none, 0 as long); } [Frame] fn frame() -> void {}",
                        "import { GameObjectUI, BehaviourUISlot } from @core:scene/ui; fn attack(owner: GameObjectUI, slot: BehaviourUISlot) { let ok = owner.attach_slot(none, 0 as long, slot); } [Frame] fn frame() -> void {}",
                        "import { GameObjectUI } from @core:scene/ui; fn attack(owner: GameObjectUI) { owner.record_status(none, 7); } [Frame] fn frame() -> void {}",
                        "import { GameObjectUI } from @core:scene/ui; declare struct UIKey(); fn attack(owner: GameObjectUI) { owner.retire(new UIKey()); } [Frame] fn frame() -> void {}");
        for (var attack : attacks) {
            Files.writeString(source, attack);
            assertThrows(BuildException.class, this::build, attack);
        }
    }

    @Test
    void trustedCoreSourceCanConstructTheGamesConcreteBehaviour() throws Exception {
        project("import { Behaviour as Base } from @core:scene/arena;\n", "create_pair();");
        var source = root.resolve("src/main.pbs");
        Files.writeString(
                source,
                "import { create_pair } from @core:mixin_fixture;\n" + Files.readString(source));
        build();
    }

    @Test
    void allowsAnUnrelatedHomonymAndNamedOrPositionalConstruction() throws Exception {
        project(
                "import { Behaviour as Base } from @yard:custom;\n",
                "let a = new Pulse(); let b = new Pulse.make();");
        var custom = Files.createDirectories(root.resolve("src/custom"));
        Files.writeString(custom.resolve("mod.barrel"), "pub mixin Behaviour;");
        Files.writeString(custom.resolve("main.pbs"), "declare mixin Behaviour;");
        build();
    }

    @Test
    void importedMembersUseTheDeclarationModulesContractAndFunction() throws Exception {
        project(
                "import { Count as Base } from @yard:counter;\n",
                """
                let first = new Pulse();
                let view: Reader = first;
                let n = view.read();
                """);
        var path = root.resolve("src/main.pbs");
        Files.writeString(path, "import { Reader } from @yard:counter;\n" + Files.readString(path));
        var base = Files.createDirectories(root.resolve("src/counter"));
        Files.writeString(base.resolve("mod.barrel"), "pub contract Reader; pub mixin Count;");
        Files.writeString(
                base.resolve("main.pbs"),
                """
                declare contract Reader { fn read()->int; }
                fn initial()->int { return 7; }
                declare mixin Count { fn value()->int { return initial(); } }
                implements Reader for Count using count { fn read()->int { return count.value(); } }
                """);
        try {
            build();
        } catch (BuildException ex) {
            fail(
                    ex.getDiagnostics().stream()
                            .map(d -> d.getCode() + " " + d.getMessage())
                            .toList()
                            .toString());
        }
    }

    @Test
    void importedMixinProvidesDefaultsToTheConcreteConstructor() throws Exception {
        project(
                "import { Count as Base } from @yard:counter;\n",
                """
                let first = new Pulse();
                if first.value != 7 { let bad = 1 / 0; }
                let second = new Pulse.make();
                if second.value != 7 { let bad = 1 / 0; }
                """);
        var base = Files.createDirectories(root.resolve("src/counter"));
        Files.writeString(base.resolve("mod.barrel"), "pub mixin Count;");
        Files.writeString(base.resolve("main.pbs"), "declare mixin Count(pub mut value: int = 7);");
        try {
            build();
        } catch (BuildException ex) {
            fail(
                    ex.getDiagnostics().stream()
                            .map(d -> d.getCode() + " " + d.getMessage())
                            .toList()
                            .toString());
        }
    }

    @Test
    void rejectsInvalidNominalDefaultInUnusedImportedMixin() throws Exception {
        project("declare mixin Base;\n", "");
        var models = Files.createDirectories(root.resolve("src/models"));
        Files.writeString(models.resolve("mod.barrel"), "pub struct Model;");
        Files.writeString(models.resolve("main.pbs"), "declare struct Model(pub value: int);");
        var counter = Files.createDirectories(root.resolve("src/counter"));
        Files.writeString(counter.resolve("mod.barrel"), "pub mixin Count;");
        Files.writeString(
                counter.resolve("main.pbs"),
                "import { Model } from @yard:models; declare mixin Count(pub mut value: Model = 0);");
        var error = assertThrows(BuildException.class, this::build);
        assertTrue(
                error.getDiagnostics().stream()
                        .anyMatch(d -> d.getCode().equals("E_SEM_FIELD_DEFAULT_TYPE")),
                error.getDiagnostics().stream()
                        .map(d -> d.getCode() + " " + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void documentedBaseChainBuildsToVerifiedBytecode() throws Exception {
        var resource = "/pbs-knowledge/specs/28. Stateful Mixins Specification.md";
        try (var stream = PbsMixinModulesTest.class.getResourceAsStream(resource)) {
            assertNotNull(stream);
            var chapter = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            var examples = Pattern.compile("(?s)```pbs\\R(.*?)```").matcher(chapter);
            while (examples.find()) {
                var snippet = examples.group(1);
                if (snippet.contains("fn verify_base_chain()")) {
                    project(
                            "declare mixin Base;\n",
                            "if !verify_base_chain() { let bad = 1 / 0; }");
                    var frame = root.resolve("src/main.pbs");
                    var main = Files.readString(frame);
                    int entry = main.indexOf("[Frame]");
                    Files.writeString(
                            frame,
                            main.substring(0, entry) + snippet + "\n" + main.substring(entry));
                    build();
                    return;
                }
            }
            fail("Missing verify_base_chain example");
        }
    }

    @Test
    void previousBodiesUseTheirOwnAliasesAndContractApplication() throws Exception {
        project(
                """
                import { Count as Base, Reader as Source, Tag as Name } from @yard:counter;
                override implements Source<Name> for Tool using tool {
                    fn read(input: Name) -> int { return base.read(input) + 1; }
                    fn nth() -> int { return 100; }
                }
                override implements Source<Name> for PulseTool using pulse {
                    fn read(input: Name) -> int { return base.read(input) + base.nth(); }
                    fn nth() -> int { return 10; }
                }
                """,
                """
                let pulse = new Pulse();
                let view: Reader<Tag> = pulse;
                if view.read(new Tag(3)) != 124 { let bad = 1 / 0; }
                """);
        var path = root.resolve("src/main.pbs");
        Files.writeString(
                path, "import { Reader, Tag } from @yard:counter;\n" + Files.readString(path));
        var parent = Files.createDirectories(root.resolve("src/counter"));
        Files.writeString(
                parent.resolve("mod.barrel"),
                "pub contract Reader<T>; pub mixin Count; pub struct Tag;");
        Files.writeString(
                parent.resolve("main.pbs"),
                """
                declare contract Reader<T> {
                    fn read(input: T) -> int;
                    fn nth() -> int;
                }
                declare contract Other { fn nth() -> int; }
                declare struct Tag(pub number: int);
                fn factor() -> int { return 20; }
                declare mixin Count { private fn factor() -> int { return factor(); } }
                implements Reader<Tag> for Count using count {
                    fn read(input: Tag) -> int { return input.number + count.factor(); }
                    fn nth() -> int { return 30; }
                }
                implements Other for Count using count { fn nth() -> int { return 200; } }
                """);
        build();
    }
}
