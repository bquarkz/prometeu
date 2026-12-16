plugins {
    id("gradle.java-library-conventions")
}

// Resolve the variants an external consumer receives independently of this suite's full classpath.
val frontendApiCompileConsumer by configurations.creating {
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
}
val frontendApiRuntimeConsumer by configurations.creating {
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}
val arenaContractsConsumer by configurations.creating {
    isCanBeConsumed = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}

dependencies {
    frontendApiCompileConsumer(project(":prometeu-compiler:prometeu-frontend-api"))
    frontendApiRuntimeConsumer(project(":prometeu-compiler:prometeu-frontend-api"))
    arenaContractsConsumer(project(":prometeu-arena-contracts"))

    testImplementation(libs.archunit.junit5)

    testImplementation(project(":prometeu-compiler:frontends:prometeu-frontend-pbs"))
    testImplementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    testImplementation(project(":prometeu-compiler:prometeu-compiler-core"))
    testImplementation(project(":prometeu-compiler:prometeu-frontend-api"))
    testImplementation(project(":prometeu-compiler:prometeu-build-pipeline"))
    testImplementation(project(":prometeu-compiler:prometeu-irbackend-protobuf"))
    testImplementation(project(":prometeu-compiler:prometeu-deps"))
    testImplementation(project(":prometeu-infra"))
    testImplementation(project(":prometeu-lsp:prometeu-lsp-api"))
    testImplementation(project(":prometeu-lsp:prometeu-lsp-v1"))
    testImplementation(project(":prometeu-packer:prometeu-packer-api"))
    testImplementation(project(":prometeu-packer:prometeu-packer-v1"))
    testImplementation(project(":prometeu-studio-api"))
    testImplementation(project(":prometeu-studio-core"))
    testImplementation(project(":prometeu-studio-ui-javafx"))
    testImplementation(project(":prometeu-app"))
}

tasks.named<JacocoReport>("jacocoTestReport") {
    enabled = false
}

// Keep PBS conformance fixtures beside the common pipeline fixtures for the runtime harness.
tasks.named<Test>("test") {
    providers.gradleProperty("rustBackendExecutable").orNull?.let {
        systemProperty("prometeu.test.rustBackendExecutable", it)
    }
    providers.gradleProperty("pbxInspectorExecutable").orNull?.let {
        systemProperty("studio.test.pbxInspector", it)
    }
    listOf(frontendApiCompileConsumer, frontendApiRuntimeConsumer, arenaContractsConsumer).forEach { consumer ->
        systemProperty(consumer.name + ".components", consumer.incoming.resolutionResult.allComponents
            .joinToString("\n") { it.id.displayName })
    }
    systemProperty("pbs.registryConformanceDirectory",
        project(":prometeu-compiler:prometeu-build-pipeline").layout.buildDirectory.dir("registry-conformance").get().asFile.absolutePath)
}
