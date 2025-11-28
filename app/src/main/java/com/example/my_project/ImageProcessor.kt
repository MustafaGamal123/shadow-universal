// File: ImageProcessor.kt
package com.example.my_project

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.YuvImage
import android.util.Log
import androidx.camera.core.ImageProxy
import com.example.my_project.ShadowData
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

// Optional imports for TFLite (uncomment if adding the dependency):
// import org.tensorflow.lite.Interpreter

/** Simple wrapper interface for MediaPipe-like segmentation (implement in your app). */
interface MediaPipeSegmenterWrapper {
    /**
     * Run segmentation on Bitmap input and return a FloatArray of length (w * h)
     * with values in [0..1], where w,h are the bitmap width and height.
     */
    fun segment(bitmap: Bitmap): FloatArray
}

/**
 * ImageProcessor - runs segmentation (TFLite / MediaPipe wrapper / fallback BGSub),
 * refines alpha, extracts subject, computes basic shadow/contour features.
 */
class ImageProcessor(private val appContext: android.content.Context? = null) {

    companion object {
        private const val TAG = "ImageProcessor"

        const val DEFAULT_BLUR_SIZE = 5
        const val DEFAULT_MORPH_SIZE = 5
        const val DEFAULT_MIN_AREA = 1000.0
        const val DEFAULT_FRAME_SKIP = 0

        const val SEG_MODEL_W = 256
        const val SEG_MODEL_H = 256
    }

