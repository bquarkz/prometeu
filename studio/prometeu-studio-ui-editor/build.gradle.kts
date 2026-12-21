plugins {
    id("gradle.java-library-conventions")
    alias(libs.plugins.javafx)
}

javafx {
    version = libs.versions.javafx.get()
    modules("javafx.controls")
}

dependencies {
    api(libs.richtextfx)
}
