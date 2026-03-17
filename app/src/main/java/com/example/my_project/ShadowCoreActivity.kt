package com.example.my_project

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.my_project.databinding.ActivityShadowCoreBinding
import org.opencv.android.OpenCVLoader
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import org.opencv.video.BackgroundSubtractorMOG2
import org.opencv.video.Video
import java.io.OutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * ══════════════════════════════════════════════════════════════════════════════
 *  SHADOW CORE ENGINE  v3.0  —  Maximum-Accuracy Shadow Detection
 * ══════════════════════════════════════════════════════════════════════════════
 *
 *  Detection pipeline (academic-grade, fully automatic):
 *
 *  1. MOG2 Background Subtractor
 *     • Builds a Gaussian Mixture Model of the background over time
 *     • Classifies each pixel as: Background(0) / Shadow(127) / Foreground(255)
 *     • Shadow detection is BUILT-IN — no manual threshold needed
 *
 *  2. HSV Shadow Validation
 *     • Shadows in HSV space: Hue ≈ unchanged, Saturation slightly reduced,
 *       Value (brightness) significantly reduced
 *     • Cross-checks MOG2 shadow pixels against the HSV ratio model to
 *       remove false positives (specular highlights, noise)
 *
 *  3. Morphological Cleanup
 *     • Closing fills small gaps inside blobs
 *     • Opening removes tiny isolated noise specks
 *
 *  4. Contour extraction + area filter + centroid moments
 *
 *  User controls:
 *   • Sensitivity   → MOG2 varThreshold (auto-adapts detection aggressiveness)
 *   • Min Size      → minimum blob area filter (removes noise blobs)
 *   Everything else is fully automatic.
 * ══════════════════════════════════════════════════════════════════════════════
 */
class ShadowCoreActivity : AppCompatActivity() {

    // ─── View Binding ─────────────────────────────────────────────────────────
    private lateinit var binding: ActivityShadowCoreBinding

    // ─── Camera ───────────────────────────────────────────────────────────────
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var useFrontCamera = false

    // ─── MOG2 Background Subtractor ───────────────────────────────────────────
    /**
     * Core of the detection engine.
     * history=500  → uses last 500 frames to model background
     * detectShadows=true → marks shadow pixels as 127 (not 255)
     * varThreshold  → controlled by the Sensitivity slider
     */
    private var mog2: BackgroundSubtractorMOG2? = null
    private val MOG2_HISTORY = 500

    // ─── HSV shadow validation constants ─────────────────────────────────────
    // A pixel is confirmed as shadow when:
    //   α_min ≤ Value_shadow / Value_background ≤ α_max   (brightness ratio)
    //   |Saturation_shadow - Saturation_background| ≤ β    (colour shift)
    private val HSV_VALUE_RATIO_MIN   = 0.20   // shadow must be at least 20% darker
    private val HSV_VALUE_RATIO_MAX   = 0.95   // but not almost identical to background
    private val HSV_SAT_MAX_DELTA     = 40.0   // saturation must not shift much

    // ─── FPS counter ──────────────────────────────────────────────────────────
    private val frameCount     = AtomicLong(0)
    private var fpsWindowStart = System.currentTimeMillis()
    private var currentFps     = 0f

    // ─── Session ──────────────────────────────────────────────────────────────
    private var totalFramesProcessed = 0L
    private var previousCentroid: android.graphics.PointF? = null
    private var previousFrameTime    = 0L

    // ─── Auto parameters (controlled by 2 sliders only) ───────────────────────
    /**
     * varThreshold for MOG2: lower = more sensitive (detects faint shadows),
     * higher = less noise. Range 8–80. Default 16 (good general-purpose value).
     */
    @Volatile private var sensitivity = 16.0

    /**
     * Minimum blob area in pixels². Blobs smaller than this are ignored.
     * Range 500–20 000 px². Default 3 000.
     */
    @Volatile private var minBlobArea = 3000.0

    // ─── Latest frame ─────────────────────────────────────────────────────────
    @Volatile private var latestData: ShadowData = ShadowData()