    // --- tunables ---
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
                morphKernel.release()
                morphKernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE,
                    Size(field.toDouble(), field.toDouble())
                )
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

    // Background subtractor fallback
    private var backgroundSubtractor: BackgroundSubtractorMOG2? = null

    // TFLite interpreter holder (kept as Any to avoid compile-time dependency)
    private var tfliteInterpreterAny: Any? = null

    var segInputNormMean = 0f
    var segInputNormStd = 1f
    var segNormalizeTo01 = true

    private var mediaPipeSegmenter: MediaPipeSegmenterWrapper? = null

    // Reusable Mats (avoid repeated allocation)
    private val tempMat = Mat()
    private val blurredMat = Mat()
    // morphMat will not be released globally inside processing functions
    private val morphMat = Mat()
    private val fgMask = Mat()
    private val hierarchy = Mat()
    private var morphKernel = Imgproc.getStructuringElement(
        Imgproc.MORPH_ELLIPSE,
        Size(morphKernelSize.toDouble(), morphKernelSize.toDouble())
    )

    init {
        initializeBackgroundSubtractor()
    }

    private fun initializeBackgroundSubtractor() {
        synchronized(lock) {
            backgroundSubtractor = Video.createBackgroundSubtractorMOG2(500, 16.0, true)
        }
    }

    // ---------------------------
    // Helper setters / loaders
    // ---------------------------

    fun setTfliteInterpreter(interpreter: Any) {
        tfliteInterpreterAny = interpreter
    }

    fun loadTfliteFromAsset(context: android.content.Context, assetPath: String, useGpuDelegate: Boolean = false) {
        if (context.assets == null) throw IllegalArgumentException("Context required to load asset")
        val mb = loadModelFile(context, assetPath)
        // If you compile with tflite, create Interpreter from mb and call setTfliteInterpreter(interp)
        tfliteInterpreterAny = mb
    }

    private fun loadModelFile(context: android.content.Context, assetPath: String): MappedByteBuffer {
        val fd = context.assets.openFd(assetPath)
        val inputStream = FileInputStream(fd.fileDescriptor)
        val channel = inputStream.channel
        val startOffset = fd.startOffset
        val declaredLength = fd.declaredLength
        return channel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)
    }

    fun setMediaPipeSegmenter(wrapper: MediaPipeSegmenterWrapper) {
        mediaPipeSegmenter = wrapper
    }

    // ---------------------------
    // Public entry points
    // ---------------------------

    /**
     * Process an ImageProxy (camera frame). Converts to RGB Bitmap then calls processFrame().
     * Safe to call from a background thread.
     */
    fun processImageProxy(image: ImageProxy): ShadowData? {
        frameCounter++
        if (frameSkipFactor > 0 && frameCounter % (frameSkipFactor + 1) != 0L) {
            image.close()
            return null
        }

        val start = System.nanoTime()
        return try {
            val bmp = imageProxyToBitmap(image)
            image.close()
            val res = processFrame(bmp)
            val durationMs = (System.nanoTime() - start) / 1_000_000
            Log.d(TAG, "processImageProxy total ${durationMs}ms")
            res
        } catch (e: Exception) {
            Log.e(TAG, "processImageProxy error: ${e.message}")
            try { image.close() } catch (_: Exception) {}
            null
        }
    }

    /**
     * Process a Bitmap (RGB(A)). Main pipeline entry for still images.
     */
    fun processFrame(inputBitmap: Bitmap): ShadowData? {
        val startTime = System.nanoTime()
        val rgbMat = Mat()
        try {
            // convert Bitmap -> Mat (RGBA input -> 4 channels)
            Utils.bitmapToMat(inputBitmap, rgbMat)
            Imgproc.cvtColor(rgbMat, rgbMat, Imgproc.COLOR_RGBA2BGR) // convert to BGR

            // optional blur for noise reduction
            if (blurKernelSize > 1) {
                Imgproc.GaussianBlur(rgbMat, blurredMat, Size(blurKernelSize.toDouble(), blurKernelSize.toDouble()), 0.0)
            } else {
                rgbMat.copyTo(blurredMat)
            }

            val result = processMatRGB(blurredMat, startTime, null)
            if (result != null) lastCentroid = result.centroid
            return result
        } catch (e: Exception) {
            Log.e(TAG, "processFrame error: ${e.message}")
            return null
        } finally {
            rgbMat.release()
        }
    }

    // === Core RGB pipeline ===
    private fun processMatRGB(inputBgr: Mat, startTime: Long, roiOffset: Rect?): ShadowData? {
        synchronized(lock) {
            // 1) segmentation -> produce alpha matte (CV_32F 0..1)
            val alpha = runPersonSegmentation(inputBgr)

            // 2) refine alpha (smooth, morphological clean)
            val alphaRef = refineAlpha(alpha)

            // 3) extract subject (RGBA Mat)
            val subject = extractSubjectBGR(inputBgr, alphaRef)

            // 4) deshadow (fast approx) on subject RGB only; preserve alpha channel
            val subjectRgb = Mat()
            Imgproc.cvtColor(subject, subjectRgb, Imgproc.COLOR_RGBA2BGR)
            val corrected = simpleDeshadowRgb(subjectRgb, alphaRef)

            // put corrected BGR back into subject RGBA while preserving alpha
            val correctedRgba = Mat()
            Imgproc.cvtColor(corrected, correctedRgba, Imgproc.COLOR_BGR2RGBA)
            val channels = ArrayList<Mat>()
            Core.split(correctedRgba, channels) // R G B A

            // Replace alpha with refined alpha scaled (0..255)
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

            // 5) compute contour/centroid from alphaRef
            val thresholded = Mat()
            alphaRef.convertTo(thresholded, CvType.CV_8UC1, 255.0)
            Imgproc.threshold(thresholded, thresholded, 25.0, 255.0, Imgproc.THRESH_BINARY)

            // morphological clean (use a local mat so we don't overwrite shared morphMat)
            val localMorph = Mat()
            Imgproc.morphologyEx(thresholded, localMorph, Imgproc.MORPH_OPEN, morphKernel)
            Imgproc.morphologyEx(localMorph, localMorph, Imgproc.MORPH_CLOSE, morphKernel)

            val localContours = ArrayList<MatOfPoint>()
            Imgproc.findContours(localMorph, localContours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val largest = findLargestContour(localContours)
            val result = largest?.let { contour ->
                val endTime = System.nanoTime()
                val durationMs = (endTime - startTime) / 1_000_000
                calculateShadowData(contour, localMorph, durationMs, roiOffset)
            }

            // cleanup local mats (do NOT release class-level mats here)
            alpha.release()
            alphaRef.release()
            subject.release()
            subjectRgb.release()
            corrected.release()
            correctedRgba.release()
            finalSubject.release()
            thresholded.release()
            localMorph.release()
            localContours.forEach { it.release() }

            return result
        }
    }

    // -----------------------------
    // Segmentation: choose TFLite -> MediaPipe -> fallback
    // -----------------------------
    private fun runPersonSegmentation(inputBgr: Mat): Mat {
        val tfliteAny = tfliteInterpreterAny
        if (tfliteAny != null) {
            try {
                val alpha = runPersonSegmentationTFLite(inputBgr, tfliteAny)
                if (alpha != null) return alpha
            } catch (e: Exception) {
                Log.w(TAG, "TFLite segmentation failed: ${e.message}")
            }
        }

        val mp = mediaPipeSegmenter
        if (mp != null) {
            try {
                val alpha = runPersonSegmentationMediaPipe(inputBgr, mp)
                if (alpha != null) return alpha
            } catch (e: Exception) {
                Log.w(TAG, "MediaPipe segmentation failed: ${e.message}")
            }
        }

        return runPersonSegmentationFallback(inputBgr)
    }

    // -----------------------------
    // TFLite segmentation implementation (best-effort reflection path)
    // -----------------------------
    private fun runPersonSegmentationTFLite(inputBgr: Mat, interpreterAny: Any): Mat? {
        val modelW = SEG_MODEL_W
        val modelH = SEG_MODEL_H

        val inputRgb = Mat()
        Imgproc.cvtColor(inputBgr, inputRgb, Imgproc.COLOR_BGR2RGB)
        val resized = Mat()
        Imgproc.resize(inputRgb, resized, Size(modelW.toDouble(), modelH.toDouble()))

        // convert resized Mat to Bitmap for easy pixel extraction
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
                byteBuffer.putFloat(rf)
                byteBuffer.putFloat(gf)
                byteBuffer.putFloat(bf)
            }
        }
        byteBuffer.rewind()

        try {
            if (interpreterAny is MappedByteBuffer) {
                Log.w(TAG, "TFLite model loaded but Interpreter not created. Create Interpreter from MappedByteBuffer and call setTfliteInterpreter().")
                resized.release(); inputRgb.release(); bmp.recycle()
                return null
            }

            // Try reflection to call run(ByteBuffer, Object)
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
                Log.w(TAG, "Interpreter.run method not found via reflection.")
                resized.release(); inputRgb.release(); bmp.recycle()
                return null
            }
        } catch (ex: Exception) {
            Log.e(TAG, "Error running tflite interpreter: ${ex.message}")
            resized.release(); inputRgb.release(); bmp.recycle()
            return null
        }
    }

    // -----------------------------
    // MediaPipe wrapper implementation
    // -----------------------------
    private fun runPersonSegmentationMediaPipe(inputBgr: Mat, wrapper: MediaPipeSegmenterWrapper): Mat? {
        val bmp = Bitmap.createBitmap(inputBgr.width(), inputBgr.height(), Bitmap.Config.ARGB_8888)
        val tmpBgr = Mat()
        inputBgr.copyTo(tmpBgr)
        Imgproc.cvtColor(tmpBgr, tmpBgr, Imgproc.COLOR_BGR2RGBA)
        Utils.matToBitmap(tmpBgr, bmp)
        tmpBgr.release()

        val outFloats = wrapper.segment(bmp)
        if (outFloats.size != inputBgr.width() * inputBgr.height()) {
            Log.w(TAG, "MediaPipe wrapper returned unexpected length: ${outFloats.size}")
            bmp.recycle()
            return null
        }
        val alpha = Mat(inputBgr.height(), inputBgr.width(), CvType.CV_32F)
        alpha.put(0, 0, outFloats)
        bmp.recycle()
        return alpha
    }

    // -----------------------------
    // Fallback segmentation (background subtractor)
    // -----------------------------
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
            gray.release()
            fg.release()
            alpha
        } else {
            val alpha = Mat.ones(inputBgr.size(), CvType.CV_32F)
            gray.release()
            alpha
        }
    }

    // -----------------------------
    // Alpha refine utilities
    // -----------------------------
    private fun refineAlpha(alpha: Mat): Mat {
        // Input: CV_32F 0..1
        val out = Mat()
        val blurK = max(3, blurKernelSize)
        Imgproc.GaussianBlur(alpha, out, Size(blurK.toDouble(), blurK.toDouble()), 0.0)

        val tmp8 = Mat()
        out.convertTo(tmp8, CvType.CV_8UC1, 255.0)
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
        Imgproc.morphologyEx(tmp8, tmp8, Imgproc.MORPH_OPEN, kernel)
        Imgproc.morphologyEx(tmp8, tmp8, Imgproc.MORPH_CLOSE, kernel)

        val finalF = Mat()
        tmp8.convertTo(finalF, CvType.CV_32F, 1.0 / 255.0)

        // cleanup temporaries
        tmp8.release()
        kernel.release()
        out.release()

        return finalF
    }

    // -----------------------------
    // Extract subject RGBA (with alpha)
    // -----------------------------
    private fun extractSubjectBGR(bgrMat: Mat, alpha32f: Mat): Mat {
        val rgba = Mat()
        Imgproc.cvtColor(bgrMat, rgba, Imgproc.COLOR_BGR2RGBA)

        val channels = ArrayList<Mat>()
        Core.split(rgba, channels) // R,G,B,A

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

        // cleanup
        alphaFloat.release()
        for (m in chansU8) m.release()
        rgba.release()
        return subj
    }

    // -----------------------------
    // Simple deshadow (fast approx)
    // -----------------------------
    private fun simpleDeshadowRgb(subjectRgb: Mat, alpha: Mat): Mat {
        // subjectRgb: 3-channel BGR CV_8U, alpha: CV_32F 0..1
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

        // cleanup
        lab.release()
        L.release()
        localMean.release()
        epsilon.release()
        Lplus.release()
        gain.release()
        alphaU8.release()
        for (c in channels) c.release()
        corrected.release()
        labChannels.forEach { it.release() }

        return blended
    }

    // -----------------------------
    // Contour helpers
    // -----------------------------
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
        // return a clone to avoid caller holding reference to the list's Mats which may be released
        return largestContour?.let { MatOfPoint(*it.toArray()) }
    }

    private fun calculateShadowData(
        contour: MatOfPoint,
        mask: Mat,
        processTime: Long,
        roiOffset: Rect?
    ): ShadowData {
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
            solidity,
            circularity,
            (area / 10000.0).toFloat()
        )
        hull.release()

        val outMask = mask.clone()
        // clone contour to ensure ownership independent of caller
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

    // -----------------------------
    // Helpers: ImageProxy -> Bitmap (NV21 conversion)
    // -----------------------------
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

        // copy Y
        yBuffer.get(nv21, 0, ySize)

        // Interleave VU for NV21 from U and V planes
        // Account for rowStride and pixelStride
        val chromaRowStride = uPlane.rowStride
        val chromaPixelStride = uPlane.pixelStride
        var offset = ySize
        val width = image.width
        val height = image.height
        val chromaHeight = height / 2

        val uRow = ByteArray(chromaRowStride)
        val vRow = ByteArray(chromaRowStride)

        uBuffer.rewind()
        vBuffer.rewind()

        for (row in 0 until chromaHeight) {
            uBuffer.get(uRow, 0, chromaRowStride)
            vBuffer.get(vRow, 0, chromaRowStride)
            var col = 0
            while (col < width) {
                // pixelStride can be 1 or 2; handle general case
                val uIndex = col * chromaPixelStride
                val vIndex = col * chromaPixelStride
                if (uIndex < uRow.size && vIndex < vRow.size) {
                    nv21[offset++] = vRow[vIndex]
                    nv21[offset++] = uRow[uIndex]
                } else {
                    // fallback safety
                    if (vRow.isNotEmpty()) nv21[offset++] = vRow[0]
                    if (uRow.isNotEmpty()) nv21[offset++] = uRow[0]
                }
                col += 2 // because we write two bytes per 2 pixels
            }
        }

        return nv21
    }

    // -----------------------------
    // Cleanup / configuration
    // -----------------------------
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
            } catch (e: Exception) {
                Log.w(TAG, "release error: ${e.message}")
            }
            backgroundSubtractor = null
            tfliteInterpreterAny = null
            mediaPipeSegmenter = null
        }
    }

    fun validatePipeline() {
        Log.d(TAG, "Pipeline validation called")
    }
}
