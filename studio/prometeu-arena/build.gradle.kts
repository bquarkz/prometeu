plugins { id("gradle.java-library-conventions") }

dependencies {
    implementation(project(":prometeu-asset-contracts"))
    api(project(":prometeu-arena-contracts"))
    implementation(libs.jackson.databind)
    implementation(project(":prometeu-packer:prometeu-packer-api"))
}
