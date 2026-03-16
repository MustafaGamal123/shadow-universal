package com.example.my_project

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@SuppressLint("CustomSplashScreen")
class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val splashLogo: ImageView = findViewById(R.id.splash_logo)
        val appName: TextView = findViewById(R.id.splash_app_name)
        val loadingText: TextView = findViewById(R.id.splash_tagline)

        //Animations
        splashLogo.alpha = 0f
        splashLogo.scaleX = 0.5f
        splashLogo.scaleY = 0.5f
        
        splashLogo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(1000).setInterpolator(AccelerateDecelerateInterpolator()).start()
        appName.animate().alpha(1f).setStartDelay(500).setDuration(1000).start()

        lifecycleScope.launch {
            delay(2500)
            val intent = Intent(this@SplashActivity, StartActivity::class.java)
            startActivity(intent)
            finish()
        }
    }
}
