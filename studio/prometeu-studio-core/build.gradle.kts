plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-infra"))
    api(project(":prometeu-studio-api"))
    implementation(project(":prometeu-packer:prometeu-packer-api"))
    implementation(libs.jackson.databind)

    testImplementation(libs.spring.modulith.core)
    testImplementation(libs.spring.modulith.docs)
}
