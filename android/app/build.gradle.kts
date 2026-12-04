plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val deviceTests = providers.gradleProperty("furigana.deviceTests").isPresent

android {
    namespace = "io.github.topasem.furigana.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "io.github.topasem.furigana"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            // Signed with this PC's debug key (~/.android/debug.keystore), so there is no
            // password to manage. Updates install over an earlier version only if they are
            // signed with the same key: build releases on this PC, or keep a copy of that file.
            signingConfig = signingConfigs.getByName("debug")
            // Sudachi creates its plugins by reflection from names in its settings, so the code
            // must not be shrunk or renamed.
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
        }
    }
    // ./gradlew :app:assembleDebug -Pfurigana.deviceTests packs the converter's tests (core/src/test)
    // into the debug APK, to run them on a phone or emulator with tools/device_tests.sh.
    if (deviceTests) {
        sourceSets.getByName("debug") {
            kotlin.directories.add("../core/src/test/kotlin")
            resources.directories.add("../core/src/test/resources")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    if (deviceTests) debugImplementation(libs.junit) // org.json is part of Android
}
