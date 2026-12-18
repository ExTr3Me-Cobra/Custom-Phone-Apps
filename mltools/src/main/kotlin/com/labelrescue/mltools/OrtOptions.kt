package com.labelrescue.mltools

import ai.onnxruntime.OrtSession

/**
 * Session settings for every desktop text model (efficiency audit Dec 18). The scan already calls the models from
 * several threads at once (frame workers x scans side by side), so each call runs on its caller's thread: the default
 * (one pool per session, as many threads as the machine has cores, spinning while idle) put ~3 sessions x cores
 * spinning threads next to the scan's own. LR_ORT_THREADS=<n> sets the threads per call (0 = the library's default).
 */
object OrtOptions {
    val threads: Int = System.getenv("LR_ORT_THREADS")?.toIntOrNull()?.coerceIn(0, 64) ?: 0   // 0 until the Same Answer Check and a Report Card have judged 1
    fun make(): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
        if (threads > 0) {
            setIntraOpNumThreads(threads); setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", "0")
        }
    }
}
