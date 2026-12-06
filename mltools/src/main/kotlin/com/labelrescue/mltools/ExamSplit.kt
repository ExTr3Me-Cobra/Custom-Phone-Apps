package com.labelrescue.mltools

import java.util.zip.CRC32

/**
 * The held-out photo exam (owner, Dec 6): about 28% of packages by a fixed rule on the tracking
 * number (training/exam_split.py is its twin). Full-scan tests on the owner's photos score exam
 * packages with the digit model trained without them (models/digit_classifier_exam.lrw).
 * PHOTO_SET=exam (default) | train | all.
 */
object ExamSplit {
    const val SHARE = 28

    fun isExam(tracking: String): Boolean {
        val t = tracking.uppercase().filter { it.isLetterOrDigit() }
        if (t.isEmpty()) return false
        val c = CRC32(); c.update(("exam:$t").toByteArray(Charsets.US_ASCII))
        return c.value % 100 < SHARE
    }

    val set: String get() = System.getenv("PHOTO_SET") ?: "exam"

    fun keep(tracking: String) = when (set) { "all" -> true; "train" -> !isExam(tracking); else -> isExam(tracking) }

    /** The digit model for scoring the chosen photos: the exam model when scoring exam photos. */
    fun digitModelFile(models: java.io.File): java.io.File {
        val exam = java.io.File(models, "digit_classifier_exam.lrw")
        return if (set == "exam" && exam.exists()) exam else java.io.File(models, "digit_classifier.lrw")
    }
}
