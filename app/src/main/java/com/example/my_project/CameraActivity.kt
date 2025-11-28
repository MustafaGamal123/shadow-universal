package com.example.my_project  // غيّر الباكدج حسب مشروعك

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class CameraActivity : AppCompatActivity() {

    private lateinit var captureButton: Button
    private lateinit var uploadButton: Button
    private lateinit var continueButton: Button
    private lateinit var backButton: Button
    private lateinit var portraitOverlay: ImageView

    private var currentPhotoUri: Uri? = null
    private var savedShadowUri: Uri? = null

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) openCamera()
        else Toast.makeText(this, "Camera permission denied", Toast.LENGTH_SHORT).show()
    }

    private val takePicture = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) currentPhotoUri?.let { processImageUri(it) }
        else Toast.makeText(this, "Camera capture failed", Toast.LENGTH_SHORT).show()
    }

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            portraitOverlay.setImageURI(uri)
            processImageUri(uri)
        } else {
            Toast.makeText(this, "No image selected", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)

        captureButton = findViewById(R.id.captureButton)
        uploadButton = findViewById(R.id.uploadButton)
        continueButton = findViewById(R.id.continueButton)
        backButton = findViewById(R.id.backButton)
        portraitOverlay = findViewById(R.id.portraitOverlay)

        continueButton.visibility = View.GONE

        captureButton.setOnClickListener { checkPermissionAndOpenCamera() }
        uploadButton.setOnClickListener { pickImage.launch("image/*") }
        backButton.setOnClickListener { finish() }

        continueButton.setOnClickListener {
            savedShadowUri?.let { uri ->
                val intent = Intent(this, LiveShadowActivity::class.java)
                intent.putExtra(LiveShadowActivity.EXTRA_SHADOW_URI, uri.toString())
                startActivity(intent)
            } ?: Toast.makeText(this, "No shadow image created", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkPermissionAndOpenCamera() {
        when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> openCamera()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> cameraPermission.launch(Manifest.permission.CAMERA)
            else -> openCamera()
        }
    }

    private fun openCamera() {
        val storageDir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        if (storageDir != null && !storageDir.exists()) storageDir.mkdirs()

        val imageFile = File(storageDir, "portrait_${System.currentTimeMillis()}.jpg")
        imageFile.createNewFile()

        currentPhotoUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", imageFile)
        takePicture.launch(currentPhotoUri)
    }

    private fun processImageUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.Default) {
            val bitmap = uriToBitmap(uri) ?: run {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@CameraActivity, "Failed to load image", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            val processedBitmap = applyShadowToPerson(bitmap)
            val shadowUri = saveBitmapToCache(processedBitmap)

            withContext(Dispatchers.Main) {
                if (shadowUri != null) {
                    portraitOverlay.setImageURI(shadowUri)
                    savedShadowUri = shadowUri
                    continueButton.visibility = View.VISIBLE
                } else {
                    Toast.makeText(this@CameraActivity, "Failed to save processed image", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun uriToBitmap(uri: Uri): Bitmap? =
        try {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }

    private fun saveBitmapToCache(bitmap: Bitmap): Uri? =
        try {
            val dir = File(cacheDir, "shadows")
            if (!dir.exists()) dir.mkdirs()
            val file = File.createTempFile("shadow_", ".png", dir)
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (e: Exception) {
            null
        }

    private suspend fun applyShadowToPerson(original: Bitmap): Bitmap {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val segmenter = Segmentation.getClient(options)
        val maskObj = segmenter.process(InputImage.fromBitmap(original, 0)).await()

        val mask = maskObj.buffer
        val w = original.width
        val h = original.height
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.TRANSPARENT)
        val shadowColor = Color.argb(255, 50, 50, 50)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val alpha = mask.getFloat(idx * 4)
                if (alpha > 0.5f) result.setPixel(x, y, shadowColor)
            }
        }
        return result
    }
}
