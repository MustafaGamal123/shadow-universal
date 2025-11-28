package com.example.my_project

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.my_project.ui.theme.ShadowEngineTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

class ShadowAICreatureActivity : ComponentActivity() {

    // Simple state machine simulation for demo purposes
    private val creatureViewModel = CreatureViewModel()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            ShadowEngineTheme {
                CreatureScreen(viewModel = creatureViewModel)
            }
        }
    }
}

// --- Creature Logic ---

enum class CreatureState {
    IDLE, HAPPY, EXCITED, SLEEPY, SCARED
}

class CreatureViewModel {
    private val _state = MutableStateFlow(CreatureState.IDLE)
    val state = _state

    // Hysteresis & Cooldowns
    private var lastStateChangeTime = 0L
    private val stateCooldownMs = 1000L

    fun updateState(newState: CreatureState) {
        val now = System.currentTimeMillis()
        if (now - lastStateChangeTime > stateCooldownMs) {
            if (_state.value != newState) {
                _state.value = newState
                lastStateChangeTime = now
            }
        }
    }

    // Simulate ShadowData input for testing
    suspend fun simulateShadowInput() {
        // In a real implementation, this would observe ShadowData flow
        while (true) {
            delay(3000)
            // Randomly change state to demonstrate behavior
            val randomState = CreatureState.values().random()
            updateState(randomState)
        }
    }
}

// --- UI ---

@Composable
fun CreatureScreen(viewModel: CreatureViewModel) {
    val creatureState by viewModel.state.collectAsState()

    // Start simulation
    LaunchedEffect(Unit) {
        viewModel.simulateShadowInput()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A1A2E))
    ) {
        // Creature Canvas
        Creature(
            state = creatureState,
            modifier = Modifier.align(Alignment.Center)
        )

        // Debug Controls
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Current State: $creatureState",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium
            )

            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CreatureState.values().forEach { state ->
                    Button(
                        onClick = { viewModel.updateState(state) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (creatureState == state) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                        ),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text(state.name.take(3), fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun Creature(state: CreatureState, modifier: Modifier = Modifier) {
    // Animation specs
    val infiniteTransition = rememberInfiniteTransition(label = "creature_infinite")

    // Idle bobbing
    val bobbing by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 20f,
        animationSpec = infiniteRepeatable(
            animation = tween(2000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "bobbing"
    )

    // Excitement shake
    val shake by infiniteTransition.animateFloat(
        initialValue = -5f,
        targetValue = 5f,
        animationSpec = infiniteRepeatable(
            animation = tween(100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shake"
    )

    // State-based transitions
    val scale by animateFloatAsState(
        targetValue = when (state) {
            CreatureState.IDLE -> 1f
            CreatureState.HAPPY -> 1.2f
            CreatureState.EXCITED -> 1.4f
            CreatureState.SLEEPY -> 0.8f
            CreatureState.SCARED -> 0.6f
        },
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "scale"
    )

    val color by animateColorAsState(
        targetValue = when (state) {
            CreatureState.IDLE -> Color(0xFF4ECDC4)
            CreatureState.HAPPY -> Color(0xFFFFE66D)
            CreatureState.EXCITED -> Color(0xFFFF6B6B)
            CreatureState.SLEEPY -> Color(0xFF95A3B3)
            CreatureState.SCARED -> Color(0xFF6C5CE7)
        },
        label = "color"
    )

    // Draw logic
    Canvas(
        modifier = modifier
            .size(200.dp)
            .offset(
                y = if (state == CreatureState.EXCITED) shake.dp else bobbing.dp,
                x = if (state == CreatureState.SCARED) shake.dp else 0.dp
            )
    ) {
        val rotation = if (state == CreatureState.HAPPY) 10f else 0f

        rotate(rotation) {
            // Body
            drawCircle(
                color = color,
                radius = 60f * scale,
                center = center
            )

            // Face Features based on state
            val eyeOffset = 20f * scale
            val eyeY = -10f

            // Eyes (White)
            drawCircle(Color.White, 12f * scale, center + Offset(-eyeOffset, eyeY))
            drawCircle(Color.White, 12f * scale, center + Offset(eyeOffset, eyeY))

            // Pupils (Black)
            val pupilSize = if (state == CreatureState.SCARED) 2f else 5f
            val pupilYOffset = if (state == CreatureState.SLEEPY) 5f else 0f

            drawCircle(Color.Black, pupilSize * scale, center + Offset(-eyeOffset, eyeY + pupilYOffset))
            drawCircle(Color.Black, pupilSize * scale, center + Offset(eyeOffset, eyeY + pupilYOffset))

            // Mouth
            when (state) {
                CreatureState.HAPPY, CreatureState.EXCITED -> {
                    drawArc(
                        color = Color.Black,
                        startAngle = 0f,
                        sweepAngle = 180f,
                        useCenter = false,
                        topLeft = center + Offset(-20f * scale, 15f),
                        size = androidx.compose.ui.geometry.Size(40f * scale, 25f * scale),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f)
                    )
                }
                CreatureState.SCARED -> {
                    drawCircle(
                        color = Color.Black,
                        radius = 10f * scale,
                        center = center + Offset(0f, 25f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                    )
                }
                CreatureState.SLEEPY -> {
                    drawLine(
                        color = Color.Black,
                        start = center + Offset(-10f * scale, 25f),
                        end = center + Offset(10f * scale, 25f),
                        strokeWidth = 3f
                    )
                }
                else -> {
                    drawLine(
                        color = Color.Black,
                        start = center + Offset(-15f * scale, 20f),
                        end = center + Offset(15f * scale, 20f),
                        strokeWidth = 3f
                    )
                }
            }
        }
    }
}
