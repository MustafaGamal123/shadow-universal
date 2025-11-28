package com.example.my_project

import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import org.opencv.core.*

class ShadowEngineActivity : AppCompatActivity() {

    private lateinit var overlay: ShadowOverlayView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        overlay = ShadowOverlayView(this)
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)

        val mockCentroid = Point(320.0, 240.0)
        val mockRect = Rect(200, 150, 240, 200)

        val dummyMask = Mat.ones(480, 640, CvType.CV_8UC1)
        val dummyContour = MatOfPoint(
            Point(200.0, 150.0),
            Point(440.0, 150.0),
            Point(440.0, 350.0),
            Point(200.0, 350.0)
        )
        val dummyFeatures = FloatArray(16) { 0.5f }

        val sd = ShadowData(
            mask = dummyMask,
            contour = dummyContour,
            centroid = mockCentroid,
            boundingBox = mockRect,
            area = mockRect.width.toDouble() * mockRect.height,
            features = dummyFeatures,
            timestamp = System.currentTimeMillis(),
            processingTimeMs = 12L,
            roiOffset = null
        )

        overlay.updateShadowData(
            sd,
            listOf(mockCentroid, Point(330.0, 250.0), Point(340.0, 260.0)),
            123.4f
        )
    }
}
