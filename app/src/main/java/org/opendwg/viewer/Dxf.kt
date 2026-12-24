package org.opendwg.viewer

import java.io.BufferedReader
import kotlin.math.*

class Shape(val color: Int, val xy: FloatArray)
class Label(val color: Int, val text: String, val x: Float, val y: Float, val height: Float,
            val angle: Float, val alignX: Int, val alignY: Int)
class Drawing(val shapes: List<Shape>, val labels: List<Label>, val bounds: FloatArray,
              val count: Int, val skipped: Map<String, Int>)

private class Ent(val type: String) {
    val codes = ArrayList<Pair<Int, String>>()
    val children = ArrayList<Ent>()
    fun s(c: Int) = codes.firstOrNull { it.first == c }?.second
    fun d(c: Int, def: Double = 0.0) = s(c)?.toDoubleOrNull() ?: def
    fun i(c: Int, def: Int = 0) = s(c)?.toIntOrNull() ?: def
    fun all(c: Int) = codes.filter { it.first == c }.mapNotNull { it.second.toDoubleOrNull() }
}

/** 2D affine transform: x' = a*x + c*y + e, y' = b*x + d*y + f */
private class M(val a: Double, val b: Double, val c: Double, val d: Double, val e: Double, val f: Double) {
    fun x(px: Double, py: Double) = a * px + c * py + e
    fun y(px: Double, py: Double) = b * px + d * py + f
    operator fun times(o: M) = M(a * o.a + c * o.b, b * o.a + d * o.b, a * o.c + c * o.d,
        b * o.c + d * o.d, x(o.e, o.f), y(o.e, o.f))
}
private class Layer(val color: Int, val visible: Boolean)

/** AutoCAD Color Index to ARGB. 7 is drawn white on the dark background. */
private fun aci(n: Int): Int {
    val basic = intArrayOf(0xFFFFFF, 0xFF0000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x0000FF, 0xFF00FF, 0xFFFFFF, 0x808080, 0xC0C0C0)
    val rgb = when (n) {
        in 0..9 -> basic[n]
        in 10..249 -> {
            val hue = (n / 10 - 1) * 15.0
            val v = doubleArrayOf(1.0, 0.8, 0.6, 0.5, 0.35)[(n % 10) / 2]
            val s = if (n % 2 == 0) 1.0 else 0.5
            fun ch(off: Double): Int {
                val k = (off + hue / 60) % 6
                return (255 * (v - v * s * max(0.0, minOf(k, 4 - k, 1.0)))).toInt()
            }
            (ch(5.0) shl 16) or (ch(3.0) shl 8) or ch(1.0)
        }
        in 250..255 -> (0x50 + (n - 250) * 0x23) * 0x010101
        else -> 0xFFFFFF
    }
    return rgb or (0xFF shl 24)
}

private class Builder(val layers: Map<String, Layer>, val blocks: Map<String, Ent>) {
    val shapes = ArrayList<Shape>()
    val labels = ArrayList<Label>()
    val skipped = HashMap<String, Int>()
    var count = 0
    private var total = 0
    private var origin: Pair<Double, Double>? = null
    private val box = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    fun bounds() = if (box[0] > box[2]) floatArrayOf(0f, 0f, 1f, 1f) else box

    private fun put(x: Double, y: Double): Pair<Float, Float> {
        val o = origin ?: (x to y).also { origin = it }
        val px = (x - o.first).toFloat()
        val py = (o.second - y).toFloat()
        box[0] = min(box[0], px); box[1] = min(box[1], py)
        box[2] = max(box[2], px); box[3] = max(box[3], py)
        return px to py
    }

    private fun line(m: M, color: Int, pts: List<Pair<Double, Double>>) {
        if (pts.size < 2 || total > 3_000_000) return
        total += pts.size
        val out = FloatArray(pts.size * 2)
        pts.forEachIndexed { i, p ->
            val q = put(m.x(p.first, p.second), m.y(p.first, p.second))
            out[2 * i] = q.first; out[2 * i + 1] = q.second
        }
        shapes.add(Shape(color, out))
    }

