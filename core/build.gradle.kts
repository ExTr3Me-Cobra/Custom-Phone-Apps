import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File as JFile
import java.util.Locale as JLocale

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
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}

tasks.test {
    // The synthetic benchmark prints its recovery rate.
    testLogging { showStandardStreams = true; events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    maxHeapSize = "2g"
}

// PC runner live view (Code Check): test groups done, passed, failed, and the group running now.
// Only in the runner's sealed box (LR_OUT set, job kind core-test); display only.
tasks.test {
    val out = System.getenv("LR_OUT")
    if (out != null && System.getenv("LR_KIND") == "core-test") {
        val total = fileTree("src/test") { include("**/*.kt") }.files.sumOf { f -> Regex("""(?m)^\s*(internal\s+)?class\s+\w+""").findAll(f.readText()).count { "@Test" in f.readText() } }.coerceAtLeast(1)
        val dir = JFile(out, "live")
        var groups = 0; var passed = 0L; var failed = 0L
        fun write(step: String) {
            dir.mkdirs()
            val t = "title=Code Check (for bugs)\nstep=$step\nprogress=${"%.3f".format(JLocale.US, (groups.toDouble() / total).coerceIn(0.0, 1.0))}\n" +
                "stat.0=Test groups done|$groups of $total|#e6edf3\nstat.1=Checks passed|$passed|#22c55e\nstat.2=Checks failed|$failed|#ef4444\n"
            val tmp = JFile(dir, ".live.txt"); tmp.writeText(t.filter { it.code in 10..126 }); tmp.renameTo(JFile(dir, "live.txt"))
        }
        addTestListener(object : org.gradle.api.tasks.testing.TestListener {
            override fun beforeSuite(suite: org.gradle.api.tasks.testing.TestDescriptor) {
                if (suite.className != null) runCatching { write("Checking ${suite.className!!.substringAfterLast('.')}") }
            }
            override fun afterSuite(suite: org.gradle.api.tasks.testing.TestDescriptor, result: org.gradle.api.tasks.testing.TestResult) {
                if (suite.className != null) { groups++; passed += result.successfulTestCount; failed += result.failedTestCount; runCatching { write("Done ${suite.className!!.substringAfterLast('.')}") } }
            }
            override fun beforeTest(t: org.gradle.api.tasks.testing.TestDescriptor) {}
            override fun afterTest(t: org.gradle.api.tasks.testing.TestDescriptor, r: org.gradle.api.tasks.testing.TestResult) {}
        })
    }
}

apply(from = rootProject.file("gradle/live-ticks.gradle.kts"))
