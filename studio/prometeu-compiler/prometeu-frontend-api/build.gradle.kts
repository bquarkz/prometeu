plugins {
    id("gradle.java-library-conventions")
}

dependencies {
    api(project(":prometeu-asset-contracts"))
    api(project(":prometeu-animation"))
    api(project(":prometeu-arena-contracts"))
    api(project(":prometeu-infra"))

    api(project(":prometeu-compiler:prometeu-compiler-core"))
}
