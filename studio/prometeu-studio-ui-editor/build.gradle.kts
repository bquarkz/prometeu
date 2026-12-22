plugins {
    id("gradle.java-library-conventions")
    alias(libs.plugins.javafx)
}

javafx {
    version = libs.versions.javafx.get()
    modules("javafx.controls")
}

dependencies {
    api(project(":prometeu-studio-api"))
    api(libs.richtextfx)
}

// Keep the single-document editor independent of the Code workspace and language frontends.
val verifyEditorDependencies by tasks.registering {
    group = "verification"
    doLast {
        val forbidden = configurations.compileClasspath.get().incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier }
            .map { it.projectPath }
            .filter { it.contains("prometeu-studio-ui-javafx") || it.substringAfterLast(":").startsWith("prometeu-frontend-") }
        check(forbidden.isEmpty()) { "Editor depends on Code or a language frontend: $forbidden" }
    }
}

tasks.named("check") { dependsOn(verifyEditorDependencies) }
