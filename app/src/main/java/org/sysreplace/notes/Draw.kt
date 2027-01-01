package org.sysreplace.notes

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/** What a stroke is drawn with. */
enum class Brush(val id: String, val label: String) {
    Pen("pen", "Pen"), Marker("marker", "Highlighter"), Eraser("eraser", "Eraser"),
    Line("line", "Line"), Box("rect", "Rectangle"), Oval("oval", "Circle"),
}

/** One stroke: its points (x, y, x, y…) in the drawing's own units, which stay the same whatever the screen size. */
class Stroke(val brush: Brush, val color: Int, val size: Float, val pts: FloatArray) {
    val path: Path by lazy { Sketches.pathOf(this) }
}

/** A drawing: [w] × [h] units of paper and the strokes on it, oldest first. */
class Sketch(val w: Float, val h: Float, val paper: String, val strokes: List<Stroke>)

object Sketches {
    /** PNGs are written here, one after another, so a newer save never lands before an older one. */
    val io = Executors.newSingleThreadExecutor { r -> Thread(r, "drawing-save").apply { isDaemon = true } }
    const val WIDTH = 1000f
    private const val PNG_WIDTH = 1440
    const val PAPER_LINE = 40f

    fun read(f: File): Sketch? = runCatching {
        val o = JSONObject(f.readText())
        val arr = o.getJSONArray("strokes")
        val strokes = (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            val p = s.getJSONArray("p")
            Stroke(Brush.entries.firstOrNull { it.id == s.optString("t") } ?: Brush.Pen, s.getInt("c"),
                s.getDouble("s").toFloat(), FloatArray(p.length()) { p.getDouble(it).toFloat() })
        }
        Sketch(o.getDouble("w").toFloat(), o.getDouble("h").toFloat(), o.optString("paper", "plain"), strokes)
    }.getOrNull()

    fun write(f: File, s: Sketch) {
        val o = JSONObject().put("v", 1).put("w", s.w.toDouble()).put("h", s.h.toDouble()).put("paper", s.paper)
        val arr = JSONArray()
        s.strokes.forEach { st ->
            val p = JSONArray()
            // Tenths of a unit are finer than any finger: the file stays small.
            st.pts.forEach { p.put(Math.round(it * 10) / 10.0) }
            arr.put(JSONObject().put("t", st.brush.id).put("c", st.color).put("s", st.size.toDouble()).put("p", p))
        }
        o.put("strokes", arr)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(f)
    }

    /** Writes the picture shown in the note (white paper, so it reads well in a dark theme too). */
    fun writePng(f: File, s: Sketch) {
        val scale = PNG_WIDTH / s.w
        val bmp = Bitmap.createBitmap(PNG_WIDTH, (s.h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        try {
            val c = android.graphics.Canvas(bmp)
            c.scale(scale, scale)
            draw(c, s.w, s.h, s.paper, s.strokes, null)
            val tmp = File(f.parentFile, f.name + ".tmp")
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(f)
        } finally { bmp.recycle() }
    }

    /** Paper, then the strokes on a layer of their own, so the eraser clears ink but not the paper's lines. */
    fun draw(c: android.graphics.Canvas, w: Float, h: Float, paper: String, strokes: List<Stroke>, live: Stroke?) {
        c.drawRect(0f, 0f, w, h, Paint().apply { color = android.graphics.Color.WHITE })
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCFDCEB.toInt(); strokeWidth = 1.6f }
        when (paper) {
            "lined" -> { var y = PAPER_LINE * 2; while (y < h) { c.drawLine(0f, y, w, y, line); y += PAPER_LINE } }
            "grid" -> {
                var y = PAPER_LINE; while (y < h) { c.drawLine(0f, y, w, y, line); y += PAPER_LINE }
                var x = PAPER_LINE; while (x < w) { c.drawLine(x, 0f, x, h, line); x += PAPER_LINE }
            }
            "dots" -> {
                line.strokeWidth = 4f; line.strokeCap = Paint.Cap.ROUND
                var y = PAPER_LINE; while (y < h) { var x = PAPER_LINE; while (x < w) { c.drawPoint(x, y, line); x += PAPER_LINE }; y += PAPER_LINE }
            }
        }
        val layer = c.saveLayer(0f, 0f, w, h, null)
        strokes.forEach { c.drawPath(it.path, paintOf(it)) }
        live?.let { c.drawPath(it.path, paintOf(it)) }
        c.restoreToCount(layer)
    }

    private val clear = PorterDuffXfermode(PorterDuff.Mode.CLEAR)

    fun paintOf(s: Stroke) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = if (s.brush == Brush.Marker) Paint.Cap.SQUARE else Paint.Cap.ROUND
        strokeWidth = s.size
        color = s.color
        when (s.brush) {
            Brush.Marker -> alpha = 0x70
            Brush.Eraser -> xfermode = clear
            else -> {}
        }
    }

