package org.opendwg.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import java.io.BufferedReader

class Drawing(val path: Path, val shown: Int, val skipped: Int)

/** Reads ASCII DXF: LINE, CIRCLE, ARC and LWPOLYLINE (straight segments). */
fun parseDxf(reader: BufferedReader): Drawing {
    val path = Path()
    var shown = 0
    var skipped = 0
    var inEntities = false
    var type = ""
    val values = HashMap<Int, Double>()
    val points = ArrayList<Pair<Double, Double>>()
    var origin: Pair<Double, Double>? = null

    // Coordinates are shifted to the first point (keeps Float precise); Y is flipped for the screen.
    fun pt(x: Double, y: Double): Offset {
        val o = origin ?: (x to y).also { origin = it }
        return Offset((x - o.first).toFloat(), (o.second - y).toFloat())
    }
    fun v(code: Int) = values[code] ?: 0.0
    fun circle(): Rect = Rect(pt(v(10), v(20)), v(40).toFloat())

    fun flush() {
        if (!inEntities || type.isEmpty()) return
        when (type) {
            "LINE" -> {
                val a = pt(v(10), v(20))
                val b = pt(v(11), v(21))
                path.moveTo(a.x, a.y); path.lineTo(b.x, b.y)
            }
            "CIRCLE" -> path.addOval(circle())
            "ARC" -> {
                val sweep = ((v(51) - v(50)) % 360 + 360) % 360
                path.arcTo(circle(), (-v(50) - sweep).toFloat(), sweep.toFloat(), true)
            }
            "LWPOLYLINE" -> if (points.isNotEmpty()) {
                points.forEachIndexed { i, p ->
                    val o = pt(p.first, p.second)
                    if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                }
                if (v(70).toInt() and 1 == 1) path.close()
            }
            else -> { skipped++; return }
        }
        shown++
    }

    while (true) {
        val code = reader.readLine()?.trim()?.toIntOrNull() ?: break
        val value = reader.readLine()?.trim() ?: break
        if (code == 0) {
            flush()
            values.clear(); points.clear()
            type = value
            if (value == "ENDSEC") { inEntities = false; type = "" }
            if (value == "SECTION") type = ""
        } else if (code == 2 && value == "ENTITIES") {
            inEntities = true
        } else {
            val n = value.toDoubleOrNull() ?: continue
            values[code] = n
            if (type == "LWPOLYLINE") {
                if (code == 10) points.add(n to 0.0)
                if (code == 20 && points.isNotEmpty()) points[points.lastIndex] = points.last().first to n
            }
        }
    }
    flush()
    return Drawing(path, shown, skipped)
}
