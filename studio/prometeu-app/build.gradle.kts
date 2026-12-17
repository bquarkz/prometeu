import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.nio.file.Files

plugins {
    id("gradle.java-application-conventions")
    alias(libs.plugins.javafx)
}

val productVersionResource = tasks.register("productVersionResource") {
    val versionFile = rootProject.file("../product-version.txt")
    val development = providers.gradleProperty("prometeuDevVersion").map { it.toBooleanStrict() }.orElse(false)
    val output = layout.buildDirectory.file("generated/product-version/product-version.txt")
    inputs.file(versionFile)
    inputs.property("development", development)
    outputs.file(output)
    doLast {
        val base = versionFile.readText().trim()
        require(base.isNotEmpty() && base.none { it.isWhitespace() }) { "Invalid product version" }
        val version = base + if (development.get()) "-dev" else ""
        output.get().asFile.apply { parentFile.mkdirs(); writeText("$version\n") }
    }
}
tasks.processResources {
    from(productVersionResource)
}

sourceSets.main { resources.exclude("asset-capacity/**") }

// Configure the application-capable UI module before lazy classpath queries configure it.
evaluationDependsOn(":prometeu-compiler:prometeu-irbackend-protobuf")
evaluationDependsOn(":prometeu-studio-ui-javafx")

dependencies {
    implementation(libs.tomlj)
    implementation(project(":prometeu-infra"))
    implementation(project(":prometeu-lsp:prometeu-lsp-api"))
    implementation(project(":prometeu-lsp:prometeu-lsp-v1"))
    implementation(project(":prometeu-compiler:prometeu-compiler-core"))
    implementation(project(":prometeu-compiler:prometeu-build-pipeline"))
    implementation(project(":prometeu-compiler:prometeu-irbackend-protobuf"))
    implementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    implementation(project(":prometeu-compiler:prometeu-deps"))
    implementation(project(":prometeu-packer:prometeu-packer-api"))
    implementation(project(":prometeu-packer:prometeu-packer-v1"))
    implementation(project(":prometeu-studio-api"))
    implementation(project(":prometeu-studio-core"))
    implementation(project(":prometeu-studio-ui-javafx"))
    implementation(libs.spring.boot)
    implementation(libs.lsp4j)
    implementation(libs.javafx.controls)
    implementation(libs.javafx.fxml)
    testImplementation(libs.richtextfx)
}

