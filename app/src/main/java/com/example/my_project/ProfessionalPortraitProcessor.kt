package com.example.my_project

import android.content.Context
import android.graphics.*
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.tasks.await

object ProfessionalPortraitProcessor {

    suspend fun createPortraitEffect(
        context: Context,
        original: Bitmap,
        config: PortraitConfig
    ): Bitmap {

        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()

        val segmenter = Segmentation.getClient(options)
        val maskObj = segmenter.process(InputImage.fromBitmap(original, 0)).await()
        val mask = maskObj.buffer

        val w = original.width
        val h = original.height

        val processed = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(processed)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // ارسم الصورة الأصلية أولًا
        canvas.drawBitmap(original, 0f, 0f, null)

        // إنشاء هالة بيضاء حول الشخص
        val haloPixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val alpha = mask.getFloat(idx * 4)
                if (alpha > config.confidenceThreshold) {
                    for (dy in -4..4) {
                        for (dx in -4..4) {
                            val nx = x + dx
                            val ny = y + dy
                            if (nx in 0 until w && ny in 0 until h) {
                                val nidx = ny * w + nx
                                haloPixels[nidx] = Color.argb(100, 255, 255, 255)
                            }
                        }
                    }
                }
            }
        }
        val haloBitmap = Bitmap.createBitmap(haloPixels, w, h, Bitmap.Config.ARGB_8888)
        canvas.drawBitmap(haloBitmap, 0f, 0f, null)
        haloBitmap.recycle()

        // إنشاء ظل الشخص فقط بدون التأثير على الخلفية
        val shadowBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val shadowCanvas = Canvas(shadowBitmap)
        val paintShadow = Paint(Paint.ANTI_ALIAS_FLAG)
        paintShadow.colorFilter = PorterDuffColorFilter(Color.rgb(50, 50, 50), PorterDuff.Mode.SRC_IN)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val alpha = mask.getFloat(idx * 4)
                if (alpha > config.confidenceThreshold) {
                    shadowBitmap.setPixel(x, y, Color.argb(255, 50, 50, 50))
                } else {
                    shadowBitmap.setPixel(x, y, 0x00000000)
                }
            }
        }

        // ارسم الظل فوق الشخص فقط باستخدام PorterDuff
        canvas.drawBitmap(shadowBitmap, 0f, 0f, paintShadow)
        shadowBitmap.recycle()

        return processed
    }
}