    private fun arc(cx: Double, cy: Double, r: Double, start: Double, sweep: Double): List<Pair<Double, Double>> {
        val n = max(2, ceil(abs(sweep) / (PI / 36)).toInt())
        return (0..n).map { val t = start + sweep * it / n; cx + r * cos(t) to cy + r * sin(t) }
    }

    /** Polyline vertices with bulges (bulge = tan of a quarter of the arc angle). */
    private fun bulged(v: List<Triple<Double, Double, Double>>, closed: Boolean): List<Pair<Double, Double>> {
        if (v.isEmpty()) return emptyList()
        val out = arrayListOf(v[0].first to v[0].second)
        for (i in 0 until if (closed) v.size else v.size - 1) {
            val (x1, y1, b) = v[i]
            val (x2, y2, _) = v[(i + 1) % v.size]
            val chord = hypot(x2 - x1, y2 - y1)
            if (b != 0.0 && chord > 0) {
                val k = (1 - b * b) / (4 * b)
                val cx = (x1 + x2) / 2 - (y2 - y1) * k
                val cy = (y1 + y2) / 2 + (x2 - x1) * k
                out.addAll(arc(cx, cy, hypot(x1 - cx, y1 - cy), atan2(y1 - cy, x1 - cx), 4 * atan(b)).drop(1))
            } else out.add(x2 to y2)
        }
        return out
    }

    private fun spline(e: Ent): List<Pair<Double, Double>> {
        val ctrl = e.all(10).zip(e.all(20))
        val knots = e.all(40)
        val p = e.i(71, 3)
        if (p < 1 || ctrl.size <= p || knots.size < ctrl.size + p + 1) return e.all(11).zip(e.all(21))
        val w = e.all(41).let { if (it.size == ctrl.size) it else List(ctrl.size) { 1.0 } }
        val lo = knots[p]
        val hi = knots[ctrl.size]
        val n = min(2000, ctrl.size * 12)
        var k = p
        return (0..n).map { s ->
            val u = lo + (hi - lo) * s / n
            while (k < ctrl.size - 1 && u >= knots[k + 1]) k++
            val d = Array(p + 1) { j -> val i = j + k - p; doubleArrayOf(ctrl[i].first * w[i], ctrl[i].second * w[i], w[i]) }
            for (r in 1..p) for (j in p downTo r) {
                val i = j + k - p
                val den = knots[i + p - r + 1] - knots[i]
                val a = if (den == 0.0) 0.0 else (u - knots[i]) / den
                for (q in 0..2) d[j][q] = (1 - a) * d[j - 1][q] + a * d[j][q]
            }
            d[p][0] / d[p][2] to d[p][1] / d[p][2]
        }
    }

    private fun clean(s: String) = s
        .replace(Regex("""\\U\+([0-9A-Fa-f]{4})""")) { it.groupValues[1].toInt(16).toChar().toString() }
        .replace("\\P", "\n").replace("%%d", "°").replace("%%D", "°").replace("%%c", "Ø").replace("%%C", "Ø")
        .replace("%%p", "±").replace("%%P", "±").replace(Regex("""\\[ACcFfHQTWp][^;\\]*;"""), "")
        .replace(Regex("""\\[LlOoKk]"""), "").replace(Regex("""(?<!\\)[{}]"""), "")

