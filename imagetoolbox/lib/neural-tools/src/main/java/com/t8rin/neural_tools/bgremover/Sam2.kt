package com.t8rin.neural_tools.bgremover

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import com.t8rin.neural_tools.ModelFiles
import com.t8rin.neural_tools.NeuralTool
import com.t8rin.neural_tools.runWithOptions
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Viper Vision's Smart select: Meta's SAM 2.1 (Hiera-tiny), the newest Segment Anything, small
 * enough for phones. Prompts are points and a box, as with [MobileSAM]. Models are the
 * image-mode ONNX export from cstr/sam2.1-hiera-tiny-ONNX (Apache-2.0).
 */
object Sam2 : NeuralTool() {
    private val models = ModelFiles(
        "sam2",
        ModelFiles.Model(
            name = "encoder.onnx",
            size = 109_473_919L,
            sha256 = "4fda6e68561e27808cedffa8689749a622bba5f11ba66f4ca4e3a8a9f6360db5"
        ),
        ModelFiles.Model(
            name = "decoder.onnx",
            size = 20_655_795L,
            sha256 = "0ae944e08e55814c19afa4d143ef07b1a3dbad2decd77c15ec3ab220b9f57247"
        ),
        urlTemplate = "https://huggingface.co/cstr/sam2.1-hiera-tiny-ONNX/resolve/main/*?download=true"
    )

    /**
     * Viper Vision: the stronger SAM 2.1 models, optional stand-ins for Hiera-tiny (the
     * transformers.js exports from onnx-community, kept in the app's own model release).
     * Their files are laid out differently from the tiny export's (see [Session]).
     */
    enum class Variant(val title: String, internal val files: ModelFiles?, val size: Long) {
        Tiny("SAM 2.1 tiny (quick)", null, 109_473_919L + 20_655_795L),
        Small(
            "SAM 2.1 small (better)",
            ModelFiles(
                "sam2_small",
                ModelFiles.Model("vision_encoder.onnx", 467_440L, "aacf1f7137bb6fffcf6bf166abcfabe28f57a76059254f3fb611c4a64a208119"),
                ModelFiles.Model("vision_encoder.onnx_data", 162_476_288L, "260fd1f0a34e72a3dc79a739e563b4facc0ba75504818b433a1f808e66637456"),
                ModelFiles.Model("prompt_encoder_mask_decoder.onnx", 213_114L, "079c59b261f723ff5c6a125e69b0170a957b21c58738c28d2b0394ecd0587d7f"),
                ModelFiles.Model("prompt_encoder_mask_decoder.onnx_data", 20_958_208L, "f9e59a584ab8ced21fa812c211bc01084204db1c9e92a5ef4fb3a49972b4e864"),
                urlTemplate = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/vipervision-ai-models/sam2_small__*"
            ),
            467_440L + 162_476_288L + 213_114L + 20_958_208L
        ),
        BasePlus(
            "SAM 2.1 base+ (best)",
            ModelFiles(
                "sam2_base_plus",
                ModelFiles.Model("vision_encoder.onnx", 702_836L, "6fd992cf796e6ad5a29f3b92a127f2ce33f7f320d63c8b3f02bf3775f5f692f4"),
                ModelFiles.Model("vision_encoder.onnx_data", 305_746_496L, "f8a5f1b14d02eb7ed3b3576ad6774b8ebcfef6cc20674d5f316d6144c60a08a5"),
                ModelFiles.Model("prompt_encoder_mask_decoder.onnx", 213_114L, "f39eeec20243ed1c8f2cd013812e77813d937ddbc800fa4bc703761adc7e63cd"),
                ModelFiles.Model("prompt_encoder_mask_decoder.onnx_data", 20_958_208L, "445cd3f72a218815db10e336f4f1c46a6eb2713a0160a85af5365134607f32a7"),
                urlTemplate = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/vipervision-ai-models/sam2_base_plus__*"
            ),
            702_836L + 305_746_496L + 213_114L + 20_958_208L
        );

        fun isDownloaded() = files?.isDownloaded() ?: Sam2.isDownloaded()
        fun specs() = files?.specs() ?: Sam2.files()
        suspend fun download(onProgress: suspend (Float) -> Unit) = files?.download(onProgress) ?: Sam2.download(onProgress)
        fun delete() = files?.delete() ?: Sam2.deleteModels()
    }

    /** Download size of both files. */
    const val SIZE = 109_473_919L + 20_655_795L

    private val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val std = floatArrayOf(0.229f, 0.224f, 0.225f)
    /** The side of the grid [Session.outline] answers on. */
    const val GRID = 256

