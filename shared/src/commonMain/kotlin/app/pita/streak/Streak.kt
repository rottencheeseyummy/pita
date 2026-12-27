package app.pita.streak

import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetIn
import kotlin.time.Instant

/**
 * Aturan streak:
 * - Satu hari terhitung bila total mendengarkan nyata (bukan lompat posisi, bukan jeda) mencapai [GOAL_MS].
 * - Tanggal dibekukan saat mendengarkan, memakai zona waktu perangkat ketika itu. Pindah zona atau
 *   sinkron ke perangkat lain tidak pernah menggeser hari yang sudah lewat.
 * - Lagu yang melewati tengah malam dipecah ke dua hari.
 * - Hari ini yang belum penuh tidak memutus streak; streak putus bila satu hari penuh terlewat.
 */
object StreakRules {
    const val GOAL_MS = 10 * 60_000L
    const val DAY_MS = 86_400_000L

    fun dayOf(epochMs: Long, offsetSec: Int): Long = floorDiv(epochMs + offsetSec * 1000L, DAY_MS)
    fun nextMidnight(epochMs: Long, offsetSec: Int): Long = (dayOf(epochMs, offsetSec) + 1) * DAY_MS - offsetSec * 1000L
    fun offsetSec(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): Int = Instant.fromEpochMilliseconds(epochMs).offsetIn(zone).totalSeconds

    private fun floorDiv(a: Long, b: Long): Long { val q = a / b; return if (a % b != 0L && (a < 0) != (b < 0)) q - 1 else q }

    fun compute(perDay: Map<Long, Long>, today: Long): StreakSummary {
        // Terbang ke barat melewati garis tanggal bisa membuat "hari ini" lebih kecil dari hari tercatat terakhir.
        val now = maxOf(today, perDay.keys.filter { it <= today + 1 }.maxOrNull() ?: today)
        val done = perDay.filter { it.value >= GOAL_MS && it.key <= now }.keys
        val todayDone = now in done
        var current = 0
        var d = if (todayDone) now else now - 1
        while (d in done) { current++; d-- }
        var best = 0; var run = 0; var prev = Long.MIN_VALUE
        for (x in done.sorted()) { run = if (x == prev + 1) run + 1 else 1; best = maxOf(best, run); prev = x }
        return StreakSummary(current, best, todayDone, perDay[now] ?: 0, now, perDay, done.size)
    }
}

data class StreakSummary(
    val current: Int, val best: Int, val todayDone: Boolean, val todayMs: Long,
    val today: Long, val perDay: Map<Long, Long>, val totalDays: Int,
) {
    val todayProgress: Float get() = (todayMs.toFloat() / StreakRules.GOAL_MS).coerceIn(0f, 1f)
    val remainingMinutes: Int get() = (((StreakRules.GOAL_MS - todayMs).coerceAtLeast(0) + 59_999) / 60_000).toInt()

    companion object { val Empty = StreakSummary(0, 0, false, 0, 0, emptyMap(), 0) }
}