    private fun label(e: Ent, m: M, color: Int) {
        val mtext = e.type == "MTEXT"
        val raw = if (mtext) e.codes.filter { it.first == 3 || it.first == 1 }.joinToString("") { it.second } else e.s(1) ?: ""
        if (raw.isBlank()) return
        val aligned = !mtext && (e.i(72) != 0 || e.i(73) != 0 || e.i(74) != 0) && e.s(11) != null
        val x = e.d(if (aligned) 11 else 10)
        val y = e.d(if (aligned) 21 else 20)
        val rot = if (mtext && e.s(11) != null) atan2(e.d(21), e.d(11)) else Math.toRadians(e.d(50))
        val dx = m.a * cos(rot) + m.c * sin(rot)
        val dy = m.b * cos(rot) + m.d * sin(rot)
        val h = e.d(40, 1.0) * hypot(m.c, m.d)
        val at = e.i(71, 1)
        val ax = if (mtext) (at - 1) % 3 else when (e.i(72)) { 1, 4 -> 1; 2 -> 2; else -> 0 }
        // 0 = anchor on baseline, 1 = middle, 2 = top
        val ay = if (mtext) { if (at <= 3) 2 else if (at <= 6) 1 else 0 }
                 else when (max(e.i(73), if (e.type == "TEXT") 0 else e.i(74))) { 2 -> 1; 3 -> 2; else -> 0 }
        val q = put(m.x(x, y), m.y(x, y))
        labels.add(Label(color, clean(raw), q.first, q.second, h.toFloat(), -Math.toDegrees(atan2(dy, dx)).toFloat(), ax, ay))
    }

    fun draw(e: Ent, parent: M, inherit: Int, insertLayer: String?, depth: Int) {
        if (depth > 8 || total > 3_000_000 || e.i(60) == 1) return
        val name = e.s(8).let { if ((it == null || it == "0") && insertLayer != null) insertLayer else it ?: "0" }
        val layer = layers[name]
        if (layer?.visible == false) return
        val index = e.i(62, 256)
        val color = e.s(420)?.toIntOrNull()?.let { it or (0xFF shl 24) }
            ?: when (index) { 0 -> inherit; 256 -> layer?.color ?: aci(7); else -> aci(abs(index)) }
        val ocs = e.type in setOf("CIRCLE", "ARC", "LWPOLYLINE", "POLYLINE", "INSERT", "TEXT", "ATTRIB", "SOLID", "TRACE")
        val m = if (ocs && e.d(230, 1.0) < 0) parent * M(-1.0, 0.0, 0.0, 1.0, 0.0, 0.0) else parent
        when (e.type) {
            "LINE" -> line(m, color, listOf(e.d(10) to e.d(20), e.d(11) to e.d(21)))
            "CIRCLE" -> line(m, color, arc(e.d(10), e.d(20), e.d(40), 0.0, 2 * PI))
            "ARC" -> line(m, color, arc(e.d(10), e.d(20), e.d(40), Math.toRadians(e.d(50)),
                Math.toRadians(((e.d(51) - e.d(50)) % 360 + 360) % 360)))
            "ELLIPSE" -> {
                val mx = e.d(11); val my = e.d(21)
                val ratio = e.d(40, 1.0) * (if (e.d(230, 1.0) < 0) -1 else 1)
                val from = e.d(41); var to = e.d(42, 2 * PI)
                if (to <= from) to += 2 * PI
                line(m, color, (0..72).map {
                    val t = from + (to - from) * it / 72
                    e.d(10) + mx * cos(t) - my * ratio * sin(t) to e.d(20) + my * cos(t) + mx * ratio * sin(t)
                })
            }
            "LWPOLYLINE" -> {
                val v = ArrayList<Triple<Double, Double, Double>>()
                for ((c, s) in e.codes) {
                    val n = s.toDoubleOrNull() ?: continue
                    if (c == 10) v.add(Triple(n, 0.0, 0.0))
                    else if (v.isNotEmpty() && c == 20) v[v.lastIndex] = v.last().copy(second = n)
                    else if (v.isNotEmpty() && c == 42) v[v.lastIndex] = v.last().copy(third = n)
                }
                line(m, color, bulged(v, e.i(70) and 1 == 1))
            }
            "POLYLINE" -> if (e.i(70) and (16 or 64) == 0)
                line(m, color, bulged(e.children.map { Triple(it.d(10), it.d(20), it.d(42)) }, e.i(70) and 1 == 1))
            else skipped.merge("3D MESH", 1, Int::plus)
            "SPLINE" -> line(m, color, spline(e))
            "LEADER" -> line(m, color, e.all(10).zip(e.all(20)))
            "POINT" -> line(m, color, listOf(e.d(10) to e.d(20), e.d(10) to e.d(20)))
            "SOLID", "TRACE", "3DFACE" -> {
                val order = if (e.type == "3DFACE") listOf(0, 1, 2, 3, 0) else listOf(0, 1, 3, 2, 0)
                line(m, color, order.map { e.d(10 + it) to e.d(20 + it) })
            }
            "TEXT", "MTEXT", "ATTRIB" -> label(e, m, color)
            "INSERT", "DIMENSION" -> {
                val block = blocks[e.s(2)]
                if (block == null) skipped.merge(e.type, 1, Int::plus)
                else if (e.type == "DIMENSION") block.children.forEach { draw(it, m, color, name, depth + 1) }
                else {
                    val r = Math.toRadians(e.d(50)); val sx = e.d(41, 1.0); val sy = e.d(42, 1.0)
                    for (row in 0 until max(1, e.i(71, 1))) for (col in 0 until max(1, e.i(70, 1))) {
                        val t = M(1.0, 0.0, 0.0, 1.0, e.d(10), e.d(20)) *
                            M(cos(r), sin(r), -sin(r), cos(r), 0.0, 0.0) *
                            M(1.0, 0.0, 0.0, 1.0, col * e.d(44), row * e.d(45)) *
                            M(sx, 0.0, 0.0, sy, 0.0, 0.0) *
                            M(1.0, 0.0, 0.0, 1.0, -block.d(10), -block.d(20))
                        block.children.forEach { draw(it, m * t, color, name, depth + 1) }
                    }
                    e.children.forEach { draw(it, parent, color, name, depth + 1) }
                }
            }
            "ATTDEF", "VIEWPORT" -> return
            else -> skipped.merge(e.type, 1, Int::plus)
        }
        if (depth == 0) count++
    }
}

