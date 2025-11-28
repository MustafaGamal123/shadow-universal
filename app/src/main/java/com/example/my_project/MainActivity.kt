package com.example.my_project

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.my_project.ui.theme.*

class MainActivity : ComponentActivity() {

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Toast.makeText(this, "Camera permission granted", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Camera permission is required for this app", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        checkCameraPermission()
        setContent {
            ShadowEngineTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen(onFeatureClick = { navigateToFeature(it) })
                }
            }
        }
    }

    private fun checkCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun navigateToFeature(feature: AppFeature) {
        val intent = when (feature) {
            AppFeature.CAMERA -> Intent(this, CameraActivity::class.java)
            AppFeature.TOOLS -> Intent(this, ShadowToolsActivity::class.java)
            AppFeature.AI_CREATURE -> Intent(this, ShadowAICreatureActivity::class.java)
            else -> Intent(this, CameraActivity::class.java) // fallback
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Feature not yet implemented", Toast.LENGTH_SHORT).show()
        }
    }
}

data class FeatureItem(
    val feature: AppFeature,
    val title: String,
    val description: String,
    val icon: ImageVector,
    val gradientColors: List<Color>
)

enum class AppFeature {
    SHADOW_ENGINE, CAMERA, UNIVERSE, AI_CREATURE, TOOLS, HYBRID_MODE, SETTINGS, MVP_DEMO
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(onFeatureClick: (AppFeature) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE) }
    var showOnboarding by remember { mutableStateOf(prefs.getBoolean("is_first_run", true)) }

    val features = remember {
        listOf(
            FeatureItem(AppFeature.CAMERA, "Camera Snapshot", "Capture shadows", Icons.Filled.CameraAlt, listOf(Color(0xFF667eea), Color(0xFF764ba2))),
            FeatureItem(AppFeature.AI_CREATURE, "AI Creature", "Smart companion", Icons.Filled.Face, listOf(Color(0xFFff9a9e), Color(0xFFfecfef))),
            FeatureItem(AppFeature.TOOLS, "Tools Ring", "Drawing tools", Icons.Filled.Build, listOf(Color(0xFFf093fb), Color(0xFFf5576c)))
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Shadow Engine", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1A1A2E), titleContentColor = Color.White)
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(features) { feature ->
                    FeatureCard(feature = feature, onClick = { onFeatureClick(feature.feature) })
                }
            }

            if (showOnboarding) {
                AlertDialog(
                    onDismissRequest = {
                        showOnboarding = false
                        prefs.edit().putBoolean("is_first_run", false).apply()
                    },
                    title = { Text("Welcome!") },
                    text = { Text("Experience the magic of shadows.") },
                    confirmButton = {
                        Button(onClick = {
                            showOnboarding = false
                            prefs.edit().putBoolean("is_first_run", false).apply()
                        }) { Text("Get Started") }
                    }
                )
            }
        }
    }
}

@Composable
fun FeatureCard(feature: FeatureItem, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().height(180.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(4.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(feature.gradientColors)).padding(16.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Icon(imageVector = feature.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                Column {
                    Text(text = feature.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(text = feature.description, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.9f))
                }
            }
        }
    }
}
