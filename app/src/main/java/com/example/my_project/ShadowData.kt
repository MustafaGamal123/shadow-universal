package com.example.my_project

import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Rect as AndroidRect
import kotlin.math.sqrt

/**
 * Carries every result produced by one frame of the Shadow Core pipeline.
 * All types are Android-native (PointF / RectF) — safe to pass to the UI thread.
 */
data class ShadowData(

    // ── Geometry ──────────────────────────────────────────────────────────────
    /** Detected shadow contour polygons mapped to screen coordinates. */
    val contours: List<List<PointF>> = emptyList(),

    /** Union bounding box of all shadow blobs in screen coordinates. */
    val boundingBox: RectF? = null,

    /** Centroid of the dominant (largest) shadow blob. */
    val centroid: PointF? = null,

    // ── Metrics ───────────────────────────────────────────────────────────────
    val totalArea:       Double = 0.0,
    val maxBlobArea:     Double = 0.0,
    val blobCount:       Int    = 0,
    val shadowIntensity: Double = 0.0,

    /** Confidence score 0–1 produced by the MOG2 + HSV pipeline. */
    val confidence: Float = 0f,

    // ── Frame metadata ────────────────────────────────────────────────────────
    val timestamp:       Long = 0L,
    val processingTimeMs: Long = 0L,
    val frameIndex:      Long = 0L,
    val imageWidth:      Int  = 0,
    val imageHeight:     Int  = 0,

    /**
     * True while the MOG2 background model is still warming up
     * (first ~60 frames). Detection accuracy is lower during this window.
     */
    val isLearning: Boolean = false

) {
    val isEmpty: Boolean get() = contours.isEmpty()

    fun getCentroidAsPointF(): PointF? = centroid

    fun getBoundingBoxAsAndroidRect(): AndroidRect? = boundingBox?.let { r ->
        AndroidRect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
    }

    /**
     * Centroid movement speed in px/s relative to [previousCentroid].
     * @param deltaTimeMs elapsed time in milliseconds between the two frames
     */
    fun calculateSpeed(previousCentroid: PointF?, deltaTimeMs: Long): Float {
        if (previousCentroid == null || deltaTimeMs == 0L || centroid == null) return 0f
        val dx = centroid.x - previousCentroid.x
        val dy = centroid.y - previousCentroid.y
        return (sqrt((dx * dx + dy * dy).toDouble()) / deltaTimeMs * 1000.0).toFloat()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShadowData) return false
        return frameIndex == other.frameIndex && timestamp == other.timestamp
    }
    override fun hashCode(): Int = 31 * frameIndex.hashCode() + timestamp.hashCode()
}