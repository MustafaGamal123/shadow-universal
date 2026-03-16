package com.example.my_project

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class StartActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_start)

        // الأزرار
        val btnTakePhoto: Button = findViewById(R.id.btnTakePhoto)
        val btnShadowEngine: Button = findViewById(R.id.btnShadowEngine) // هذا الزر الآن سيعرض "Shadow Core"
        val btnShadowUniverse: Button = findViewById(R.id.btnShadowUniverse)
        val btnShadowAI: Button = findViewById(R.id.btnShadowAI)
        val btnShadowTools: Button = findViewById(R.id.btnShadowTools)
        val btnHybridMode: Button = findViewById(R.id.btnHybridMode)
        val btnSettings: Button = findViewById(R.id.btnSettings)
        val btnMVP: Button = findViewById(R.id.btnMVP)

        // برمجة الانتقال لكل زر
        btnTakePhoto.setOnClickListener { startActivity(Intent(this, CameraActivity::class.java)) }
        
        // تعديل: هذا الزر سينقلنا لـ ShadowCoreActivity الجديدة
        btnShadowEngine.setOnClickListener { startActivity(Intent(this, ShadowCoreActivity::class.java)) }

        btnShadowUniverse.setOnClickListener { startActivity(Intent(this, ShadowUniverseActivity::class.java)) }
        btnShadowAI.setOnClickListener { startActivity(Intent(this, ShadowAICreatureActivity::class.java)) }
        btnShadowTools.setOnClickListener { startActivity(Intent(this, ShadowToolsActivity::class.java)) }
        btnHybridMode.setOnClickListener { startActivity(Intent(this, HybridModeActivity::class.java)) }
        btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        btnMVP.setOnClickListener { startActivity(Intent(this, MVPActivity::class.java)) }
    }
}