application {
    mainClass = "p.studio.app.StudioLauncher"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.register<JavaExec>("legacyLabelMigration") {
    group = "application"
    description = "Preview, stage or finish explicit migration of project label catalogues"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "p.studio.app.compiler.LegacyLabelMigrationCommand"
    workingDir = rootProject.projectDir
}

// `run` must not keep JARs or class directories open in Gradle's mutable build
// outputs: another build can replace them while the desktop JVM is running.
tasks.named<JavaExec>("run") {
    providers.gradleProperty("prometeuDevHome").orNull?.let {
        systemProperty("user.home", it)
        systemProperty("java.util.prefs.PreferencesFactory", "p.infra.preferences.DevPreferencesFactory")
        systemProperty("prometeu.dev.preferences", it)
    }
    var launchClasspath: java.io.File? = null
    doFirst {
        val snapshot = Files.createTempDirectory("prometeu-studio-run-").toFile()
        launchClasspath = snapshot
        try {
            val frozen = classpath.files.mapIndexed { index, source ->
                val target = snapshot.resolve(index.toString()).resolve(source.name)
                target.parentFile.mkdirs()
                if (source.isDirectory) {
                    check(source.copyRecursively(target)) { "Unable to snapshot Studio classpath: $source" }
                } else {
                    source.copyTo(target)
                }
                target
            }
            classpath = files(frozen)
        } catch (failure: Exception) {
            snapshot.deleteRecursively()
            throw failure
        }
    }
    doLast { launchClasspath?.deleteRecursively() }
}

val studioJava = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
// Development consumers need product JARs and their dependencies, but no bundled JDK.
val prepareDevClasspath by tasks.registering(Sync::class) {
    group = "application"
    dependsOn(tasks.named("jar"))
    from(tasks.named("jar"))
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("dev-classpath/lib"))
    duplicatesStrategy = DuplicatesStrategy.FAIL
}
val studioRuntime = layout.buildDirectory.dir("studio-runtime")
val assembleStudioRuntime by tasks.registering(Exec::class) {
    val jdk = studioJava.get().metadata.installationPath.asFile
    inputs.property("jdk", jdk.absolutePath)
    outputs.dir(studioRuntime)
    doFirst { delete(studioRuntime) }
    // jlink license files can be read-only; Gradle Sync must be able to refresh the installed image.
    doLast {
        studioRuntime.get().asFile.walkTopDown().filter { it.isFile }.forEach {
            check(it.setWritable(true, true)) { "Cannot normalize staged runtime permissions" }
        }
    }
    commandLine(jdk.resolve("bin/jlink"), "--module-path", jdk.resolve("jmods"), "--add-modules", "ALL-MODULE-PATH", "--strip-debug", "--no-header-files",
        "--no-man-pages", "--output", studioRuntime.get().asFile)
}
distributions {
    main { contents {
        from(assembleStudioRuntime) { into("runtime") }
        from(rootProject.file("tools/pixelbolt-adapter")) {
            include("index.mjs", "README.md"); into("tools/pixelbolt-adapter")
        }
        from(project(":prometeu-studio-ui-javafx").file("src/main/resources/p/studio/ui/javafx/fonts")) {
            include("*-LICENSE.txt");into("licenses")
        }
    } }
}
tasks.register<JavaExec>("stageStudioInstallation") {
    group = "application"
    description = "Stages and validates the bundled Studio/Java installation; no project launcher is created."
    dependsOn(tasks.named("installDist"))
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "p.studio.app.install.ManagedStudioInstallation"
    args(layout.buildDirectory.dir("install/prometeu-app").get().asFile.absolutePath,
        providers.gradleProperty("studioInstallationRoot").getOrElse(
            "${System.getProperty("user.home")}/Library/Application Support/Prometeu/Studio"))
}

javafx {
    version = libs.versions.javafx.get()
    modules("javafx.controls", "javafx.fxml")
}

// Opt-in desktop gate: real JavaFX toolkit and windows, no display required by normal unit tests.
tasks.processTestResources {
    from(rootProject.file("test-projects/pong")) {
        into("fixtures/pong")
        include("prometeu.json", "src/**", "scenes/**", "prefabs/**", "assets/**", "sources/**", "i18n/**")
        exclude("assets/.prometeu/cache.json")
    }
}

