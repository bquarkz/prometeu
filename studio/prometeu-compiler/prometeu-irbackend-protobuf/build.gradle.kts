import com.google.protobuf.gradle.proto

plugins {
    id("gradle.java-library-conventions")
    id("com.google.protobuf") version "0.10.0"
}

dependencies {
    implementation(libs.jackson.databind)
    api(project(":prometeu-compiler:prometeu-frontend-api"))
    implementation(project(":prometeu-compiler:prometeu-build-pipeline"))
    implementation("com.google.protobuf:protobuf-java:4.29.3")
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:4.29.3" }
}

sourceSets.main {
    proto { srcDir("../../../contracts/compiler") }
}

tasks.jar {
    from("PROTOBUF-LICENSE.txt") { into("META-INF/licenses") }
}

tasks.named<JacocoReport>("jacocoTestReport") {
    dependsOn(tasks.named("compileJava"), tasks.named("generateProto"))
    classDirectories.setFrom(sourceSets.main.get().output.classesDirs.asFileTree.matching { exclude("p/studio/compiler/irbackend/protobuf/wire/**") })
}

tasks.register<JavaExec>("exportInteropFixture") {
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "p.studio.compiler.irbackend.protobuf.InteropFixtureExporter"
    args(layout.buildDirectory.dir("interop-fixtures").get().asFile.absolutePath)
}