    /**
     * Viper Vision: [outputImage] with everything outside [logits] (a [GRID]×[GRID] grid, above 0:
     * in; see [Session.outline]) made transparent. [crisp]: see [Session.segment].
     */
    fun render(logits: FloatArray, outputImage: Bitmap, crisp: Boolean = false): Bitmap {
        val outputWidth = outputImage.width
        val outputHeight = outputImage.height
        val pixels = IntArray(outputWidth * outputHeight)
        outputImage.getPixels(pixels, 0, outputWidth, 0, 0, outputWidth, outputHeight)
        val last = MASK - 1f
        for (oy in 0 until outputHeight) {
            val v = ((oy + 0.5f) * MASK / outputHeight - 0.5f).coerceIn(0f, last)
            val v0 = floor(v).toInt()
            val v1 = minOf(v0 + 1, MASK - 1)
            val fv = v - v0
            for (ox in 0 until outputWidth) {
                val u = ((ox + 0.5f) * MASK / outputWidth - 0.5f).coerceIn(0f, last)
                val u0 = floor(u).toInt()
                val u1 = minOf(u0 + 1, MASK - 1)
                val fu = u - u0
                val top = logits[v0 * MASK + u0] * (1 - fu) + logits[v0 * MASK + u1] * fu
                val bottom = logits[v1 * MASK + u0] * (1 - fu) + logits[v1 * MASK + u1] * fu
                val logit = top * (1 - fv) + bottom * fv
                val opacity = 1f / (1f + exp(-(if (crisp) logit * CRISP else logit).coerceIn(-20f, 20f)))
                val i = oy * outputWidth + ox
                val alpha = ((pixels[i] ushr 24) * opacity).roundToInt().coerceIn(0, 255)
                pixels[i] = (alpha shl 24) or (pixels[i] and 0xFFFFFF)
            }
        }
        return createBitmap(outputWidth, outputHeight).apply {
            setPixels(pixels, 0, outputWidth, 0, 0, outputWidth, outputHeight)
            setHasAlpha(true)
        }
    }

    private const val SIDE = 1024
    private const val MASK = 256
    /** How much steeper the in-or-out curve is for a crisp result (see Session.segment). */
    private const val CRISP = 6f

    fun isDownloaded() = models.isDownloaded()
    fun files() = models.specs()
    suspend fun download(onProgress: suspend (Float) -> Unit) = models.download(onProgress)
    fun deleteModels() = models.delete()

    fun openSession(image: Bitmap, runOptions: OrtSession.RunOptions? = null, variant: Variant = Variant.Tiny): Session {
        check(variant.isDownloaded()) { "Download the Smart select models first" }
        return Session(image, runOptions, variant)
    }

    /**
     * One photo, ready for prompts. The tiny export and the stronger ones differ only in names
     * and shapes: the stronger ones take "pixel_values", give "image_embeddings.0/1/2", and
     * their decoder wants points as [1, 1, N, 2], an (empty) "input_boxes", and returns three
     * candidate masks of which the best scored is taken.
     */
    class Session internal constructor(
        image: Bitmap,
        runOptions: OrtSession.RunOptions?,
        val variant: Variant = Variant.Tiny
    ) : Closeable {
        private val environment = OrtEnvironment.getEnvironment()
        private val features: Map<String, OnnxTensor>
        private val decoder: OrtSession
        private val strong = variant.files

        init {
            // SAM 2 squashes the photo to 1024×1024 (no padding); coordinates are scaled the same way.
            val resized = image.scale(SIDE, SIDE)
            val pixels = IntArray(SIDE * SIDE)
            resized.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
            if (resized !== image) resized.recycle()
            val plane = SIDE * SIDE
            val buffer = FloatBuffer.allocate(plane * 3)
            for (i in 0 until plane) {
                val pixel = pixels[i]
                buffer.put(i, ((pixel shr 16 and 255) / 255f - mean[0]) / std[0])
                buffer.put(plane + i, ((pixel shr 8 and 255) / 255f - mean[1]) / std[1])
                buffer.put(2 * plane + i, ((pixel and 255) / 255f - mean[2]) / std[2])
            }
            features = options().use { options ->
                val encoderFile = strong?.file("vision_encoder.onnx") ?: models.file("encoder.onnx")
                val names = if (strong != null) listOf("image_embeddings.0", "image_embeddings.1", "image_embeddings.2")
                else listOf("image_embed", "high_res_0", "high_res_1")
                environment.createSession(encoderFile.absolutePath, options).use { encoder ->
                    OnnxTensor.createTensor(environment, buffer, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())).use { input ->
                        encoder.runWithOptions(mapOf((if (strong != null) "pixel_values" else "image") to input), runOptions).use { result ->
                            names.associateWith { name ->
                                val tensor = result.get(name).get() as OnnxTensor
                                val values = tensor.floatBuffer
                                val copy = FloatArray(values.remaining()).also(values::get)
                                OnnxTensor.createTensor(environment, FloatBuffer.wrap(copy), tensor.info.shape)
                            }
                        }
                    }
                }
            }
            decoder = runCatching {
                options().use {
                    environment.createSession(
                        (strong?.file("prompt_encoder_mask_decoder.onnx") ?: models.file("decoder.onnx")).absolutePath, it
                    )
                }
            }.onFailure {
                features.values.forEach(OnnxTensor::close)
            }.getOrThrow()
        }

