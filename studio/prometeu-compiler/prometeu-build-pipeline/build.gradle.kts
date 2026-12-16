plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-asset-contracts"))
    implementation(project(":prometeu-packer:prometeu-packer-api"))
    testImplementation(project(":prometeu-arena"))
    implementation(project(":prometeu-animation"))
    api(project(":prometeu-infra"))
    implementation(project(":prometeu-compiler:prometeu-deps"))
    implementation(project(":prometeu-compiler:prometeu-compiler-core"))
    implementation(project(":prometeu-compiler:prometeu-frontend-api"))
    implementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    testImplementation(project(":prometeu-compiler:prometeu-irbackend-protobuf"))
}

tasks.withType<Test>().configureEach {
    providers.gradleProperty("rustBackendExecutable").orNull?.let {
        systemProperty("prometeu.test.rustBackendExecutable", it)
    }
    providers.gradleProperty("pbxInspectorExecutable").orNull?.let {
        systemProperty("studio.test.pbxInspector", it)
    }
    providers.gradleProperty("pbxFixtureExecutable").orNull?.let {
        systemProperty("prometeu.test.pbxFixtureExecutable", it)
    }
    providers.gradleProperty("pbxRegistryFixtureExecutable").orNull?.let {
        systemProperty("prometeu.test.pbxRegistryFixtureExecutable", it)
    }
}

// Package the shared, generated catalog under the existing resource namespace.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.layout.projectDirectory.dir("../docs/specs")) {
        include("INTRINSICS.csv", "BUILTIN_CONSTANTS.csv")
        into("runtime-catalog/compiler")
    }
    from(rootProject.tasks.named("generateRuntimeCatalogProperties")) {
        into("runtime-catalog/compiler")
    }
}

tasks.register<Test>("pongPipelineTest") {
    group = "verification"
    description = "Checks analysis, compilation and bytecode publication on the Pong project."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    include("**/PongProjectPipelineIntegrationTest.class")
    val pong = rootProject.file("test-projects/pong")
    inputs.files(fileTree(pong) {
        include("prometeu.json", "src/**", "scenes/**", "assets/**", "prefabs/**")
        exclude("assets/.prometeu/cache.json")
    }).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("studio.test.pong", pong.absolutePath)
}