tasks.named<Test>("test") {
    exclude("**/GlyphBanksDesktopTest.class", "**/GuestTestsInstalledRuntimeTest.class", "**/AssetAuthoringDesktopTest.class", "**/AnimationInstalledRuntimeTest.class", "**/InstalledKnowledgeTest.class", "**/HeadlessInstalledRuntimeTest.class", "**/HeadlessTaskIntegrationTest.class", "**/HeadlessMcpDesktopTest.class", "**/MemcardInstalledRuntimeTest.class", "**/NativePackInstalledTest.class")
    providers.gradleProperty("studioRuntimeInstall").orNull?.let { systemProperty("studio.test.runtimeInstall", it) }
}
tasks.register<Test>("assetAuthoringDesktopTest") {
    group = "verification"
    description = "Inspects and qualifies the actual Assets authoring workspace (requires a display)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/AssetAuthoringDesktopTest.class")
    systemProperty("java.awt.headless", "false")
}
tasks.register<Test>("installedKnowledgeTest") {
    group = "verification"
    description = "Reads installed references and compiles their example in an isolated JVM outside the checkout."
    val development = providers.gradleProperty("prometeuDevVersion").map { it.toBooleanStrict() }.orElse(false)
    dependsOn(if (development.get()) prepareDevClasspath else tasks.named("installDist"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/InstalledKnowledgeTest.class")
    val distribution = layout.buildDirectory.dir(if (development.get()) "dev-classpath" else "install/prometeu-app")
    inputs.dir(distribution)
    systemProperty("studio.test.distribution", distribution.get().asFile.absolutePath)
    if (development.get()) systemProperty("studio.test.java", studioJava.get().executablePath.asFile.absolutePath)
    systemProperty("pbs.registryConformanceDirectory",
        project(":prometeu-compiler:prometeu-build-pipeline").layout.buildDirectory.dir("registry-conformance").get().asFile.absolutePath)
}

tasks.register<Test>("headlessProcessTest") {
    group = "verification"
    description = "Exercises the configured packaged headless runtime (requires -PstudioRuntimeInstall)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/HeadlessInstalledRuntimeTest.class")
    include("**/GuestTestsInstalledRuntimeTest.class")
    include("**/AnimationInstalledRuntimeTest.class")
    include("**/BeaconWorkshopInstalledRuntimeTest.class")
    include("**/NativePackInstalledTest.class")
    include("**/PongSceneInstalledRuntimeTest.class")
    inputs.files(fileTree(rootProject.file("test-projects/pong")) {
        include("prometeu.json", "src/**", "scenes/*.json", "prefabs/*.json", "assets/**", "sources/**", "i18n/**")
        exclude("assets/.prometeu/cache.json")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    include("**/PongPrefabLifecycleRuntimeTest.class")
    include("**/PbsArenaLifecycleInstalledRuntimeTest.class")
    val workshop = rootProject.file("test-projects/beacon-workshop")
    inputs.files(fileTree(workshop) {
        include("prometeu.json", "src/**", "scenes/*.json", "prefabs/*.json", "assets/**")
        exclude("assets/.prometeu/cache.json")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("studio.test.workshop", workshop.absolutePath)
    systemProperty("pbs.registryConformanceDirectory",
        project(":prometeu-compiler:prometeu-build-pipeline").layout.buildDirectory.dir("registry-conformance").get().asFile.absolutePath)
    include("**/HeadlessTaskIntegrationTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.pong", rootProject.file("test-projects/pong").absolutePath)
}

tasks.register<Test>("memcardProcessTest") {
    group = "verification"
    description = "Qualifies PBS memcard save/reopen/version upgrade through the configured runtime installation."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/MemcardInstalledRuntimeTest.class")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}

tasks.register<Test>("headlessMcpDesktopTest") {
    group = "verification"
    description = "Proves MCP/runtime/DEV parity and adversarial lifecycle (requires POSIX desktop, free Debug port 7777 and -PstudioRuntimeInstall)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/HeadlessMcpDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}

// Subprocess tests exercise the actual Studio main and OS ownership boundaries.
tasks.withType<Test>().configureEach {
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.pbxInspector", providers.gradleProperty("pbxInspectorExecutable").getOrElse(
        rootProject.file("../runtime/target/debug/examples/pbx_inspect" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "").absolutePath))
    systemProperty("studio.test.classpath", sourceSets["test"].runtimeClasspath.asPath)
    systemProperty("studio.test.studioHost", providers.gradleProperty("studioPlayHost").getOrElse(
        rootProject.file("../runtime/target/debug/prometeu-host-desktop-winit" + if (System.getProperty("os.name").startsWith("Windows")) ".exe" else "").absolutePath))
    systemProperty("studio.test.studioCartridge", rootProject.file("../runtime/test-cartridges/dummy-boy").absolutePath)
}

tasks.named<Test>("test") { exclude("**/StudioPlayProcessTest.class") }
tasks.named<Test>("test") { exclude("**/StudioPlayDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/DebugRealWindowTest.class") }
tasks.named<Test>("test") { exclude("**/StudioProjectsDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/StudioArenasDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/CodexAcpSmokeTest.class") }
tasks.register<Test>("codexAcpSmoke") {
    group = "verification"
    description = "Sends one minimal ACP prompt using an existing ChatGPT login in a disposable project."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/CodexAcpSmokeTest.class")
    systemProperty("studio.test.codexAcp", providers.gradleProperty("studioCodexAcp").getOrElse(""))
    systemProperty("studio.test.codexProject", providers.gradleProperty("studioCodexProject").getOrElse(""))
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}
tasks.register<Test>("studioProjectsDesktopTest") {
    group = "verification"
    description = "Qualifies launcher, new-project wizard, loading shield and window lifecycle on a desktop."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/StudioProjectsDesktopTest.class", "**/StudioArenasDesktopTest.class")
    // JavaFX cannot be restarted after Platform.exit(); keep each class in its own serial JVM.
    forkEvery = 1
    maxParallelForks = 1
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.test.projectsCaptures", layout.buildDirectory.dir("projects-desktop-captures").get().asFile.absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}
tasks.register<Test>("studioPlayDesktopTest") {
    group = "verification"
    description = "Qualifies the default Play frontend with an installed native runtime and a desktop."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/StudioPlayDesktopTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.pong", rootProject.file("test-projects/pong").absolutePath)
    systemProperty("studio.test.playStress", providers.gradleProperty("studioPlayStress").getOrElse("false"))
    systemProperty("java.awt.headless", "false")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}
tasks.register<Test>("debugRealWindowTest") {
    group = "verification"
    description = "Checks debugger navigation, shortcuts and source editing in a real desktop window."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/DebugRealWindowTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.pong", rootProject.file("test-projects/pong").absolutePath)
    systemProperty("java.awt.headless", "false")
    outputs.upToDateWhen { false }
}
tasks.register<Test>("studioPlayProcessTest") {
    group = "verification"
    description = "Qualifies real interactive binary IPC (requires the Studio host binary, no display)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/StudioPlayProcessTest.class")
    include("**/StudioPlayInstalledRuntimeTest.class")
    include("**/SceneAbiQualificationTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.workshop", rootProject.file("test-projects/beacon-workshop").absolutePath)
    outputs.upToDateWhen { false }
}
tasks.named<Test>("test") { exclude("**/StudioPlayInstalledRuntimeTest.class") }
tasks.named<Test>("test") { exclude("**/SceneAbiQualificationTest.class") }

tasks.register<Test>("sceneAbiQualificationTest") {
    group = "verification"
    description = "Qualifies authored ScenePlay against the selected installed runtime."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/SceneAbiQualificationTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.workshop", rootProject.file("test-projects/beacon-workshop").absolutePath)
    outputs.upToDateWhen { false }
}

tasks.named<Test>("test") { exclude("**/InstalledConnectorTest.class") }
tasks.register<Test>("installedConnectorTest") {
    group = "verification"
    description = "Validates installed Java, stable updates, project preparation and JavaFX startup (requires a display)."
    dependsOn(tasks.named("installDist"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/InstalledConnectorTest.class")
    systemProperty("studio.test.distribution", layout.buildDirectory.dir("install/prometeu-app").get().asFile.absolutePath)
}

tasks.named<Test>("test") { exclude("**/GuestTestPilotTest.class") }
tasks.register<Test>("guestTestPilotTest") {
    group = "verification"
    description = "Runs isolated public shop/save tests on a disposable copy of the selected actual game."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/GuestTestPilotTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
    systemProperty("studio.test.guestPilotProject", providers.gradleProperty("studioGuestPilotProject").getOrElse(""))
}

tasks.named<Test>("test") { exclude("**/GuestTestsDesktopTest.class") }
tasks.register<Test>("guestTestsDesktopTest") {
    group = "verification"
    description = "Qualifies the actual Tests workspace and authenticated MCP against the installed provider."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/GuestTestsDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}

tasks.named<Test>("test") { exclude("**/AssetCapacityInstalledRuntimeTest.class", "**/AssetManagedBuildInstalledRuntimeTest.class") }
tasks.register<Test>("assetCapacityProcessTest") {
    group = "verification"
    description = "Qualifies glyph/scene 16/17 boundaries against the exact installed runtime."
    // The selected installation is external and can be rebuilt at the same path.
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Qualification must observe the currently installed native binaries") { true }
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/AssetCapacityInstalledRuntimeTest.class")
    include("**/AssetManagedBuildInstalledRuntimeTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}

tasks.register<Test>("studioControlsDesktopTest") {
    group = "verification"
    description = "Checks native mouse rendering and the Studio shell in isolated JavaFX windows."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/StudioControlsDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.test.controlsCaptures", layout.buildDirectory.dir("controls-desktop-captures").get().asFile.absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}


// Explicit full-path real-model qualification; excluded from ordinary unit tests by integration tag.
tasks.register<Test>("integratedAiLiveTest") {
    group = "verification"
    description = "Qualifies integrated ACP discovery, project MCP references and internal language with an existing login."
    dependsOn(tasks.named("installDist"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/IntegratedAiLiveTest.class")
    systemProperty("studio.test.distribution", layout.buildDirectory.dir("install/prometeu-app").get().asFile.absolutePath)
    systemProperty("studio.test.codexAcp", providers.gradleProperty("studioCodexAcp").getOrElse(""))
    outputs.upToDateWhen { false }
}

tasks.named<Test>("test") { exclude("**/InstalledEditorQualificationTest.class") }
tasks.register<Test>("installedEditorTest") {
    group = "verification"
    description = "Qualifies desktop Code editing, MCP handoff and crash recovery using installed JARs and Java."
    dependsOn(tasks.named("installDist"))
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/InstalledEditorQualificationTest.class")
    val distribution = layout.buildDirectory.dir("install/prometeu-app")
    inputs.dir(distribution)
    systemProperty("studio.test.distribution", distribution.get().asFile.absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}

tasks.register<Test>("glyphBanksTest") {
    group = "verification"
    description = "Checks image library and GlyphBank transactions against the real Packer."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/GlyphBanksIntegrationTest.class", "**/GlyphBankRelocationIntegrationTest.class", "**/AssetBatchIntegrationTest.class")
}

tasks.register<Test>("pixelboltIntegrationTest") {
    group = "verification"
    description = "Checks the Studio image task against a local Pixelbolt package supplied in PIXELBOLT_ROOT."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    include("**/McpImageAuthoringToolsTest.class")
}

tasks.register<Test>("glyphScaleDesktopTest") {
    group = "verification"
    description = "Measures Assets and Banks on a disposable large Pong-based asset fixture (requires a display and Python 3)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/GlyphScaleDesktopTest.class")
    systemProperty("studio.test.scaleGenerator", file("src/test/resources/probes/glyph-scale-generator.py").absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
}

tasks.register<Test>("glyphBanksDesktopTest") {
    group = "verification"
    description = "Checks the new Assets and Banks views against the real Packer (requires a display)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    // The Studio launcher does not resolve javafx.swing; exercise the same constraint here.
    classpath = sourceSets["test"].runtimeClasspath.filter { !it.name.startsWith("javafx-swing-") }
    useJUnitPlatform()
    include("**/GlyphBanksDesktopTest.class")
    outputs.upToDateWhen { false }
}

tasks.register<JavaExec>("installedIconSmoke") {
    group = "verification"
    description = "Checks Pixelarticons using installed jars and modular JavaFX (requires a display)."
    dependsOn(tasks.named("installDist"), tasks.named("testClasses"))
    val installedLib = layout.buildDirectory.dir("install/prometeu-app/lib")
    classpath = files(sourceSets["test"].output.classesDirs, fileTree(installedLib) { include("*.jar"); exclude("javafx-*.jar") })
    mainClass = "p.studio.app.assets.InstalledIconProbe"
    doFirst {
        jvmArgs("--module-path", fileTree(installedLib) { include("javafx-*.jar"); exclude("javafx-swing-*.jar") }.asPath,
            "--add-modules", "javafx.controls,javafx.fxml")
    }
}

tasks.register<Test>("glyphBanksRuntimeTest") {
    group = "verification"
    description = "Demonstrates library to moved bank on an installed headless runtime."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/GlyphBanksRuntimeTest.class", "**/TilemapLoadingRuntimeTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}

// Exercise target builds against the selected installed Rust compiler.
tasks.register<Test>("targetBuildIntegrationTest") {
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    include("**/TargetBuildIntegrationTest.class")
    systemProperty("studio.test.runtimeInstall", providers.gradleProperty("studioRuntimeInstall").getOrElse(""))
}
