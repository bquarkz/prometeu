plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    testImplementation(libs.spring.modulith.core)
    testImplementation(libs.spring.boot)
}
