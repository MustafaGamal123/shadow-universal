package com.example.my_project

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.my_project.ui.theme.ShadowEngineTheme

class HybridModeActivity : ComponentActivity() {
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        setContent {
            ShadowEngineTheme {
                HybridScreen()
            }
        }
    }
}

@Composable
fun HybridScreen() {
    var universeEnabled by remember { mutableStateOf(true) }
    var creatureEnabled by remember { mutableStateOf(true) }
    var toolsEnabled by remember { mutableStateOf(true) }
    
    Box(modifier = Modifier.fillMaxSize()) {
        // Background (Universe)
        if (universeEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0F3460))
            )
            // In a real hybrid, we would embed UniverseScreen() here, simplified for now
            // or replicate the universe logic
        }
        
        // Creature
        if (creatureEnabled) {
            Creature(
                state = CreatureState.IDLE,
                modifier = Modifier.align(Alignment.BottomEnd)
            )
        }
        
        // Controls
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp)
        ) {
            Text("Hybrid Mode", color = Color.White, style = MaterialTheme.typography.titleLarge)
            
            Spacer(Modifier.height(16.dp))
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = universeEnabled, onCheckedChange = { universeEnabled = it })
                Spacer(Modifier.width(8.dp))
                Text("Universe", color = Color.White)
            }
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = creatureEnabled, onCheckedChange = { creatureEnabled = it })
                Spacer(Modifier.width(8.dp))
                Text("Creature", color = Color.White)
            }
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = toolsEnabled, onCheckedChange = { toolsEnabled = it })
                Spacer(Modifier.width(8.dp))
                Text("Tools", color = Color.White)
            }
        }
    }
}