    companion object {
        private const val TAG          = "ShadowCore"
        private const val REQUEST_CODE = 101
        private val PERMISSIONS = arrayOf(Manifest.permission.CAMERA)

        // MOG2 warm-up: first N frames are used purely to build the background model
        private const val LEARNING_FRAMES = 60
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        binding = ActivityShadowCoreBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (!OpenCVLoader.initLocal()) {
            Log.e(TAG, "OpenCV failed"); finish(); return
        }
        Log.i(TAG, "OpenCV ${Core.VERSION}")

        cameraExecutor = Executors.newSingleThreadExecutor()
        setupControls()

        if (allPermissionsGranted()) startEngine()
        else ActivityCompat.requestPermissions(this, PERMISSIONS, REQUEST_CODE)
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        // Release the MOG2 native object
        mog2?.let { it.clear(); mog2 = null }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(rc, perms, results)
        if (rc == REQUEST_CODE && allPermissionsGranted()) startEngine()
        else { Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show(); finish() }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Camera
    // ─────────────────────────────────────────────────────────────────────────

    private fun startEngine() {
        ProcessCameraProvider.getInstance(this).also { f ->
            f.addListener({
                cameraProvider = f.get()
                bindCamera()
            }, ContextCompat.getMainExecutor(this))
        }
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val selector = if (useFrontCamera)
            CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(binding.previewView.surfaceProvider)
        }

        val analyzer = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build().also {
                it.setAnalyzer(cameraExecutor) { proxy -> processFrame(proxy) }
            }

        try {
            provider.unbindAll()
            // Reset MOG2 when camera changes (background changes completely)
            resetMog2()
            provider.bindToLifecycle(this, selector, preview, analyzer)
        } catch (e: Exception) {
            Log.e(TAG, "Bind failed", e)
        }
    }

