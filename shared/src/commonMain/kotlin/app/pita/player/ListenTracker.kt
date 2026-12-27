package app.pita.player

import app.pita.core.Track
import app.pita.data.Listen
import app.pita.streak.StreakRules
import kotlin.uuid.Uuid

/**
 * Mengubah "sedang memutar" menjadi catatan mendengarkan. Waktu dihitung dari jam monoton, jadi seek,
 * jeda, buffering, dan perubahan jam sistem tidak menambah menit. Dipanggil dari service pemutar
 * supaya tetap mencatat ketika UI sudah ditutup.
 */
class ListenTracker(
    private val device: String,
    private val wallMs: () -> Long,
    private val monoMs: () -> Long,
    private val offsetSec: (Long) -> Int = { StreakRules.offsetSec(it) },
    private val newId: () -> String = { Uuid.random().toHexString() },
    private val sink: (Listen) -> Unit,
) {
    private var track: Track? = null
    private var playing = false
    private var lastMono = 0L
    private var open: Listen? = null
    private var written = 0L

    fun update(track: Track?, playing: Boolean) {
        accumulate()
        if (track?.key != this.track?.key) { flush(true); open = null; written = 0 }
        if (this.playing && !playing) flush(true)
        this.track = track; this.playing = playing; lastMono = monoMs()
    }

    /** Lagu yang sama diulang dari awal: mulai catatan baru. */
    fun restarted() { accumulate(); flush(true); open = null; written = 0; lastMono = monoMs() }

    /** Dipanggil berkala (±5 detik) selama memutar. */
    fun tick() { accumulate(); flush(false) }

    private fun accumulate() {
        val now = monoMs()
        val t = track
        if (playing && t != null) {
            // Batas atas melindungi dari laptop yang tidur: jeda panjang tanpa tick bukan waktu mendengarkan.
            var delta = (now - lastMono).coerceIn(0, MAX_GAP_MS)
            val wall = wallMs(); val off = offsetSec(wall); val day = StreakRules.dayOf(wall, off)
            val cur = open
            if (cur == null) {
                open = Listen(newId(), device, wall - delta, StreakRules.dayOf(wall - delta, off), off, 0, t)
            }
            val o = open!!
            if (day > o.day) {
                val midnight = StreakRules.nextMidnight(o.at, o.offset)
                val after = (wall - midnight).coerceIn(0, delta)
                open = o.copy(ms = o.ms + delta - after); flush(true)
                open = Listen(newId(), device, wall - after, day, off, after, t, continued = true); written = 0
                delta = 0
            }
            open = open!!.let { it.copy(ms = it.ms + delta) }
        }
        lastMono = now
    }

    private fun flush(force: Boolean) {
        val o = open ?: return
        if (o.ms < MIN_MS && !o.continued || o.ms <= written) return
        if (force || o.ms - written >= WRITE_EVERY_MS) { written = o.ms; sink(o) }
    }

    companion object { const val MIN_MS = 5_000L; const val WRITE_EVERY_MS = 15_000L; const val MAX_GAP_MS = 30_000L }
}
