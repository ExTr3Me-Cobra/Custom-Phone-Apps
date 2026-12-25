// ML Kit Shape Lab: a tiny test app that feeds Google's barcode reader pictures of many shapes on an emulator
// (GitHub workflow mlkit-shape-lab.yml) and records which ones end it. Only built when LR_MLKIT_LAB is set.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.labelrescue.mlkitlab"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "com.labelrescue.mlkitlab"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += setOf("x86_64", "arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.mlkit.barcode)
    implementation(libs.zxing.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
