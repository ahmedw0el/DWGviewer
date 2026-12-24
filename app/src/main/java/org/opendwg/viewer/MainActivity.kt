package org.opendwg.viewer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var drawing by remember { mutableStateOf<Drawing?>(null) }
    var message by remember { mutableStateOf("Open a DXF file to start") }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    fun fit() {
        val b = drawing?.path?.getBounds() ?: return
        val s = minOf(size.width / maxOf(b.width, 1e-3f), size.height / maxOf(b.height, 1e-3f)) * 0.9f
        scale = s
        offset = Offset(size.width / 2f, size.height / 2f) - b.center * s
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            message = "Loading…"
            drawing = null
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)!!.bufferedReader().use(::parseDxf)
                }
            }
            val d = result.getOrNull()
            if (d != null && d.shown > 0) {
                drawing = d
                message = "${d.shown} shapes shown, ${d.skipped} not supported yet"
                fit()
            } else {
                message = "Nothing to show. v0.1 reads text (ASCII) DXF only, not DWG yet."
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.padding(24.dp)) {
                    Text("What’s new", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(16.dp))
                    Text("v0.1", style = MaterialTheme.typography.titleMedium)
                    Text("• Open ASCII DXF files\n• Lines, circles, arcs, straight polylines\n• Pan, pinch to zoom, fit to screen\n• Works offline")
                }
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("DWG Viewer") },
                    navigationIcon = { TextButton({ scope.launch { drawer.open() } }) { Text("☰") } },
                    actions = {
                        TextButton({ fit() }) { Text("Fit") }
                        TextButton({ picker.launch(arrayOf("*/*")) }) { Text("Open") }
                    }
                )
            },
            bottomBar = { Text(message, Modifier.navigationBarsPadding().padding(12.dp)) }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize(), Alignment.Center) {
                Canvas(
                    Modifier.fillMaxSize().clipToBounds().background(Color.Black)
                        .onSizeChanged { size = it; fit() }
                        .pointerInput(Unit) {
                            detectTransformGestures { center, pan, zoom, _ ->
                                offset = center - (center - offset) * zoom + pan
                                scale *= zoom
                            }
                        }
                ) {
                    drawing?.let { d ->
                        withTransform({
                            translate(offset.x, offset.y)
                            scale(scale, scale, Offset.Zero)
                        }) { drawPath(d.path, Color.White, style = Stroke(width = 0f)) }
                    }
                }
            }
        }
    }
}