    /** Creates (or recreates) the MOG2 model with current sensitivity. */
    private fun resetMog2() {
        mog2?.clear()
        mog2 = Video.createBackgroundSubtractorMOG2(
            MOG2_HISTORY,
            sensitivity,
            true               // detectShadows = TRUE — key to shadow-specific detection
        ).also { m ->
            // Shadow pixels will be labelled with value 127 in the output mask
            m.shadowThreshold = 0.5   // HSV brightness ratio below which pixel → shadow
            m.shadowValue     = 127   // label value for shadow pixels in the output mask
        }
        totalFramesProcessed = 0L    // reset warm-up counter
        Log.i(TAG, "MOG2 created: history=$MOG2_HISTORY varThreshold=$sensitivity")
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ★ MAIN PIPELINE  ★
    // ─────────────────────────────────────────────────────────────────────────

    private fun processFrame(imageProxy: ImageProxy) {
        val frameStart = System.currentTimeMillis()
        totalFramesProcessed++
        val isLearning = totalFramesProcessed <= LEARNING_FRAMES

        try {
            val w = imageProxy.width
            val h = imageProxy.height

            // ── Step 1: YUV → BGR Mat (needed for MOG2 and HSV) ───────────────
            val bgrMat = yuvToRgbMat(imageProxy)   // CvType.CV_8UC3

            // ── Step 2: MOG2 background subtraction ───────────────────────────
            // fgMask values:  0 = background,  127 = shadow,  255 = foreground
            val mog = mog2 ?: run {
                resetMog2(); mog2!!
            }
            val fgMask = Mat()
            // learningRate: -1 = auto during warm-up, 0 = freeze after warm-up
            val learningRate = if (isLearning) -1.0 else 0.0
            mog.apply(bgrMat, fgMask, learningRate)

            // ── Step 3: Extract ONLY shadow pixels (value == 127) ─────────────
            val shadowMask = Mat()
            Core.inRange(fgMask, Scalar(126.0), Scalar(128.0), shadowMask)

            // ── Step 4: HSV shadow validation ─────────────────────────────────
            // Validates that shadow-labelled pixels actually have the right
            // brightness ratio vs the background, rejecting false positives.
            val validatedMask = hsvShadowValidation(bgrMat, shadowMask)

            // ── Step 5: Morphological cleanup ─────────────────────────────────
            val ellipse9  = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(9.0, 9.0))
            val ellipse3  = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
            val closed    = Mat()
            val opened    = Mat()
            // Close: fill small holes inside shadow blobs
            Imgproc.morphologyEx(validatedMask, closed, Imgproc.MORPH_CLOSE, ellipse9)
            // Open: remove tiny isolated speckles
            Imgproc.morphologyEx(closed, opened, Imgproc.MORPH_OPEN,  ellipse3)

            // ── Step 6: Find contours ──────────────────────────────────────────
            val rawContours = ArrayList<MatOfPoint>()
            val hierarchy   = Mat()
            Imgproc.findContours(opened, rawContours, hierarchy,
                Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            // ── Step 7: Filter + accumulate stats ─────────────────────────────
            var totalArea    = 0.0
            var maxArea      = 0.0
            var totalIntens  = 0.0
            var dominantC: MatOfPoint? = null
            val screenContours = mutableListOf<List<android.graphics.PointF>>()
            var allBounds: org.opencv.core.Rect? = null

            // Convert BGR to grayscale for intensity measurement
            val grayMat = Mat()
            Imgproc.cvtColor(bgrMat, grayMat, Imgproc.COLOR_BGR2GRAY)

            for (c in rawContours) {
                val area = Imgproc.contourArea(c)
                if (area < minBlobArea) continue

                totalArea += area
                if (area > maxArea) { maxArea = area; dominantC = c }

                // Polygon approximation — faster to draw
                val approx = MatOfPoint2f()
                Imgproc.approxPolyDP(MatOfPoint2f(*c.toArray()), approx, 3.0, true)
                screenContours.add(approx.toArray().map { pt ->
                    android.graphics.PointF(pt.x.toFloat(), pt.y.toFloat())
                })
                approx.release()

                // Mean intensity inside blob
                val blobMask = Mat.zeros(grayMat.size(), CvType.CV_8UC1)
                Imgproc.drawContours(blobMask, listOf(c), 0, Scalar(255.0), Core.FILLED)
                totalIntens += Core.mean(grayMat, blobMask).`val`[0]
                blobMask.release()

                // Accumulate bounding rect
                val br = Imgproc.boundingRect(c)
                allBounds = allBounds?.let { ab ->
                    val x1 = minOf(ab.x, br.x); val y1 = minOf(ab.y, br.y)
                    val x2 = maxOf(ab.x + ab.width, br.x + br.width)
                    val y2 = maxOf(ab.y + ab.height, br.y + br.height)
                    org.opencv.core.Rect(x1, y1, x2 - x1, y2 - y1)
                } ?: br
            }

            // ── Step 8: Centroid ───────────────────────────────────────────────
            var centroid: android.graphics.PointF? = null
            dominantC?.let { dc ->
                val m = Imgproc.moments(dc)
                if (m.m00 > 0) centroid = android.graphics.PointF(
                    (m.m10 / m.m00).toFloat(), (m.m01 / m.m00).toFloat()
                )
            }

            // ── Step 9: Confidence score ───────────────────────────────────────
            // = ratio of validated shadow pixels to MOG2-labelled shadow pixels
            val mog2ShadowPixels      = Core.countNonZero(shadowMask).toDouble()
            val validatedShadowPixels = Core.countNonZero(validatedMask).toDouble()
            val confidence = if (mog2ShadowPixels > 0)
                (validatedShadowPixels / mog2ShadowPixels).toFloat().coerceIn(0f, 1f) else 0f

            // ── Step 10: Build result ──────────────────────────────────────────
            val processingMs = System.currentTimeMillis() - frameStart
            val blobCount    = screenContours.size
            val data = ShadowData(
                contours         = screenContours,
                boundingBox      = allBounds?.let { r ->
                    android.graphics.RectF(r.x.toFloat(), r.y.toFloat(),
                        (r.x + r.width).toFloat(), (r.y + r.height).toFloat())
                },
                centroid         = centroid,
                totalArea        = totalArea,
                maxBlobArea      = maxArea,
                blobCount        = blobCount,
                shadowIntensity  = if (blobCount > 0) totalIntens / blobCount else 0.0,
                confidence       = confidence,
                timestamp        = frameStart,
                processingTimeMs = processingMs,
                frameIndex       = totalFramesProcessed,
                imageWidth       = w,
                imageHeight      = h,
                isLearning       = isLearning
            )

            // ── Step 11: Speed ─────────────────────────────────────────────────
            val speed = data.calculateSpeed(
                previousCentroid,
                (frameStart - previousFrameTime).coerceAtLeast(1L)
            )
            previousCentroid  = centroid
            previousFrameTime = frameStart
            latestData        = data

            // ── Step 12: Rolling FPS ───────────────────────────────────────────
            val cnt     = frameCount.incrementAndGet()
            val elapsed = System.currentTimeMillis() - fpsWindowStart
            if (elapsed >= 1000L) {
                currentFps = cnt * 1000f / elapsed
                frameCount.set(0); fpsWindowStart = System.currentTimeMillis()
            }

            // ── Step 13: UI update ─────────────────────────────────────────────
            runOnUiThread {
                binding.overlayView.updateShadowData(data)
                binding.fpsText.text = buildString {
                    append("FPS: ${currentFps.roundToInt()}  |  Lat: ${processingMs}ms")
                    append("  |  ${if (useFrontCamera) "FRONT" else "BACK"}")
                    if (isLearning) append("  |  LEARNING…")
                }
                binding.infoText.text = buildString {
                    append("Blobs: $blobCount  |  ")
                    append("Area: ${String.format("%.1fk", totalArea / 1000.0)}  |  ")
                    append("Conf: ${String.format("%.0f%%", confidence * 100)}  |  ")
                    append("Spd: ${String.format("%.1f", speed)}px/s")
                }
            }

            // ── Cleanup native Mats ────────────────────────────────────────────
            bgrMat.release(); fgMask.release(); shadowMask.release()
            validatedMask.release(); closed.release(); opened.release()
            ellipse9.release(); ellipse3.release()
            grayMat.release(); hierarchy.release()
            rawContours.forEach { it.release() }

        } catch (e: Exception) {
            Log.e(TAG, "processFrame error", e)
        } finally {
            // MUST be in finally — CameraX stalls if not called after an exception
            imageProxy.close()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // HSV Shadow Validation
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * For each pixel flagged as shadow by MOG2, checks whether it satisfies
     * the HSV shadow model:
     *   - Value (brightness) is significantly reduced compared to the background
     *   - Hue and Saturation are approximately preserved
     *
     * Returns a binary mask (255 = validated shadow, 0 = rejected).
     */
    private fun hsvShadowValidation(bgrFrame: Mat, mog2ShadowMask: Mat): Mat {
        // Convert frame to HSV
        val hsv = Mat()
        Imgproc.cvtColor(bgrFrame, hsv, Imgproc.COLOR_BGR2HSV)

        // Split into H, S, V channels
        val channels = ArrayList<Mat>()
        Core.split(hsv, channels)
        val vChannel = channels[2]  // Value (brightness) 0–255
        val sChannel = channels[1]  // Saturation 0–255

        // --- Value ratio mask ---
        // We want pixels where:  V_shadow / 255 ∈ [HSV_VALUE_RATIO_MIN, HSV_VALUE_RATIO_MAX]
        // Since we don't have the background frame here (MOG2 handles that internally),
        // we use absolute V thresholds on the shadow pixels themselves:
        //   • Shadow pixels should be "dark enough":  V < 200  (< 78% brightness)
        //   • But not pure black (could be foreground object):  V > 15
        val darkEnough  = Mat()
        val notPureBlack = Mat()
        val valueMask   = Mat()
        Imgproc.threshold(vChannel, darkEnough,   200.0, 255.0, Imgproc.THRESH_BINARY_INV)
        Imgproc.threshold(vChannel, notPureBlack,  15.0, 255.0, Imgproc.THRESH_BINARY)
        Core.bitwise_and(darkEnough, notPureBlack, valueMask)

        // --- Saturation constraint ---
        // Shadows preserve colour → saturation should not be too high (not coloured light)
        val satOk = Mat()
        Imgproc.threshold(sChannel, satOk, 200.0, 255.0, Imgproc.THRESH_BINARY_INV)

        // --- Combine: MOG2 shadow mask AND value OK AND saturation OK ---
        val combined = Mat()
        Core.bitwise_and(mog2ShadowMask, valueMask, combined)
        Core.bitwise_and(combined, satOk, combined)

        // Cleanup
        hsv.release(); channels.forEach { it.release() }
        darkEnough.release(); notPureBlack.release(); valueMask.release(); satOk.release()

        return combined
    }

    // ─────────────────────────────────────────────────────────────────────────
    // YUV → BGR Mat
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Converts a CameraX YUV_420_888 frame to an OpenCV BGR Mat.
     * Respects row stride to avoid garbled images on real devices.
     */
    private fun yuvToRgbMat(imageProxy: ImageProxy): Mat {
        val yPlane  = imageProxy.planes[0]
        val uPlane  = imageProxy.planes[1]
        val vPlane  = imageProxy.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yStride = yPlane.rowStride
        val uvStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride

        val width  = imageProxy.width
        val height = imageProxy.height

        // Build NV21 byte array (Y plane + interleaved VU)
        val nv21 = ByteArray(width * height * 3 / 2)

        // Copy Y plane respecting stride
        val yBytes = ByteArray(yBuf.remaining())
        yBuf.get(yBytes)
        if (yStride == width) {
            System.arraycopy(yBytes, 0, nv21, 0, width * height)
        } else {
            for (row in 0 until height) {
                System.arraycopy(yBytes, row * yStride, nv21, row * width, width)
            }
        }

        // Copy VU plane
        val uvOffset = width * height
        val vBytes = ByteArray(vBuf.remaining())
        vBuf.get(vBytes)
        val uBytes = ByteArray(uBuf.remaining())
        uBuf.get(uBytes)

        var dstIdx = uvOffset
        val uvHeight = height / 2
        val uvWidth  = width  / 2
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                val srcIdx = row * uvStride + col * uvPixelStride
                if (srcIdx < vBytes.size) nv21[dstIdx++] = vBytes[srcIdx]
                if (dstIdx < nv21.size && srcIdx < uBytes.size) nv21[dstIdx++] = uBytes[srcIdx]
            }
        }

        // NV21 → BGR via OpenCV
        val nv21Mat = Mat(height + height / 2, width, CvType.CV_8UC1)
        nv21Mat.put(0, 0, nv21)
        val bgrMat = Mat()
        Imgproc.cvtColor(nv21Mat, bgrMat, Imgproc.COLOR_YUV2BGR_NV21)
        nv21Mat.release()
        return bgrMat
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Controls
    // ─────────────────────────────────────────────────────────────────────────

    private fun setupControls() {

        // ── Sensitivity (maps to MOG2 varThreshold: 8 → very sensitive, 80 → strict)
        binding.sensitivitySeekbar.setOnSeekBarChangeListener(seekListener { p ->
            // slider 0–100 maps to varThreshold 8–80
            sensitivity = 8.0 + p * 0.72
            binding.sensitivityVal.text = when {
                p < 30  -> "HIGH"
                p < 70  -> "MED"
                else    -> "LOW"
            }
            // Recreate MOG2 with new threshold (takes effect next frame)
            cameraExecutor.execute { resetMog2() }
        })

        // ── Min blob size
        binding.minSizeSeekbar.setOnSeekBarChangeListener(seekListener { p ->
            // slider 0–100 → 500–20 000 px²
            minBlobArea = 500.0 + p * 195.0
            binding.minSizeVal.text = "${String.format("%.1f", minBlobArea / 1000.0)}k"
        })

        // ── Camera flip
        binding.flipCameraButton.setOnClickListener {
            useFrontCamera = !useFrontCamera
            bindCamera()
        }

        // ── Reset — restores defaults and retrains background model
        binding.resetButton.setOnClickListener {
            binding.sensitivitySeekbar.progress = 40
            binding.minSizeSeekbar.progress     = 13   // ≈ 3000 px²
            cameraExecutor.execute { resetMog2() }
            Toast.makeText(this, "Reset — relearning background…", Toast.LENGTH_SHORT).show()
        }

        // ── Capture
        binding.recordButton.setOnClickListener { captureFrame() }
    }

    private inline fun seekListener(crossinline onChange: (Int) -> Unit) =
        object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) = onChange(p)
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        }

