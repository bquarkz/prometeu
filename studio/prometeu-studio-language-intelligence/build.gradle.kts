plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    api(project(":prometeu-compiler:prometeu-frontend-api"))
    testImplementation(libs.spring.modulith.core)
    testImplementation(libs.spring.boot)
}
