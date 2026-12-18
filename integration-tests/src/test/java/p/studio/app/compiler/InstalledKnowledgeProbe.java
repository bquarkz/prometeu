package p.studio.app.compiler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import p.packer.Packer;
import p.studio.AppMode;
import p.studio.api.automation.AutomationException;
import p.studio.api.automation.AutomationFailure;
import p.studio.api.automation.ProjectKnowledge;
import p.studio.app.animation.AnimationInstalledProbe;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.services.FrontendReferenceProvider.Reference;
import p.studio.core.project.*;
import p.studio.core.shipper.StudioShipperService;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.compiler.CompilerLanguageServiceBridge;
import p.studio.lsp.services.compiler.ExternalSourceRegistry;
import p.studio.test.InstalledBackendPipeline;
import p.studio.test.PbxInspector;
import p.studio.utilities.logs.LogAggregator;

/** Separate JVM gate: product classes/resources must resolve exclusively from installDist JARs. */
public final class InstalledKnowledgeProbe {
    public static void main(String[] arguments) throws Exception {
        var provider = FrontendRegistryService.require("pbs");
        check(
                provider.getClass()
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .getPath()
                        .endsWith(".jar"),
                "Frontend must come from installed JAR");
        check(
                CompilerProjectKnowledge.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .getPath()
                        .endsWith(".jar"),
                "App must come from installed JAR");
        check(
                !Files.exists(Path.of("settings.gradle.kts")) && !Files.exists(Path.of("docs")),
                "No repository in working directory");
        verifyRuntimeCatalogs(provider.getClass().getClassLoader());
        if (arguments.length == 1 && arguments[0].equals("--catalog-only")) return;
        verifyBeaconWorkshop(provider.getClass().getClassLoader());
        var guideType = Class.forName("p.studio.app.mcp.McpConnectionGuide");
        check(
                guideType
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .getPath()
                        .endsWith(".jar"),
                "Lifecycle guide must come from installed JAR");
        var guide = (String) guideType.getField("INSTRUCTIONS").get(null);
        for (var requirement :
                List.of(
                        "studio_tests_start",
                        "studio_tests_transcript",
                        "disposable_reopen",
                        "studio_evidence_persist",
                        "studio_evidence_compare",
                        "explicit alpha",
                        "human manual-control",
                        "studio_headless_reset",
                        "same buildId",
                        "Unknown completedFrames is null",
                        "memcardChoice",
                        "details.control",
                        "clientRequestId",
                        "studio_assets_preview",
                        "studio_assets_commit",
                        "studio_assets_result",
                        "Sound is deferred"))
            check(
                    guide.contains(requirement),
                    "Missing installed recovery guidance: " + requirement);
        System.out.println("Installed lifecycle and recovery guide verified");
        Path root = Files.createDirectory(Path.of("example")).toRealPath();
        var docs = provider.documentation().orElseThrow().references(1, AppMode.Game);
        verifySpecificationAliases(provider.getClass().getClassLoader(), docs);
        var assetGuide =
                docs.stream()
                        .filter(r -> r.id().equals("pbs:example:game:1:asset-authoring/GUIDE.md"))
                        .findFirst()
                        .orElseThrow();
        for (var term :
                List.of(
                        "compose_palettes",
                        "SCENE_TILED_V1",
                        "affectedReferences",
                        "cartridge",
                        "Sound"))
            check(assetGuide.text().contains(term), "Missing installed asset guidance: " + term);
        try (var input = guideType.getClassLoader().getResourceAsStream("product-version.txt")) {
            check(
                    input != null
                            && !new String(input.readAllBytes(), StandardCharsets.UTF_8).isBlank(),
                    "Missing installed product version");
        }
        System.out.println("Installed shared asset authoring and product version verified");

        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:generic-contracts.md")),
                "Missing installed generic-contract specification");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/contracts.pbs")),
                "Missing installed generic-contract example");
        check(
                docs.stream()
                        .anyMatch(r ->
                                r.id().equals("pbs:spec:generic-structs-and-free-functions.md")),
                "Missing installed generic struct/function specification");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/generics.pbs")),
                "Missing installed generic struct/function example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:sdk-list-and-cursor.md")),
                "Missing installed List/Cursor specification");
        check(
                docs.stream()
                        .anyMatch(r -> r.id().equals("pbs:example:game:1:src/collections.pbs")),
                "Missing installed List/Cursor example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:sdk-linked-and-cursor.md")),
                "Missing installed Linked specification");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/linked.pbs")),
                "Missing installed Linked example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:sdk-set-and-identity.md")),
                "Missing installed Set/Identity specification");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/sets.pbs")),
                "Missing installed Set example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:sdk-map-and-keyval.md")),
                "Missing installed Map/Keyval specification");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/maps.pbs")),
                "Missing installed Map/Keyval example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:spec:sdk-stack-and-queue.md")),
                "Missing installed Stack/Queue specification");
        check(
                docs.stream()
                        .anyMatch(r -> r.id().equals("pbs:example:game:1:src/stack-queue.pbs")),
                "Missing installed Stack/Queue example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/lifecycle.pbs")),
                "Missing installed lifecycle example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:LIFECYCLE.md")),
                "Missing installed lifecycle documentation");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:example:game:1:src/hashing.pbs")),
                "Missing installed hashing example");
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:sdk:game:1:sdk/hash/main.pbs")),
                "Missing installed hash SDK");
        for (var reference : docs) {
            if (reference.id().startsWith("pbs:example:game:1:")) {
                Path file = root.resolve(reference.id().substring("pbs:example:game:1:".length()));
                Files.createDirectories(file.getParent());
                Files.writeString(file, reference.text());
            }
        }
        var mapper = new ObjectMapper();
        var access = new ProjectAccessRegistry();
        var registration =
                access.register(
                        root,
                        () -> {
                            throw new AssertionError("References require no grant");
                        },
                        () -> true);
        var catalog =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper));
        var knowledge = new CompilerProjectKnowledge(access, catalog, mapper);
        var context = knowledge.context(root);
        String cacheReference = "pbs:example:game:1:beacon-workshop/assets/.prometeu/cache.json";
        check(
                context.references().stream().noneMatch(ref -> ref.id().equals(cacheReference)),
                "Cache must not be advertised");
        try {
            knowledge.readReference(root, cacheReference, 0, 100);
            throw new AssertionError("Installed cache reference must not be readable");
        } catch (AutomationException failure) {
            check(
                    failure.failure().code() == AutomationFailure.Code.REFERENCE_NOT_FOUND,
                    "Cache must fail with REFERENCE_NOT_FOUND");
        }
        for (var kind :
                List.of(
                        ProjectKnowledge.ReferenceKind.QUICKSTART,
                        ProjectKnowledge.ReferenceKind.SYNTAX,
                        ProjectKnowledge.ReferenceKind.SEMANTICS,
                        ProjectKnowledge.ReferenceKind.EXAMPLE,
                        ProjectKnowledge.ReferenceKind.SDK))
            check(
                    context.references().stream().anyMatch(ref -> ref.kind() == kind),
                    "Missing " + kind);
        for (var reference : docs) {
            var actual = new StringBuilder();
            int offset = 0;
            while (true) {
                var page = knowledge.readReference(root, reference.id(), offset, 997);
                actual.append(page.text());
                if (page.nextOffset() == null) break;
                offset = page.nextOffset();
            }
            check(
                    actual.toString().equals(reference.text()),
                    "Incorrect installed reference: " + reference.id());
        }
        var result =
                InstalledBackendPipeline.create()
                        .compile(
                                BuilderPipelineContext.fromConfig(
                                        new BuilderPipelineConfig(false, root.toString())),
                                LogAggregator.stdout());
        check(
                result.diagnostics().stream().noneMatch(issue -> issue.isError()),
                "Example must compile without errors");
        check(result.bytecodeBytes().length > 0, "Example must produce bytecode");
        var inspected = PbxInspector.inspect(result.bytecodeBytes());
        for (var role : List.of("BeforePause", "BeforeResume")) {
            check(
                    StreamSupport.stream(inspected.path("functions").spliterator(), false)
                                    .filter(f -> f.path("role").asText().equals(role))
                                    .count()
                            == 1,
                    "Installed example must preserve exactly one " + role);
        }
        verifyIsolatedTargets(root.resolve("isolated-tests"));
        Path listRoot = Files.createDirectory(Path.of("list-example")).toRealPath();
        Files.createDirectories(listRoot.resolve("src"));
        Files.copy(root.resolve("prometeu.json"), listRoot.resolve("prometeu.json"));
        Files.writeString(listRoot.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                listRoot.resolve("src/main.pbs"),
                Files.readString(root.resolve("src/collections.pbs"))
                        + "\n"
                        + """
                        [Frame] fn frame() -> void {
                            if collectionsExample()!=42 {let failure=1/0;}
                        }
                        """);
        var listResult =
                InstalledBackendPipeline.create()
                        .compile(
                                BuilderPipelineContext.fromConfig(
                                        new BuilderPipelineConfig(false, listRoot.toString())),
                                LogAggregator.stdout());
        check(
                listResult.diagnostics().stream().noneMatch(issue -> issue.isError()),
                "Installed List/Cursor example must compile");
        Path fixtures = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(fixtures);
        Files.write(fixtures.resolve("pbs-list-installed.pbx"), listResult.bytecodeBytes());
        check(
                docs.stream().anyMatch(r -> r.id().equals("pbs:sdk:game:1:sdk/mem/main.pbs")),
                "Missing installed mem SDK");
        var memcardResult =
                InstalledBackendPipeline.create()
                        .compile(
                                BuilderPipelineContext.fromConfig(
                                        new BuilderPipelineConfig(
                                                false, root.resolve("memcard").toString())),
                                LogAggregator.stdout());
        check(
                memcardResult.diagnostics().stream().noneMatch(issue -> issue.isError()),
                "Installed opt-in memcard project must compile");
        var memcardPbx = PbxInspector.inspect(memcardResult.bytecodeBytes());
        check(
                StreamSupport.stream(memcardPbx.path("functions").spliterator(), false)
                                .filter(f -> f.path("role").asText().equals("MemcardBoot"))
                                .count()
                        == 1,
                "Installed MemcardBoot role");
        check(
                StreamSupport.stream(memcardPbx.path("syscalls").spliterator(), false)
                        .anyMatch(call ->
                                call.path("module").asText().equals("mem")
                                        && call.path("name").asText().equals("slot_stat")
                                        && call.path("ret_slots").asInt() == 7),
                "Installed memcard ABI must preserve all seven stat results");
        Files.write(fixtures.resolve("pbs-memcard-installed.pbx"), memcardResult.bytecodeBytes());
        System.out.println("Installed memcard execution fixture generated");
        System.out.println("Installed List/Cursor execution fixture generated");
        Path linkedRoot = Files.createDirectory(Path.of("linked-example")).toRealPath();
        Files.createDirectories(linkedRoot.resolve("src"));
        Files.copy(root.resolve("prometeu.json"), linkedRoot.resolve("prometeu.json"));
        Files.writeString(linkedRoot.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                linkedRoot.resolve("src/main.pbs"),
                Files.readString(root.resolve("src/linked.pbs"))
                        + "\n"
                        + """
                        [Frame] fn frame() -> void {
                            if linkedExample()!=42 {let failure=1/0;}
                        }
                        """);
        var linkedResult =
                InstalledBackendPipeline.create()
                        .compile(
                                BuilderPipelineContext.fromConfig(
                                        new BuilderPipelineConfig(false, linkedRoot.toString())),
                                LogAggregator.stdout());
        check(
                linkedResult.diagnostics().stream().noneMatch(issue -> issue.isError()),
                "Installed Linked example must compile");
        Files.write(fixtures.resolve("pbs-linked-installed.pbx"), linkedResult.bytecodeBytes());
        System.out.println("Installed Linked execution fixture generated");
        for (var example :
                Map.of(
                                "set",
                                "sets.pbs",
                                "hash",
                                "hashing.pbs",
                                "map",
                                "maps.pbs",
                                "stack-queue",
                                "stack-queue.pbs",
                                "animation",
                                "animation.pbs")
                        .entrySet()) {
            Path exampleRoot =
                    Files.createDirectory(Path.of(example.getKey() + "-example")).toRealPath();
            Files.createDirectories(exampleRoot.resolve("src"));
            Files.copy(root.resolve("prometeu.json"), exampleRoot.resolve("prometeu.json"));
            Files.writeString(exampleRoot.resolve("src/mod.barrel"), "pub fn frame() -> void;");
            String function =
                    switch (example.getKey()) {
                        case "animation" -> "animationExample";
                        case "set" -> "setExample";
                        case "map" -> "mapsExample";
                        case "stack-queue" -> "stackQueueExample";
                        default -> "hashingExample";
                    };
            Files.writeString(
                    exampleRoot.resolve("src/main.pbs"),
                    Files.readString(root.resolve("src/" + example.getValue()))
                            + (example.getKey().equals("animation")
                                    ? "\n[Frame] fn frame()->void { animationExample(); }"
                                    : "\n[Frame] fn frame()->void {if "
                                            + function
                                            + "()!=42 {let failure=1/0;}}"));
            var exampleResult =
                    InstalledBackendPipeline.create()
                            .compile(
                                    BuilderPipelineContext.fromConfig(
                                            new BuilderPipelineConfig(
                                                    false, exampleRoot.toString())),
                                    LogAggregator.stdout());
            check(
                    exampleResult.diagnostics().stream().noneMatch(issue -> issue.isError()),
                    "Installed "
                            + example.getKey()
                            + " example must compile: "
                            + exampleResult.diagnostics());
            Files.write(
                    fixtures.resolve("pbs-" + example.getKey() + "-installed.pbx"),
                    exampleResult.bytecodeBytes());
            System.out.println("Installed " + example.getKey() + " execution fixture generated");
        }
        ProductionContractsInstalledProbe.verify(root, fixtures.resolve("production-contracts"));
        AnimationInstalledProbe.verify(
                Files.createDirectory(Path.of("animation-authored")).toRealPath(), fixtures);
        AnimationInstalledProbe.verify(
                Files.createDirectory(Path.of("animation-hyphenated")).toRealPath(),
                fixtures,
                "zelda-1");
        verifyExternalSources(provider.getClass().getClassLoader());
        registration.unsubscribe();
        System.out.println(
                "Installed knowledge verified: " + docs.size() + " references; example compiled");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void verifyIsolatedTargets(Path root) throws Exception {
        var originals = new HashMap<Path, byte[]>();
        try (var files = Files.walk(root.resolve("src"))) {
            for (var file : files.filter(Files::isRegularFile).toList())
                originals.put(file, Files.readAllBytes(file));
        }
        for (var target : List.of("life", "life-fail", "production")) {
            Path output =
                    target.equals("production")
                            ? null
                            : root.resolve(".studio/test-builds/" + target + "/installed");
            var config =
                    target.equals("production")
                            ? new BuilderPipelineConfig(false, root.toString())
                            : new BuilderPipelineConfig(
                                    false, root.toString(), null, null, target, output);
            var result =
                    InstalledBackendPipeline.create()
                            .compile(
                                    BuilderPipelineContext.fromConfig(config),
                                    LogAggregator.stdout());
            check(
                    result.diagnostics().stream().noneMatch(issue -> issue.isError()),
                    "Installed isolated target must compile: "
                            + target
                            + " "
                            + result.diagnostics());
            check(
                    result.bytecodeBytes().length > 0,
                    "Installed isolated target must produce bytecode: " + target);
            boolean logs =
                    StreamSupport.stream(
                                    PbxInspector.inspect(result.bytecodeBytes())
                                            .path("syscalls")
                                            .spliterator(),
                                    false)
                            .anyMatch(call -> call.path("module").asText().equals("log"));
            check(
                    logs == !target.equals("production"),
                    "Test log support must remain outside production: " + target);
            for (var original : originals.entrySet())
                check(
                        Arrays.equals(original.getValue(), Files.readAllBytes(original.getKey())),
                        "Installed target must preserve production source/barrel: "
                                + original.getKey());
        }
        System.out.println(
                "Installed isolated targets verified: life, life-fail and default production");
    }

    private static void verifySpecificationAliases(ClassLoader loader, List<Reference> docs)
            throws Exception {
        var resource = loader.getResource("pbs-knowledge/index.json");
        check(
                resource != null && resource.getProtocol().equals("jar"),
                "Reference index must come from installed JAR");
        var entries = new HashMap<String, JsonNode>();
        try (var stream = resource.openStream()) {
            new ObjectMapper()
                    .readTree(stream)
                    .get("references")
                    .forEach(entry -> entries.put(entry.get("id").asText(), entry));
        }
        var aliases =
                docs.stream()
                        .filter(ref -> ref.id().startsWith("pbs:spec:") && ref.id().endsWith(".md"))
                        .toList();
        check(aliases.size() == 12, "All 12 published filename IDs must remain installed");
        for (var alias : aliases) {
            var old = entries.get(alias.id());
            var chapter =
                    docs.stream()
                            .filter(ref ->
                                    ref.id().matches("pbs:spec:[0-9]+")
                                            && entries.get(ref.id())
                                                    .get("resource")
                                                    .equals(old.get("resource")))
                            .findFirst()
                            .orElseThrow();
            check(
                    chapter.text().equals(alias.text()),
                    "Installed alias text mismatch: " + alias.id());
            check(
                    entries.get(chapter.id()).get("sha256").equals(old.get("sha256")),
                    "Installed alias hash mismatch: " + alias.id());
            check(
                    loader.getResource(old.get("resource").asText()).getProtocol().equals("jar"),
                    "Alias must use a canonical JAR resource");
        }
        System.out.println("Installed specification aliases verified: 12 canonical resources");
    }

    private static void verifyRuntimeCatalogs(ClassLoader loader) throws Exception {
        var names =
                List.of("INTRINSICS.csv", "BUILTIN_CONSTANTS.csv", "runtime-catalog.properties");
        var compiler = new HashMap<String, byte[]>();
        for (var name : names) {
            for (var owner : List.of("compiler", "pbs-sdk")) {
                var resource = loader.getResource("runtime-catalog/" + owner + "/" + name);
                check(
                        resource != null && resource.getProtocol().equals("jar"),
                        "Missing installed catalog: " + owner + "/" + name);
                try (var stream = resource.openStream()) {
                    var bytes = stream.readAllBytes();
                    if (owner.equals("compiler")) compiler.put(name, bytes);
                    else
                        check(
                                Arrays.equals(compiler.get(name), bytes),
                                "Compiler/SDK contract mismatch: " + name);
                }
            }
        }
        var properties = new Properties();
        properties.load(new ByteArrayInputStream(compiler.get("runtime-catalog.properties")));
        check(
                properties.getProperty("runtime.revision").matches("[0-9a-f]{40}"),
                "Missing target revision");
        for (var name : names.subList(0, 2)) {
            var digest =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(compiler.get(name)));
            check(
                    digest.equals(properties.getProperty(name + ".sha256")),
                    "Packaged catalog hash mismatch: " + name);
        }
        System.out.println(
                "Installed compiler/SDK catalog identity verified: "
                        + properties.getProperty("runtime.revision"));
    }

    private static void verifyExternalSources(ClassLoader loader) throws Exception {
        var resource = loader.getResource("game/stdlib/1/sdk/gfx/main.pbs");
        check(
                resource != null && resource.getProtocol().equals("jar"),
                "SDK must be read from a JAR URL");
        check(
                CompilerLanguageServiceBridge.class
                        .getProtectionDomain()
                        .getCodeSource()
                        .getLocation()
                        .getPath()
                        .endsWith(".jar"),
                "LSP bridge must come from installed JAR");
        Path root = Files.createDirectory(Path.of("external-sources")).toRealPath();
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        String source = "import { Gfx } from @sdk:gfx;\nfn main() -> void { Gfx.clear(0); }\n";
        Path file = Files.writeString(root.resolve("src/main.pbs"), source);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn main() -> void;\n");
        var context = new LspProjectContext("installed", "pbs", root);
        var bridge = new CompilerLanguageServiceBridge();
        try (var registry = new ExternalSourceRegistry()) {
            String consumer = registry.connect(null, false);
            int[] sdkUse = position(source, "Gfx.clear", "Gfx.".length());
            var targets =
                    bridge.navigation(
                                    context,
                                    file.toUri().toString(),
                                    source,
                                    sdkUse[0],
                                    sdkUse[1],
                                    registry,
                                    consumer)
                            .locations();
            check(targets.size() == 1, "Packaged SDK definition must resolve");
            String uri = targets.getFirst().uri();
            check(uri.startsWith("prometeu-source:"), "SDK must use a virtual URI");
            var content = registry.read(consumer, uri);
            check(
                    content.descriptor().readOnly()
                            && content.descriptor().origin().equals("bundled"),
                    "Bundled SDK must be read-only");
            try (var stream = resource.openStream()) {
                check(
                        content.text()
                                .equals(new String(stream.readAllBytes(), StandardCharsets.UTF_8)),
                        "SDK text must exactly match JAR bytes");
            }
            int[] hostUse = position(content.text(), "LowGfx.clear", "LowGfx.".length());
            check(
                    bridge.externalHover(context, uri, hostUse[0], hostUse[1], registry, consumer)
                            .markdown()
                            .contains("clear"),
                    "SDK hover must work");
            var host =
                    bridge.navigation(
                                    context, uri, null, hostUse[0], hostUse[1], registry, consumer)
                            .locations()
                            .getFirst();
            check(
                    registry.read(consumer, host.uri())
                            .text()
                            .split("\n")[host.startLine()]
                            .contains("clear"),
                    "SDK to host definition range must match");
            check(
                    !bridge.externalSemanticTokens(context, uri, registry, consumer)
                            .tokens()
                            .isEmpty(),
                    "SDK semantic highlighting must work");
            int[] colorUse = position(content.text(), "color: Color", 7);
            var core =
                    bridge.navigation(
                                    context,
                                    uri,
                                    null,
                                    colorUse[0],
                                    colorUse[1],
                                    registry,
                                    consumer)
                            .locations()
                            .getFirst();
            var coreContent = registry.read(consumer, core.uri());
            check(
                    coreContent.descriptor().readOnly()
                            && coreContent
                                    .descriptor()
                                    .name()
                                    .replace('\\', '/')
                                    .contains("core/color"),
                    "SDK to core definition must resolve");
            var coreResource = loader.getResource("game/stdlib/1/core/color/main.pbs");
            check(
                    coreResource != null && coreResource.getProtocol().equals("jar"),
                    "Core must be read from a JAR URL");
            try (var stream = coreResource.openStream()) {
                check(
                        coreContent
                                .text()
                                .equals(new String(stream.readAllBytes(), StandardCharsets.UTF_8)),
                        "Core text must exactly match JAR bytes");
            }
            check(
                    coreContent.text().split("\n")[core.startLine()].contains("Color"),
                    "Core definition range must match");
            registry.disconnect(consumer);
            registry.connect(consumer, false);
            check(
                    registry.revalidate(consumer, uri, path -> bridge.currentSource(context, path))
                            .text()
                            .equals(content.text()),
                    "Bundled source must revalidate after reconnect");
        }
        try (var files = Files.walk(root)) {
            check(
                    files.filter(Files::isRegularFile)
                            .map(root::relativize)
                            .map(Path::toString)
                            .collect(Collectors.toSet())
                            .equals(Set.of("prometeu.json", "src/main.pbs", "src/mod.barrel")),
                    "Navigation must not extract bundled sources into the project");
        }
        System.out.println(
                "Packaged external sources verified: JAR bytes, SDK/host/core navigation, hover, tokens, read-only, reconnect, no extraction");
    }

    private static void verifyBeaconWorkshop(ClassLoader loader) throws Exception {
        String resource = "pbs-knowledge/examples/game/1/beacon-workshop/distribution.json";
        var location = loader.getResource(resource);
        check(
                location != null && location.getProtocol().equals("jar"),
                "Beacon Workshop must come from installed JAR");
        String prefix = "pbs-knowledge/examples/game/1/beacon-workshop/";
        var connection = (JarURLConnection) location.openConnection();
        try (var jar = new JarFile(Path.of(connection.getJarFileURL().toURI()).toFile())) {
            check(
                    jar.stream()
                            .map(JarEntry::getName)
                            .filter(name -> name.startsWith(prefix))
                            .noneMatch(name ->
                                    name.equals(prefix + "assets/.prometeu/cache.json")
                                            || name.contains("__pycache__/")
                                            || name.matches(
                                                    "(?:.*/)?\\.(?:asset-publish|record|animation)-.*\\.tmp")),
                    "Installed JAR must not carry transient example resources");
        }
        var mapper = new ObjectMapper();
        Path root = Files.createDirectory(Path.of("beacon-workshop")).toRealPath();
        var paths = new HashSet<String>();
        try (var input = location.openStream()) {
            for (var file : mapper.readTree(input).path("files")) {
                check(paths.add(file.path("path").asText()), "Game inventory paths must be unique");
                Path target = root.resolve(file.path("path").asText()).normalize();
                check(target.startsWith(root), "Packaged game path must stay inside project");
                var url = loader.getResource(file.path("resource").asText());
                check(
                        url != null && url.getProtocol().equals("jar"),
                        "Every game resource must come from installed JAR");
                try (var bytes = url.openStream()) {
                    byte[] data = bytes.readAllBytes();
                    check(
                            HexFormat.of()
                                    .formatHex(MessageDigest.getInstance("SHA-256").digest(data))
                                    .equals(file.path("sha256").asText()),
                            "Installed game resource hash mismatch");
                    Files.createDirectories(target.getParent());
                    Files.write(target, data);
                }
            }
        }
        check(
                paths.containsAll(
                        List.of(
                                "assets/.prometeu/index.json",
                                "assets/workshop/asset.json",
                                "assets/workshop/animations.studio.json",
                                "assets/workshop/beacon_on.png",
                                "assets/room/scene-bank.pack-request.json")),
                "Canonical asset resources must remain installed");
        check(!paths.contains("assets/.prometeu/cache.json"), "Inventory must exclude local cache");
        check(
                !Files.exists(root.resolve("assets/.prometeu/cache.json")),
                "Installed game must start without cache");
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var build =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(layouts),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .prepare(project, ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(60, TimeUnit.SECONDS);
            check(
                    build.success(),
                    "Installed Beacon Workshop must compile and pack: " + build.diagnostics());
            Path output =
                    Path.of(System.getProperty("pbs.registryConformanceDirectory"))
                            .resolve("beacon-workshop/installed-cartridge");
            try (var files = Files.walk(build.manifestPath().getParent())) {
                for (Path source : files.filter(Files::isRegularFile).toList()) {
                    Path target =
                            output.resolve(
                                    build.manifestPath().getParent().relativize(source).toString());
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            mapper.writeValue(
                    output.resolve("installed-source.json").toFile(),
                    Map.of(
                            "resource",
                            location.toString(),
                            "programSha256",
                            HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(
                                                            Files.readAllBytes(
                                                                    output.resolve(
                                                                            "program.pbx"))))));
        }
        System.out.println(
                "Installed Beacon Workshop verified: original resources, hashes, generated factories, compile and pack");
        System.out.println("Installed Beacon Workshop transient exclusion verified");
    }

    private static int[] position(String text, String needle, int offset) {
        int index = text.indexOf(needle);
        check(index >= 0, "Missing source fragment: " + needle);
        String prefix = text.substring(0, index + offset);
        return new int[] {
            (int) prefix.chars().filter(c -> c == '\n').count(),
            prefix.length() - prefix.lastIndexOf('\n') - 1
        };
    }
}
