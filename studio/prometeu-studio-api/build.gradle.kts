plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    implementation(project(":prometeu-infra"))
    api(project(":prometeu-asset-contracts"))
    api(project(":prometeu-animation"))
    api(project(":prometeu-arena"))
}
