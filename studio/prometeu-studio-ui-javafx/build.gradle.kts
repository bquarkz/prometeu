import java.time.Duration

plugins {
    id("gradle.java-application-conventions")
    alias(libs.plugins.javafx)
}

javafx {
    version = libs.versions.javafx.get()
    modules("javafx.controls", "javafx.swing")
}

application {
    mainClass = "p.studio.ui.javafx.StudioLauncher"
}

// Gradle's unqualified task selector also finds this application's `run` after
// the product's run. Keep the foundation demo opt-in when invoked at the root.
tasks.named<JavaExec>("run") {
    onlyIf("the foundation demo was explicitly selected") {
        gradle.startParameter.currentDir.toPath().normalize().startsWith(projectDir.toPath().normalize()) ||
            gradle.startParameter.taskNames.any { it.removePrefix(":") == "prometeu-studio-ui-javafx:run" }
    }
}

dependencies {
    implementation(project(":prometeu-studio-api"))
    implementation(project(":prometeu-studio-language-intelligence"))
    testImplementation(project(":prometeu-studio-core"))
    testImplementation(project(":prometeu-studio-document"))
    testImplementation(libs.jackson.databind)
    implementation(libs.richtextfx)
    implementation(libs.slf4j.api)
    implementation(libs.commonmark)
}

distributions {
    main {
        contents {
            from("src/main/resources/p/studio/ui/javafx/fonts") {
                include("*-LICENSE.txt")
                into("licenses")
            }
        }
    }
}

tasks.register<JavaExec>("gallery") {
    group = "application"
    description = "Opens the independent Studio component gallery, without a project or backend."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = application.mainClass
    args("--gallery")
}

tasks.named<Test>("test") { exclude("**/FoundationDesktopTest.class", "**/BankSheetsDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/PlayComponentsDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/DebugInspectionViewDesktopTest.class") }
tasks.named<Test>("test") { exclude("**/SceneConflictCloseDesktopTest.class") }
tasks.register<Test>("playComponentsDesktopTest") {
    group = "verification"
    description = "Checks JavaFX playback and execution console components on a desktop."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/PlayComponentsDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    outputs.upToDateWhen { false }
}
tasks.register<Test>("debugInspectionDesktopTest") {
    group = "verification"
    description = "Checks paused debugger inspection and stale responses in a JavaFX window."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/DebugInspectionViewDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    outputs.upToDateWhen { false }
}
tasks.register<Test>("desktopTest") {
    group = "verification"
    description = "Qualifies actual JavaFX windows and captures the foundation (requires a macOS desktop)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/FoundationDesktopTest.class", "**/BankSheetsDesktopTest.class")
    include("**/SpritePivotDialogDesktopTest.class")
    include("**/SceneViewDesktopTest.class")
    include("**/SceneConflictCloseDesktopTest.class")
    include("**/BehaviourRepairDesktopTest.class")
    include("**/CodeCurrentLineDesktopTest.class")
    // JavaFX cannot restart after Platform.exit(); each class owns its toolkit.
    forkEvery = 1
    systemProperty("java.awt.headless", "false")
    systemProperty("studio.ui.captureDir", layout.buildDirectory.dir("desktop-captures").get().asFile.absolutePath)
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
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


tasks.register<Test>("aiWorkspaceDesktopTest") {
    group = "verification"
    description = "Checks the actual AI project view and recovery labels with a controlled agent (requires a desktop)."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform()
    include("**/AiWorkspaceDesktopTest.class")
    systemProperty("java.awt.headless", "false")
    systemProperty("javafx.cachedir", layout.buildDirectory.dir("javafx-test-cache").get().asFile.absolutePath)
    timeout.set(Duration.ofSeconds(60))
    outputs.upToDateWhen { false }
}
