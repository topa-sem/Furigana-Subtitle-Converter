// The converter itself: plain Kotlin/JVM, no Android dependencies, so it runs (and is tested)
// on a desktop JVM as well as on the phone.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.sudachi)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}

tasks.test {
    // Optional inputs for the tests that compare against the Python converter; those tests are
    // skipped when the files are not given:
    //   ./gradlew :core:test -Pfurigana.dict=/path/to/system_core.dic -Pfurigana.fontDir=/path/to/fonts
    listOf("furigana.dict", "furigana.fontDir").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty(key, it) }
    }
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
