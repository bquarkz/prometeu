import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.nio.file.Files
import com.google.protobuf.gradle.proto

plugins {
    id("gradle.java-application-conventions")
    alias(libs.plugins.javafx)
    id("com.google.protobuf") version "0.10.0"
}

protobuf { protoc { artifact = "com.google.protobuf:protoc:4.29.3" } }
sourceSets.main { proto { srcDir("../../contracts/runtime") } }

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

tasks.named<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("compileJava"), tasks.named("generateProto"))
    classDirectories.setFrom(sourceSets.main.get().output.classesDirs.asFileTree.matching { exclude("p/studio/runtime/play/**") })
}

// Configure the application-capable UI module before lazy classpath queries configure it.
evaluationDependsOn(":prometeu-compiler:prometeu-irbackend-protobuf")
evaluationDependsOn(":prometeu-studio-ui-javafx")

dependencies {
    implementation(project(":prometeu-studio-language-intelligence"))
    implementation(project(":prometeu-vfs"))
    implementation("com.google.protobuf:protobuf-java:4.29.3")
    implementation(libs.tomlj)
    implementation(project(":prometeu-infra"))
    implementation(project(":prometeu-compiler:prometeu-compiler-core"))
    implementation(project(":prometeu-compiler:prometeu-build-pipeline"))
    implementation(project(":prometeu-compiler:prometeu-irbackend-protobuf"))
    implementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    implementation(project(":prometeu-compiler:prometeu-deps"))
    implementation(project(":prometeu-packer:prometeu-packer-api"))
    implementation(project(":prometeu-packer:prometeu-packer-v1"))
    implementation(project(":prometeu-studio-api"))
    implementation(project(":prometeu-studio-core"))
    implementation(project(":prometeu-arena"))
    implementation(project(":prometeu-studio-ui-javafx"))
    implementation(libs.spring.boot)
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

val studioJava = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(providers.gradleProperty("prometeuJavaVersion").get().toInt()) }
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

tasks.named<Test>("test") {
    exclude("**/GlyphBanksDesktopTest.class", "**/GuestTestsInstalledRuntimeTest.class", "**/AnimationInstalledRuntimeTest.class", "**/InstalledKnowledgeTest.class", "**/HeadlessInstalledRuntimeTest.class", "**/HeadlessTaskIntegrationTest.class", "**/HeadlessMcpDesktopTest.class", "**/MemcardInstalledRuntimeTest.class", "**/NativePackInstalledTest.class")
    providers.gradleProperty("studioRuntimeInstall").orNull?.let { systemProperty("studio.test.runtimeInstall", it) }
}
tasks.register<Exec>("installedKnowledgeTest") {
    group = "verification"
    val development = providers.gradleProperty("prometeuDevVersion").map { it.toBooleanStrict() }.orElse(false)
    dependsOn(if (development.get()) prepareDevClasspath else tasks.named("installDist"))
    val distribution = layout.buildDirectory.dir(if (development.get()) "dev-classpath" else "install/prometeu-app")
    val java = if (development.get()) studioJava.get().executablePath.asFile else distribution.get().file("runtime/bin/java").asFile
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test",
        "--tests", "p.studio.app.compiler.InstalledKnowledgeTest", "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PstudioDistribution=${distribution.get().asFile.absolutePath}", "-PstudioJava=${java.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
}

tasks.register<Exec>("headlessProcessTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    val integration = rootProject.file("../integration-tests")
    commandLine(rootProject.file("gradlew"), "-p", integration, "test", "--tests", "p.studio.app.runtime.HeadlessInstalledRuntimeTest", "--tests", "p.studio.app.runtime.GuestTestsInstalledRuntimeTest", "--tests", "p.studio.app.runtime.HeadlessTaskIntegrationTest", "--tests", "p.studio.app.runtime.PongSceneInstalledRuntimeTest", "--tests", "p.studio.app.runtime.PongPrefabLifecycleRuntimeTest", "--tests", "p.studio.app.runtime.PbsArenaLifecycleInstalledRuntimeTest", "--tests", "p.studio.app.animation.AnimationInstalledRuntimeTest", "--tests", "p.studio.app.animation.BeaconWorkshopInstalledRuntimeTest", "--tests", "p.studio.app.packer.NativePackInstalledTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
}

tasks.register<Exec>("memcardProcessTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    val integration = rootProject.file("../integration-tests")
    commandLine(rootProject.file("gradlew"), "-p", integration, "test", "--tests", "p.studio.app.runtime.MemcardInstalledRuntimeTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
}

tasks.register<Exec>("headlessMcpDesktopTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test", "--tests", "p.studio.app.runtime.HeadlessMcpDesktopTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}", "-Pprometeu.desktop=true",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}",
        "-PstudioGuestPilotProject=${providers.gradleProperty("studioGuestPilotProject").getOrElse("")}")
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

tasks.named<Test>("test") { exclude("**/DebugRealWindowTest.class") }
tasks.named<Test>("test") { exclude("**/BeaconInspectorDesktopTest.class") }
tasks.register<Test>("beaconInspectorDesktopTest") {
    group = "verification"
    description = "Checks live Beacon behaviour schema updates in Studio inspectors (requires a display)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/BeaconInspectorDesktopTest.class")
    forkEvery = 1
    systemProperty("java.awt.headless", "false")
    outputs.upToDateWhen { false }
}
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
tasks.register<Exec>("debugRealWindowTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test", "--tests", "p.studio.app.DebugRealWindowTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}", "-Pprometeu.desktop=true",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}",
        "-PstudioGuestPilotProject=${providers.gradleProperty("studioGuestPilotProject").getOrElse("")}")
}
tasks.named<Test>("test") { exclude("**/SceneAbiQualificationTest.class") }

