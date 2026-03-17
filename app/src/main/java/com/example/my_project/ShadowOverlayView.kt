package com.example.my_project

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Transparent overlay drawn on top of the CameraX PreviewView.
 *
 * Draws:
 *  • Filled + outlined shadow contours
 *  • Dashed bounding box with label
 *  • Centroid crosshair
 *  • Animated scan line + corner HUD frame
 *  • Confidence ring gauge (bottom-right)
 *  • "LEARNING" pulse banner while MOG2 warms up
 *  • Optional draggable bitmap shadow layer
 */
class ShadowOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    // ── Detection state ───────────────────────────────────────────────────────
    @Volatile private var shadowData: ShadowData = ShadowData()

    // ── Bitmap drag layer ─────────────────────────────────────────────────────
    private var shadowBitmap: Bitmap? = null
    private val bitmapMatrix  = Matrix()
    private var bitmapPosX    = 0f
    private var bitmapPosY    = 0f
    private var bitmapScale   = 1f
    private var bitmapRotation = 0f
    private var lastTouchX    = 0f
    private var lastTouchY    = 0f
    private var isDragging    = false

    // ── Autonomous animation ──────────────────────────────────────────────────
    private var autonomousAnimator: ValueAnimator? = null
    var isAutonomousRunning = false
        private set

    // ── Scan-line ─────────────────────────────────────────────────────────────
    private var scanY = 0f

    // ── Learning pulse ────────────────────────────────────────────────────────
    private var learningAlpha = 255
    private var learningAnimator: ValueAnimator? = null

    // ── Paints ────────────────────────────────────────────────────────────────
    private val contourFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2200FFCC"); style = Paint.Style.FILL
    }
    private val contourStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FFCC"); style = Paint.Style.STROKE
        strokeWidth = 3f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val bboxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF6600"); style = Paint.Style.STROKE
        strokeWidth = 2f; pathEffect = DashPathEffect(floatArrayOf(12f, 6f), 0f)
    }
    private val centroidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF3366"); style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2f
    }
    private val scanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3300FFCC"); style = Paint.Style.STROKE; strokeWidth = 1f
    }
    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FFCC"); style = Paint.Style.STROKE
        strokeWidth = 4f; strokeCap = Paint.Cap.SQUARE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND
    }
    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FFCC"); textSize = 26f; typeface = Typeface.MONOSPACE
    }
    private val learningPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFAA00"); textSize = 34f
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 200 }

    // ── Reusable objects ──────────────────────────────────────────────────────
    private val contourPath = Path()
    private val scaledRect  = RectF()

    // ─────────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────────

    fun updateShadowData(data: ShadowData) {
        shadowData = data
        // Start learning pulse if needed
        if (data.isLearning && learningAnimator == null) startLearningPulse()
        else if (!data.isLearning) stopLearningPulse()
        postInvalidate()
    }

    fun setShadowBitmap(bmp: Bitmap) {
        shadowBitmap = bmp
        bitmapPosX   = width / 2f
        bitmapPosY   = height / 2f
        val maxDim   = max(bmp.width, bmp.height)
        bitmapScale  = if (maxDim > width / 2) (width / 2f) / maxDim else 1f
        invalidate()
    }

    fun startAutonomousMotion() {
        if (isAutonomousRunning) return
        isAutonomousRunning = true
        autonomousAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 800L; repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                bitmapPosX    += (Random.nextFloat() - 0.5f) * 20f
                bitmapPosY    += (Random.nextFloat() - 0.5f) * 20f
                bitmapRotation += (Random.nextFloat() - 0.5f) * 4f
                clampBitmapPosition(); invalidate()
            }
            start()
        }
    }

    fun stopAutonomousMotion() {
        isAutonomousRunning = false
        autonomousAnimator?.cancel(); autonomousAnimator = null
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (shadowBitmap == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x; lastTouchY = event.y
                isDragging = true; stopAutonomousMotion(); return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    bitmapPosX += event.x - lastTouchX
                    bitmapPosY += event.y - lastTouchY
                    lastTouchX = event.x; lastTouchY = event.y
                    clampBitmapPosition(); invalidate()
                }; return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { isDragging = false; return true }
        }
        return super.onTouchEvent(event)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Draw
    // ─────────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val data = shadowData

        drawScanLine(canvas)
        drawCornerFrame(canvas)

        if (!data.isEmpty) {
            val sx = width.toFloat()  / data.imageWidth.coerceAtLeast(1)
            val sy = height.toFloat() / data.imageHeight.coerceAtLeast(1)
            drawContours(canvas, data, sx, sy)
            drawBoundingBox(canvas, data, sx, sy)
            drawCentroid(canvas, data, sx, sy)
        }

        drawConfidenceRing(canvas, data)

        if (data.isLearning) drawLearningBanner(canvas)

        // Draggable bitmap layer
        shadowBitmap?.let { bmp ->
            bitmapMatrix.reset()
            bitmapMatrix.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
            bitmapMatrix.postScale(bitmapScale, bitmapScale)
            bitmapMatrix.postRotate(bitmapRotation)
            bitmapMatrix.postTranslate(bitmapPosX, bitmapPosY)
            canvas.drawBitmap(bmp, bitmapMatrix, bitmapPaint)
        }

        scanY = (scanY + 4f) % height.coerceAtLeast(1)
        postInvalidateDelayed(16)
    }

    // ─── Draw helpers ─────────────────────────────────────────────────────────

    private fun drawContours(canvas: Canvas, data: ShadowData, sx: Float, sy: Float) {
        data.contours.forEach { pts ->
            if (pts.size < 3) return@forEach
            contourPath.reset()
            contourPath.moveTo(pts[0].x * sx, pts[0].y * sy)
            for (i in 1 until pts.size) contourPath.lineTo(pts[i].x * sx, pts[i].y * sy)
            contourPath.close()
            canvas.drawPath(contourPath, contourFillPaint)
            canvas.drawPath(contourPath, contourStrokePaint)
        }
    }

    private fun drawBoundingBox(canvas: Canvas, data: ShadowData, sx: Float, sy: Float) {
        val r = data.boundingBox ?: return
        scaledRect.set(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy)
        canvas.drawRect(scaledRect, bboxPaint)
        hudTextPaint.textSize = 22f
        val conf = String.format("%.0f%%", data.confidence * 100)
        canvas.drawText(
            "SHADOW  ${data.blobCount}  [$conf]",
            scaledRect.left + 6f,
            (scaledRect.top - 8f).coerceAtLeast(32f),
            hudTextPaint
        )
    }

    private fun drawCentroid(canvas: Canvas, data: ShadowData, sx: Float, sy: Float) {
        val c = data.centroid ?: return
        val cx = c.x * sx; val cy = c.y * sy; val arm = 20f
        canvas.drawLine(cx - arm, cy, cx + arm, cy, centroidPaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, centroidPaint)
        canvas.drawCircle(cx, cy, 5f, centroidPaint)
    }

    private fun drawConfidenceRing(canvas: Canvas, data: ShadowData) {
        val radius = 50f
        val cx = width  - radius - 20f
        val cy = height - radius - 110f

        ringPaint.color = Color.parseColor("#33FFFFFF")
        canvas.drawArc(cx-radius, cy-radius, cx+radius, cy+radius, -90f, 360f, false, ringPaint)

        val fraction = data.confidence.coerceIn(0f, 1f)
        ringPaint.color = when {
            fraction < 0.40f -> Color.parseColor("#FF3366")
            fraction < 0.70f -> Color.parseColor("#FFAA00")
            else             -> Color.parseColor("#00FFCC")
        }
        canvas.drawArc(cx-radius, cy-radius, cx+radius, cy+radius,
            -90f, fraction * 360f, false, ringPaint)

        hudTextPaint.textSize  = 20f
        hudTextPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(String.format("%.0f%%", fraction * 100), cx, cy + 7f, hudTextPaint)
        hudTextPaint.textSize = 14f
        canvas.drawText("CONF", cx, cy + 24f, hudTextPaint)
        hudTextPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawLearningBanner(canvas: Canvas) {
        learningPaint.alpha = learningAlpha
        hudTextPaint.textSize = 14f
        val text = "◉  LEARNING BACKGROUND…"
        val x = 20f
        val y = height - 130f
        canvas.drawText(text, x, y, learningPaint)
    }

    private fun drawScanLine(canvas: Canvas) {
        canvas.drawLine(0f, scanY, width.toFloat(), scanY, scanPaint)
    }

    private fun drawCornerFrame(canvas: Canvas) {
        val len = 40f; val pad = 20f
        val w = width.toFloat(); val h = height.toFloat()
        canvas.drawLine(pad, pad, pad+len, pad, cornerPaint)
        canvas.drawLine(pad, pad, pad, pad+len, cornerPaint)
        canvas.drawLine(w-pad, pad, w-pad-len, pad, cornerPaint)
        canvas.drawLine(w-pad, pad, w-pad, pad+len, cornerPaint)
        canvas.drawLine(pad, h-pad, pad+len, h-pad, cornerPaint)
        canvas.drawLine(pad, h-pad, pad, h-pad-len, cornerPaint)
        canvas.drawLine(w-pad, h-pad, w-pad-len, h-pad, cornerPaint)
        canvas.drawLine(w-pad, h-pad, w-pad, h-pad-len, cornerPaint)
    }

    private fun startLearningPulse() {
        learningAnimator = ValueAnimator.ofInt(60, 255).apply {
            duration = 700L; repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { learningAlpha = it.animatedValue as Int; postInvalidate() }
            start()
        }
    }

    private fun stopLearningPulse() {
        learningAnimator?.cancel(); learningAnimator = null
    }

    private fun clampBitmapPosition() {
        val bmp = shadowBitmap ?: return
        val halfW = bmp.width  * bitmapScale / 2f
        val halfH = bmp.height * bitmapScale / 2f
        bitmapPosX = bitmapPosX.coerceIn(halfW, (width  - halfW).coerceAtLeast(halfW))
        bitmapPosY = bitmapPosY.coerceIn(halfH, (height - halfH).coerceAtLeast(halfH))
    }
}