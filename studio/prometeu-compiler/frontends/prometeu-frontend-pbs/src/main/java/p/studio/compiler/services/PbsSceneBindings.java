package p.studio.compiler.services;

import java.util.*;
import p.studio.api.project.EditorScene.Vector2Field;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.pbs.PbsBehaviourFields;
import p.studio.compiler.pbs.PbsMixins;
import p.studio.compiler.pbs.PbsSourceNames;
import p.studio.compiler.pbs.ast.PbsAst;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.stdlib.StdlibModuleSource;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.Diagnostics;
import p.studio.compiler.source.tables.ModuleReference;
import p.studio.compiler.source.tables.ModuleTable;
import p.studio.utilities.structures.ReadOnlyList;

/** Produces the closed set of constructor calls the Core needs for the authored ROM. */
final class PbsSceneBindings {
    static final ReadOnlyList<String> PATH = ReadOnlyList.from("scene", "bindings");
    private static final ModuleReference SCENE =
            new ModuleReference("core", ReadOnlyList.from("scene"));
    private static final ModuleReference ARENA =
            new ModuleReference("core", ReadOnlyList.from("scene", "arena"));

    private record Entry(
            String name,
            PbsAst.RomDecl config,
            ModuleReference module,
            PbsBehaviourFields fields,
            Set<String> hooks) {}

    private record Hook(String contract, String variable) {}

    private static final List<Hook> HOOKS =
            List.of(
                    new Hook("Updatable", "updater"),
                    new Hook("Blitable", "painter"),
                    new Hook("Initializable", "initializer"),
                    new Hook("Preparable", "preparer"),
                    new Hook("Cleanable", "cleaner"));

    static boolean isModule(PbsAst.ModuleRef ref) {
        return ref.project().equals("core") && ref.pathSegments().equals(PATH);
    }

