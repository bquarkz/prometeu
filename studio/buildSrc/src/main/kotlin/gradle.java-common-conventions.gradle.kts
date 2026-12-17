plugins {
    java
    jacoco
}

repositories {
    mavenCentral()
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    constraints {
    }

    implementation(libs.findLibrary("jacoco-core").get())

    compileOnly(libs.findLibrary("lombok").get())
    annotationProcessor(libs.findLibrary("lombok").get())
    testCompileOnly(libs.findLibrary("lombok").get())
    testAnnotationProcessor(libs.findLibrary("lombok").get())

    testImplementation(libs.findLibrary("junit-jupiter").get())
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    implementation(libs.findLibrary("slf4j-api").get())
    implementation(libs.findLibrary("slf4j-simple").get())
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(providers.gradleProperty("prometeuJavaVersion").get().toInt())
    }
}

jacoco { toolVersion = libs.findVersion("jacoco").get().requiredVersion }

tasks.named<Test>("test") {
    description = "Runs unit tests only; integration verification belongs to prometeu-tooling."
    useJUnitPlatform { excludeTags("integration") }
    finalizedBy("jacocoTestReport")
}

tasks.withType<JacocoReport> {
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}
