package com.labelrescue.app.pipeline

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.OcrPage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * ML Kit text recognition in a process of its own. ML Kit's native OCR pipeline crashed the
 * app (SIGSEGV) when several images were read at once in one process. Here each helper process
 * holds its own recognizer and reads one image at a time; if one still crashes, only that
 * helper dies, and the app carries on (see [OcrProcessPool]).
 *
 * Protocol (Messenger): the request carries the path of a file with the image's gray bytes and
 * its width and height (Binder can't carry a whole photo); the reply carries the OCR page as JSON.
 */
abstract class OcrServiceBase : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var messenger: Messenger
    private val recognizer by lazy { MlKitText() }

    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("ocr-helper").apply { start() }
        messenger = Messenger(object : Handler(worker.looper) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val data = msg.data
                val out = Message.obtain(null, MSG_RESULT, msg.arg1, 0)
                out.data = Bundle().apply {
                    putString(KEY_JSON, runCatching {
                        val f = File(data.getString(KEY_PATH)!!)
                        val img = GrayImage(data.getInt(KEY_W), data.getInt(KEY_H), f.readBytes())
                        toJson(recognizer.recognize(img))
                    }.getOrElse { "" })
                }
                runCatching { reply.send(out) }
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() { worker.quitSafely(); super.onDestroy() }

    companion object {
        const val MSG_READ = 1
        const val MSG_RESULT = 2
        const val KEY_PATH = "path"; const val KEY_W = "w"; const val KEY_H = "h"; const val KEY_JSON = "json"

        fun toJson(p: OcrPage): String = JSONArray().apply {
            for (l in p.lines) put(JSONObject().apply {
                put("t", l.text); put("c", cf(l.confidence)); put("a", l.angle.toDouble()); put("b", box(l.box))
                put("e", JSONArray().apply {
                    for (e in l.elements) put(JSONObject().apply {
                        put("t", e.text); put("c", cf(e.confidence)); put("b", box(e.box))
                        put("s", JSONArray().apply { for (s in e.symbols) put(JSONObject().apply { put("t", s.text); put("c", cf(s.confidence)); put("b", box(s.box)) }) })
                    })
                })
            })
        }.toString()

        fun fromJson(s: String): OcrPage {
            if (s.isEmpty()) return OcrPage(emptyList())
            val a = JSONArray(s)
            return OcrPage((0 until a.length()).map { i ->
                val l = a.getJSONObject(i)
                val es = l.getJSONArray("e")
                com.labelrescue.core.ocr.OcrLine(
                    l.getString("t"), uncf(l.getDouble("c")), unbox(l.optJSONArray("b")), l.getDouble("a").toFloat(),
                    (0 until es.length()).map { j ->
                        val e = es.getJSONObject(j); val ss = e.getJSONArray("s")
                        com.labelrescue.core.ocr.OcrElement(
                            e.getString("t"), uncf(e.getDouble("c")), unbox(e.optJSONArray("b")),
                            (0 until ss.length()).map { k -> val x = ss.getJSONObject(k); com.labelrescue.core.ocr.OcrSymbol(x.getString("t"), uncf(x.getDouble("c")), unbox(x.optJSONArray("b"))) },
                        )
                    },
                )
            })
        }

        /** JSON has no NaN (ML Kit reports NaN when it has no confidence): sent as -1. */
        private fun cf(f: Float): Double = if (f.isNaN()) -1.0 else f.toDouble()
        private fun uncf(d: Double): Float = if (d < 0) Float.NaN else d.toFloat()
        private fun box(r: com.labelrescue.core.image.IntRect?) = r?.let { JSONArray(listOf(it.left, it.top, it.right, it.bottom)) } ?: JSONObject.NULL
        private fun unbox(a: JSONArray?) = a?.let { com.labelrescue.core.image.IntRect(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3)) }
    }
}

/** Six helpers, each in its own process (declared in the manifest as :ocr1 to :ocr6). */
class OcrService1 : OcrServiceBase()
class OcrService2 : OcrServiceBase()
class OcrService3 : OcrServiceBase()
class OcrService4 : OcrServiceBase()
class OcrService5 : OcrServiceBase()
class OcrService6 : OcrServiceBase()
