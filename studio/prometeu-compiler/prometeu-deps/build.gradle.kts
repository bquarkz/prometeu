plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-infra"))
    api(project(":prometeu-compiler:prometeu-compiler-core"))
    implementation(project(":prometeu-arena-contracts"))
    implementation(project(":prometeu-compiler:prometeu-frontend-registry"))
    implementation(libs.jackson.databind)
}
