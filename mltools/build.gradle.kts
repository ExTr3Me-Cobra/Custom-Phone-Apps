import java.lang.management.ManagementFactory

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// JVM-only tools for the on-device models: synthetic training data (rendered with Java2D, so it
// can't live in :core, which ships in the app) and the with/without-model accuracy benchmark.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.zxing.core)
    implementation(libs.onnxruntime.jvm)
    testImplementation(libs.junit)
}

val modelsDir = rootProject.layout.projectDirectory.dir("models")

/** ./gradlew :mltools:datasets -Pout=build/datasets -Pscale=1.0 */
tasks.register<JavaExec>("datasets") {
    group = "ml"
    description = "Generates synthetic training data for the three models."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labelrescue.mltools.DatasetsKt")
    jvmArgs("-Xmx3g", "-Djava.awt.headless=true")
    args(
        (project.findProperty("out") as String?) ?: layout.buildDirectory.dir("datasets").get().asFile.path,
        (project.findProperty("scale") as String?) ?: "1.0",
        (project.findProperty("which") as String?) ?: "all",
    )
}

/** ./gradlew :mltools:benchmark  — compares recovery with/without each model and writes models/manifest.json. */
tasks.register<JavaExec>("benchmark") {
    group = "ml"
    description = "Recovery rate with and without each model; keeps only models that help."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labelrescue.mltools.BenchmarkKt")
    jvmArgs("-Xmx3g", "-Djava.awt.headless=true")
    args(modelsDir.asFile.path, (project.findProperty("cases") as String?) ?: "96")
}

// Test memory: 2 GB, or more on a big machine where labels run side by side (CaseParallel):
// about 1 GB per label at once, at most a third of the machine's memory.
val testHeapGb: Long = run {
    val cases = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    val total = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize
    (cases + 1).toLong().coerceAtMost(total / 3 / (1L shl 30)).coerceAtLeast(2L)
}

// Java crash reports (Dec 6: two C2 SIGSEGVs left no trace): the test JVM writes them here, and the
// finalizer prints the key part into the job log (gradle -q shows it), even when the test run failed.
val crashDir = layout.buildDirectory.dir("crash").get().asFile
tasks.register("printCrashReports") {
    doLast {
        crashDir.listFiles { f -> f.name.startsWith("hs_err") }?.forEach { f ->
            val lines = f.readLines()
            val keep = lines.take(40) + lines.dropWhile { !it.startsWith("Java frames") }.take(25)
            logger.quiet("JAVA CRASH REPORT ${f.name}:\n" + keep.joinToString("\n"))
        }
    }
}
tasks.test {
    doFirst { crashDir.mkdirs() }
    jvmArgs("-Djava.awt.headless=true", "-XX:ErrorFile=${crashDir.absolutePath}/hs_err_pid%p.log")
    finalizedBy("printCrashReports")
    maxHeapSize = "${testHeapGb}g"
    testLogging { showStandardStreams = true; events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    // The PC box runs gradle -q: keep test output (incl. SLOW CASE watchdog lines) in the job log anyway.
    testLogging.quiet { events("standard_out", "standard_error", "failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

/**
 * ./gradlew :mltools:curateCrops -Pcrops=<export>/training_crops
 * Re-cuts and verifies the digit crops of an app export into training/real_crops (see CurateCrops.kt).
 */
tasks.register<JavaExec>("curateCrops") {
    group = "ml"
    description = "Re-cuts and verifies exported digit crops into training/real_crops."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labelrescue.mltools.CurateCropsKt")
    jvmArgs("-Xmx2g", "-Djava.awt.headless=true")
    args(
        (project.findProperty("crops") as String?) ?: "",
        rootProject.layout.projectDirectory.dir("training/real_crops").asFile.path,
        modelsDir.asFile.path,
    )
}
