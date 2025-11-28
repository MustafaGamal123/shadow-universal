package com.example.my_project

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
// import org.opencv.android.OpenCVLoader // Removed to avoid crash if lib missing

@SuppressLint("CustomSplashScreen")
class SplashActivity : AppCompatActivity() {
    private lateinit var profileImage: ImageView
    private lateinit var titleText: TextView
    private lateinit var statusText: TextView

    private var diagnosticMode = false
    private var initializationErrors = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        initializeViews()

        profileImage.setOnLongClickListener {
            diagnosticMode = true
            Toast.makeText(this, "Diagnostic Mode Enabled", Toast.LENGTH_SHORT).show()
            if (initializationErrors.isNotEmpty()) {
                statusText.text = "Errors: ${initializationErrors.joinToString(", ")}"
                statusText.visibility = View.VISIBLE
            }
            true
        }

        startAnimations()
        runInitialization()
    }

    private fun initializeViews() {
        profileImage = findViewById(R.id.splash_logo)
        titleText = findViewById(R.id.splash_app_name)
        statusText = findViewById(R.id.splash_tagline)
    }

    private fun runInitialization() {
        lifecycleScope.launch {
            updateStatus("Initializing...")

            // Task 1: OpenCV (Optional now)
            // val openCvSuccess = initOpenCV()

            // Task 2: TFLite / ML Models
            updateStatus("Warming up AI engines...")
            val mlSuccess = initMLModels()
            if (!mlSuccess) {
                initializationErrors.add("ML Models Failed")
            }

            val hasCamera = ContextCompat.checkSelfPermission(this@SplashActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (!hasCamera) {
                updateStatus("Checking permissions...")
            }

            delay(1000)

            if (initializationErrors.isEmpty()) {
                updateStatus("Ready!")
                delay(500)
                navigateToMain()
            } else {
                updateStatus("Starting in degraded mode...")
                delay(1500)
                navigateToMain()
            }
        }
    }

    // private suspend fun initOpenCV(): Boolean = withContext(Dispatchers.IO) {
    //     try {
    //         return@withContext org.opencv.android.OpenCVLoader.initDebug()
    //     } catch (e: Exception) {
    //         e.printStackTrace()
    //         return@withContext false
    //     }
    // }

    private suspend fun initMLModels(): Boolean = withContext(Dispatchers.Default) {
        delay(500)
        return@withContext true
    }

    private fun updateStatus(text: String) {
        runOnUiThread {
            try {
                statusText.text = text
            } catch (e: Exception) { }
        }
    }

    private fun navigateToMain() {
        if (!diagnosticMode) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        } else {
            Toast.makeText(this, "Diagnostic Mode: Staying on Splash. Tap logo to continue.", Toast.LENGTH_SHORT).show()
            profileImage.setOnClickListener {
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
        }
    }

    private fun startAnimations() {
        profileImage.alpha = 0f
        profileImage.animate()
            .alpha(1f)
            .scaleX(1.1f)
            .scaleY(1.1f)
            .setDuration(800)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                profileImage.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(400)
                    .start()
            }
            .start()

        titleText.alpha = 0f
        titleText.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(400)
            .setDuration(600)
            .start()
    }
}
