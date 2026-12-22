plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-infra"))
    implementation(project(":prometeu-vfs"))
    implementation(project(":prometeu-studio-document"))
    implementation(project(":prometeu-studio-language-intelligence"))
    api(project(":prometeu-studio-api"))
    implementation(project(":prometeu-packer:prometeu-packer-api"))
    implementation(libs.jackson.databind)

    testImplementation(libs.spring.modulith.core)
    testImplementation(libs.spring.modulith.docs)
}
