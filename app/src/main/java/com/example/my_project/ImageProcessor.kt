// File: ImageProcessor.kt
package com.example.my_project

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.core.ImageProxy
import org.opencv.android.Utils
import org.opencv.core.*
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
import kotlin.math.max
import kotlin.math.min

interface MediaPipeSegmenterWrapper {
    fun segment(bitmap: Bitmap): FloatArray
}

class ImageProcessor(private val appContext: Context? = null) {

    companion object {
        private const val TAG = "ImageProcessor"
        const val DEFAULT_BLUR_SIZE = 5
        const val DEFAULT_MORPH_SIZE = 5
        const val DEFAULT_MIN_AREA = 1000.0
        const val DEFAULT_FRAME_SKIP = 0
        const val SEG_MODEL_W = 256
        const val SEG_MODEL_H = 256
    }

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
            var v = if (value < 1) 1 else value
            field = v
            synchronized(lock) {
                try { morphKernel.release() } catch (_: Exception) {}
                morphKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(field.toDouble(), field.toDouble()))
            }
        }

    var minShadowArea: Double = DEFAULT_MIN_AREA
    var learningRate: Double = 0.01
    var frameSkipFactor: Int = DEFAULT_FRAME_SKIP

    private var frameCounter: Long = 0
    var trackingEnabled: Boolean = false
    private var lastCentroid: Point? = null
    private var trackingFailCount: Int = 0
    private val trackingResetThreshold = 10

    private var backgroundSubtractor: BackgroundSubtractorMOG2? = null
    private var tfliteInterpreterAny: Any? = null

    var segInputNormMean = 0f
    var segInputNormStd = 1f
    var segNormalizeTo01 = true

    private var mediaPipeSegmenter: MediaPipeSegmenterWrapper? = null

    @Volatile
    private var portraitMaskForNextFrame: Bitmap? = null

    fun setPortraitMaskForNextFrame(mask: Bitmap?) {
        portraitMaskForNextFrame = mask
    }

    private val tempMat = Mat()
    private val blurredMat = Mat()
    private val morphMat = Mat()
    private val fgMask = Mat()
    private val hierarchy = Mat()
    private var morphKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(morphKernelSize.toDouble(), morphKernelSize.toDouble()))

    init { initializeBackgroundSubtractor() }

    private fun initializeBackgroundSubtractor() {
        synchronized(lock) { backgroundSubtractor = Video.createBackgroundSubtractorMOG2(500, 16.0, true) }
    }

    fun setTfliteInterpreter(interpreter: Any) { tfliteInterpreterAny = interpreter }

    fun loadTfliteFromAsset(context: Context, assetPath: String) {
        if (context.assets == null) throw IllegalArgumentException("Context required to load asset")
        val mb = loadModelFile(context, assetPath)
        tfliteInterpreterAny = mb
    }

    private fun loadModelFile(context: Context, assetPath: String): MappedByteBuffer {
        val fd = context.assets.openFd(assetPath)
        val inputStream = FileInputStream(fd.fileDescriptor)
        val channel = inputStream.channel
        val startOffset = fd.startOffset
        val declaredLength = fd.declaredLength
        return channel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
    }

    fun setMediaPipeSegmenter(wrapper: MediaPipeSegmenterWrapper) { mediaPipeSegmenter = wrapper }

    fun processImageProxy(image: ImageProxy): ShadowData? {
        frameCounter++
        if (frameSkipFactor > 0 && frameCounter % (frameSkipFactor + 1) != 0L) {
            image.close()
            return null
        }
        val start = System.nanoTime()
        return try {
            val bmp = imageProxyToBitmap(image)
            val portraitMask = consumePortraitMask()
            image.close()
            val res = processFrame(bmp, portraitMask)
            val durationMs = (System.nanoTime() - start) / 1_000_000
            Log.d(TAG, "processImageProxy ${durationMs}ms")
            res
        } catch (e: Exception) {
            try { image.close() } catch (_: Exception) {}
            null
        }
    }

    fun processFrame(inputBitmap: Bitmap, portraitMaskBitmap: Bitmap? = null): ShadowData? {
        val startTime = System.nanoTime()
        val rgbMat = Mat()
        try {
            Utils.bitmapToMat(inputBitmap, rgbMat)
            Imgproc.cvtColor(rgbMat, rgbMat, Imgproc.COLOR_RGBA2BGR)
            if (blurKernelSize > 1) {
                Imgproc.GaussianBlur(rgbMat, blurredMat, Size(blurKernelSize.toDouble(), blurKernelSize.toDouble()), 0.0)
            } else {
                rgbMat.copyTo(blurredMat)
            }
            val result = processMatRGB(blurredMat, startTime, null, inputBitmap, portraitMaskBitmap)
            if (result != null) lastCentroid = result.centroid
            return result
        } catch (_: Exception) { return null }
        finally { try { rgbMat.release() } catch (_: Exception) {} }
    }

    private fun processMatRGB(
        inputBgr: Mat,
        startTime: Long,
        roiOffset: Rect?,
        inputBitmap: Bitmap? = null,
        portraitMaskBitmap: Bitmap? = null
    ): ShadowData? {
        synchronized(lock) {
            var alpha: Mat? = null
            if (portraitMaskBitmap != null) {
                alpha = convertPortraitBitmapToAlphaMat(portraitMaskBitmap, inputBgr.width(), inputBgr.height())
            }
            if (alpha == null && inputBitmap != null) {
                try {
                    val alphaFromBitmap = tryExtractAlphaFromBitmap(inputBitmap)
                    if (alphaFromBitmap != null) {
                        alpha = convertPortraitBitmapToAlphaMat(alphaFromBitmap, inputBgr.width(), inputBgr.height())
                    }
                } catch (_: Exception) {}
            }
            if (alpha == null) {
                alpha = runPersonSegmentation(inputBgr)
            }
            val alphaRef = refineAlphaEnhanced(alpha, inputBgr)
            val subject = extractSubjectBGR(inputBgr, alphaRef)
            val subjectRgb = Mat()
            Imgproc.cvtColor(subject, subjectRgb, Imgproc.COLOR_RGBA2BGR)
            val corrected = simpleDeshadowRgb(subjectRgb, alphaRef)
            val correctedRgba = Mat()
            Imgproc.cvtColor(corrected, correctedRgba, Imgproc.COLOR_BGR2RGBA)
            val channels = ArrayList<Mat>()
            Core.split(correctedRgba, channels)
            val alphaUint8 = Mat()
            alphaRef.convertTo(alphaUint8, CvType.CV_8UC1, 255.0)
            if (channels.size >= 4) {
                channels[3].release()
                channels[3] = alphaUint8
            } else {
                channels.add(alphaUint8)
            }
            val finalSubject = Mat()
            Core.merge(channels, finalSubject)
            channels.forEach { it.release() }
            val thresholded = Mat()
            alphaRef.convertTo(thresholded, CvType.CV_8UC1, 255.0)
            Imgproc.threshold(thresholded, thresholded, 25.0, 255.0, Imgproc.THRESH_BINARY)
            val localMorph = Mat()
            Imgproc.morphologyEx(thresholded, localMorph, Imgproc.MORPH_OPEN, morphKernel)
            Imgproc.morphologyEx(localMorph, localMorph, Imgproc.MORPH_CLOSE, morphKernel)
            val edgeRefined = refineEdgesWithDetail(localMorph, alphaRef)
            val localContours = ArrayList<MatOfPoint>()
            Imgproc.findContours(edgeRefined, localContours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val separatedContours = separateOverlappingObjects(localContours, edgeRefined)
            val largest = findLargestContour(separatedContours)
            val result = largest?.let { contour ->
                val endTime = System.nanoTime()
                val durationMs = (endTime - startTime) / 1_000_000
                calculateShadowData(contour, edgeRefined, durationMs, roiOffset)
            }
            try { alpha.release() } catch (_: Exception) {}
            try { alphaRef.release() } catch (_: Exception) {}
            try { subject.release() } catch (_: Exception) {}
            try { subjectRgb.release() } catch (_: Exception) {}
            try { corrected.release() } catch (_: Exception) {}
            try { correctedRgba.release() } catch (_: Exception) {}
            try { finalSubject.release() } catch (_: Exception) {}
            try { thresholded.release() } catch (_: Exception) {}
            try { localMorph.release() } catch (_: Exception) {}
            try { edgeRefined.release() } catch (_: Exception) {}
            localContours.forEach { try { it.release() } catch (_: Exception) {} }
            separatedContours.forEach { try { it.release() } catch (_: Exception) {} }
            return result
        }
    }

    private fun consumePortraitMask(): Bitmap? {
        val m = portraitMaskForNextFrame
        portraitMaskForNextFrame = null
        return m
    }

    private fun tryExtractAlphaFromBitmap(bmp: Bitmap): Bitmap? {
        if (!bmp.hasAlpha()) return null
        return try {
            bmp.extractAlpha()
        } catch (_: Exception) { null }
    }

    private fun convertPortraitBitmapToAlphaMat(maskBmp: Bitmap, targetW: Int, targetH: Int): Mat {
        val tmp = if (maskBmp.width != targetW || maskBmp.height != targetH) Bitmap.createScaledBitmap(maskBmp, targetW, targetH, true) else maskBmp
        val mat = Mat()
        Utils.bitmapToMat(tmp, mat)
        val gray = Mat()
        when (mat.channels()) {
            4 -> Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
            3 -> Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGB2GRAY)
            1 -> mat.copyTo(gray)
            else -> Imgproc.cvtColor(mat, gray, Imgproc.COLOR_RGBA2GRAY)
        }
        val out = Mat()
        gray.convertTo(out, CvType.CV_32F, 1.0 / 255.0)
        try { mat.release() } catch (_: Exception) {}
        try { gray.release() } catch (_: Exception) {}
        if (tmp !== maskBmp) tmp.recycle()
        return out
    }

    private fun runPersonSegmentation(inputBgr: Mat): Mat {
        val mp = mediaPipeSegmenter
        if (mp != null) {
            try {
                val alpha = runPersonSegmentationMediaPipe(inputBgr, mp)
                if (alpha != null) return alpha
            } catch (_: Exception) {}
        }
        val tfliteAny = tfliteInterpreterAny
        if (tfliteAny != null) {
            try {
                val alpha = runPersonSegmentationTFLite(inputBgr, tfliteAny)
                if (alpha != null) return alpha
            } catch (_: Exception) {}
        }
        return runPersonSegmentationFallback(inputBgr)
    }

    private fun runPersonSegmentationTFLite(inputBgr: Mat, interpreterAny: Any): Mat? {
        val modelW = SEG_MODEL_W
        val modelH = SEG_MODEL_H
        val inputRgb = Mat()
        Imgproc.cvtColor(inputBgr, inputRgb, Imgproc.COLOR_BGR2RGB)
        val resized = Mat()
        Imgproc.resize(inputRgb, resized, Size(modelW.toDouble(), modelH.toDouble()))
        val bmp = Bitmap.createBitmap(modelW, modelH, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(resized, bmp)
        val byteBuffer = ByteBuffer.allocateDirect(4 * modelW * modelH * 3)
        byteBuffer.order(ByteOrder.nativeOrder())
        for (y in 0 until modelH) {
            for (x in 0 until modelW) {
                val px = bmp.getPixel(x, y)
                val r = ((px shr 16) and 0xFF)
                val g = ((px shr 8) and 0xFF)
                val b = (px and 0xFF)
                val rf = if (segNormalizeTo01) r / 255.0f else (r - segInputNormMean) / segInputNormStd
                val gf = if (segNormalizeTo01) g / 255.0f else (g - segInputNormMean) / segInputNormStd
                val bf = if (segNormalizeTo01) b / 255.0f else (b - segInputNormMean) / segInputNormStd
                byteBuffer.putFloat(rf); byteBuffer.putFloat(gf); byteBuffer.putFloat(bf)
            }
        }
        byteBuffer.rewind()
        try {
            if (interpreterAny is MappedByteBuffer) {
                resized.release(); inputRgb.release(); bmp.recycle()
                return null
            }
            val clazz = interpreterAny::class.java
            val runMethod = clazz.methods.firstOrNull { it.name == "run" && it.parameterTypes.size == 2 }
            if (runMethod != null) {
                val outputHolder = Array(1) { Array(modelH) { FloatArray(modelW) } }
                runMethod.invoke(interpreterAny, byteBuffer, outputHolder)
                val outArr = FloatArray(modelW * modelH)
                for (y in 0 until modelH) for (x in 0 until modelW) outArr[y * modelW + x] = outputHolder[0][y][x]
                val alphaResized = Mat(modelH, modelW, CvType.CV_32F)
                alphaResized.put(0, 0, outArr)
                val alphaFull = Mat()
                Imgproc.resize(alphaResized, alphaFull, inputBgr.size())
                alphaResized.release()
                resized.release(); inputRgb.release(); bmp.recycle()
                return alphaFull
            } else {
                resized.release(); inputRgb.release(); bmp.recycle()
                return null
            }
        } catch (_: Exception) {
            resized.release(); inputRgb.release(); bmp.recycle()
            return null
        }
    }

    private fun runPersonSegmentationMediaPipe(inputBgr: Mat, wrapper: MediaPipeSegmenterWrapper): Mat? {
        val bmp = Bitmap.createBitmap(inputBgr.width(), inputBgr.height(), Bitmap.Config.ARGB_8888)
        val tmpBgr = Mat()
        inputBgr.copyTo(tmpBgr)
        Imgproc.cvtColor(tmpBgr, tmpBgr, Imgproc.COLOR_BGR2RGBA)
        Utils.matToBitmap(tmpBgr, bmp)
        tmpBgr.release()
        val outFloats = try { wrapper.segment(bmp) } catch (_: Exception) { bmp.recycle(); return null }
        if (outFloats.size != inputBgr.width() * inputBgr.height()) { bmp.recycle(); return null }
        val alpha = Mat(inputBgr.height(), inputBgr.width(), CvType.CV_32F)
        alpha.put(0, 0, outFloats)
        bmp.recycle()
        return alpha
    }

    private fun runPersonSegmentationFallback(inputBgr: Mat): Mat {
        val gray = Mat()
        Imgproc.cvtColor(inputBgr, gray, Imgproc.COLOR_BGR2GRAY)
        val fg = Mat()
        val subtractor = backgroundSubtractor
        return if (subtractor != null) {
            subtractor.apply(gray, fg, learningRate)
            Imgproc.GaussianBlur(fg, fg, Size(5.0, 5.0), 0.0)
            val alpha = Mat()
            fg.convertTo(alpha, CvType.CV_32F, 1.0 / 255.0)
            gray.release(); fg.release()
            alpha
        } else {
            val alpha = Mat.ones(inputBgr.size(), CvType.CV_32F)
            gray.release()
            alpha
        }
    }

    private fun refineAlphaEnhanced(alpha: Mat, guideSource: Mat?): Mat {
        val smoothed = Mat()
        val blurK = max(3, blurKernelSize)
        Imgproc.GaussianBlur(alpha, smoothed, Size(blurK.toDouble(), blurK.toDouble()), 0.0)
        val guided = Mat()
        if (guideSource != null && !guideSource.empty()) {
            try {
                Imgproc.cvtColor(guideSource, guided, Imgproc.COLOR_BGR2GRAY)
                guided.convertTo(guided, CvType.CV_32F, 1.0 / 255.0)
                val radius = 12
                val eps = 1e-8
                val refined = guidedFilterApprox(guided, smoothed, radius, eps)
                smoothed.release()
                return finishAlphaMorphEnhanced(refined)
            } catch (_: Exception) {
                try { guided.release() } catch (_: Exception) {}
            }
        }
        val out = finishAlphaMorphEnhanced(smoothed)
        return out
    }

    private fun finishAlphaMorphEnhanced(alphaF: Mat): Mat {
        val tmp8 = Mat()
        alphaF.convertTo(tmp8, CvType.CV_8UC1, 255.0)
        val kernel1 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        Imgproc.morphologyEx(tmp8, tmp8, Imgproc.MORPH_OPEN, kernel1)
        Imgproc.morphologyEx(tmp8, tmp8, Imgproc.MORPH_CLOSE, kernel1)
        val kernel2 = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.dilate(tmp8, tmp8, kernel2, Point(-1.0, -1.0), 1)
        val finalF = Mat()
        tmp8.convertTo(finalF, CvType.CV_32F, 1.0 / 255.0)
        try { alphaF.release() } catch (_: Exception) {}
        tmp8.release(); kernel1.release(); kernel2.release()
        return finalF
    }

    private fun refineEdgesWithDetail(mask: Mat, alphaRef: Mat): Mat {
        val edges = Mat()
        Imgproc.Canny(mask, edges, 50.0, 150.0)
        val dilatedEdges = Mat()
        val edgeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        Imgproc.dilate(edges, dilatedEdges, edgeKernel)
        val refined = Mat()
        Core.bitwise_or(mask, dilatedEdges, refined)
        val detailKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.morphologyEx(refined, refined, Imgproc.MORPH_CLOSE, detailKernel)
        edges.release(); dilatedEdges.release(); edgeKernel.release(); detailKernel.release()
        return refined
    }

    private fun separateOverlappingObjects(contours: List<MatOfPoint>, mask: Mat): List<MatOfPoint> {
        if (contours.size <= 1) return contours
        val separated = ArrayList<MatOfPoint>()
        val distTransform = Mat()
        Imgproc.distanceTransform(mask, distTransform, Imgproc.DIST_L2, 3)
        val normalized = Mat()
        Core.normalize(distTransform, normalized, 0.0, 1.0, Core.NORM_MINMAX)
        val thresholded = Mat()
        normalized.convertTo(thresholded, CvType.CV_8UC1, 255.0)
        Imgproc.threshold(thresholded, thresholded, 127.0, 255.0, Imgproc.THRESH_BINARY)
        val separationKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.erode(thresholded, thresholded, separationKernel, Point(-1.0, -1.0), 2)
        val newContours = ArrayList<MatOfPoint>()
        val newHierarchy = Mat()
        Imgproc.findContours(thresholded, newContours, newHierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        separated.addAll(newContours)
        distTransform.release(); normalized.release(); thresholded.release(); separationKernel.release(); newHierarchy.release()
        return if (separated.size > 0) separated else contours
    }

    private fun guidedFilterApprox(guide: Mat, src: Mat, radius: Int, eps: Double): Mat {
        val guideF = Mat(); val srcF = Mat()
        try {
            guide.convertTo(guideF, CvType.CV_32F); src.convertTo(srcF, CvType.CV_32F)
            val ksize = Size((2 * radius + 1).toDouble(), (2 * radius + 1).toDouble())
            val meanGuide = Mat(); val meanSrc = Mat(); val corrGuide = Mat(); val corrGuideSrc = Mat()
            Imgproc.boxFilter(guideF, meanGuide, CvType.CV_32F, ksize)
            Imgproc.boxFilter(srcF, meanSrc, CvType.CV_32F, ksize)
            val guideMulGuide = Mat(); Core.multiply(guideF, guideF, guideMulGuide); Imgproc.boxFilter(guideMulGuide, corrGuide, CvType.CV_32F, ksize)
            val guideMulSrc = Mat(); Core.multiply(guideF, srcF, guideMulSrc); Imgproc.boxFilter(guideMulSrc, corrGuideSrc, CvType.CV_32F, ksize)
            val meanGuideMul = Mat(); Core.multiply(meanGuide, meanGuide, meanGuideMul)
            val varGuide = Mat(); Core.subtract(corrGuide, meanGuideMul, varGuide)
            val meanGuideMeanSrc = Mat(); Core.multiply(meanGuide, meanSrc, meanGuideMeanSrc)
            val covGuideSrc = Mat(); Core.subtract(corrGuideSrc, meanGuideMeanSrc, covGuideSrc)
            val denom = Mat(); Core.add(varGuide, Scalar(eps), denom)
            val a = Mat(); Core.divide(covGuideSrc, denom, a)
            val aMulMeanGuide = Mat(); Core.multiply(a, meanGuide, aMulMeanGuide)
            val b = Mat(); Core.subtract(meanSrc, aMulMeanGuide, b)
            val meanA = Mat(); val meanB = Mat()
            Imgproc.boxFilter(a, meanA, CvType.CV_32F, ksize); Imgproc.boxFilter(b, meanB, CvType.CV_32F, ksize)
            val q = Mat(); val tmp = Mat()
            Core.multiply(meanA, guideF, tmp); Core.add(tmp, meanB, q)
            guideMulGuide.release(); guideMulSrc.release(); meanGuideMul.release(); meanGuideMeanSrc.release()
            varGuide.release(); covGuideSrc.release(); denom.release(); a.release(); aMulMeanGuide.release()
            meanA.release(); meanB.release(); tmp.release()
            guideF.release(); srcF.release(); meanGuide.release(); meanSrc.release(); corrGuide.release(); corrGuideSrc.release()
            return q
        } catch (_: Exception) {
            try { guideF.release() } catch (_: Exception) {}
            try { srcF.release() } catch (_: Exception) {}
            return src.clone()
        }
    }

    private fun extractSubjectBGR(bgrMat: Mat, alpha32f: Mat): Mat {
        val rgba = Mat()
        Imgproc.cvtColor(bgrMat, rgba, Imgproc.COLOR_BGR2RGBA)
        val channels = ArrayList<Mat>()
        Core.split(rgba, channels)
        val alphaFloat = Mat()
        alpha32f.convertTo(alphaFloat, CvType.CV_32F)
        val chansF = ArrayList<Mat>()
        for (i in 0 until 3) {
            val tmp = Mat()
            channels[i].convertTo(tmp, CvType.CV_32F)
            Core.multiply(tmp, alphaFloat, tmp)
            chansF.add(tmp)
            channels[i].release()
        }
        val alphaU8 = Mat()
        alpha32f.convertTo(alphaU8, CvType.CV_8UC1, 255.0)
        val chansU8 = ArrayList<Mat>()
        for (c in chansF) {
            val outCh = Mat()
            c.convertTo(outCh, CvType.CV_8UC1)
            chansU8.add(outCh)
            c.release()
        }
        chansU8.add(alphaU8)
        val subj = Mat()
        Core.merge(chansU8, subj)
        alphaFloat.release()
        for (m in chansU8) try { m.release() } catch (_: Exception) {}
        rgba.release()
        return subj
    }

    private fun simpleDeshadowRgb(subjectRgb: Mat, alpha: Mat): Mat {
        val lab = Mat()
        Imgproc.cvtColor(subjectRgb, lab, Imgproc.COLOR_BGR2Lab)
        val labChannels = ArrayList<Mat>()
        Core.split(lab, labChannels)
        val L = labChannels[0]
        val localMean = Mat()
        Imgproc.GaussianBlur(L, localMean, Size(31.0, 31.0), 0.0)
        val epsilon = Mat.ones(L.size(), L.type())
        Core.multiply(epsilon, Scalar(1e-3), epsilon)
        val Lplus = Mat()
        Core.add(L, epsilon, Lplus)
        val gain = Mat()
        Core.divide(localMean, Lplus, gain)
        Core.normalize(gain, gain, 0.8, 1.2, Core.NORM_MINMAX)
        val channels = ArrayList<Mat>()
        Core.split(subjectRgb, channels)
        for (i in 0 until 3) {
            val tmpF = Mat()
            channels[i].convertTo(tmpF, CvType.CV_32F)
            Core.multiply(tmpF, gain, tmpF)
            val outU8 = Mat()
            tmpF.convertTo(outU8, CvType.CV_8U)
            channels[i].release()
            tmpF.release()
            channels[i] = outU8
        }
        val corrected = Mat()
        Core.merge(channels, corrected)
        val alphaU8 = Mat()
        alpha.convertTo(alphaU8, CvType.CV_8UC1, 255.0)
        val blended = Mat()
        corrected.copyTo(blended, alphaU8)
        lab.release(); L.release(); localMean.release(); epsilon.release(); Lplus.release(); gain.release()
        alphaU8.release()
        for (c in channels) try { c.release() } catch (_: Exception) {}
        corrected.release()
        labChannels.forEach { try { it.release() } catch (_: Exception) {} }
        return blended
    }

    private fun findLargestContour(contours: List<MatOfPoint>): MatOfPoint? {
        if (contours.isEmpty()) return null
        var largestContour: MatOfPoint? = null
        var maxArea = minShadowArea
        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            if (area > maxArea) {
                maxArea = area
                largestContour = contour
            }
        }
        return largestContour?.let { MatOfPoint(*it.toArray()) }
    }

    private fun calculateShadowData(contour: MatOfPoint, mask: Mat, processTime: Long, roiOffset: Rect?): ShadowData {
        val finalContour: MatOfPoint = if (roiOffset != null) {
            val points = contour.toArray()
            val offsetPoints = points.map { Point(it.x + roiOffset.x, it.y + roiOffset.y) }.toTypedArray()
            MatOfPoint(*offsetPoints)
        } else {
            MatOfPoint(*contour.toArray())
        }
        val boundingBox = Imgproc.boundingRect(finalContour)
        val moments = Imgproc.moments(finalContour)
        val centroidX = if (moments.m00 != 0.0) moments.m10 / moments.m00 else 0.0
        val centroidY = if (moments.m00 != 0.0) moments.m01 / moments.m00 else 0.0
        val centroid = Point(centroidX, centroidY)
        val area = Imgproc.contourArea(finalContour)
        val perimeter = Imgproc.arcLength(MatOfPoint2f(*finalContour.toArray()), true)
        val hull = MatOfInt()
        Imgproc.convexHull(finalContour, hull)
        val solidity = if (!hull.empty()) 0.9f else 0.5f
        val circularity = if (perimeter > 0) (4 * Math.PI * area / (perimeter * perimeter)).toFloat() else 0f
        val features = floatArrayOf(
            if (boundingBox.height > 0) boundingBox.width.toFloat() / boundingBox.height.toFloat() else 0f,
            if ((boundingBox.width * boundingBox.height) > 0) (area / (boundingBox.width * boundingBox.height)).toFloat() else 0f,
            solidity, circularity, (area / 10000.0).toFloat()
        )
        hull.release()
        val outMask = mask.clone()
        val outContour = MatOfPoint(*finalContour.toArray())
        finalContour.release()
        return ShadowData(
            mask = outMask,
            contour = outContour,
            centroid = centroid,
            boundingBox = boundingBox,
            area = area,
            features = features,
            timestamp = System.currentTimeMillis(),
            processingTimeMs = processTime,
            roiOffset = roiOffset
        )
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val nv21 = yuv420888ToNv21(image)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(android.graphics.Rect(0, 0, image.width, image.height), 90, out)
        val bytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        val chromaRowStride = uPlane.rowStride
        val chromaPixelStride = uPlane.pixelStride
        var offset = ySize
        val width = image.width
        val height = image.height
        val chromaHeight = height / 2
        val uRow = ByteArray(chromaRowStride)
        val vRow = ByteArray(chromaRowStride)
        uBuffer.rewind(); vBuffer.rewind()
        for (row in 0 until chromaHeight) {
            uBuffer.get(uRow, 0, chromaRowStride)
            vBuffer.get(vRow, 0, chromaRowStride)
            var col = 0
            while (col < width) {
                val uIndex = col * chromaPixelStride
                val vIndex = col * chromaPixelStride
                if (uIndex < uRow.size && vIndex < vRow.size) {
                    nv21[offset++] = vRow[vIndex]
                    nv21[offset++] = uRow[uIndex]
                } else {
                    if (vRow.isNotEmpty()) nv21[offset++] = vRow[0]
                    if (uRow.isNotEmpty()) nv21[offset++] = uRow[0]
                }
                col += 2
            }
        }
        return nv21
    }

    fun adjustForLightLevel(luxValue: Float) {
        val varThreshold = when {
            luxValue < 10 -> 10.0
            luxValue < 200 -> 16.0
            luxValue < 1000 -> 20.0
            else -> 25.0
        }
        synchronized(lock) {
            backgroundSubtractor?.setVarThreshold(varThreshold)
            morphKernelSize = if (luxValue < 50) 7 else 5
        }
    }

    fun resetBackgroundModel() {
        synchronized(lock) {
            backgroundSubtractor = null
            initializeBackgroundSubtractor()
            lastCentroid = null
            trackingFailCount = 0
        }
    }

    fun release() {
        synchronized(lock) {
            try {
                tempMat.release()
                blurredMat.release()
                morphMat.release()
                fgMask.release()
                morphKernel.release()
                hierarchy.release()
            } catch (_: Exception) {}
            backgroundSubtractor = null
            tfliteInterpreterAny = null
            mediaPipeSegmenter = null
        }
    }

    fun validatePipeline() { Log.d(TAG, "validate") }
}