    static StdlibModuleSource generate(
            ReadOnlyList<PbsParsedSourceFile> files,
            ModuleTable modules,
            PbsMixins mixins,
            FESurfaceContext surface,
            DiagnosticSink diagnostics) {
        var authored = new TreeSet<String>();
        var authoredUI = new TreeSet<String>();
        for (var asset : surface.assets())
            if ("GameObjectDef".equals(asset.romModel())
                    && asset.romValues().get("behaviours") instanceof Map<?, ?> types)
                types.keySet().forEach(name -> authored.add((String) name));
        for (var asset : surface.assets())
            if ("BehaviourUIDef".equals(asset.romModel())
                    && asset.romValues().get("kind") instanceof String name) authoredUI.add(name);

        var structs = new HashMap<ModuleReference, Map<String, PbsAst.StructDecl>>();
        for (var file : files)
            for (var decl : file.ast().topDecls())
                if (decl instanceof PbsAst.StructDecl s)
                    structs.computeIfAbsent(
                                    modules.get(file.moduleId()), ignored -> new HashMap<>())
                            .put(s.name(), s);

        var entries = new TreeMap<String, Entry>();
        var uiEntries = new TreeMap<String, Entry>();
        for (var file : files)
            for (var decl : file.ast().topDecls()) {
                if (!(decl instanceof PbsAst.RomDecl rom) || rom.attributes().isEmpty()) continue;
                var attr = rom.attributes().getFirst();
                boolean ui = attr.name().equals("BehaviourUI");
                if ((!attr.name().equals("Behaviour") && !ui)
                        || attr.arguments().size() != 1
                        || !(attr.arguments().getFirst().value()
                                instanceof PbsAst.AttributeStringValue value)) continue;
                var name = PbsSourceNames.decodeString(value.value());
                if (!(ui ? authoredUI : authored).contains(name)) continue;
                var module = modules.get(file.moduleId());
                var owner = structs.getOrDefault(module, Map.of()).get(name);
                if (owner == null) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARENA_BINDING_TYPE",
                            (ui ? "UI behaviour '" : "Arena behaviour '")
                                    + name
                                    + "' requires a struct with the same name in its module",
                            rom.span());
                    continue;
                }
                if (!(ui ? mixins.isManagedBehaviourUI(owner) : mixins.isManagedBehaviour(owner))) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARENA_BINDING_TYPE",
                            (ui ? "UI behaviour '" : "Arena behaviour '")
                                    + name
                                    + "' must use the "
                                    + (ui ? "BehaviourUI" : "Behaviour")
                                    + " mixin",
                            owner.span());
                    continue;
                }
                if (!PbsLexer.isIdentifierLexeme(name)
                        || !PbsLexer.isIdentifierLexeme(rom.name())) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARENA_BINDING_NAME",
                            "Invalid behaviour or configuration name",
                            rom.span());
                    continue;
                }
                if (module.pathSegments().isEmpty()
                        || !module.pathSegments().stream().allMatch(PbsLexer::isIdentifierLexeme)) {
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARENA_BINDING_MODULE",
                            "Declare a managed behaviour in an importable module",
                            rom.span());
                    continue;
                }
                PbsBehaviourFields fields;
                try {
                    fields = PbsBehaviourFields.describe(rom);
                } catch (IllegalArgumentException invalid) {
                    Diagnostics.error(
                            diagnostics, "E_ROM_FIELD_SCHEMA", invalid.getMessage(), rom.span());
                    continue;
                }
                var hooks = new HashSet<String>();
                for (var hook : HOOKS)
                    if (mixins.implementsContract(owner, SCENE, hook.contract()))
                        hooks.add(hook.contract());
                for (var contract : List.of("Enableable", "Disableable"))
                    if (mixins.implementsContract(owner, SCENE, contract)) hooks.add(contract);
                var entry = new Entry(name, rom, module, fields, hooks);
                if ((ui ? uiEntries : entries).putIfAbsent(name, entry) != null)
                    Diagnostics.error(
                            diagnostics,
                            "E_SEM_ARENA_BINDING_DUPLICATE",
                            "Multiple live bindings for " + name,
                            rom.span());
            }
        var code =
                new StringBuilder(
                        """
                        import { SceneDef, Updatable, Blitable, Initializable, Preparable, Enableable, Disableable, Cleanable, LiveScene, SceneBinder } from @core:scene;
                        import { GameObjectDef, GameObject, BehaviourRef, LiveBehaviour, ObjectBehaviours, ArenaAssembly, BindingIssue, DynamicFactory, create_renderer_behaviour, create_camera_behaviour } from @core:scene/arena;
                        import { BehaviourUIDef, GameObjectUI, BehaviourUISlot, BehaviourUIRef, UIAssembly } from @core:scene/ui;
                        """);
        var indices = new LinkedHashMap<String, Integer>();
        var retained = new HashSet<String>();
        for (var entry : entries.values()) {
            int index = indices.size();
            indices.put(entry.name(), index);
            code.append(
                    "import { %s as Actor%d, %s as Config%d } from @%s:%s;\n"
                            .formatted(
                                    entry.name(),
                                    index,
                                    entry.config().name(),
                                    index,
                                    PbsSourceNames.project(entry.module().project()),
                                    String.join("/", entry.module().pathSegments().asList())));
            for (var reference : entry.fields().references().values()) {
                retained.add(entry.name());
                retained.add(reference.targetType());
            }
        }
        var uiIndices = new LinkedHashMap<String, Integer>();
        var renderer = entries.get("SpriteRenderer");
        boolean bindRenderer =
                renderer != null
                        && PbsSourceNames.project(renderer.module().project()).equals("core")
                        && renderer.module()
                                .pathSegments()
                                .equals(ReadOnlyList.from("scene", "arena"));
        int rendererIndex = bindRenderer ? indices.get("SpriteRenderer") : -1;
        var camera = entries.get("Camera2D");
        boolean bindCamera =
                camera != null
                        && PbsSourceNames.project(camera.module().project()).equals("core")
                        && camera.module()
                                .pathSegments()
                                .equals(ReadOnlyList.from("scene", "arena"));
        int cameraIndex = bindCamera ? indices.get("Camera2D") : -1;
        if (bindRenderer)
            code.append("import { create_sprite_renderer } from @core:scene/arena;\n");
        var uiRetained = new HashSet<String>();
        for (var entry : uiEntries.values()) {
            int index = uiIndices.size();
            uiIndices.put(entry.name(), index);
            code.append(
                    "import { %s as UIActor%d, %s as UIConfig%d } from @%s:%s;\n"
                            .formatted(
                                    entry.name(),
                                    index,
                                    entry.config().name(),
                                    index,
                                    PbsSourceNames.project(entry.module().project()),
                                    String.join("/", entry.module().pathSegments().asList())));
            for (var reference : entry.fields().references().values()) {
                uiRetained.add(entry.name());
                if (indices.containsKey(reference.targetType()))
                    retained.add(reference.targetType());
                else uiRetained.add(reference.targetType());
            }
        }

        code.append("declare struct AuthoredAssembly(");
        var typedSlots = new StringJoiner(", ");
        boolean shortcutAttach = indices.size() > 1;
        if (shortcutAttach) {
            typedSlots.add("pub validatedRecords: array<GameObjectDef>");
            typedSlots.add("pub mut validatedCount: long");
        }
        indices.forEach((name, index) -> {
            if (retained.contains(name))
                typedSlots.add("pub actors%d: array<Actor%d>".formatted(index, index));
        });
        code.append(typedSlots).append(") {\nctor make(count: long) {\n");
        if (shortcutAttach)
            code.append(
                    "this.validatedRecords = new array<GameObjectDef>(count); this.validatedCount = 0 as long;\n");
        indices.forEach((name, index) -> {
            if (retained.contains(name))
                code.append("this.actors%d = new array<Actor%d>(count);\n".formatted(index, index));
        });
        code.append(
                """
                } }
                declare struct AuthoredBindings();
                implements SceneBinder for AuthoredBindings using binder {
                    fn assemblies(arenaCount: long, uiCount: long, uiSlots: long) -> (arena: ArenaAssembly, ui: UIAssembly) {
                        let arena = new AuthoredAssembly.make(arenaCount);
                        let arenaAssembly: ArenaAssembly = arena;
                        let uiAssembly: UIAssembly = new AuthoredUIAssembly.make(uiCount, uiSlots, arena);
                        return (arena: arenaAssembly, ui: uiAssembly);
                    }
                }
                implements ArenaAssembly for AuthoredAssembly using assembly {
                    fn validate(record: GameObjectDef) -> optional BindingIssue {
                        let count = record.behaviourCount;
                """);
        code.append(
                """
                if count < 0 || count > %d { return some(new BindingIssue(-1, "", "behaviours")); }
                let occupied = new array<str>(count);
                let found = 0;
                """
                        .formatted(authored.size()));
        for (var name : authored) {
            if (!PbsLexer.isIdentifierLexeme(name)) {
                Diagnostics.error(
                        diagnostics,
                        "E_SEM_ARENA_BINDING_NAME",
                        "Invalid behaviour name",
                        files.getFirst().ast().span());
                continue;
            }
            code.append("if let slot = record.behaviours[\"%s\"] {\n".formatted(name));
            var entry = entries.get(name);
            if (entry == null)
                code.append(
                        "return some(new BindingIssue(-1, \"%s\", \"type\"));\n".formatted(name));
            else {
                int index = indices.get(name);
                code.append(
                        """
                        if slot < 0 || slot >= count { return some(new BindingIssue(-1, "%1$s", "slot")); }
                        if let previous = occupied[slot] { return some(new BindingIssue(-1, "%1$s", "slot")); }
                        occupied[slot] = "%1$s";
                        found += 1;
                        if let config = record.configs[Config%2$d] {
                        """
                                .formatted(name, index));
                for (var member : entry.config().fields()) {
                    var key = entry.fields().keysByMember().get(member.name());
                    var spec = entry.fields().bySerializedKey().get(key);
                    var vector = entry.fields().vectors().get(key);
                    if (vector != null) {
                        var checks = vectorChecks(member.name(), vector);
                        if (!checks.isEmpty())
                            code.append(
                                    "if %s { return some(new BindingIssue(-1, \"%s\", \"%s\")); }\n"
                                            .formatted(checks, name, member.name()));
                    }
                    if (spec == null) continue;
                    var checks = new StringJoiner(" || ");
                    if (spec.minimum() > Integer.MIN_VALUE)
                        checks.add("config.%s < %d".formatted(member.name(), spec.minimum()));
                    if (spec.maximum() < Integer.MAX_VALUE)
                        checks.add("config.%s > %d".formatted(member.name(), spec.maximum()));
                    if (checks.length() != 0)
                        code.append(
                                "if %s { return some(new BindingIssue(-1, \"%s\", \"%s\")); }\n"
                                        .formatted(checks, name, member.name()));
                }
                code.append(
                        "} else { return some(new BindingIssue(-1, \"%s\", \"config\")); }\n"
                                .formatted(name));
            }
            code.append("}\n");
        }
        code.append(
                """
                    if found != count { return some(new BindingIssue(-1, "", "behaviours")); }
                """);
        if (shortcutAttach)
            code.append(
                    """
                        if assembly.validatedCount < assembly.validatedRecords.length {
                            assembly.validatedRecords[assembly.validatedCount] = record;
                            assembly.validatedCount += 1 as long;
                        }
                    """);
        code.append(
                """
                    return none;
                }
                fn attach_to(owner: GameObject, index: long) -> optional ObjectBehaviours {
                    let count = owner.definition.behaviourCount;
                    let slots = new array<LiveBehaviour>(count);
                """);
        if (bindRenderer)
            code.append(
                    """
                        let precreatedRenderer: optional Actor%d = none;
                        if owner.definition.behaviours["SpriteRenderer"].hasSome() {
                            if let config = owner.definition.configs[Config%d] {
                                let created = create_sprite_renderer(owner, config);
                                if created.status != 0 { return none; }
                                precreatedRenderer = created.renderer;
                            } else { return none; }
                        }
                    """
                            .formatted(rendererIndex, rendererIndex));
        if (shortcutAttach)
            code.append(
                    """
                        let validated = false;
                        if index >= (0 as long) && index < assembly.validatedRecords.length {
                            if let record = assembly.validatedRecords[index] { validated = record == owner.definition; }
                        }
                    """);
        code.append(
                """
                    for i: long from (0 as long) until (count as long) {
                """);
        for (var entry : entries.values()) {
            var name = entry.name();
            int index = indices.get(name);
            code.append(
                    """
                    if let slot = owner.definition.behaviours["%s"] {
                        if slot as long == i {
                            if let config = owner.definition.configs[Config%d] {
                    """
                            .formatted(name, index));
            if (bindRenderer && index == rendererIndex)
                code.append("if let actor = precreatedRenderer {\n");
            else code.append("let actor = new Actor%d.attach(owner, config);\n".formatted(index));
            code.append("let keep: BehaviourRef = actor;\n");
            if (retained.contains(name))
                code.append(
                        """
                        let actors = assembly.actors%d;
                        actors[index] = actor;
                        """
                                .formatted(index));
            var arguments = new StringJoiner(", ");
            for (var hook : HOOKS) {
                boolean enabled = entry.hooks().contains(hook.contract());
                if (enabled)
                    code.append(
                            "let %s: %s = actor;\n".formatted(hook.variable(), hook.contract()));
                arguments.add(enabled ? "some(" + hook.variable() + ")" : "none");
            }
            if (bindRenderer && index == rendererIndex)
                code.append(
                        "slots[i] = create_renderer_behaviour(\"%s\", actor, %s);\n"
                                .formatted(name, arguments));
            else if (bindCamera && index == cameraIndex)
                code.append(
                        "slots[i] = create_camera_behaviour(\"%s\", actor, %s);\n"
                                .formatted(name, arguments));
            else
                code.append(
                        "slots[i] = new LiveBehaviour.make(\"%s\", keep, %s);\n"
                                .formatted(name, arguments));
            if (entry.hooks().contains("Enableable"))
                code.append("let enableHook: Enableable = actor;\n");
            if (entry.hooks().contains("Disableable"))
                code.append("let disableHook: Disableable = actor;\n");
            code.append(
                    "if let live = slots[i] { live.set_activation_hooks(%s, %s); }\n"
                            .formatted(
                                    entry.hooks().contains("Enableable")
                                            ? "some(enableHook)"
                                            : "none",
                                    entry.hooks().contains("Disableable")
                                            ? "some(disableHook)"
                                            : "none"));
            if (shortcutAttach) code.append("if validated { continue; }\n");
            if (bindRenderer && index == rendererIndex) code.append("} else { return none; }\n");
            code.append("} else { return none; }\n}\n}\n");
        }
        code.append("}\n");
        code.append("return some(new ObjectBehaviours.make(owner, slots));\n");
        code.append(
                """
                }
                fn link(record: GameObjectDef, index: long) -> optional BindingIssue {
                    for i: long from (0 as long) until (record.behaviourCount as long) {
                """);
        for (var entry : entries.values()) {
            if (entry.fields().references().isEmpty()) continue;
            int index = indices.get(entry.name());
            code.append(
                    """
                    if let slot = record.behaviours["%s"] {
                        if slot as long == i {
                            if let actor = assembly.actors%d[index] {
                                if let config = record.configs[Config%d] {
                    """
                            .formatted(entry.name(), index, index));
            int referenceIndex = 0;
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                var reference = entry.fields().references().get(key);
                if (reference == null) continue;
                String target = "target" + referenceIndex++;
                String targets = target + "Peers";
                code.append("let %s = config.%s;\n".formatted(target, member.name()));
                if (reference.optional()) code.append("if %s != -1 {\n".formatted(target));
                var fail =
                        "return some(new BindingIssue(-1, \"%s\", \"%s\"));"
                                .formatted(entry.name(), member.name());
                var targetIndex = indices.get(reference.targetType());
                if (targetIndex == null) code.append(fail).append('\n');
                else
                    code.append(
                            """
                            let %1$s = assembly.actors%2$d;
                            if %3$s < 0 || %3$s as long >= %1$s.length { %4$s }
                            if let peer = %1$s[%3$s] { actor.%5$s = some(peer); }
                            else { %4$s }
                            """
                                    .formatted(targets, targetIndex, target, fail, member.name()));
                if (reference.optional())
                    code.append("} else { actor.%s = none; }\n".formatted(member.name()));
            }
            code.append("}\n}\n}\n}\n");
        }
        code.append(
                """
                    }
                    return none;
                }
                fn unlink(index: long) {
                """);
        for (var entry : entries.values()) {
            if (entry.fields().references().isEmpty()) continue;
            code.append(
                    "if let actor = assembly.actors%d[index] {\n"
                            .formatted(indices.get(entry.name())));
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                if (entry.fields().references().containsKey(key))
                    code.append("actor.%s = none;\n".formatted(member.name()));
            }
            code.append("}\n");
        }
        code.append("} }\n");
        code.append(
                "declare struct DynamicBindings(pub assembly: AuthoredAssembly, pub mut used: bool) { ctor make() { this.assembly = new AuthoredAssembly.make(1 as long); this.used = false; } }\n");
        code.append("implements DynamicFactory for DynamicBindings using dynamic {\n");
        code.append(
                "fn claim() -> bool { if dynamic.used { return false; } dynamic.used = true; return true; }\n");
        code.append("fn validate(record: GameObjectDef) -> optional BindingIssue {\n");
        code.append(
                "let binder: ArenaAssembly = dynamic.assembly; if let issue = binder.validate(record) { return some(issue); }\n");
        if (bindCamera)
            code.append(
                    "if record.behaviourCount == 1 && record.behaviours[\"Camera2D\"].hasSome() { return none; }\n");
        code.append(
                "if record.behaviourCount != 2 || !record.behaviours[\"SpriteRenderer\"].hasSome() { return some(new BindingIssue(-1, \"\", \"dynamic behaviours\")); }\n");
        code.append("let supported = 0;\n");
        for (var entry : entries.values()) {
            if (!entry.name().equals("SpriteRenderer")
                    && entry.hooks().contains("Updatable")
                    && entry.fields().references().isEmpty())
                code.append(
                        "if record.behaviours[\"%s\"].hasSome() { supported += 1; }\n"
                                .formatted(entry.name()));
        }
        code.append(
                "if supported != 1 { return some(new BindingIssue(-1, \"\", \"dynamic references or updater\")); } return none; }\n");
        code.append(
                "fn attach(owner: GameObject) -> optional ObjectBehaviours { let binder: ArenaAssembly = dynamic.assembly; return binder.attach_to(owner, 0 as long); }\n");
        code.append(
                "fn link(record: GameObjectDef) -> optional BindingIssue { let binder: ArenaAssembly = dynamic.assembly; return binder.link(record, 0 as long); }\n");
        code.append(
                "fn unlink() { let binder: ArenaAssembly = dynamic.assembly; binder.unlink(0 as long); } }\n");
        code.append(
                "fn dynamic_factory() -> DynamicFactory { let value: DynamicFactory = new DynamicBindings.make(); return value; }\n");
        code.append("declare struct AuthoredUIAssembly(");
        var uiSlots = new StringJoiner(", ");
        uiSlots.add("pub arena: AuthoredAssembly");
        uiIndices.forEach((name, index) -> {
            if (uiRetained.contains(name)) {
                uiSlots.add("pub actors%d: array<UIActor%d>".formatted(index, index));
                uiSlots.add("pub owners%d: array<int>".formatted(index));
            }
        });
        code.append(uiSlots)
                .append(
                        ") { ctor make(count: long, slots: long, arena: AuthoredAssembly) {\nthis.arena = arena;\n");
        uiIndices.forEach((name, index) -> {
            if (uiRetained.contains(name)) {
                code.append(
                        "this.actors%d = new array<UIActor%d>(slots);\n".formatted(index, index));
                code.append("this.owners%d = new array<int>(count);\n".formatted(index));
                code.append(
                        "for i: long from (0 as long) until count { this.owners%d[i] = 0; }\n"
                                .formatted(index));
            }
        });
        code.append(
                """
                } }
                implements UIAssembly for AuthoredUIAssembly using assembly {
                    fn validate(record: BehaviourUIDef) -> bool {
                """);
        for (var entry : uiEntries.values()) {
            int index = uiIndices.get(entry.name());
            code.append(
                    "if record.kind == \"%s\" {\nif let config = record.configs[UIConfig%d] {\n"
                            .formatted(entry.name(), index));
            if (entry.name().equals("GlyphUI"))
                code.append(
                        """
                        if config.bank < 0 || config.bank >= 16 || config.glyph < 0 || config.glyph > 65535 ||
                            config.palette < 0 || config.palette >= 64 ||
                            (config.size != 8 && config.size != 16 && config.size != 32) { return false; }
                        """);
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                var spec = entry.fields().bySerializedKey().get(key);
                var vector = entry.fields().vectors().get(key);
                if (vector != null) {
                    var checks = vectorChecks(member.name(), vector);
                    if (!checks.isEmpty())
                        code.append("if %s { return false; }\n".formatted(checks));
                }
                if (spec == null) continue;
                var checks = new StringJoiner(" || ");
                if (spec.minimum() > Integer.MIN_VALUE)
                    checks.add("config.%s < %d".formatted(member.name(), spec.minimum()));
                if (spec.maximum() < Integer.MAX_VALUE)
                    checks.add("config.%s > %d".formatted(member.name(), spec.maximum()));
                if (checks.length() != 0)
                    code.append("if %s { return false; }\n".formatted(checks));
            }
            code.append("return true;\n}\nreturn false;\n}\n");
        }
        code.append(
                "return false;\n}\nfn attach(owner: GameObjectUI, record: BehaviourUIDef, object: int, index: int, slot: int) -> optional BehaviourUISlot {\n");
        for (var entry : uiEntries.values()) {
            int index = uiIndices.get(entry.name());
            code.append(
                    "if record.kind == \"%s\" {\nif let config = record.configs[UIConfig%d] {\n"
                            .formatted(entry.name(), index));
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                var spec = entry.fields().bySerializedKey().get(key);
                var vector = entry.fields().vectors().get(key);
                if (vector != null) {
                    var checks = vectorChecks(member.name(), vector);
                    if (!checks.isEmpty())
                        code.append("if %s { return none; }\n".formatted(checks));
                }
                if (spec == null) continue;
                var checks = new StringJoiner(" || ");
                if (spec.minimum() > Integer.MIN_VALUE)
                    checks.add("config.%s < %d".formatted(member.name(), spec.minimum()));
                if (spec.maximum() < Integer.MAX_VALUE)
                    checks.add("config.%s > %d".formatted(member.name(), spec.maximum()));
                if (checks.length() != 0) code.append("if %s { return none; }\n".formatted(checks));
            }
            code.append(
                    "let actor = new UIActor%d.attach(owner, config);\nlet keep: BehaviourUIRef = actor;\n"
                            .formatted(index));
            if (entry.name().equals("GlyphUI"))
                code.append("if !owner.register_glyph(index, actor) { return none; }\n");
            if (uiRetained.contains(entry.name()))
                code.append(
                        """
                        assembly.actors%1$d[slot] = actor;
                        if let previous = assembly.owners%1$d[object] {
                            if previous == 0 { assembly.owners%1$d[object] = slot + 1; }
                            else { assembly.owners%1$d[object] = -1; }
                        } else { assembly.owners%1$d[object] = slot + 1; }
                        """
                                .formatted(index));
            var arguments = new StringJoiner(", ");
            for (var hook : HOOKS) {
                boolean enabled = entry.hooks().contains(hook.contract());
                if (enabled)
                    code.append(
                            "let %s: %s = actor;\n".formatted(hook.variable(), hook.contract()));
                arguments.add(enabled ? "some(" + hook.variable() + ")" : "none");
            }
            if (entry.hooks().contains("Enableable"))
                code.append("let enableHook: Enableable = actor;\n");
            if (entry.hooks().contains("Disableable"))
                code.append("let disableHook: Disableable = actor;\n");
            code.append(
                    "let live = new BehaviourUISlot.make(keep, %s);\nlive.set_activation_hooks(%s, %s);\nreturn some(live);\n}\nreturn none;\n}\n"
                            .formatted(
                                    arguments,
                                    entry.hooks().contains("Enableable")
                                            ? "some(enableHook)"
                                            : "none",
                                    entry.hooks().contains("Disableable")
                                            ? "some(disableHook)"
                                            : "none"));
        }
        code.append(
                """
                    return none;
                    }
                    fn link(record: BehaviourUIDef, slot: int) -> bool {
                """);
        for (var entry : uiEntries.values()) {
            if (entry.fields().references().isEmpty()) continue;
            int index = uiIndices.get(entry.name());
            code.append(
                    "if record.kind == \"%s\" {\nif let actor = assembly.actors%d[slot] {\nif let config = record.configs[UIConfig%d] {\n"
                            .formatted(entry.name(), index, index));
            int referenceIndex = 0;
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                var reference = entry.fields().references().get(key);
                if (reference == null) continue;
                String target = "target" + referenceIndex++;
                code.append("let %s = config.%s;\n".formatted(target, member.name()));
                if (reference.optional()) code.append("if %s != -1 {\n".formatted(target));
                var arenaTargetIndex = indices.get(reference.targetType());
                var targetIndex = uiIndices.get(reference.targetType());
                if (arenaTargetIndex != null)
                    code.append(
                            """
                            if %1$s < 0 || %1$s as long >= assembly.arena.actors%2$d.length { return false; }
                            if let peer = assembly.arena.actors%2$d[%1$s] { actor.%3$s = some(peer); }
                            else { return false; }
                            """
                                    .formatted(target, arenaTargetIndex, member.name()));
                else if (targetIndex == null) code.append("return false;\n");
                else
                    code.append(
                            """
                            if %1$s < 0 || %1$s as long >= assembly.owners%2$d.length { return false; }
                            if let encodedSlot = assembly.owners%2$d[%1$s] {
                                let targetSlot = encodedSlot - 1;
                                if targetSlot < 0 { return false; }
                                if let peer = assembly.actors%2$d[targetSlot] { actor.%3$s = some(peer); }
                                else { return false; }
                            } else { return false; }
                            """
                                    .formatted(target, targetIndex, member.name()));
                if (reference.optional())
                    code.append("} else { actor.%s = none; }\n".formatted(member.name()));
            }
            code.append("return true;\n}\n}\nreturn false;\n}\n");
        }
        code.append("return true;\n}\nfn unlink(slot: int) {\n");
        for (var entry : uiEntries.values()) {
            if (entry.fields().references().isEmpty()) continue;
            code.append(
                    "if let actor = assembly.actors%d[slot] {\n"
                            .formatted(uiIndices.get(entry.name())));
            for (var member : entry.config().fields()) {
                var key = entry.fields().keysByMember().get(member.name());
                if (entry.fields().references().containsKey(key))
                    code.append("actor.%s = none;\n".formatted(member.name()));
            }
            code.append("}\n");
        }
        code.append(
                """
                    }
                }
                fn scene_binder() -> SceneBinder {
                    let binder: SceneBinder = new AuthoredBindings();
                    return binder;
                }
                fn load_live_scene(definition: SceneDef, autoEnter: bool) -> LiveScene {
                    return new LiveScene.make(definition, scene_binder(), autoEnter);
                }
                """);
        return new StdlibModuleSource(
                "core",
                PATH,
                ReadOnlyList.from(new StdlibModuleSource.SourceFile("main.pbs", code.toString())),
                "pub fn scene_binder() -> SceneBinder;\npub fn dynamic_factory() -> DynamicFactory;\npub fn load_live_scene(definition: SceneDef, autoEnter: bool) -> LiveScene;");
    }

    private static String vectorChecks(String member, Vector2Field field) {
        var checks = new StringJoiner(" || ");
        for (String axis : new String[] {"x", "y"}) {
            if (field.minimum() > Integer.MIN_VALUE)
                checks.add("config.%s.%s < %d".formatted(member, axis, field.minimum()));
            if (field.maximum() < Integer.MAX_VALUE)
                checks.add("config.%s.%s > %d".formatted(member, axis, field.maximum()));
        }
        return checks.toString();
    }
}
