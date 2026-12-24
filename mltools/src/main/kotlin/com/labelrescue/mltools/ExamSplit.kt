package com.labelrescue.mltools

import java.util.zip.CRC32

/**
 * The held-out photo exam (owner, Dec 6): about 28% of packages by a fixed rule on the tracking
 * number (training/exam_split.py is its twin). Full-scan tests on the owner's photos score exam
 * packages with the digit model trained without them (models/digit_classifier_exam.lrw).
 * PHOTO_SET=exam (default) | train | all | final.
 */
object ExamSplit {
    const val SHARE = 28

    /**
     * Final exam packages (training/final_exam.txt, written by tools/final_exam.py; twin of training/exam_split.py): held out
     * like exam packages and kept out of the everyday Report Card; PHOTO_SET=final scans them (milestone report only).
     */
    val FINAL: Set<String> by lazy {
        listOf("../training/final_exam.txt", "training/final_exam.txt").map { java.io.File(it) }.firstOrNull { it.exists() }
            ?.readLines()?.map { l -> l.substringBefore("#").uppercase().filter { it.isLetterOrDigit() } }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
    }

    /**
     * Labels of the damaged exam (training/real_damaged_test/labels.csv, column tracking): test material. The Digit Locator's
     * real strips leave them out too (Dec 24: 5 of them had taught it while tools/cropper_cases.py counted them as unseen).
     */
    val DAMAGED_EXAM: Set<String> by lazy {
        listOf("../training/real_damaged_test/labels.csv", "training/real_damaged_test/labels.csv").map { java.io.File(it) }.firstOrNull { it.exists() }
            ?.readLines()?.let { ls -> val c = ls.first().split(",").indexOf("tracking"); if (c < 0) emptySet() else ls.drop(1).mapNotNull { it.split(",").getOrNull(c)?.uppercase()?.filter { ch -> ch.isLetterOrDigit() } }.filter { it.isNotEmpty() }.toSet() }.orEmpty()
    }

    fun isDamagedExam(tracking: String) = tracking.uppercase().filter { it.isLetterOrDigit() } in DAMAGED_EXAM

    fun isFinal(tracking: String) = tracking.uppercase().filter { it.isLetterOrDigit() } in FINAL

    /** Held out from everything that learns: everyday exam packages and final-exam packages. */
    fun isExam(tracking: String): Boolean {
        val t = tracking.uppercase().filter { it.isLetterOrDigit() }
        if (t.isEmpty()) return false
        if (t in FINAL) return true
        val c = CRC32(); c.update(("exam:$t").toByteArray(Charsets.US_ASCII))
        return c.value % 100 < SHARE
    }

    /** A test that must run on one set whatever the job says (PC jobs pass no PHOTO_SET) sets this. */
    @JvmStatic var forced: String? = null
    val set: String get() = forced ?: System.getenv("PHOTO_SET") ?: "exam"

    /** An everyday exam package: held out, and not a final-exam package (fair-test audit, Dec 23: every everyday score uses this). */
    fun isEveryday(tracking: String) = isExam(tracking) && !isFinal(tracking)

    fun keep(tracking: String) = when (set) {
        "all" -> true; "train" -> !isExam(tracking); "final" -> isFinal(tracking)
        else -> isExam(tracking) && !isFinal(tracking)      // the everyday exam never holds a final-exam package
    }

    /** The digit model for scoring the chosen photos: the exam model when scoring exam photos. */
    fun digitModelFile(models: java.io.File): java.io.File {
        val exam = java.io.File(models, "digit_classifier_exam.lrw")
        return if ((set == "exam" || set == "final") && exam.exists()) exam else java.io.File(models, "digit_classifier.lrw")
    }

    /** [digitModelFile] plus the Digit Reader Team's other members (digit_classifier_b / _c.lrw) when they are there. */
    fun digitModelFiles(models: java.io.File): List<java.io.File> =
        listOf(digitModelFile(models)) + com.labelrescue.core.ml.Models.DIGIT_TEAM.map { java.io.File(models, "$it.lrw") }.filter { it.exists() }
}
