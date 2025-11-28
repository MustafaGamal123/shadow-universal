package com.example.my_project

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.my_project.ui.theme.ShadowEngineTheme
import kotlinx.coroutines.delay
import kotlin.random.Random

class ShadowUniverseActivity : ComponentActivity() {
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        setContent {
            ShadowEngineTheme {
                UniverseScreen()
            }
        }
    }
}

@Composable
fun UniverseScreen() {
    var timeOfDay by remember { mutableStateOf(TimeOfDay.DAY) }
    // Use a state list to trigger recomposition when particles update
    val particles = remember { mutableStateListOf<Particle>() }
    
    // Initial population
    LaunchedEffect(Unit) {
        particles.addAll(generateParticles(100))
    }
    
    // Animation loop
    LaunchedEffect(Unit) {
        while (true) {
            // Update all particles
            val updated = particles.map { it.update() }
            particles.clear()
            particles.addAll(updated)
            delay(16) // Target ~60 FPS
        }
    }
    
    Box(modifier = Modifier.fillMaxSize()) {
        // Dynamic Background
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    brush = Brush.verticalGradient(
                        colors = when (timeOfDay) {
                            TimeOfDay.DAY -> listOf(
                                Color(0xFF87CEEB),
                                Color(0xFFFFFFFF)
                            )
                            TimeOfDay.NIGHT -> listOf(
                                Color(0xFF0A0A1E),
                                Color(0xFF1A1A3E)
                            )
                            TimeOfDay.SUNSET -> listOf(
                                Color(0xFFFF6B6B),
                                Color(0xFFFFA500)
                            )
                        }
                    )
                )
        ) {
            // Draw particles
            particles.forEach { particle ->
                drawCircle(
                    color = particle.color,
                    radius = particle.size,
                    center = Offset(particle.x, particle.y),
                    alpha = particle.alpha
                )
            }
            
            // Draw stars (Night only)
            if (timeOfDay == TimeOfDay.NIGHT) {
                // Using deterministic random for stars so they twinkle but stay put relative to frame
                // (Simplified: re-randomized each frame for "twinkle" effect here)
                repeat(50) {
                    val x = Random.nextFloat() * size.width
                    val y = Random.nextFloat() * size.height * 0.5f
                    drawCircle(
                        color = Color.White,
                        radius = 2f,
                        center = Offset(x, y),
                        alpha = Random.nextFloat() * 0.8f + 0.2f
                    )
                }
            }
        }
        
        // Controls overlay
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .align(androidx.compose.ui.Alignment.BottomCenter), // Align to bottom
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Button(onClick = { timeOfDay = TimeOfDay.DAY }) {
                Text("Day ☀️")
            }
            Button(onClick = { timeOfDay = TimeOfDay.SUNSET }) {
                Text("Sunset 🌅")
            }
            Button(onClick = { timeOfDay = TimeOfDay.NIGHT }) {
                Text("Night 🌙")
            }
        }
    }
}

enum class TimeOfDay {
    DAY, SUNSET, NIGHT
}

data class Particle(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val color: Color,
    val size: Float,
    var alpha: Float
) {
    fun update(): Particle {
        // Screen wrapping logic (assuming typical phone width/height for wrapping, 
        // logic can be refined with actual screen size passed in)
        val maxWidth = 1080f 
        val maxHeight = 2400f 
        
        var newX = x + vx
        var newY = y + vy
        
        if (newX < 0) newX = maxWidth
        else if (newX > maxWidth) newX = 0f
        
        if (newY < 0) newY = maxHeight
        else if (newY > maxHeight) newY = 0f
        
        return copy(x = newX, y = newY)
    }
}

fun generateParticles(count: Int): List<Particle> {
    return List(count) {
        Particle(
            x = Random.nextFloat() * 1080f,
            y = Random.nextFloat() * 2400f,
            vx = Random.nextFloat() * 2f - 1f,
            vy = Random.nextFloat() * 2f - 1f,
            color = Color(
                red = Random.nextFloat(),
                green = Random.nextFloat(),
                blue = Random.nextFloat()
            ),
            size = Random.nextFloat() * 5f + 2f,
            alpha = Random.nextFloat() * 0.6f + 0.4f
        )
    }
}