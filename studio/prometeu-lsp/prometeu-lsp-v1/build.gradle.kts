plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-lsp:prometeu-lsp-api"))
    implementation(project(":prometeu-compiler:prometeu-compiler-core"))
    implementation(project(":prometeu-compiler:prometeu-frontend-api"))
    implementation(project(":prometeu-compiler:prometeu-build-pipeline"))
    implementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    implementation(project(":prometeu-compiler:prometeu-deps"))
    implementation(libs.lsp4j)
}
