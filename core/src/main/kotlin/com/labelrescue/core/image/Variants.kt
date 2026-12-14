package com.labelrescue.core.image

import kotlin.math.abs
import kotlin.math.max

/** One preprocessed version of (part of) a frame. [toFrame] maps its pixels back to the frame. */
class Variant(val name: String, val image: GrayImage, val toFrame: Affine)

/**
 * Preprocessing variants. Every decoder runs on every variant: different damage is readable
 * under different processing (contrast for faded print, threshold for smudges, sharpening for
 * blur, rotation for skew, upscaling for small print).
 */
object Variants {

    data class Options(
        val maxSide: Int = 2000,
        /** Upscale when the region's longest side is below this. */
        val upscaleBelow: Int = 1400,
        val rotations: List<Double> = listOf(-3.0, 3.0),
        val includeThreshold: Boolean = true,
        /** Optional learned restoration (denoise/deblur), added as its own variant. */
        val restore: ((GrayImage) -> GrayImage)? = null,
        /**
         * Build only these variants (null = all). The ones built are pixel-identical to the same
         * names from a full build; callers that used to build everything and filter by name pass
         * their filter here instead (audit A12). LR_NO_LAZY_VARIANTS=1 builds everything again.
         */
        val only: Set<String>? = null,
    )

    /** Audit A12 switch: on unless LR_NO_LAZY_VARIANTS=1. */
    @JvmField var LAZY: Boolean = System.getenv("LR_NO_LAZY_VARIANTS") != "1"

    /** Builds only the variants [only] allows, then filters, so the result equals make(...).filter { it.name in only }. */
    fun make(frame: GrayImage, region: IntRect?, opt: Options, only: Set<String>): List<Variant> =
        make(frame, region, opt.copy(only = only)).filter { it.name in only }

    fun make(frame: GrayImage, region: IntRect? = null, opt: Options = Options()): List<Variant> {
        var base = frame
        var toFrame = Affine.IDENTITY
        if (region != null) {
            val r = region.intersect(IntRect(0, 0, frame.width, frame.height))
            if (!r.isEmpty && (r.width < frame.width || r.height < frame.height)) {
                base = frame.crop(r)
                toFrame = Affine.translate(r.left.toDouble(), r.top.toDouble())
            }
        }
        val longest = max(base.width, base.height)
        if (longest > opt.maxSide) {
            val f = opt.maxSide.toDouble() / longest
            base = base.scaledBy(f)
            toFrame = Affine.scale(1 / f).then(toFrame)
        }
        val only = if (LAZY) opt.only else null
        fun want(name: String) = only == null || name in only
        val out = ArrayList<Variant>()
        if (want("gray")) out += Variant("gray", base, toFrame)
        val needThreshold = opt.includeThreshold && want("threshold")
        val clahe = if (want("clahe") || needThreshold) Filters.clahe(Filters.normalize(base)) else null
        if (clahe != null && want("clahe")) out += Variant("clahe", clahe, toFrame)
        if (want("sharpen")) out += Variant("sharpen", Filters.sharpen(base), toFrame)
        if (needThreshold) out += Variant("threshold", Filters.adaptiveThreshold(clahe!!), toFrame)
        if (want("restored")) opt.restore?.let { r -> out += Variant("restored", r(base), toFrame) }
        if (longest < opt.upscaleBelow) {
            val f = if (longest < opt.upscaleBelow / 2) 3.0 else 2.0
            val name = "upscale${f.toInt()}x"
            if (want(name)) out += Variant(name, Filters.sharpen(base.scaledBy(f), 1.0, 0.8), Affine.scale(1 / f).then(toFrame))
        }
        val skew = if (want("deskew")) Filters.estimateSkew(base) else 0.0
        if (abs(skew) >= 0.6) {
            // The sign convention of the estimate vs. rotation is checked by trying both and keeping
            // the one that ends up straighter.
            val a = base.rotated(skew); val b = base.rotated(-skew)
            val best = if (abs(Filters.estimateSkew(a.first)) <= abs(Filters.estimateSkew(b.first))) a else b
            out += Variant("deskew", best.first, best.second.then(toFrame))
        }
        for (deg in opt.rotations) {
            val name = "rot${if (deg > 0) "+" else ""}${deg.toInt()}"
            if (!want(name)) continue
            val (img, back) = base.rotated(deg)
            out += Variant(name, img, back.then(toFrame))
        }
        return out
    }
}
