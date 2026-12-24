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

/** ./gradlew :mltools:locatorReal -Pcache=<Layout Tool OUT>/cache -Pout=<datasets dir>/locator_real_1.lrd [-Pper=40] : real practice strips for the Digit Locator. */
tasks.register<JavaExec>("locatorReal") {
    group = "ml"
    description = "Real practice strips for the Digit Locator Model from a Layout Tool cache (training packages only)."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labelrescue.mltools.LocatorRealKt")
    jvmArgs("-Xmx3g", "-Djava.awt.headless=true")
    args((project.findProperty("cache") as String?) ?: "", (project.findProperty("out") as String?) ?: "", (project.findProperty("per") as String?) ?: "40")
}

/** ./gradlew :mltools:benchmark  — compares recovery with/without each model and writes models/manifest.json. */
// Test memory: 2 GB, or more on a big machine where labels run side by side (CaseParallel):
// about 1 GB per label at once, at most a third of the machine's memory.
// mltools/threads-per-case.txt (optional, one number): cores counted per label on a big machine (16+ cores).
// Without it 4 (= a scan's most threads at once). A scan averages fewer busy threads than that, so a lower
// number runs more labels at once; the heap may then take up to half the machine's memory.
val threadsPerCase: Int? = file("threads-per-case.txt").takeIf { it.exists() && Runtime.getRuntime().availableProcessors() >= 16 }
    ?.readText()?.trim()?.toIntOrNull()?.coerceIn(1, 32)
val casesAtOnce: Int = (Runtime.getRuntime().availableProcessors() / (threadsPerCase ?: 4)).coerceAtLeast(1)
val testHeapGb: Long = run {
    val total = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize
    (casesAtOnce + 1).toLong().coerceAtMost(total / (if (threadsPerCase != null) 2 else 3) / (1L shl 30)).coerceAtLeast(2L)
}

tasks.register<JavaExec>("benchmark") {
    group = "ml"
    description = "Recovery rate with and without each model; keeps only models that help."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.labelrescue.mltools.BenchmarkKt")
    // Cases run side by side (Benchmark.atOnce): the same memory rule as the tests, never under the old 3 GB.
    jvmArgs("-Xmx${maxOf(3L, testHeapGb)}g", "-Djava.awt.headless=true")
    args(modelsDir.asFile.path, (project.findProperty("cases") as String?) ?: "96")
}


// Java crash reports (Dec 6: two C2 SIGSEGVs left no trace): the test JVM writes them here, and the
// finalizer prints the key part into the job log (gradle -q shows it), even when the test run failed.
val crashDir = layout.buildDirectory.dir("crash").get().asFile
tasks.register("printCrashReports") {
    doLast {
        crashDir.listFiles { f -> f.name.startsWith("hs_err") }?.forEach { f ->
            val lines = f.readLines()
            // Header, the stack, what each register points at (names the compiled method a bad jump came from),
            // the last methods the JIT compiled or threw away, and the machine (memory, CPU) for a hardware check.
            fun section(start: String, n: Int) = lines.dropWhile { !it.startsWith(start) }.take(n)
            val keep = lines.take(40) + section("Stack: [", 40) + section("Java frames", 25) +
                section("Register to memory mapping", 45) + section("Compilation events", 22) +
                section("Deoptimization events", 14) + section("Memory:", 3) + section("CPU:", 3)
            logger.quiet("JAVA CRASH REPORT ${f.name}:\n" + keep.joinToString("\n"))
        }
        // The JIT log (every compile with its time and thread): the last entries before the crash.
        crashDir.listFiles { f -> f.name.startsWith("jit") }?.maxByOrNull { it.lastModified() }?.let { f ->
            if (crashDir.listFiles { g -> g.name.startsWith("hs_err") }?.isNotEmpty() == true)
                logger.quiet("JIT LOG (last 60 lines, ${f.name}):\n" + f.readLines().takeLast(60).joinToString("\n"))
        }
    }
}
tasks.test {
    doFirst { crashDir.mkdirs() }
    jvmArgs("-Djava.awt.headless=true", "-XX:ErrorFile=${crashDir.absolutePath}/hs_err_pid%p.log",
        "-Xlog:jit+compilation=debug:file=${crashDir.absolutePath}/jit.log:uptime,tid:filecount=2,filesize=20m")
    finalizedBy("printCrashReports")
    maxHeapSize = "${testHeapGb}g"
    // -PtestForks=N: test classes side by side, each in its own JVM (the Digit Locator seeds' Layout Tool passes).
    (findProperty("testForks") as String?)?.toIntOrNull()?.let { maxParallelForks = it }
    if (threadsPerCase != null && System.getenv("LR_CASE_THREADS") == null) environment("LR_CASE_THREADS", casesAtOnce.toString())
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

apply(from = rootProject.file("gradle/live-ticks.gradle.kts"))
