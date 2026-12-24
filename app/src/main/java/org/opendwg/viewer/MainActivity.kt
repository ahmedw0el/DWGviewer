package org.opendwg.viewer
import kotlinx.coroutines.delay
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import android.provider.OpenableColumns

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
import androidx.compose.ui.draw.clip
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


private val RED = Color(0xFFE51937)
private fun theme(dark: Boolean) = if (dark) darkColorScheme(primary = RED, onPrimary = Color.White,
    background = Color(0xFF222933), surface = Color(0xFF3B4453), surfaceVariant = Color(0xFF2D3542))
else lightColorScheme(primary = RED, background = Color(0xFFF2F3F5), surface = Color(0xFFDDE1E7), surfaceVariant = Color.White)

/** AutoCAD colour 7: white on dark, black on light. */
private fun ink(c: Color, dark: Boolean) = if (!dark && c == Color.White) Color.Black else c

private fun recentDir(context: Context) = File(context.filesDir, "recent").apply { mkdirs() }
private fun recents(context: Context) = recentDir(context).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()

/** Keeps a private copy so recent files reopen without storage permission. */
private fun addRecent(context: Context, uri: Uri): File {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "drawing"
    val file = File(recentDir(context), name.replace('/', '_'))
    context.contentResolver.openInputStream(uri)!!.use { from -> file.outputStream().use { from.copyTo(it) } }
    recents(context).drop(10).forEach { it.delete() }
    return file
}

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Uri?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) incoming = intent?.data
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        setContent {
            var mode by remember { mutableStateOf(prefs.getString("theme", "System")!!) }
            var splash by remember { mutableStateOf(true) }
            val dark = mode == "Dark" || (mode == "System" && isSystemInDarkTheme())
            LaunchedEffect(Unit) { delay(900); splash = false }
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark && !splash
                    isAppearanceLightNavigationBars = !dark && !splash
                }
            }
            MaterialTheme(colorScheme = theme(dark)) {
                if (splash) Column(Modifier.fillMaxSize().background(Color(0xFF222933)), Arrangement.Center, Alignment.CenterHorizontally) {
                    Image(painterResource(R.drawable.ic_fg), null, Modifier.size(120.dp).clip(RoundedCornerShape(26.dp)).background(RED))
                    Text("DWG Viewer", Modifier.padding(16.dp), Color.White, style = MaterialTheme.typography.headlineSmall)
                } else App(incoming, { incoming = null }, dark, mode) { mode = it; prefs.edit().putString("theme", it).apply() }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming = intent.data
    }
}

/** Loads DXF directly; DWG is first converted with the bundled LibreDWG tool. */
private fun load(context: Context, input: File): Drawing {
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
fun App(incoming: Uri?, consumed: () -> Unit, dark: Boolean, mode: String, setMode: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf("Home") }
    var title by remember { mutableStateOf("") }
    var drawing by remember { mutableStateOf<Drawing?>(null) }
    var message by remember { mutableStateOf("") }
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


    fun open(source: () -> File) {
        screen = "View"; drawing = null; title = ""; message = "Loading…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { source().let { it.setLastModified(System.currentTimeMillis()); it.name to load(context, it) } } }
            result.onSuccess { (name, d) ->
                title = name; drawing = d
                val missing = d.skipped.entries.sortedByDescending { it.value }.take(4).joinToString { "${it.key} ${it.value}" }
                message = "${d.count} elements" + if (missing.isEmpty()) "" else " · not supported: $missing"
                fit()
            }.onFailure { message = "Couldn’t open this file: ${it.message}" }
        }
    }
    LaunchedEffect(incoming) { incoming?.let { uri -> consumed(); open { addRecent(context, uri) } } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) open { addRecent(context, uri) }
    }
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

    BackHandler(screen != "Home") { screen = "Home" }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(when (screen) { "View" -> title; "Home" -> "DWG Viewer"; else -> screen }, maxLines = 1) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                navigationIcon = { if (screen != "Home") IconButton({ screen = "Home" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (screen == "View") TextButton({ fit() }) { Text("Fit") } }
            )
        },
        bottomBar = {
            if (screen == "View") Text(message, Modifier.navigationBarsPadding().padding(12.dp))
            else NavigationBar {
                NavigationBarItem(screen == "Home", { screen = "Home" }, { Icon(Icons.Default.Home, null) }, label = { Text("Home") })
                NavigationBarItem(false, { picker.launch(arrayOf("*/*")) }, { Icon(Icons.Default.Add, null) }, label = { Text("Files") })
                NavigationBarItem(screen == "Settings", { screen = "Settings" }, { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (screen) {
                "View" -> {
                Canvas(
                    Modifier.fillMaxSize().clipToBounds().background(if (dark) Color(0xFF212830) else Color.White)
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
                                drawPath(path, ink(color, dark), style = Stroke(width = 0f, cap = StrokeCap.Square))
                            }
                            drawIntoCanvas { canvas ->
                                val c = canvas.nativeCanvas
                                for (t in d.labels) {
                                    if (t.height * scale < 3f) continue
                                    paint.color = ink(Color(t.color), dark).toArgb()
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
                "Settings" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(10.dp)) {
                    Text("Theme", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("System", "Light", "Dark").forEach { FilterChip(mode == it, { setMode(it) }, { Text(it) }) }
                    }
                    HorizontalDivider()
                    Text("About", style = MaterialTheme.typography.titleMedium)
                    Text("DWG Viewer 0.3\nFree, open-source (GPL-3.0) CAD viewer. DWG conversion by LibreDWG. Files stay on your phone.")
                    Text("What’s new", style = MaterialTheme.typography.titleMedium)
                    Text("v0.3\n• New logo and splash screen\n• Home screen with recent files and Files button\n• Settings with About and changelog\n• Dark, light and system themes\n• CAD-style colors\n• Updates install over the app from now on")
                    Text("v0.2\n• DWG files and Open with\n• Colors, blocks, text, dimensions, curves")
                    Text("v0.1\n• DXF viewing with pan, zoom and fit")
                }
                else -> {
                    val files = recents(context)
                    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Text("Recent files", style = MaterialTheme.typography.titleLarge) }
                        if (files.isEmpty()) item { Text("No drawings yet. Tap Files to open a DWG or DXF.") }
                        items(files) { f ->
                            Surface(Modifier.fillMaxWidth().clickable { open { f } }, RoundedCornerShape(6.dp), MaterialTheme.colorScheme.surfaceVariant) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(f.name, maxLines = 1)
                                    Text("${f.extension.uppercase()} · ${maxOf(1, f.length() / 1024)} KB", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
