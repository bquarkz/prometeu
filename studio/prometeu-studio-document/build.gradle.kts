plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    api(project(":prometeu-vfs"))
    testImplementation(libs.spring.modulith.core)
    testImplementation(libs.spring.boot)
}
