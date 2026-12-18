import java.security.MessageDigest

plugins {
    base
    jacoco
    id("com.diffplug.spotless") version "8.12.0"
}

repositories {
    mavenCentral()
}

dependencies {
}

spotless {
    java {
        target(fileTree(rootDir) {
            include("**/src/*/java/**/*.java")
            exclude("**/build/**", "**/.gradle/**")
        })

        shortenFullyQualifiedTypes()
        importOrder()
        removeUnusedImports()
        googleJavaFormat().aosp()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// Keep packaged catalog digests derived from the exact shared bytes.
val generateRuntimeCatalogProperties = tasks.register("generateRuntimeCatalogProperties") {
    val catalogDir = layout.projectDirectory.dir("../docs/specs")
    val provenance = layout.projectDirectory.file("docs/vm-arch/runtime-catalog.properties")
    val output = layout.buildDirectory.file("generated/runtimeCatalog/runtime-catalog.properties")
    val names = listOf("INTRINSICS.csv", "BUILTIN_CONSTANTS.csv")
    inputs.file(provenance)
    inputs.files(names.map { catalogDir.file(it) })
    outputs.file(output)
    doLast {
        val lines = mutableListOf(provenance.asFile.readText().trimEnd())
        names.forEach { name ->
            val hash = MessageDigest.getInstance("SHA-256").digest(catalogDir.file(name).asFile.readBytes())
                .joinToString("") { "%02x".format(it) }
            lines.add("$name.sha256=$hash")
        }
        output.get().asFile.apply { parentFile.mkdirs(); writeText(lines.joinToString("\n", postfix = "\n")) }
    }
}

// An unqualified `run` must launch the product, not every application subproject.
tasks.register("run") {
    group = "application"
    description = "Starts Prometeu Studio. Foundation demos have explicit module tasks."
    dependsOn(":prometeu-app:run")
}

val jacocoTestReport = tasks.register<JacocoReport>("jacocoTestReport") {
    group = "Verification"
    description = "Generates consolidated unit-test coverage for all subprojects."

    val javaSubprojects = subprojects.filter { subproject ->
        subproject.subprojects.isEmpty() && subproject.plugins.hasPlugin("java")
    }

    dependsOn(javaSubprojects.map { it.tasks.named("jacocoTestReport") })

    additionalSourceDirs.setFrom(javaSubprojects.map { it.layout.projectDirectory.dir("src/main/java") })
    sourceDirectories.setFrom(javaSubprojects.map { it.layout.projectDirectory.dir("src/main/java") })
    classDirectories.setFrom(javaSubprojects.map { project ->
        project.fileTree(project.layout.buildDirectory.dir("classes/java/main")) {
            exclude("p/studio/compiler/irbackend/protobuf/wire/**")
            exclude("p/studio/runtime/play/**")
        }
    })
    // Opt-in integration tasks must not contribute coverage to the unit gate.
    executionData.setFrom(javaSubprojects.map { it.layout.buildDirectory.file("jacoco/test.exec") })

    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}
