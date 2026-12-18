// PC runner window (Animated view, Dec 16): each finished test ticks by in live/tests.txt (the last 14 test names
// with ok / FAILED / skipped, and the counts). Only in the runner's sealed box (LR_OUT set); display only.
// Applied by :core and :mltools. A finished test is real progress, so this file may count for the box's stall watch.
tasks.withType<Test>().configureEach {
    val out = System.getenv("LR_OUT") ?: return@configureEach
    val dir = java.io.File(out, "live")
    val last = ArrayDeque<String>()
    var ok = 0L; var bad = 0L; var skip = 0L; var n = 0L
    fun clean(s: String, max: Int) = s.filter { it.code in 32..126 && it != '|' }.take(max)
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {}
        override fun beforeTest(t: TestDescriptor) {}
        override fun afterTest(t: TestDescriptor, r: TestResult) {
            runCatching {
                n++
                val how = when (r.resultType) { TestResult.ResultType.SUCCESS -> { ok++; "ok" }; TestResult.ResultType.FAILURE -> { bad++; "FAILED" }; else -> { skip++; "skipped" } }
                last.addLast("${clean(t.className?.substringAfterLast('.') ?: "", 60)}|${clean(t.displayName, 90)}|$how|${r.endTime - r.startTime}")
                while (last.size > 14) last.removeFirst()
                val sb = StringBuilder("tests_done=$n\ntests_ok=$ok\ntests_failed=$bad\ntests_skipped=$skip\n")
                last.forEachIndexed { i, s -> sb.append("tick.").append(i).append('=').append(s).append('\n') }
                dir.mkdirs()
                val tmp = java.io.File(dir, ".tests.txt"); tmp.writeText(sb.toString())
                java.nio.file.Files.move(tmp.toPath(), java.io.File(dir, "tests.txt").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            }
        }
    })
}

// Build steps (Dec 18): each task gradle starts goes to live/build.txt, so the window's stage view shows the build
// itself (compiling, packing) instead of a spinner. Only in the runner's box (LR_OUT set); display only, never fails a task.
// One small file per task start = real progress for the stall watch (a frozen compile still writes nothing).
System.getenv("LR_OUT")?.let { out ->
    val dir = java.io.File(out, "live")
    tasks.configureEach {
        val path = this.path
        doFirst {
            runCatching {
                dir.mkdirs()
                val tmp = java.io.File(dir, ".build-${Integer.toHexString(path.hashCode())}.tmp")
                tmp.writeText("task=${path.filter { it.code in 32..126 }.take(120)}\n")
                java.nio.file.Files.move(tmp.toPath(), java.io.File(dir, "build.txt").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            }
        }
    }
}
