plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.mariogarcia79.oledlink"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.mariogarcia79.oledlink"
        minSdk = 28
        targetSdk = 35
        versionCode = 17
        versionName = "2.6.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.all {
            // Path to the firmware simulator for FirmwareSimulatorTest (skipped if not built).
            it.environment("OLED_LINK_SIM", rootProject.file("../firmware/host-test/oled_link_sim").absolutePath)
        }
    }
}

dependencies {
    // No AndroidX: only the framework SDK and kotlinx-coroutines-core.
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
}