    fun pathOf(s: Stroke): Path {
        val p = Path()
        val pts = s.pts
        if (pts.size < 2) return p
        val x0 = pts[0]; val y0 = pts[1]
        val x1 = pts[pts.size - 2]; val y1 = pts[pts.size - 1]
        when (s.brush) {
            Brush.Line -> { p.moveTo(x0, y0); p.lineTo(x1, y1) }
            Brush.Box -> p.addRect(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1), Path.Direction.CW)
            Brush.Oval -> p.addOval(RectF(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)), Path.Direction.CW)
            else -> {
                // Smoothed: curves through the middles between the points instead of straight corners.
                p.moveTo(x0, y0)
                if (pts.size == 2) { p.lineTo(x0 + 0.01f, y0); return p }
                var px = x0; var py = y0
                var i = 2
                while (i < pts.size) {
                    val x = pts[i]; val y = pts[i + 1]
                    p.quadTo(px, py, (px + x) / 2, (py + y) / 2)
                    px = x; py = y; i += 2
                }
                p.lineTo(px, py)
            }
        }
        return p
    }
}

private val COLORS = listOf(
    0xFF202124, 0xFF5F6368, 0xFFD93025, 0xFFF29900, 0xFFFBD000, 0xFF1E8E3E,
    0xFF12B5CB, 0xFF1A73E8, 0xFF8430CE, 0xFFE52592, 0xFF8D5524, 0xFFFFFFFF,
).map { it.toInt() }
private val PAPERS = listOf("plain" to "Plain", "lined" to "Lined", "grid" to "Squared", "dots" to "Dotted")

