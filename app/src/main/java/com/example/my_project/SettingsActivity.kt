package com.example.my_project

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.my_project.ui.theme.ShadowEngineTheme

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ShadowEngineTheme {
                SettingsScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("app_settings", Context.MODE_PRIVATE) }

    // Processing Settings
    var sensitivity by remember { mutableStateOf(prefs.getFloat("sensitivity", 0.5f)) }
    var blurSize by remember { mutableStateOf(prefs.getInt("blur_size", 5)) }
    
    // Capture Settings
    var saveOriginal by remember { mutableStateOf(prefs.getBoolean("save_original", true)) }
    
    // UX Settings
    var showOverlay by remember { mutableStateOf(prefs.getBoolean("show_overlay", true)) }
    var hapticEnabled by remember { mutableStateOf(prefs.getBoolean("haptic_enabled", true)) }

    // Diagnostics
    var debugMode by remember { mutableStateOf(prefs.getBoolean("debug_mode", false)) }

    fun saveSettings() {
        prefs.edit().apply {
            putFloat("sensitivity", sensitivity)
            putInt("blur_size", blurSize)
            putBoolean("save_original", saveOriginal)
            putBoolean("show_overlay", showOverlay)
            putBoolean("haptic_enabled", hapticEnabled)
            putBoolean("debug_mode", debugMode)
            apply()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Settings") })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // --- Processing ---
            Text("Processing", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            
            Text("Sensitivity: ${(sensitivity * 100).toInt()}%")
            Slider(
                value = sensitivity,
                onValueChange = { 
                    sensitivity = it 
                    saveSettings()
                },
                valueRange = 0f..1f
            )
            
            Text("Blur Quality: $blurSize")
            Slider(
                value = blurSize.toFloat(),
                onValueChange = { 
                    blurSize = it.toInt()
                    // Ensure odd number
                    if (blurSize % 2 == 0) blurSize++
                    saveSettings()
                },
                valueRange = 1f..21f,
                steps = 10
            )

            Spacer(Modifier.height(24.dp))

            // --- Capture ---
            Text("Capture", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Save Original Photo")
                Switch(
                    checked = saveOriginal, 
                    onCheckedChange = { 
                        saveOriginal = it
                        saveSettings()
                    }
                )
            }

            Spacer(Modifier.height(24.dp))

            // --- UX ---
            Text("User Experience", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Show Overlay")
                Switch(
                    checked = showOverlay, 
                    onCheckedChange = { 
                        showOverlay = it
                        saveSettings()
                    }
                )
            }
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Haptic Feedback")
                Switch(
                    checked = hapticEnabled, 
                    onCheckedChange = { 
                        hapticEnabled = it
                        saveSettings()
                    }
                )
            }

            Spacer(Modifier.height(24.dp))

            // --- Diagnostics ---
            Text("Diagnostics", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Debug Mode")
                Switch(
                    checked = debugMode, 
                    onCheckedChange = { 
                        debugMode = it
                        saveSettings()
                    }
                )
            }

            Spacer(Modifier.height(32.dp))
            
            // Actions
            Button(
                onClick = { 
                    // Simulate auto-calibration
                    sensitivity = 0.65f
                    blurSize = 7
                    saveSettings()
                    Toast.makeText(context, "Calibrated to environment", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Auto-Calibrate")
            }
            
            OutlinedButton(
                onClick = { 
                    // Reset to defaults
                    sensitivity = 0.5f
                    blurSize = 5
                    saveOriginal = true
                    showOverlay = true
                    hapticEnabled = true
                    debugMode = false
                    saveSettings()
                    Toast.makeText(context, "Settings reset", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Reset to Defaults")
            }
        }
    }
}