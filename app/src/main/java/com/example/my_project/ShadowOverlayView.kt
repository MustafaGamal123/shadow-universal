package com.example.my_project

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import org.opencv.core.MatOfPoint
import org.opencv.core.Point

class ShadowOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private var shadowData: ShadowData? = null
    private var additionalPoints: List<Point> = emptyList()
    private var shadowAngle: Float = 0f

    private var shadowBitmap: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val matrix = Matrix()

    private var posX = 0f
    private var posY = 0f
    private var scale = 1.0f
    private var rotation = 0f

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false

    private var animator: ValueAnimator? = null
    private var running = false

    fun updateShadowData(data: ShadowData, points: List<Point>, angle: Float) {
        shadowData = data
        additionalPoints = points
        shadowAngle = angle
        invalidate()
    }

    fun setShadowBitmap(bmp: Bitmap) {
        shadowBitmap = bmp
        posX = width / 2f
        posY = height / 2f
        val maxDim = max(bmp.width, bmp.height)
        scale = if (maxDim > width / 2) (width / 2f) / maxDim else 1.0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        shadowData?.let { sd ->
            val rect = RectF(
                sd.boundingBox.x.toFloat(),
                sd.boundingBox.y.toFloat(),
                (sd.boundingBox.x + sd.boundingBox.width).toFloat(),
                (sd.boundingBox.y + sd.boundingBox.height).toFloat()
            )
            canvas.drawRect(rect, paint)
            additionalPoints.forEach { pt ->
                canvas.drawCircle(pt.x.toFloat(), pt.y.toFloat(), 10f, paint)
            }
        }

        shadowBitmap?.let { bmp ->
            matrix.reset()
            matrix.postTranslate(-bmp.width / 2f, -bmp.height / 2f)
            matrix.postScale(scale, scale)
            matrix.postRotate(rotation)
            matrix.postTranslate(posX, posY)
            canvas.drawBitmap(bmp, matrix, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                dragging = true
                stopAutonomousMotion()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val dx = event.x - lastTouchX
                    val dy = event.y - lastTouchY
                    posX += dx
                    posY += dy
                    lastTouchX = event.x
                    lastTouchY = event.y
                    clampPosition()
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun clampPosition() {
        val bmp = shadowBitmap ?: return
        val halfW = bmp.width * scale / 2f
        val halfH = bmp.height * scale / 2f
        posX = min(max(posX, halfW), width - halfW)
        posY = min(max(posY, halfH), height - halfH)
    }

    fun startAutonomousMotion() {
        if (running) return
        running = true
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 800L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                val dx = (Random.nextFloat() - 0.5f) * 20f
                val dy = (Random.nextFloat() - 0.5f) * 20f
                val drot = (Random.nextFloat() - 0.5f) * 4f
                posX += dx
                posY += dy
                rotation += drot
                clampPosition()
                invalidate()
            }
            start()
        }
    }

    fun stopAutonomousMotion() {
        running = false
        animator?.cancel()
        animator = null
    }

    fun isAutonomousRunning(): Boolean = running
}
