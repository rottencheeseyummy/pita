package app.pita.player

import app.pita.core.Track
import kotlinx.coroutines.flow.StateFlow

enum class RepeatMode { Off, All, One }

data class PlayerState(
    val queue: List<Track> = emptyList(),
    val index: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.Off,
    val error: String? = null,
) {
    val track: Track? get() = queue.getOrNull(index)
    val hasNext: Boolean get() = index in 0 until queue.size - 1 || (repeat == RepeatMode.All && queue.isNotEmpty()) || (shuffle && queue.size > 1)
}

/** Kontrak pemutar. Android memakai Media3 di foreground service; Windows memakai WinRT MediaPlayer. */
interface Player {
    val state: StateFlow<PlayerState>
    /** Posisi terkini; murah dipanggil tiap frame dari thread UI. */
    fun positionMs(): Long
    fun play(tracks: List<Track>, startIndex: Int)
    fun toggle()
    fun pause()
    fun seekTo(ms: Long)
    fun next()
    fun previous()
    fun jumpTo(index: Int)
    fun playNext(track: Track)
    fun addToQueue(track: Track)
    fun removeAt(index: Int)
    fun move(from: Int, to: Int)
    fun setShuffle(on: Boolean)
    fun setRepeat(mode: RepeatMode)
    fun retry()
}

/** Antrean murni tanpa audio: dipakai pemutar Windows dan diuji langsung. */
class QueueModel(private val shuffler: (List<Int>) -> List<Int> = { it.shuffled() }) {
    var items: List<Track> = emptyList(); private set
    var index = -1; private set
    var repeat = RepeatMode.Off
    var shuffle = false; private set
    private var order: List<Int> = emptyList()

    val current get() = items.getOrNull(index)

    fun set(tracks: List<Track>, start: Int) {
        items = tracks; index = if (tracks.isEmpty()) -1 else start.coerceIn(tracks.indices); reorder()
    }
    fun setShuffle(on: Boolean) { shuffle = on; reorder() }
    private fun reorder() {
        order = if (!shuffle) items.indices.toList() else listOfNotNull(index.takeIf { it >= 0 }) + shuffler(items.indices.filter { it != index })
    }

    /** Indeks berikutnya; [auto] true bila lagu habis sendiri (repeat satu lagu hanya berlaku di sini). */
    fun peekNext(auto: Boolean): Int? {
        if (index < 0) return null
        if (auto && repeat == RepeatMode.One) return index
        val p = order.indexOf(index)
        return order.getOrNull(p + 1) ?: if (repeat == RepeatMode.All) order.firstOrNull() else null
    }
    fun peekPrevious(): Int? {
        if (index < 0) return null
        val p = order.indexOf(index)
        return order.getOrNull(p - 1) ?: if (repeat == RepeatMode.All) order.lastOrNull() else null
    }
    fun jump(i: Int) { if (i in items.indices) index = i }
    fun add(t: Track, next: Boolean) {
        if (items.isEmpty()) { set(listOf(t), 0); return }
        val at = if (next) index + 1 else items.size
        items = items.toMutableList().apply { add(at, t) }
        order = order.map { if (it >= at) it + 1 else it }.toMutableList().apply { if (next) add(indexOf(index) + 1, at) else add(at) }
    }
    /** Mengembalikan true bila lagu yang sedang aktif ikut terhapus. */
    fun remove(i: Int): Boolean {
        if (i !in items.indices) return false
        val wasCurrent = i == index
        items = items.toMutableList().apply { removeAt(i) }
        order = order.filter { it != i }.map { if (it > i) it - 1 else it }
        index = when { items.isEmpty() -> -1; i < index -> index - 1; else -> index.coerceAtMost(items.size - 1) }
        return wasCurrent
    }
    fun move(from: Int, to: Int) {
        if (from !in items.indices || to !in items.indices || from == to) return
        items = items.toMutableList().apply { add(to, removeAt(from)) }
        fun map(i: Int) = when { i == from -> to; from < to && i in (from + 1)..to -> i - 1; to < from && i in to until from -> i + 1; else -> i }
        index = map(index); order = if (shuffle) order.map(::map) else items.indices.toList()
    }
}
