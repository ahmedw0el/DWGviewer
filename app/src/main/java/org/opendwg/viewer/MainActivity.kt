package org.opendwg.viewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.io.File
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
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
    private var incoming by mutableStateOf<Uri?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incoming = intent?.data
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App(incoming) } }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming = intent.data
    }
}

/** Loads DXF directly; DWG is first converted with the bundled LibreDWG tool. */
private fun load(context: Context, uri: Uri): Drawing {
    val input = File(context.cacheDir, "input")
    context.contentResolver.openInputStream(uri)!!.use { from -> input.outputStream().use { from.copyTo(it) } }
    val head = ByteArray(4)
    input.inputStream().use { it.read(head) }
    if (!String(head).startsWith("AC1")) return input.bufferedReader().use(::parseDxf)
    val output = File(context.cacheDir, "converted.dxf").apply { delete() }
    val log = File(context.cacheDir, "convert.log")
    val tool = context.applicationInfo.nativeLibraryDir + "/libdwg2dxf.so"
    val code = ProcessBuilder(tool, "-y", "-o", output.path, input.path)
        .redirectErrorStream(true).redirectOutput(log).start().waitFor()
    check(output.length() > 0) { "DWG conversion failed (code $code)" }
    return output.bufferedReader().use(::parseDxf)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(incoming: Uri?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var drawing by remember { mutableStateOf<Drawing?>(null) }
    var message by remember { mutableStateOf("Open a DWG or DXF file to start") }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    fun fit() {
        val d = drawing ?: return
        val b = Rect(d.bounds[0], d.bounds[1], d.bounds[2], d.bounds[3])
        val s = minOf(size.width / maxOf(b.width, 1e-3f), size.height / maxOf(b.height, 1e-3f)) * 0.9f
        scale = s
        offset = Offset(size.width / 2f, size.height / 2f) - b.center * s
    }

    fun open(uri: Uri) {
        scope.launch {
            message = "Loading…"
            drawing = null
            val result = withContext(Dispatchers.IO) { runCatching { load(context, uri) } }
            result.onSuccess { d ->
                drawing = d
                val missing = d.skipped.entries.sortedByDescending { it.value }.take(4).joinToString { "${it.key} ${it.value}" }
                message = "${d.count} elements" + if (missing.isEmpty()) "" else " · not supported: $missing"
                fit()
            }.onFailure { message = "Couldn’t open this file: ${it.message}" }
        }
    }
    LaunchedEffect(incoming) { incoming?.let { open(it) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::open) }
    val paths = remember(drawing) {
        drawing?.shapes?.groupBy { it.color }?.map { (color, list) ->
            val path = Path()
            for (sh in list) {
                path.moveTo(sh.xy[0], sh.xy[1])
                for (i in 2 until sh.xy.size step 2) path.lineTo(sh.xy[i], sh.xy[i + 1])
            }
            Color(color) to path
        } ?: emptyList()
    }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 100f } }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.padding(24.dp)) {
                    Text("What’s new", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(16.dp))
                    Text("v0.2", style = MaterialTheme.typography.titleMedium)
                    Text("• Opens DWG files (converted on the phone with LibreDWG)\n• Open with: open drawings from your file manager\n• Colors by layer and element, hidden layers respected\n• Blocks, text, dimensions, polylines with curves, splines, ellipses, solids, leaders, points\n• Status bar lists what is still unsupported")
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
                        }) { paths.forEach { (color, path) ->
                                drawPath(path, color, style = Stroke(width = 0f, cap = StrokeCap.Square))
                            }
                            drawIntoCanvas { canvas ->
                                val c = canvas.nativeCanvas
                                for (t in d.labels) {
                                    if (t.height * scale < 3f) continue
                                    paint.color = t.color
                                    paint.textAlign = arrayOf(Paint.Align.LEFT, Paint.Align.CENTER, Paint.Align.RIGHT)[t.alignX]
                                    val lines = t.text.split("\n")
                                    val k = t.height * 1.35f / 100f
                                    c.save(); c.translate(t.x, t.y); c.rotate(t.angle); c.scale(k, k)
                                    val block = 75f + 130f * (lines.size - 1)
                                    var y = when (t.alignY) { 2 -> 75f; 1 -> 75f - block / 2; else -> 75f - block }
                                    for (l in lines) { c.drawText(l, 0f, y, paint); y += 130f }
                                    c.restore()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
