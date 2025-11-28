package com.example.my_project

import android.graphics.PointF
import android.graphics.Rect as AndroidRect
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import kotlin.math.sqrt

/**

 * Data class representing comprehensive shadow detection results
 */
data class ShadowData(
    val mask: Mat,
    val contour: MatOfPoint,
    val centroid: Point,
    val boundingBox: Rect, // OpenCV Rect
    val area: Double,
    val features: FloatArray,
    val timestamp: Long,
    val processingTimeMs: Long = 0,
    val roiOffset: Rect? = null
) {
    /**

     * Release OpenCV resources
     */
    fun release() {
        try {
            mask.release()
            contour.release()
        } catch (_: Exception) {}
    }

    /**

     * Calculate movement speed between two centroids
     */
    fun calculateSpeed(previousCentroid: Point?, deltaTime: Long): Float {
        if (previousCentroid == null || deltaTime == 0L) return 0f
        val dx = centroid.x - previousCentroid.x
        val dy = centroid.y - previousCentroid.y
        return (sqrt(dx * dx + dy * dy) / deltaTime * 1000).toFloat()
    }

    /**

     * Convert OpenCV Point → Android PointF
     */
    fun getCentroidAsPointF(): PointF {
        return PointF(centroid.x.toFloat(), centroid.y.toFloat())
    }

    /**

     * Convert bounding box → Android Rect
     */
    fun getBoundingBoxAsAndroidRect(): AndroidRect {
        return AndroidRect(
            boundingBox.x,
            boundingBox.y,
            boundingBox.x + boundingBox.width,
            boundingBox.y + boundingBox.height
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as ShadowData
        return timestamp == other.timestamp
    }

    override fun hashCode(): Int = timestamp.hashCode()
}
