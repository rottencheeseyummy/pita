package app.pita.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.*

/**
 * Menggambar pita dua sisi. Lebar mengikuti cos(puntiran): saat tandanya berubah, pita terlihat dari belakang
 * dan memakai warna [back]. Bentuk datar tanpa gradasi; kesan kain datang dari puntirannya.
 */
fun DrawScope.drawRibbon(
    from: Float, to: Float, steps: Int, width: Float, front: Color, back: Color,
    twist: (Float) -> Float = { 0f }, at: (Float) -> Offset,
) {
    if (to <= from) return
    val n = max(2, (steps * (to - from)).roundToInt() + 1)
    val lx = FloatArray(n + 2)
    val ly = FloatArray(n + 2)
    val rx = FloatArray(n + 2)
    val ry = FloatArray(n + 2)
    var count = 0
    var side = 0
    val path = Path()
    fun flush(color: Color) {
        if (count < 2) { count = 0; return }
        path.reset()
        path.moveTo(lx[0], ly[0])
        for (i in 1 until count) path.lineTo(lx[i], ly[i])
        for (i in count - 1 downTo 0) path.lineTo(rx[i], ry[i])
        path.close()
        drawPath(path, color)
        count = 0
    }
    val e = 0.002f
    val span = to - from
    for (i in 0..n) {
        val t = from + span * i / n
        val c = at(t)
        val a = at((t - e).coerceAtLeast(0f))
        val b = at((t + e).coerceAtMost(1f))
        val dx = b.x - a.x; val dy = b.y - a.y; val len = hypot(dx, dy).coerceAtLeast(1e-4f)
        val k = cos(twist(t)); val s = if (k >= 0) 1 else -1
        // Pita tidak pernah setipis garis: tepinya tetap terlihat saat menyamping.
        val hw = width / 2 * max(abs(k), 0.10f)
        val nx = -dy / len * hw; val ny = dx / len * hw
        val lxx = c.x + nx; val lyy = c.y + ny; val rxx = c.x - nx; val ryy = c.y - ny
        if (side != 0 && s != side) {
            lx[count] = lxx; ly[count] = lyy; rx[count] = rxx; ry[count] = ryy; count++
            flush(if (side > 0) front else back)
        }
        lx[count] = lxx; ly[count] = lyy; rx[count] = rxx; ry[count] = ryy; count++
        side = s
    }
    flush(if (side >= 0) front else back)
}

/** Pita lurus dengan ujung berlekuk V (swallowtail), mis. penanda navigasi dan label. */
fun swallowtail(x: Float, y: Float, w: Float, h: Float, notch: Float, down: Boolean = false): Path = Path().apply {
    if (down) { moveTo(x, y); lineTo(x + w, y); lineTo(x + w, y + h); lineTo(x + w / 2, y + h - notch); lineTo(x, y + h) }
    else { moveTo(x, y); lineTo(x + w, y); lineTo(x + w - notch, y + h / 2); lineTo(x + w, y + h); lineTo(x, y + h) }
    close()
}

/** Titik pada kurva Bezier kubik. */
fun cubic(a: Offset, b: Offset, c: Offset, d: Offset, t: Float): Offset {
    val u = 1 - t
    return a * (u * u * u) + b * (3 * u * u * t) + c * (3 * u * t * t) + d * (t * t * t)
}