tasks.register<Exec>("sceneAbiQualificationTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    val integration = rootProject.file("../integration-tests")
    commandLine(rootProject.file("gradlew"), "-p", integration, "test", "--tests", "p.studio.app.runtime.SceneAbiQualificationTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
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
tasks.register<Exec>("guestTestPilotTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test", "--tests", "p.studio.app.runtime.GuestTestPilotTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}", "-Pprometeu.desktop=true",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}",
        "-PstudioGuestPilotProject=${providers.gradleProperty("studioGuestPilotProject").getOrElse("")}")
}

tasks.named<Test>("test") { exclude("**/GuestTestsDesktopTest.class") }
tasks.register<Exec>("guestTestsDesktopTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test", "--tests", "p.studio.app.runtime.GuestTestsDesktopTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}", "-Pprometeu.desktop=true",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}",
        "-PstudioGuestPilotProject=${providers.gradleProperty("studioGuestPilotProject").getOrElse("")}")
}

tasks.named<Test>("test") { exclude("**/AssetCapacityInstalledRuntimeTest.class", "**/AssetManagedBuildInstalledRuntimeTest.class") }
tasks.register<Exec>("assetCapacityProcessTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    val integration = rootProject.file("../integration-tests")
    commandLine(rootProject.file("gradlew"), "-p", integration, "test", "--tests", "p.studio.app.runtime.AssetCapacityInstalledRuntimeTest", "--tests", "p.studio.app.runtime.AssetManagedBuildInstalledRuntimeTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
}

tasks.register<Exec>("integratedAiLiveTest") {
    group = "verification"
    description = "Qualifies integrated ACP discovery, project MCP references and internal language with an existing login."
    dependsOn(prepareDevClasspath, tasks.named("installDist"))
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "integratedAiLiveTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PstudioDistribution=${layout.buildDirectory.dir("install/prometeu-app").get().asFile.absolutePath}")
    providers.gradleProperty("studioCodexAcp").orNull?.let { args("-PstudioCodexAcp=$it") }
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

tasks.register<Exec>("glyphBanksTest") {
    group = "verification"
    description = "Checks image library and GlyphBank transactions against the real Packer."
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test",
        "--tests", "p.studio.app.assets.GlyphBanksIntegrationTest",
        "--tests", "p.studio.app.animation.AssetBatchIntegrationTest",
        "--tests", "p.studio.app.assets.GlyphBankRelocationIntegrationTest",
        "--tests", "p.studio.app.assets.GlyphBanksIntegrationTestNativeIntegration",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}")
    providers.gradleProperty("studioRuntimeInstall").orNull?.let { args("-PruntimeInstall=$it") }
}

tasks.register<Exec>("glyphBankRelocationIntegrationTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    commandLine(rootProject.file("gradlew"), "-p", rootProject.file("../integration-tests"), "test",
        "--tests", "p.studio.app.assets.GlyphBankRelocationIntegrationTest",
        "--tests", "p.studio.app.assets.GlyphBanksIntegrationTestNativeIntegration",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}")
    providers.gradleProperty("studioRuntimeInstall").orNull?.let { args("-PruntimeInstall=$it") }
}

tasks.register<Test>("pixelboltIntegrationTest") {
    group = "verification"
    description = "Checks the Studio image task against a local Pixelbolt package supplied in PIXELBOLT_ROOT."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    include("**/McpImageAuthoringToolsTest.class")
}

tasks.register<Test>("glyphBanksDesktopTest") {
    group = "verification"
    description = "Checks the Studio classpath does not resolve JavaFX Swing."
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

tasks.register<Exec>("glyphBanksRuntimeTest") {
    group = "verification"
    dependsOn(prepareDevClasspath)
    val integration = rootProject.file("../integration-tests")
    commandLine(rootProject.file("gradlew"), "-p", integration, "test",
        "--tests", "p.studio.app.assets.GlyphBanksRuntimeTest", "--tests", "p.studio.app.assets.TilemapLoadingRuntimeTest",
        "-PstudioRoot=${rootProject.projectDir.absolutePath}",
        "-PruntimeInstall=${providers.gradleProperty("studioRuntimeInstall").getOrElse("")}")
}

// PLAN-17: retain previous work while the LSP adapter is outside the active build.
sourceSets.main {
    java.exclude("p/studio/app/lsp/**")
    java.exclude("p/studio/app/compiler/SourceTokenPresentation.java")
}