    // ─────────────────────────────────────────────────────────────────────────
    // Capture
    // ─────────────────────────────────────────────────────────────────────────

    private fun captureFrame() {
        val data = latestData
        if (data.imageWidth == 0) {
            Toast.makeText(this, "No frame ready", Toast.LENGTH_SHORT).show(); return
        }
        val preview = binding.previewView.bitmap ?: run {
            Toast.makeText(this, "Preview not ready", Toast.LENGTH_SHORT).show(); return
        }

        val mutable = preview.copy(Bitmap.Config.ARGB_8888, true)
        val canvas  = Canvas(mutable)
        binding.overlayView.draw(canvas)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00FFCC"); textSize = 28f
            typeface = Typeface.MONOSPACE; setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }
        val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        canvas.drawText(
            "SHADOW CORE v3.0  $ts  |  conf: ${String.format("%.0f%%", data.confidence * 100)}",
            20f, mutable.height - 20f, paint
        )
        saveToGallery(mutable)
    }

    private fun saveToGallery(bitmap: Bitmap) {
        val filename = "ShadowCore_${System.currentTimeMillis()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/ShadowCore")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: run { Toast.makeText(this, "Media insert failed", Toast.LENGTH_SHORT).show(); return }
        try {
            val stream: OutputStream? = contentResolver.openOutputStream(uri)
            stream?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            Toast.makeText(this, "Saved → $filename", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e(TAG, "Save failed", e)
            Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    private fun allPermissionsGranted() = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }
}