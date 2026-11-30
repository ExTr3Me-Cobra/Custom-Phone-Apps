package com.labelrescue.core.diag

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class TombstoneTest {
    private class W { val o = ByteArrayOutputStream()
        fun v(x: Long) { var y = x; while (true) { if (y and 0x7FL.inv() == 0L) { o.write(y.toInt()); return }; o.write(((y and 0x7F) or 0x80).toInt()); y = y ushr 7 } }
        fun num(n: Int, x: Long) = apply { v((n shl 3).toLong()); v(x) }
        fun bytes(n: Int, b: ByteArray) = apply { v(((n shl 3) or 2).toLong()); v(b.size.toLong()); o.write(b) }
        fun str(n: Int, s: String) = bytes(n, s.toByteArray())
        fun msg(n: Int, w: W) = bytes(n, w.o.toByteArray())
    }

    @Test fun decodesCrashingThreadSignalAndLogs() {
        val frame = W().num(1, 0x1a2b3c).str(4, "tflite::Run").num(5, 12).str(6, "/data/app/x/base.apk!libtensorflowlite_jni.so").str(8, "06fd46")
        val thread = W().num(1, 4242).str(2, "litert-rec.tflite").msg(4, frame)
        val other = W().num(1, 7).str(2, "main").msg(4, W().num(1, 0x10).str(6, "/apex/libc.so"))
        val sig = W().num(1, 11).str(2, "SIGSEGV").num(3, 2).str(4, "SEGV_ACCERR").num(8, 1).num(9, 0xdeadbeef)
        val log = W().str(1, "main").msg(2, W().str(1, "11-30 15:15:54.700").num(3, 4242).num(4, 5).str(5, "LabelRescueModels").str(6, "GPU delegate unavailable"))
        val t = W().str(2, "samsung/x").str(4, "2026-11-30").num(5, 100).num(6, 4242).msg(10, sig)
            .msg(16, W().num(1, 4242).msg(2, thread)).msg(16, W().num(1, 7).msg(2, other)).msg(18, log)
        val s = Tombstone.decode(t.o.toByteArray())
        println(s)
        assertTrue(s, "CRASHING THREAD 4242 \"litert-rec.tflite\"" in s)
        assertTrue(s, "libtensorflowlite_jni.so (tflite::Run+12)" in s && "001a2b3c" in s)
        assertTrue(s, "SIGSEGV" in s && "SEGV_ACCERR" in s && "0xdeadbeef" in s)
        assertTrue(s, "GPU delegate unavailable" in s)
        // Garbage never throws.
        Tombstone.decode(ByteArray(300) { (it * 37).toByte() })
    }
}
