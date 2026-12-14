package com.labelrescue.mltools

import java.io.File
import java.net.URI
import java.security.MessageDigest

/**
 * Which PaddleOCR Text Reader the desktop photo tests use. Default (Dec 13): PP-OCRv6 tiny, the shipped one
 * (app: models/ppocr rec/det .tflite converted from models/ppocr6/tiny by training/convert_ppocr.py v6-tiny). LR_PPOCR5=1:
 * the old PP-OCRv5 mobile from build/ppocr (training/fetch_test_models.py) with models/ppocr5_dict.txt. [useV6] uses PP-OCRv6 small or tiny (Apache-2.0, ONNX) from models/ppocr6/<size> (kept in the
 * repo because the PC box has no internet; not packaged into the APK), else downloads it into build/ppocr6-<size>;
 * both checked by SHA-256. Dictionaries are in models/ppocr6 (from the models' inference.yml).
 */
object PpocrModels {
    @JvmStatic var dir = File("../build/ppocr")
    @JvmStatic var dict: File = File("../models/ppocr5_dict.txt")

    fun det(): File = File(dir, "det_static.onnx").takeIf { it.exists() } ?: File(dir, "det.onnx")
    fun detDynamic(): File = File(dir, "det.onnx")
    fun rec(): File = File(dir, "rec.onnx")

    private val V6 = mapOf(
        "small" to mapOf("rec" to "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
            "det" to "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e"),
        "tiny" to mapOf("rec" to "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
            "det" to "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8"),
    )

    /** The old PP-OCRv5 mobile reader (shipped until Dec 13). */
    fun useV5() { dir = File("../build/ppocr"); dict = File("../models/ppocr5_dict.txt") }

    init { if (System.getenv("LR_PPOCR5") == null) useV6(System.getenv("LR_PPOCR6") ?: "tiny") }   // LR_PPOCR6=small|tiny

    fun useV6(size: String) {
        val inRepo = File("../models/ppocr6/$size")
        val d = if (V6.getValue(size).all { (p, w) -> File(inRepo, "$p.onnx").let { it.exists() && sha(it) == w } }) inRepo
            else File("../build/ppocr6-$size").apply { mkdirs() }
        for ((part, want) in V6.getValue(size)) {
            val f = File(d, "$part.onnx")
            if (!f.exists() || sha(f) != want) {
                URI("https://huggingface.co/PaddlePaddle/PP-OCRv6_${size}_${part}_onnx/resolve/main/inference.onnx").toURL()
                    .openStream().use { i -> f.outputStream().use { i.copyTo(it) } }
                check(sha(f) == want) { "PP-OCRv6 $size $part: downloaded file differs from the tested one" }
            }
        }
        dir = d; dict = File("../models/ppocr6/${size}_dict.txt")
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
}