/**
 * The drawing screen. [initial] is the drawing being changed (null for a new one). [onSave] gets every saved
 * version (on leaving, and when the app goes to the background); [onClose] leaves.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrawScreen(initial: Sketch?, onSave: (Sketch) -> Unit, onClose: () -> Unit) {
    var paper by remember { mutableStateOf(initial?.paper ?: "plain") }
    val strokes = remember { mutableStateListOf<Stroke>().apply { initial?.strokes?.let(::addAll) } }
    val undone = remember { mutableStateListOf<Stroke>() }
    var size0 by remember { mutableStateOf(initial?.let { it.w to it.h }) }
    var brush by remember { mutableStateOf(Brush.Pen) }
    var color by remember { mutableIntStateOf(COLORS[0]) }
    // Each brush keeps its own size: a thin pen and a wide highlighter.
    val sizes = remember { mutableStateMapOf(Brush.Pen to 6f, Brush.Marker to 28f, Brush.Eraser to 30f, Brush.Line to 6f, Brush.Box to 6f, Brush.Oval to 6f) }
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf<Stroke?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var view by remember { mutableStateOf(IntSize.Zero) }

    fun current(): Sketch? = size0?.let { (w, h) -> Sketch(w, h, paper, strokes.toList()) }
    fun save() { if (changed) current()?.let { changed = false; onSave(it) } }
    fun close() { save(); onClose() }
    BackHandler { close() }
    // Saved when the app goes to the background too, so nothing is lost if Android closes it there.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) save() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Drawing") },
            navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Done") } },
            actions = {
                IconButton(onClick = { undone.add(strokes.removeAt(strokes.lastIndex)); changed = true }, enabled = strokes.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Outlined.Undo, "Undo")
                }
                IconButton(onClick = { strokes.add(undone.removeAt(undone.lastIndex)); changed = true }, enabled = undone.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Outlined.Redo, "Redo")
                }
                if (zoom != 1f || pan != Offset.Zero) IconButton(onClick = { zoom = 1f; pan = Offset.Zero }) { Icon(Icons.Outlined.FitScreen, "Show the whole page") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        PAPERS.forEach { (id, name) ->
                            DropdownMenuItem({ Text("$name paper") }, { menu = false; if (paper != id) { paper = id; changed = true } },
                                leadingIcon = { RadioButton(paper == id, null) })
                        }
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Clear the page") }, { menu = false; clearing = true }, enabled = strokes.isNotEmpty(),
                            leadingIcon = { Icon(Icons.Outlined.LayersClear, null) })
                    }
                }
            })
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest).clipToBounds()
                .onSizeChanged { s ->
                    view = s
                    // A new drawing takes the shape of the space it's drawn in.
                    if (size0 == null && s.width > 0 && s.height > 0) size0 = Sketches.WIDTH to Sketches.WIDTH * s.height / s.width
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val first = awaitFirstDown(requireUnconsumed = false)
                        val (w, h) = size0 ?: return@awaitEachGesture
                        fun fit() = minOf(view.width / w, view.height / h)
                        fun origin() = Offset((view.width - w * fit()) / 2, (view.height - h * fit()) / 2)
                        fun toPaper(p: Offset) = (p - origin() - pan) / (fit() * zoom)
                        val b = brush; val c = color; val sz = sizes[b] ?: 6f
                        val shape = b == Brush.Line || b == Brush.Box || b == Brush.Oval
                        val pts = ArrayList<Float>(256)
                        toPaper(first.position).let { pts += it.x; pts += it.y }
                        var drawing = true
                        live = Stroke(b, c, sz, pts.toFloatArray())
                        first.consume()
                        while (true) {
                            val ev = awaitPointerEvent()
                            val down = ev.changes.filter { it.pressed }
                            if (down.isEmpty()) break
                            if (down.size >= 2) {
                                // Two fingers move and zoom the page; the stroke they started is dropped.
                                drawing = false; live = null
                                val centroid = ev.calculateCentroid()
                                val newZoom = (zoom * ev.calculateZoom()).coerceIn(1f, 6f)
                                if (centroid != Offset.Unspecified) {
                                    val under = (centroid - origin() - pan) / (fit() * zoom)
                                    pan = centroid - origin() - under * (fit() * newZoom) + ev.calculatePan()
                                }
                                zoom = newZoom
                                ev.changes.forEach { it.consume() }
                            } else if (drawing) {
                                val p = toPaper(down[0].position)
                                if (shape) {
                                    if (pts.size > 2) { pts[2] = p.x; pts[3] = p.y } else { pts += p.x; pts += p.y }
                                } else {
                                    // Points closer than a unit add nothing but size.
                                    val dx = p.x - pts[pts.size - 2]; val dy = p.y - pts[pts.size - 1]
                                    if (dx * dx + dy * dy >= 1f) { pts += p.x; pts += p.y }
                                }
                                live = Stroke(b, c, sz, pts.toFloatArray())
                                ev.changes.forEach { it.consume() }
                            }
                        }
                        if (drawing && (!shape || pts.size >= 4)) {
                            strokes.add(Stroke(b, c, sz, pts.toFloatArray())); undone.clear(); changed = true
                        }
                        live = null
                    }
                }) {
                Canvas(Modifier.fillMaxSize()) {
                    val (w, h) = size0 ?: return@Canvas
                    val fit = minOf(size.width / w, size.height / h)
                    drawIntoCanvas { c ->
                        val nc = c.nativeCanvas
                        nc.save()
                        nc.translate((size.width - w * fit) / 2 + pan.x, (size.height - h * fit) / 2 + pan.y)
                        nc.scale(fit * zoom, fit * zoom)
                        Sketches.draw(nc, w, h, paper, strokes, live)
                        nc.restore()
                    }
                }
            }
            DrawTools(brush, color, sizes[brush] ?: 6f,
                onBrush = { brush = it }, onColor = { color = it; if (brush == Brush.Eraser) brush = Brush.Pen },
                onSize = { sizes[brush] = it })
        }
    }
    if (clearing) Confirm("Clear the page?", "Undo brings it back.", "Clear") { ok ->
        clearing = false
        if (ok) { undone.clear(); undone.addAll(strokes.reversed()); strokes.clear(); changed = true }
    }
}

@Composable
private fun DrawTools(brush: Brush, color: Int, size: Float, onBrush: (Brush) -> Unit, onColor: (Int) -> Unit, onSize: (Float) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Brush.entries.forEach { b ->
                    val icon: ImageVector = when (b) {
                        Brush.Pen -> Icons.Outlined.Create; Brush.Marker -> Icons.Outlined.BorderColor
                        Brush.Eraser -> Icons.Outlined.AutoFixNormal; Brush.Line -> Icons.Outlined.HorizontalRule
                        Brush.Box -> Icons.Outlined.CropSquare; Brush.Oval -> Icons.Outlined.Circle
                    }
                    FilledTonalIconToggleButton(checked = b == brush, onCheckedChange = { onBrush(b) }) { Icon(icon, b.label) }
                }
            }
            // Always there (so the page doesn't jump); picking a color while erasing goes back to the pen.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                COLORS.forEach { c ->
                    val picked = c == color
                    Box(Modifier.size(32.dp).background(Color(c), CircleShape)
                        .border(if (picked) 3.dp else 1.dp, if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        .clickable { onColor(c) })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    val dot = (size / 2.5f).coerceIn(2f, 36f).dp
                    Box(Modifier.size(dot).background(if (brush == Brush.Eraser) MaterialTheme.colorScheme.outline else Color(color).copy(
                        alpha = if (brush == Brush.Marker) 0.45f else 1f), CircleShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                }
                Slider(value = size, onValueChange = onSize, valueRange = 2f..90f, modifier = Modifier.weight(1f).padding(start = 8.dp))
            }
        }
    }
}
