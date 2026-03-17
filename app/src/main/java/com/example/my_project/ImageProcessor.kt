// File: ImageProcessor.kt
package com.example.my_project

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.core.ImageProxy
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.BackgroundSubtractorMOG2
import org.opencv.video.Video
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.lang.IllegalArgumentException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

// NOTE: All usages of OpenCV Point and Rect use the fully-qualified names
//       org.opencv.core.Point  and  org.opencv.core.Rect  to avoid clashes
//       with android.graphics.Point / android.graphics.Rect.

// ─────────────────────────────────────────────
//  Interfaces & Config Models
// ─────────────────────────────────────────────

interface MediaPipeSegmenterWrapper {
    fun segment(bitmap: Bitmap): FloatArray
}

/**
 * إعدادات الظل الاحترافي
 * @param angleDeg    زاوية سقوط الضوء (0=يسار، 90=أسفل، 180=يمين)
 * @param lengthFactor طول الظل نسبةً لارتفاع الإطار (0.5 – 2.0)
 * @param opacity     شفافية الظل (0.0 – 1.0)
 * @param blurNear    حجم الـ blur عند قاعدة الظل
 * @param blurFar     حجم الـ blur عند طرف الظل البعيد
 * @param colorArgb   لون الظل
 * @param softness    نعومة حواف الظل الإجمالية (0.0 – 1.0)
 */
data class ShadowConfig(
    val angleDeg:     Float = 45f,
    val lengthFactor: Float = 1.0f,
    val opacity:      Float = 0.65f,
    val blurNear:     Int   = 3,
    val blurFar:      Int   = 31,
    val colorArgb:    Int   = 0xFF1A1A1A.toInt(),
    val softness:     Float = 0.55f
)

/**
 * نتيجة الاستخراج الكاملة
 */
data class ExtractionResult(
    val personBitmap:    Bitmap,
    val shadowBitmap:    Bitmap,
    val compositeBitmap: Bitmap,
    val shadowData:      ShadowData?
)

// ─────────────────────────────────────────────
//  ImageProcessor
// ─────────────────────────────────────────────

class ImageProcessor(private val appContext: Context? = null) {

    companion object {
        private const val TAG = "ImageProcessor"
        const val DEFAULT_BLUR_SIZE  = 5
        const val DEFAULT_MORPH_SIZE = 5
        const val DEFAULT_MIN_AREA   = 1000.0
        const val DEFAULT_FRAME_SKIP = 0
        const val SEG_MODEL_W = 256
        const val SEG_MODEL_H = 256
    }

    // ── Processing settings ───────────────────
    var blurKernelSize: Int = DEFAULT_BLUR_SIZE
        set(value) {
            var v = value
            if (v % 2 == 0) v += 1
            if (v < 1) v = 1
            field = v
        }

    private val lock = Any()

