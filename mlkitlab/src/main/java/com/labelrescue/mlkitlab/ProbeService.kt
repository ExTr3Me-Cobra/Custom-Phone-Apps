package com.labelrescue.mlkitlab

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One read by Google's barcode reader in a process of its own (":probe"), handed over exactly as the app does it:
 * gray bytes as NV21 with flat colour planes, Code 128 + Data Matrix only. If the reader ends the process, the
 * test sees the connection drop and writes DIED for that picture.
 */
class ProbeService : Service() {
    private val thread = HandlerThread("probe").apply { start() }
    private val scanner by lazy {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_CODE_128, Barcode.FORMAT_DATA_MATRIX).build())
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { com.google.mlkit.common.MlKit.initialize(applicationContext) }
    }

    private val messenger by lazy {
        Messenger(Handler(thread.looper) { m: Message ->
            val d = m.data; val reply = m.replyTo
            val out = Bundle().apply { putInt("id", d.getInt("id")) }
            try {
                val w = d.getInt("w"); val h = d.getInt("h")
                val gray = File(d.getString("path")!!).readBytes()
                val nv = ByteArray(w * h + 2 * ((w + 1) / 2) * ((h + 1) / 2))
                System.arraycopy(gray, 0, nv, 0, w * h)
                java.util.Arrays.fill(nv, w * h, nv.size, 128.toByte())
                val t0 = System.nanoTime()
                val found = Tasks.await(scanner.process(InputImage.fromByteArray(nv, w, h, 0, InputImage.IMAGE_FORMAT_NV21)), 60, TimeUnit.SECONDS)
                out.putLong("ms", (System.nanoTime() - t0) / 1_000_000)
                out.putInt("n", found.size)
                out.putString("text", found.firstOrNull()?.rawValue ?: "")
            } catch (e: Throwable) {
                out.putString("error", e.javaClass.simpleName + ": " + (e.message ?: "").take(120))
            }
            runCatching { reply?.send(Message.obtain().apply { data = out }) }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}
