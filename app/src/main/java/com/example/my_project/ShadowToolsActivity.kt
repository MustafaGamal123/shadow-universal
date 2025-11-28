package com.example.my_project

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.my_project.ui.theme.ShadowEngineTheme
import java.io.File
import java.io.FileOutputStream

class ShadowToolsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ShadowEngineTheme {
                DrawingScreen()
            }
        }
    }
}

// --- Drawing Logic ---

data class PathState(
    val path: Path,
    val color: Color,
    val strokeWidth: Float
)

class DrawingViewModel {
    private val _paths = mutableStateListOf<PathState>()
    val paths: List<PathState> = _paths

    private val _undoStack = mutableListOf<PathState>()

    var currentColor by mutableStateOf(Color.White)
    var currentStrokeWidth by mutableStateOf(10f)
    var isEraser by mutableStateOf(false)

    fun addPath(path: Path) {
        _paths.add(PathState(path, if (isEraser) Color.Transparent else currentColor, currentStrokeWidth))
        _undoStack.clear()
    }

    fun undo() {
        if (_paths.isNotEmpty()) _undoStack.add(_paths.removeLast())
    }

    fun redo() {
        if (_undoStack.isNotEmpty()) _paths.add(_undoStack.removeLast())
    }

    fun clear() {
        _paths.clear()
        _undoStack.clear()
    }

    fun saveDrawing(context: Context, width: Int, height: Int) {
        try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint().apply {
                style = android.graphics.Paint.Style.STROKE
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
                isAntiAlias = true
            }

            paths.forEach { pathState ->
                paint.color = android.graphics.Color.argb(
                    (pathState.color.alpha * 255).toInt(),
                    (pathState.color.red * 255).toInt(),
                    (pathState.color.green * 255).toInt(),
                    (pathState.color.blue * 255).toInt()
                )
                paint.strokeWidth = pathState.strokeWidth
                if (pathState.color == Color.Transparent) {
                    paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
                } else paint.xfermode = null
                // TODO: Convert Compose Path to Android Path if needed
            }

            val file = File(context.cacheDir, "drawing_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            Toast.makeText(context, "Drawing saved (Mock)", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

// --- UI ---

@Composable
fun DrawingScreen() {
    val viewModel = remember { DrawingViewModel() }
    val context = LocalContext.current
    var currentPath by remember { mutableStateOf<Path?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF1A1A2E))
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset -> currentPath = Path().apply { moveTo(offset.x, offset.y) } },
                        onDrag = { change, _ -> currentPath?.lineTo(change.position.x, change.position.y) },
                        onDragEnd = { currentPath?.let { viewModel.addPath(it) }; currentPath = null }
                    )
                }
        ) {
            viewModel.paths.forEach { pathState ->
                drawPath(
                    path = pathState.path,
                    color = pathState.color,
                    style = Stroke(width = pathState.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    blendMode = if (pathState.color == Color.Transparent) BlendMode.Clear else BlendMode.SrcOver
                )
            }

            currentPath?.let {
                drawPath(
                    path = it,
                    color = if (viewModel.isEraser) Color.Transparent else viewModel.currentColor,
                    style = Stroke(width = viewModel.currentStrokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    blendMode = if (viewModel.isEraser) BlendMode.Clear else BlendMode.SrcOver
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
        ) {
            if (!viewModel.isEraser) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    val colors = listOf(Color.White, Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Magenta)
                    colors.forEach { color ->
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .padding(4.dp)
                                .background(color, CircleShape)
                                .clickable { viewModel.currentColor = color }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = { viewModel.undo() }) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "Undo", tint = Color.White)
                }
                IconButton(onClick = { viewModel.redo() }) {
                    Icon(Icons.Filled.ArrowForward, contentDescription = "Redo", tint = Color.White)
                }
                IconButton(
                    onClick = { viewModel.isEraser = !viewModel.isEraser },
                    modifier = Modifier.background(
                        if (viewModel.isEraser) MaterialTheme.colorScheme.primary else Color.Transparent,
                        CircleShape
                    )
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = "Eraser/Brush", tint = Color.White)
                }
                IconButton(onClick = { viewModel.clear() }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Clear", tint = Color.White)
                }
                IconButton(onClick = { viewModel.saveDrawing(context, 1080, 1920) }) {
                    Icon(Icons.Filled.Save, contentDescription = "Save", tint = Color.White)
                }
            }
        }
    }
}