/** Reads ASCII DXF: layers, blocks and model-space entities. */
fun parseDxf(reader: BufferedReader): Drawing {
    val records = ArrayList<Ent>()
    var current: Ent? = null
    while (true) {
        val code = reader.readLine()?.trim()?.toIntOrNull() ?: break
        val value = reader.readLine() ?: break
        if (code == 0) current = Ent(value.trim()).also { records.add(it) }
        else current?.codes?.add(code to if (code == 1 || code == 3) value else value.trim())
    }
    val layers = HashMap<String, Layer>()
    val blocks = HashMap<String, Ent>()
    val entities = ArrayList<Ent>()
    var section = ""
    var block: Ent? = null
    var owner: Ent? = null
    for (r in records) {
        when (r.type) {
            "SECTION" -> section = r.s(2) ?: ""
            "ENDSEC" -> section = ""
            "LAYER" -> if (section == "TABLES") {
                val c = r.i(62, 7)
                val rgb = r.s(420)?.toIntOrNull()?.let { it or (0xFF shl 24) } ?: aci(abs(c))
                layers[r.s(2) ?: "0"] = Layer(rgb, c >= 0 && r.i(70) and 1 == 0)
            }
            "BLOCK" -> block = r.also { blocks[r.s(2) ?: ""] = r }
            "ENDBLK" -> block = null
            "SEQEND" -> owner = null
            "VERTEX" -> owner?.children?.add(r)
            else -> {
                if (r.type == "ATTRIB" && owner != null) owner.children.add(r)
                else if (section == "BLOCKS") block?.children?.add(r)
                else if (section == "ENTITIES" && r.i(67) == 0) entities.add(r)
                if (r.type == "POLYLINE" || (r.type == "INSERT" && r.i(66) == 1)) owner = r
            }
        }
    }
    val b = Builder(layers, blocks)
    val identity = M(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
    entities.forEach { b.draw(it, identity, aci(7), null, 0) }
    return Drawing(b.shapes, b.labels, b.bounds(), b.count, b.skipped)
}
