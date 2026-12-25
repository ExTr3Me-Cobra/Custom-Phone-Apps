plugins {
    id("com.android.application")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.viperfinder.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.viperfinder.app"
        minSdk = 26 // The oldest Android that Viper Vision runs on
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0 build $buildNumber"
    }
    signingConfigs {
        create("stable") {
            storeFile = (project.findProperty("signKeystore") as String?)?.let { file(it) }
            storePassword = "android"
            keyAlias = "viperfinder"
            keyPassword = "android"
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.getByName(if (project.hasProperty("signKeystore")) "stable" else "debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/{LICENSE,NOTICE}*") }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    // Talks to the phone's own Wireless debugging, for the permissions of "adb shell".
    // Its spake2-java 1.1.1 dependency is only on JitPack, so that source is included in src/main/java.
    implementation("com.flyfishxu:kadb:2.1.5") { exclude(group = "com.github.Flyfish233") }
    implementation("cafe.cryptography:curve25519-elisabeth:0.1.0")
    implementation("cafe.cryptography:ed25519-elisabeth:0.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
