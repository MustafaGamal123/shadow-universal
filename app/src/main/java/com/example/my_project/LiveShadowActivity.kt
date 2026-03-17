package com.example.my_project

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LiveShadowActivity: opens CameraX preview and overlays an interactive ShadowOverlayView.
 * Expects EXTRA_SHADOW_URI (string uri) in the Intent.
 */
class LiveShadowActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SHADOW_URI = "extra_shadow_uri"
    }

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: ShadowOverlayView
    private lateinit var toggleAiButton: ImageButton

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "Camera permission required", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live_shadow)

        previewView = findViewById(R.id.previewView)
        overlayView = findViewById(R.id.shadowOverlayView)
        toggleAiButton = findViewById(R.id.toggleAiButton)

        toggleAiButton.setOnClickListener {
            if (overlayView.isAutonomousRunning) {
                overlayView.stopAutonomousMotion()
                toggleAiButton.setImageResource(android.R.drawable.ic_media_play)
            } else {
                overlayView.startAutonomousMotion()
                toggleAiButton.setImageResource(android.R.drawable.ic_media_pause)
            }
        }

        // Load shadow bitmap from Intent extra (asynchronously)
        intent.getStringExtra(EXTRA_SHADOW_URI)?.let { uriStr ->
            val uri = Uri.parse(uriStr)

            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        val bmp = BitmapFactory.decodeStream(stream)

                        withContext(Dispatchers.Main) {
                            overlayView.setShadowBitmap(bmp)

                            // Start autonomous motion by default
                            overlayView.startAutonomousMotion()
                            toggleAiButton.setImageResource(android.R.drawable.ic_media_pause)
                        }
                    }
                } catch (e: Exception) {
                    e.printStackTrace()

                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@LiveShadowActivity,
                            "Failed to load shadow",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        // Request camera permission and start preview
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({

            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val selector = CameraSelector.Builder()
                .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                .build()

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    selector,
                    preview
                )

            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this, "Failed to start camera", Toast.LENGTH_SHORT).show()
            }

        }, ContextCompat.getMainExecutor(this))
    }

    override fun onPause() {
        super.onPause()
        overlayView.stopAutonomousMotion()
    }

    override fun onDestroy() {
        overlayView.stopAutonomousMotion()
        super.onDestroy()
    }
}