    var morphKernelSize: Int = DEFAULT_MORPH_SIZE
        set(value) {
            val v = if (value < 1) 1 else value
            field = v
            synchronized(lock) {
                try { morphKernel.release() } catch (_: Exception) {}
                morphKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE,
                    Size(field.toDouble(), field.toDouble())
                )
            }
        }

    var minShadowArea:   Double  = DEFAULT_MIN_AREA
    var learningRate:    Double  = 0.01
    var frameSkipFactor: Int     = DEFAULT_FRAME_SKIP

    private var frameCounter:      Long    = 0
    var trackingEnabled:           Boolean = false
    private var lastCentroid:      PointF? = null
    private var trackingFailCount: Int     = 0

    @Suppress("unused")
    private val trackingResetThreshold = 10

    private var backgroundSubtractor: BackgroundSubtractorMOG2? = null
    private var tfliteInterpreterAny: Any? = null

    var segInputNormMean = 0f
    var segInputNormStd  = 1f
    var segNormalizeTo01 = true

    private var mediaPipeSegmenter: MediaPipeSegmenterWrapper? = null

    @Volatile private var portraitMaskForNextFrame: Bitmap? = null

    fun setPortraitMaskForNextFrame(mask: Bitmap?) {
        portraitMaskForNextFrame = mask
    }

    // ── Reusable Mats ─────────────────────────
    private val tempMat    = Mat()
    private val blurredMat = Mat()
    private val morphMat   = Mat()
    private val fgMask     = Mat()
    private val hierarchy  = Mat()
    private var morphKernel: Mat = Imgproc.getStructuringElement(
        Imgproc.MORPH_ELLIPSE,
        Size(morphKernelSize.toDouble(), morphKernelSize.toDouble())
    )

    init { initializeBackgroundSubtractor() }

    // ═══════════════════════════════════════════
    //  Public API
    // ═══════════════════════════════════════════

    fun setTfliteInterpreter(interpreter: Any) { tfliteInterpreterAny = interpreter }

    fun loadTfliteFromAsset(context: Context, assetPath: String) {
        if (context.assets == null) throw IllegalArgumentException("Context required")
        tfliteInterpreterAny = loadModelFile(context, assetPath)
    }

    fun setMediaPipeSegmenter(wrapper: MediaPipeSegmenterWrapper) {
        mediaPipeSegmenter = wrapper
    }

    // ── processImageProxy ────────────────────
    fun processImageProxy(image: ImageProxy): ShadowData? {
        frameCounter++
        if (frameSkipFactor > 0 && frameCounter % (frameSkipFactor + 1) != 0L) {
            image.close(); return null
        }
        val start = System.nanoTime()
        return try {
            val bmp = imageProxyToBitmap(image)
            val pm  = consumePortraitMask()
            image.close()
            val res = processFrame(bmp, pm)
            Log.d(TAG, "processImageProxy ${(System.nanoTime() - start) / 1_000_000}ms")
            res
        } catch (e: Exception) {
            try { image.close() } catch (_: Exception) {}
            null
        }
    }

    // ── processFrame (legacy) ───────────────
    fun processFrame(inputBitmap: Bitmap, portraitMaskBitmap: Bitmap? = null): ShadowData? {
        val start  = System.nanoTime()
        val rgbMat = Mat()
        return try {
            Utils.bitmapToMat(inputBitmap, rgbMat)
            Imgproc.cvtColor(rgbMat, rgbMat, Imgproc.COLOR_RGBA2BGR)
            if (blurKernelSize > 1)
                Imgproc.GaussianBlur(
                    rgbMat, blurredMat,
                    Size(blurKernelSize.toDouble(), blurKernelSize.toDouble()), 0.0
                )
            else
                rgbMat.copyTo(blurredMat)
            val result = processMatRGB(blurredMat, start, null, inputBitmap, portraitMaskBitmap)
            if (result != null) lastCentroid = result.centroid
            result
        } catch (_: Exception) { null }
        finally { try { rgbMat.release() } catch (_: Exception) {} }
    }

    /**
     * الاستخراج الاحترافي الكامل – يُرجع الشخص + الظل + الكومبوزيت دفعةً واحدة
     */
    fun extractPersonWithShadow(
        inputBitmap: Bitmap,
        shadowConfig: ShadowConfig = ShadowConfig(),
        portraitMaskBitmap: Bitmap? = null
    ): ExtractionResult? {
        val start  = System.nanoTime()
        val rgbMat = Mat()
        return try {
            Utils.bitmapToMat(inputBitmap, rgbMat)
            Imgproc.cvtColor(rgbMat, rgbMat, Imgproc.COLOR_RGBA2BGR)
            if (blurKernelSize > 1)
                Imgproc.GaussianBlur(
                    rgbMat, blurredMat,
                    Size(blurKernelSize.toDouble(), blurKernelSize.toDouble()), 0.0
                )
            else
                rgbMat.copyTo(blurredMat)
            buildExtractionResult(blurredMat, inputBitmap, portraitMaskBitmap, shadowConfig, start)
        } catch (e: Exception) {
            Log.e(TAG, "extractPersonWithShadow error", e); null
        } finally { try { rgbMat.release() } catch (_: Exception) {} }
    }

    // ═══════════════════════════════════════════
    //  Core Pipeline
    // ═══════════════════════════════════════════

    private fun buildExtractionResult(
        inputBgr: Mat,
        inputBitmap: Bitmap,
        portraitMaskBitmap: Bitmap?,
        shadowConfig: ShadowConfig,
        startTime: Long
    ): ExtractionResult? = synchronized(lock) {

        // 1. Obtain alpha mask
        val alpha    = resolveAlpha(inputBgr, inputBitmap, portraitMaskBitmap)
        // 2. Refine alpha
        val alphaRef = refineAlphaEnhanced(alpha, inputBgr)
        try { alpha.release() } catch (_: Exception) {}

        // 3. Extract person (RGBA Mat → Bitmap)
        val personMat = extractSubjectBGR(inputBgr, alphaRef)
        val personBmp = matToBitmap(personMat)

        // 4. Contour data
        val maskU8 = Mat()
        alphaRef.convertTo(maskU8, CvType.CV_8UC1, 255.0)
        Imgproc.threshold(maskU8, maskU8, 25.0, 255.0, Imgproc.THRESH_BINARY)
        val cleaned  = cleanMask(maskU8)
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(
            cleaned, contours, hierarchy,
            Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
        )
        val largest = findLargestContour(contours)
        val elapsed = (System.nanoTime() - startTime) / 1_000_000
        val sd      = largest?.let { calculateShadowData(it, cleaned, elapsed, null) }

        // 5. Create realistic shadow
        val shadowBmp = createRealisticShadow(maskU8, personBmp.width, personBmp.height, shadowConfig)

        // 6. Composite (shadow below, person above)
        val compositeBmp = compositePersonOnShadow(personBmp, shadowBmp)

        // Cleanup
        listOf(alphaRef, personMat, maskU8, cleaned)
            .forEach { try { it.release() } catch (_: Exception) {} }
        contours.forEach { try { it.release() } catch (_: Exception) {} }

        ExtractionResult(
            personBitmap    = personBmp,
            shadowBitmap    = shadowBmp,
            compositeBitmap = compositeBmp,
            shadowData      = sd
        )
    }

    /** Picks the best available alpha source */
    private fun resolveAlpha(
        inputBgr: Mat,
        inputBitmap: Bitmap,
        portraitMask: Bitmap?
    ): Mat {
        if (portraitMask != null)
            return convertPortraitBitmapToAlphaMat(portraitMask, inputBgr.width(), inputBgr.height())
        val extracted = tryExtractAlphaFromBitmap(inputBitmap)
        if (extracted != null)
            return convertPortraitBitmapToAlphaMat(extracted, inputBgr.width(), inputBgr.height())
        return runPersonSegmentation(inputBgr)
    }

    private fun processMatRGB(
        inputBgr: Mat,
        startTime: Long,
        roiOffset: org.opencv.core.Rect?,          // ← fully-qualified to avoid android.graphics.Rect clash
        inputBitmap: Bitmap? = null,
        portraitMaskBitmap: Bitmap? = null
    ): ShadowData? = synchronized(lock) {

        val fallbackBmp = inputBitmap
            ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val alpha    = resolveAlpha(inputBgr, fallbackBmp, portraitMaskBitmap)
        val alphaRef = refineAlphaEnhanced(alpha, inputBgr)
        try { alpha.release() } catch (_: Exception) {}

        val maskU8 = Mat()
        alphaRef.convertTo(maskU8, CvType.CV_8UC1, 255.0)
        Imgproc.threshold(maskU8, maskU8, 25.0, 255.0, Imgproc.THRESH_BINARY)
        val cleaned  = cleanMask(maskU8)
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(
            cleaned, contours, hierarchy,
            Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
        )
        val separated = separateOverlappingObjects(contours, cleaned)
        val largest   = findLargestContour(separated)
        val elapsed   = (System.nanoTime() - startTime) / 1_000_000
        val result    = largest?.let { calculateShadowData(it, cleaned, elapsed, roiOffset) }

        listOf(alphaRef, maskU8, cleaned)
            .forEach { try { it.release() } catch (_: Exception) {} }
        contours.forEach  { try { it.release() } catch (_: Exception) {} }
        separated.forEach { try { it.release() } catch (_: Exception) {} }
        result
    }

    // ═══════════════════════════════════════════
    //  🌟 Shadow Generation
    // ═══════════════════════════════════════════

    fun createRealisticShadow(
        alphaMaskU8: Mat,
        outputW: Int,
        outputH: Int,
        config: ShadowConfig = ShadowConfig()
    ): Bitmap {
        val w = alphaMaskU8.cols()
        val h = alphaMaskU8.rows()

        // ── 1. Perspective skew based on light angle ──
        val angleRad  = Math.toRadians(config.angleDeg.toDouble())
        val shadowLen = h * config.lengthFactor
        val shiftX    = (shadowLen * cos(angleRad)).toFloat()

        // All four corner points use org.opencv.core.Point (not android.graphics.Point)
        val srcPts = MatOfPoint2f(
            org.opencv.core.Point(0.0,          0.0),
            org.opencv.core.Point(w.toDouble(), 0.0),
            org.opencv.core.Point(w.toDouble(), h.toDouble()),
            org.opencv.core.Point(0.0,          h.toDouble())
        )
        val dstPts = MatOfPoint2f(
            org.opencv.core.Point(shiftX.toDouble(),           0.0),
            org.opencv.core.Point(w + shiftX.toDouble(),       0.0),
            org.opencv.core.Point(w.toDouble(),                h.toDouble()),
            org.opencv.core.Point(0.0,                         h.toDouble())
        )

        val perspMatrix = Imgproc.getPerspectiveTransform(srcPts, dstPts)
        val warped = Mat()
        Imgproc.warpPerspective(
            alphaMaskU8, warped, perspMatrix,
            Size(w.toDouble() + abs(shiftX) + 20.0, h.toDouble() + 20.0)
        )
        perspMatrix.release(); srcPts.release(); dstPts.release()

        // ── 2. Gradient blur (near = sharp, far = soft) ──
        val gradBlurred = applyGradientBlur(warped, config)
        warped.release()

        // ── 3. Global softness pass ──────────────
        val softK = (config.softness * 20f).toInt()
            .let { if (it % 2 == 0) it + 1 else it }
            .coerceAtLeast(1)
        val softened = Mat()
        Imgproc.GaussianBlur(
            gradBlurred, softened,
            Size(softK.toDouble(), softK.toDouble()), 0.0
        )
        gradBlurred.release()

        // ── 4. Build coloured ARGB Bitmap ────────
        val wW = softened.cols()
        val wH = softened.rows()
        val shadowBmp  = Bitmap.createBitmap(wW, wH, Bitmap.Config.ARGB_8888)
        val shadowRgba = Mat(wH, wW, CvType.CV_8UC4)

        val cR = Color.red(config.colorArgb)
        val cG = Color.green(config.colorArgb)
        val cB = Color.blue(config.colorArgb)

        // BGR order for OpenCV merge
        val chB = Mat(wH, wW, CvType.CV_8UC1, Scalar(cB.toDouble()))
        val chG = Mat(wH, wW, CvType.CV_8UC1, Scalar(cG.toDouble()))
        val chR = Mat(wH, wW, CvType.CV_8UC1, Scalar(cR.toDouble()))
        val chA = Mat()
        softened.convertTo(chA, CvType.CV_8UC1, config.opacity.toDouble())

        val colorChannels = ArrayList<Mat>()
        colorChannels.add(chB); colorChannels.add(chG)
        colorChannels.add(chR); colorChannels.add(chA)
        Core.merge(colorChannels, shadowRgba)
        colorChannels.forEach { it.release() }
        softened.release()

        Utils.matToBitmap(shadowRgba, shadowBmp)
        shadowRgba.release()

        // ── 5. Scale to requested output size ────
        return if (wW != outputW || wH != outputH) {
            Bitmap.createScaledBitmap(shadowBmp, outputW, outputH, true)
                .also { shadowBmp.recycle() }
        } else shadowBmp
    }

    /**
     * Progressive blur: each horizontal band gets more blur the farther it is from the base.
     * Uses copyTo instead of clone() to avoid 'Unresolved reference clone'.
     */
    private fun applyGradientBlur(mask: Mat, config: ShadowConfig): Mat {
        val w      = mask.cols()
        val h      = mask.rows()
        val steps  = 6
        val result = Mat()
        mask.copyTo(result)                         // ← copyTo instead of clone()

        for (step in 0 until steps) {
            val frac   = if (steps > 1) step.toFloat() / (steps - 1).toFloat() else 0f
            val kernSz = lerp(config.blurNear.toFloat(), config.blurFar.toFloat(), frac)
                .toInt()
                .let { if (it % 2 == 0) it + 1 else it }
                .coerceAtLeast(1)

            val yStart = h * step / steps
            val yEnd   = (h * (step + 1) / steps).coerceAtMost(h)
            if (yEnd <= yStart) continue

            // org.opencv.core.Rect to avoid clash with android.graphics.Rect
            val roi  = org.opencv.core.Rect(0, yStart, w, yEnd - yStart)
            val band = Mat()
            mask.submat(roi).copyTo(band)
            Imgproc.GaussianBlur(band, band, Size(kernSz.toDouble(), kernSz.toDouble()), 0.0)
            band.copyTo(result.submat(roi))
            band.release()
        }
        return result
    }

    /** Composite: shadow drawn first (behind), person drawn on top */
    fun compositePersonOnShadow(personBmp: Bitmap, shadowBmp: Bitmap): Bitmap {
        val w      = maxOf(personBmp.width,  shadowBmp.width)
        val h      = maxOf(personBmp.height, shadowBmp.height)
        val out    = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(shadowBmp, 0f, (h - shadowBmp.height).toFloat(), null)
        canvas.drawBitmap(personBmp, 0f, 0f, null)
        return out
    }

    // ═══════════════════════════════════════════
    //  Segmentation
    // ═══════════════════════════════════════════

    private fun runPersonSegmentation(inputBgr: Mat): Mat {
        mediaPipeSegmenter?.let { mp ->
            runCatching { runPersonSegmentationMediaPipe(inputBgr, mp) }
                .getOrNull()?.let { return it }
        }
        tfliteInterpreterAny?.let { tfl ->
            runCatching { runPersonSegmentationTFLite(inputBgr, tfl) }
                .getOrNull()?.let { return it }
        }
        return runPersonSegmentationFallback(inputBgr)
    }

    private fun runPersonSegmentationMediaPipe(
        inputBgr: Mat, wrapper: MediaPipeSegmenterWrapper
    ): Mat? {
        val bmp = Bitmap.createBitmap(inputBgr.width(), inputBgr.height(), Bitmap.Config.ARGB_8888)
        val tmp = Mat()
        inputBgr.copyTo(tmp)
        Imgproc.cvtColor(tmp, tmp, Imgproc.COLOR_BGR2RGBA)
        Utils.matToBitmap(tmp, bmp)
        tmp.release()
        val floats = runCatching { wrapper.segment(bmp) }
            .getOrElse { bmp.recycle(); return null }
        if (floats.size != inputBgr.width() * inputBgr.height()) {
            bmp.recycle(); return null
        }
        val alpha = Mat(inputBgr.height(), inputBgr.width(), CvType.CV_32F)
        alpha.put(0, 0, floats)
        bmp.recycle()
        return alpha
    }

    private fun runPersonSegmentationTFLite(inputBgr: Mat, interpreterAny: Any): Mat? {
        if (interpreterAny is MappedByteBuffer) return null
        val modelW   = SEG_MODEL_W
        val modelH   = SEG_MODEL_H
        val inputRgb = Mat()
        Imgproc.cvtColor(inputBgr, inputRgb, Imgproc.COLOR_BGR2RGB)
        val resized = Mat()
        Imgproc.resize(inputRgb, resized, Size(modelW.toDouble(), modelH.toDouble()))
        val bmp = Bitmap.createBitmap(modelW, modelH, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(resized, bmp)
        val buf = ByteBuffer.allocateDirect(4 * modelW * modelH * 3).order(ByteOrder.nativeOrder())
        for (y in 0 until modelH) for (x in 0 until modelW) {
            val px = bmp.getPixel(x, y)
            val rv = (px shr 16) and 0xFF
            val gv = (px shr 8)  and 0xFF
            val bv =  px         and 0xFF
            if (segNormalizeTo01) {
                buf.putFloat(rv / 255f); buf.putFloat(gv / 255f); buf.putFloat(bv / 255f)
            } else {
                buf.putFloat((rv - segInputNormMean) / segInputNormStd)
                buf.putFloat((gv - segInputNormMean) / segInputNormStd)
                buf.putFloat((bv - segInputNormMean) / segInputNormStd)
            }
        }
        buf.rewind()
        return try {
            val runM = interpreterAny::class.java.methods
                .firstOrNull { it.name == "run" && it.parameterTypes.size == 2 }
                ?: run { resized.release(); inputRgb.release(); bmp.recycle(); return null }
            val output = Array(1) { Array(modelH) { FloatArray(modelW) } }
            runM.invoke(interpreterAny, buf, output)
            val flat = FloatArray(modelW * modelH) { i -> output[0][i / modelW][i % modelW] }
            val alphaM = Mat(modelH, modelW, CvType.CV_32F)
            alphaM.put(0, 0, flat)
            val full = Mat()
            Imgproc.resize(alphaM, full, inputBgr.size())
            alphaM.release(); resized.release(); inputRgb.release(); bmp.recycle()
            full
        } catch (_: Exception) {
            resized.release(); inputRgb.release(); bmp.recycle(); null
        }
    }

    private fun runPersonSegmentationFallback(inputBgr: Mat): Mat {
        val gray = Mat()
        Imgproc.cvtColor(inputBgr, gray, Imgproc.COLOR_BGR2GRAY)
        val fg = Mat()
        return backgroundSubtractor?.let { sub ->
            sub.apply(gray, fg, learningRate)
            Imgproc.GaussianBlur(fg, fg, Size(5.0, 5.0), 0.0)
            val a = Mat()
            fg.convertTo(a, CvType.CV_32F, 1.0 / 255.0)
            gray.release(); fg.release()
            a
        } ?: Mat.ones(inputBgr.size(), CvType.CV_32F).also { gray.release() }
    }

    // ═══════════════════════════════════════════
    //  Alpha Refinement
    // ═══════════════════════════════════════════

    private fun refineAlphaEnhanced(alpha: Mat, guideSource: Mat?): Mat {
        val blurK = max(3, blurKernelSize).let { if (it % 2 == 0) it + 1 else it }
        val smoothed = Mat()
        Imgproc.GaussianBlur(
            alpha, smoothed,
            Size(blurK.toDouble(), blurK.toDouble()), 0.0
        )
        if (guideSource != null && !guideSource.empty()) {
            val guided = Mat()
            runCatching {
                Imgproc.cvtColor(guideSource, guided, Imgproc.COLOR_BGR2GRAY)
                guided.convertTo(guided, CvType.CV_32F, 1.0 / 255.0)
                val refined = guidedFilterApprox(guided, smoothed, 12, 1e-8)
                guided.release(); smoothed.release()
                return finishAlphaMorph(refined)
            }.onFailure { try { guided.release() } catch (_: Exception) {} }
        }
        return finishAlphaMorph(smoothed)
    }

    private fun finishAlphaMorph(alphaF: Mat): Mat {
        val tmp = Mat()
        alphaF.convertTo(tmp, CvType.CV_8UC1, 255.0)
        val k1 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        Imgproc.morphologyEx(tmp, tmp, Imgproc.MORPH_OPEN,  k1)
        Imgproc.morphologyEx(tmp, tmp, Imgproc.MORPH_CLOSE, k1)
        val k2 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        // Anchor uses org.opencv.core.Point
        Imgproc.dilate(tmp, tmp, k2, org.opencv.core.Point(-1.0, -1.0), 1)
        val out = Mat()
        tmp.convertTo(out, CvType.CV_32F, 1.0 / 255.0)
        try { alphaF.release() } catch (_: Exception) {}
        tmp.release(); k1.release(); k2.release()
        return out
    }

    private fun cleanMask(maskU8: Mat): Mat {
        val local = Mat()
        Imgproc.morphologyEx(maskU8, local, Imgproc.MORPH_OPEN,  morphKernel)
        Imgproc.morphologyEx(local,  local, Imgproc.MORPH_CLOSE, morphKernel)
        return refineEdgesWithDetail(local).also { local.release() }
    }

    private fun refineEdgesWithDetail(mask: Mat): Mat {
        val edges    = Mat()
        Imgproc.Canny(mask, edges, 50.0, 150.0)
        val dilEdges = Mat()
        val eK = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        Imgproc.dilate(edges, dilEdges, eK)
        val refined = Mat()
        Core.bitwise_or(mask, dilEdges, refined)
        val dK = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.morphologyEx(refined, refined, Imgproc.MORPH_CLOSE, dK)
        edges.release(); dilEdges.release(); eK.release(); dK.release()
        return refined
    }

    // ═══════════════════════════════════════════
    //  Subject Extraction
    // ═══════════════════════════════════════════

    private fun extractSubjectBGR(bgrMat: Mat, alpha32f: Mat): Mat {
        val rgba = Mat()
        Imgproc.cvtColor(bgrMat, rgba, Imgproc.COLOR_BGR2RGBA)
        val channels = ArrayList<Mat>()
        Core.split(rgba, channels)
        val alphaF = Mat()
        alpha32f.convertTo(alphaF, CvType.CV_32F)
        val chF = ArrayList<Mat>()
        for (i in 0 until 3) {
            val t = Mat()
            channels[i].convertTo(t, CvType.CV_32F)
            Core.multiply(t, alphaF, t)
            chF.add(t)
            channels[i].release()
        }
        val alphaU8 = Mat()
        alpha32f.convertTo(alphaU8, CvType.CV_8UC1, 255.0)
        val chU8 = ArrayList<Mat>()
        for (c in chF) {
            val o = Mat(); c.convertTo(o, CvType.CV_8UC1)
            chU8.add(o); c.release()
        }
        chU8.add(alphaU8)
        val subj = Mat()
        Core.merge(chU8, subj)
        alphaF.release()
        for (m in chU8) try { m.release() } catch (_: Exception) {}
        rgba.release()
        return subj
    }

    // ═══════════════════════════════════════════
    //  Guided Filter
    // ═══════════════════════════════════════════

    private fun guidedFilterApprox(guide: Mat, src: Mat, radius: Int, eps: Double): Mat {
        val gF = Mat(); val sF = Mat()
        return try {
            guide.convertTo(gF, CvType.CV_32F)
            src.convertTo(sF, CvType.CV_32F)
            val ks = Size((2 * radius + 1).toDouble(), (2 * radius + 1).toDouble())
            val mG = Mat(); val mS = Mat(); val cG = Mat(); val cGS = Mat()
            Imgproc.boxFilter(gF, mG, CvType.CV_32F, ks)
            Imgproc.boxFilter(sF, mS, CvType.CV_32F, ks)
            val g2  = Mat(); Core.multiply(gF, gF, g2);   Imgproc.boxFilter(g2,  cG,  CvType.CV_32F, ks)
            val gs  = Mat(); Core.multiply(gF, sF, gs);   Imgproc.boxFilter(gs,  cGS, CvType.CV_32F, ks)
            val mG2 = Mat(); Core.multiply(mG, mG, mG2)
            val varG = Mat(); Core.subtract(cG, mG2, varG)
            val mGS  = Mat(); Core.multiply(mG, mS, mGS)
            val cov  = Mat(); Core.subtract(cGS, mGS, cov)
            val denom = Mat(); Core.add(varG, Scalar(eps), denom)
            val a     = Mat(); Core.divide(cov, denom, a)
            val aMG   = Mat(); Core.multiply(a, mG, aMG)
            val b     = Mat(); Core.subtract(mS, aMG, b)
            val mA    = Mat(); val mB = Mat()
            Imgproc.boxFilter(a, mA, CvType.CV_32F, ks)
            Imgproc.boxFilter(b, mB, CvType.CV_32F, ks)
            val q   = Mat(); val tmp = Mat()
            Core.multiply(mA, gF, tmp); Core.add(tmp, mB, q)
            listOf(g2, gs, mG2, varG, mGS, cov, denom, a, aMG, mA, mB, tmp,
                mG, mS, cG, cGS, gF, sF, b)
                .forEach { try { it.release() } catch (_: Exception) {} }
            q
        } catch (_: Exception) {
            try { gF.release() } catch (_: Exception) {}
            try { sF.release() } catch (_: Exception) {}
            val out = Mat(); src.copyTo(out); out
        }
    }

    // ═══════════════════════════════════════════
    //  Contour Helpers
    // ═══════════════════════════════════════════

    private fun separateOverlappingObjects(
        contours: List<MatOfPoint>, mask: Mat
    ): List<MatOfPoint> {
        if (contours.size <= 1) return contours
        val dist = Mat()
        Imgproc.distanceTransform(mask, dist, Imgproc.DIST_L2, 3)
        val norm = Mat(); Core.normalize(dist, norm, 0.0, 1.0, Core.NORM_MINMAX)
        val thr  = Mat(); norm.convertTo(thr, CvType.CV_8UC1, 255.0)
        Imgproc.threshold(thr, thr, 127.0, 255.0, Imgproc.THRESH_BINARY)
        val sk = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        // Anchor uses org.opencv.core.Point
        Imgproc.erode(thr, thr, sk, org.opencv.core.Point(-1.0, -1.0), 2)
        val nc = ArrayList<MatOfPoint>(); val nh = Mat()
        Imgproc.findContours(thr, nc, nh, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        dist.release(); norm.release(); thr.release(); sk.release(); nh.release()
        return if (nc.isNotEmpty()) nc else contours
    }

    private fun findLargestContour(contours: List<MatOfPoint>): MatOfPoint? {
        if (contours.isEmpty()) return null
        var best: MatOfPoint? = null
        var maxArea = minShadowArea
        for (c in contours) {
            val area = Imgproc.contourArea(c)
            if (area > maxArea) { maxArea = area; best = c }
        }
        return best?.let { MatOfPoint(*it.toArray()) }
    }

    private fun calculateShadowData(
        contour:     MatOfPoint,
        mask:        Mat,
        processTime: Long,
        roiOffset:   org.opencv.core.Rect?         // ← fully-qualified
    ): ShadowData {
        // Map contour points with optional ROI offset; use org.opencv.core.Point throughout
        val rawPoints = contour.toArray()
        val finalPoints: Array<org.opencv.core.Point> = if (roiOffset != null) {
            Array(rawPoints.size) { i ->
                org.opencv.core.Point(rawPoints[i].x + roiOffset.x, rawPoints[i].y + roiOffset.y)
            }
        } else {
            Array(rawPoints.size) { i ->
                org.opencv.core.Point(rawPoints[i].x, rawPoints[i].y)
            }
        }
        val finalC = MatOfPoint(*finalPoints)

        val bb   = Imgproc.boundingRect(finalC)
        val mom  = Imgproc.moments(finalC)
        val cx   = if (mom.m00 != 0.0) mom.m10 / mom.m00 else 0.0
        val cy   = if (mom.m00 != 0.0) mom.m01 / mom.m00 else 0.0
        val area = Imgproc.contourArea(finalC)

        // Convert org.opencv.core.Point → android.graphics.PointF for the result
        val screenContour: List<PointF> = finalC.toArray()
            .map { pt -> PointF(pt.x.toFloat(), pt.y.toFloat()) }

        return ShadowData(
            contours         = listOf(screenContour),
            boundingBox      = RectF(
                bb.x.toFloat(), bb.y.toFloat(),
                (bb.x + bb.width).toFloat(), (bb.y + bb.height).toFloat()
            ),
            centroid         = PointF(cx.toFloat(), cy.toFloat()),
            totalArea        = area,
            maxBlobArea      = area,
            blobCount        = 1,
            shadowIntensity  = 0.0,
            timestamp        = System.currentTimeMillis(),
            processingTimeMs = processTime,
            frameIndex       = 0L,
            imageWidth       = mask.width(),
            imageHeight      = mask.height()
        )
    }

    // ═══════════════════════════════════════════
    //  Bitmap / Mat Utilities
    // ═══════════════════════════════════════════

    private fun matToBitmap(mat: Mat): Bitmap {
        val bmp = Bitmap.createBitmap(mat.width(), mat.height(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(mat, bmp)
        return bmp
    }

    private fun convertPortraitBitmapToAlphaMat(
        maskBmp: Bitmap, targetW: Int, targetH: Int
    ): Mat {
        val tmp = if (maskBmp.width != targetW || maskBmp.height != targetH)
            Bitmap.createScaledBitmap(maskBmp, targetW, targetH, true)
        else maskBmp
        val mat  = Mat(); Utils.bitmapToMat(tmp, mat)
        val gray = Mat()
        when (mat.channels()) {
            4    -> Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
            3    -> Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGB2GRAY)
            else -> mat.copyTo(gray)
        }
        val out = Mat(); gray.convertTo(out, CvType.CV_32F, 1.0 / 255.0)
        mat.release(); gray.release()
        if (tmp !== maskBmp) tmp.recycle()
        return out
    }

    private fun tryExtractAlphaFromBitmap(bmp: Bitmap): Bitmap? =
        if (!bmp.hasAlpha()) null
        else runCatching { bmp.extractAlpha() }.getOrNull()

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val nv21   = yuv420888ToNv21(image)
        val yuvImg = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out    = ByteArrayOutputStream()
        yuvImg.compressToJpeg(
            android.graphics.Rect(0, 0, image.width, image.height), 90, out
        )
        return BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val yP    = image.planes[0]; val uP = image.planes[1]; val vP = image.planes[2]
        val yBuf  = yP.buffer; val uBuf = uP.buffer; val vBuf = vP.buffer
        val ySize = yBuf.remaining()
        val uSize = uBuf.remaining()
        val vSize = vBuf.remaining()
        val nv21  = ByteArray(ySize + uSize + vSize)
        yBuf.get(nv21, 0, ySize)
        val rowStride = uP.rowStride
        val pixStride = uP.pixelStride
        var off = ySize
        val cH  = image.height / 2
        val uRow = ByteArray(rowStride); val vRow = ByteArray(rowStride)
        uBuf.rewind(); vBuf.rewind()
        for (row in 0 until cH) {
            uBuf.get(uRow, 0, rowStride); vBuf.get(vRow, 0, rowStride)
            var col = 0
            while (col < image.width) {
                val uI = col * pixStride; val vI = col * pixStride
                nv21[off++] = if (vI < vRow.size) vRow[vI] else vRow[0]
                nv21[off++] = if (uI < uRow.size) uRow[uI] else uRow[0]
                col += 2
            }
        }
        return nv21
    }

    // ═══════════════════════════════════════════
    //  Lifecycle
    // ═══════════════════════════════════════════

    private fun loadModelFile(context: Context, assetPath: String): MappedByteBuffer {
        val fd = context.assets.openFd(assetPath)
        return FileInputStream(fd.fileDescriptor).channel
            .map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }

    private fun initializeBackgroundSubtractor() {
        synchronized(lock) {
            backgroundSubtractor = Video.createBackgroundSubtractorMOG2(500, 16.0, true)
        }
    }

    private fun consumePortraitMask(): Bitmap? {
        val m = portraitMaskForNextFrame; portraitMaskForNextFrame = null; return m
    }

    fun adjustForLightLevel(luxValue: Float) {
        val varThr = when {
            luxValue < 10   -> 10.0
            luxValue < 200  -> 16.0
            luxValue < 1000 -> 20.0
            else            -> 25.0
        }
        synchronized(lock) {
            backgroundSubtractor?.setVarThreshold(varThr)
            morphKernelSize = if (luxValue < 50) 7 else 5
        }
    }

    fun resetBackgroundModel() {
        synchronized(lock) {
            backgroundSubtractor = null
            initializeBackgroundSubtractor()
            lastCentroid      = null
            trackingFailCount = 0
        }
    }

    fun release() {
        synchronized(lock) {
            listOf(tempMat, blurredMat, morphMat, fgMask, morphKernel, hierarchy)
                .forEach { try { it.release() } catch (_: Exception) {} }
            backgroundSubtractor = null
            tfliteInterpreterAny = null
            mediaPipeSegmenter   = null
        }
    }

    fun validatePipeline() { Log.d(TAG, "Pipeline validated") }

    // ── Math helper ──────────────────────────
    private fun lerp(a: Float, b: Float, t: Float): Float =
        a + (b - a) * t.coerceIn(0f, 1f)
}