        /** [outputImage] with everything outside the object made transparent. */
        fun segment(
            points: List<MobileSAM.Point>,
            runOptions: OrtSession.RunOptions? = null,
            box: RectF? = null,
            outputImage: Bitmap,
            /**
             * Viper Vision: a clean in-or-out result with only a thin soft edge. Without it, the
             * places the model is unsure about come out partly see-through, as a faint grid-like
             * haze over things near the selection (it works on a coarse 256 px grid).
             */
            crisp: Boolean = false
        ): Bitmap = render(outline(points, runOptions, box), outputImage, crisp)

        /**
         * Viper Vision: how sure the model is that each cell of its [GRID]×[GRID] grid over the
         * photo belongs to the object (above 0: in), for the best-scored outline. For combining
         * several selections before anything is drawn; [render] turns it into a cut-out.
         */
        fun outline(
            points: List<MobileSAM.Point>,
            runOptions: OrtSession.RunOptions? = null,
            box: RectF? = null
        ): FloatArray {
            require(points.any { it.positive } || box != null) { "Select a foreground point first" }
            val count = points.size + if (box != null) 2 else 0
            val coords = FloatArray(count * 2)
            val labels = LongArray(count)
            // The box's corners go first (labels 2 and 3), then the taps (1 object, 0 not).
            var index = 0
            if (box != null) {
                coords[0] = box.left.coerceIn(0f, 1f) * SIDE
                coords[1] = box.top.coerceIn(0f, 1f) * SIDE
                coords[2] = box.right.coerceIn(0f, 1f) * SIDE
                coords[3] = box.bottom.coerceIn(0f, 1f) * SIDE
                labels[0] = 2
                labels[1] = 3
                index = 2
            }
            points.forEach { point ->
                coords[index * 2] = point.x.coerceIn(0f, 1f) * SIDE
                coords[index * 2 + 1] = point.y.coerceIn(0f, 1f) * SIDE
                labels[index] = if (point.positive) 1 else 0
                index++
            }
            val tensors = mutableMapOf<String, OnnxTensor>()
            try {
                if (strong != null) {
                    tensors["input_points"] = OnnxTensor.createTensor(
                        environment, FloatBuffer.wrap(coords), longArrayOf(1, 1, count.toLong(), 2)
                    )
                    tensors["input_labels"] = OnnxTensor.createTensor(
                        environment, LongBuffer.wrap(labels), longArrayOf(1, 1, count.toLong())
                    )
                    // The box goes in as two corner points above, so no boxes here.
                    tensors["input_boxes"] = OnnxTensor.createTensor(
                        environment, java.nio.ByteBuffer.allocateDirect(0).asFloatBuffer(), longArrayOf(1, 0, 4)
                    )
                } else {
                    tensors["point_coords"] = OnnxTensor.createTensor(
                        environment, FloatBuffer.wrap(coords), longArrayOf(1, count.toLong(), 2)
                    )
                    tensors["point_labels"] = OnnxTensor.createTensor(
                        environment, LongBuffer.wrap(labels), longArrayOf(1, count.toLong())
                    )
                }
                val inputs = tensors + features
                return decoder.runWithOptions(inputs, runOptions).use { output ->
                    // Tiny gives four outlines: 0, then 1–3 (part, object, whole). The stronger
                    // models give three. Always the best scored of the three. (Tiny's outline 0
                    // used to be taken for anything but a single tap; on 56 photos with known
                    // outlines it matched 0.76 for a painted object, the best scored one 0.89.)
                    val scores = (output.get(if (strong != null) "iou_scores" else "iou").get() as OnnxTensor).floatBuffer
                    val best = if (strong != null) (0..2).maxBy { scores.get(it) } else (1..3).maxBy { scores.get(it) }
                    val masks = (output.get(if (strong != null) "pred_masks" else "mask_logits").get() as OnnxTensor).floatBuffer
                    val logits = FloatArray(MASK * MASK)
                    masks.position(best * MASK * MASK)
                    masks.get(logits)
                    logits
                }
            } finally {
                tensors.values.forEach(OnnxTensor::close)
            }
        }

        override fun close() {
            try {
                decoder.close()
            } finally {
                features.values.forEach(OnnxTensor::close)
            }
        }

        private fun options() = OrtSession.SessionOptions().apply {
            addConfigEntry("mlas.disable_kleidiai", "1")
            setIntraOpNumThreads(com.t8rin.neural_tools.FastCores.threads)
        }
    }
}
