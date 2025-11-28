package com.example.my_project

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc

class PortraitProcessor {

    companion object {
        private const val TAG = "PortraitProcessor"
        private const val TARGET_SIZE = 512  // Standard size for processing
    }

    /**
     * Convert celebrity photo to shadow silhouette
     * @param inputBitmap Photo of celebrity/person
     * @return Processed shadow template or null if failed
     */
    fun convertToShadowTemplate(inputBitmap: Bitmap): ShadowTemplate? {
        return try {
            // Step 1: Load image
            val inputMat = Mat()
            Utils.bitmapToMat(inputBitmap, inputMat)
            
            // Step 2: Resize to standard size
            val resizedMat = Mat()
            val size = Size(TARGET_SIZE.toDouble(), TARGET_SIZE.toDouble())
            Imgproc.resize(inputMat, resizedMat, size)
            
            // Step 3: Convert to grayscale
            val grayMat = Mat()
            Imgproc.cvtColor(resizedMat, grayMat, Imgproc.COLOR_RGBA2GRAY)
            
            // Step 4: Apply threshold to create silhouette
            val binaryMat = Mat()
            Imgproc.threshold(
                grayMat,
                binaryMat,
                0.0,
                255.0,
                Imgproc.THRESH_BINARY + Imgproc.THRESH_OTSU
            )
            
            // Step 5: Find main contour (person outline)
            val contours = mutableListOf<MatOfPoint>()
            val hierarchy = Mat()
            Imgproc.findContours(
                binaryMat,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )
            
            // Find largest contour
            var largestContour: MatOfPoint? = null
            var maxArea = 0.0
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area > maxArea) {
                    maxArea = area
                    largestContour = contour
                }
            }
            
            if (largestContour == null) {
                Log.e(TAG, "No contour found in image")
                return null
            }
            
            // Step 6: Create clean silhouette mask
            val silhouetteMask = Mat.zeros(binaryMat.size(), CvType.CV_8UC1)
            Imgproc.drawContours(
                silhouetteMask,
                listOf(largestContour),
                0,
                Scalar(255.0),
                -1  // Fill contour
            )
            
            // Step 7: Simplify contour (reduce detail)
            val simplifiedContour = MatOfPoint2f()
            val contour2f = MatOfPoint2f(*largestContour.toArray())
            val epsilon = 0.01 * Imgproc.arcLength(contour2f, true)
            Imgproc.approxPolyDP(contour2f, simplifiedContour, epsilon, true)
            
            // Convert back to output bitmap
            val outputBitmap = Bitmap.createBitmap(
                TARGET_SIZE,
                TARGET_SIZE,
                Bitmap.Config.ARGB_8888
            )
            val outputMat = Mat()
            Imgproc.cvtColor(silhouetteMask, outputMat, Imgproc.COLOR_GRAY2RGBA)
            Utils.matToBitmap(outputMat, outputBitmap)
            
            // Clean up
            inputMat.release()
            resizedMat.release()
            grayMat.release()
            binaryMat.release()
            hierarchy.release()
            silhouetteMask.release()
            outputMat.release()
            contour2f.release()
            simplifiedContour.release()
            contours.forEach { it.release() }
            
            ShadowTemplate(
                bitmap = outputBitmap,
                contour = largestContour,
                area = maxArea,
                name = "Celebrity Template"
            )
            
        } catch (e: Exception) {
            Log.e(TAG, "Error converting to shadow: ${e.message}")
            null
        }
    }

    /**
     * Calculate similarity between user's shadow and template
     * @param userContour User's current shadow contour
     * @param templateContour Celebrity template contour
     * @return Similarity score (0.0 to 1.0)
     */
    fun calculateSimilarity(
        userContour: MatOfPoint,
        templateContour: MatOfPoint
    ): Float {
        return try {
            // Use Hu Moments for shape matching
            val userMoments = Imgproc.moments(userContour)
            val templateMoments = Imgproc.moments(templateContour)
            
            val userHu = Mat()
            val templateHu = Mat()
            Imgproc.HuMoments(userMoments, userHu)
            Imgproc.HuMoments(templateMoments, templateHu)
            
            // Calculate distance between Hu moments
            var totalDiff = 0.0
            for (i in 0 until 7) {
                val diff = Math.abs(
                    userHu.get(i, 0)[0] - templateHu.get(i, 0)[0]
                )
                totalDiff += diff
            }
            
            // Convert to similarity score (0-1)
            val similarity = 1.0f / (1.0f + totalDiff.toFloat())
            
            userHu.release()
            templateHu.release()
            
            similarity.coerceIn(0f, 1f)
            
        } catch (e: Exception) {
            Log.e(TAG, "Error calculating similarity: ${e.message}")
            0f
        }
    }
}

/**
 * Data class for shadow template
 */
data class ShadowTemplate(
    val bitmap: Bitmap,
    val contour: MatOfPoint,
    val area: Double,
    val name: String
)