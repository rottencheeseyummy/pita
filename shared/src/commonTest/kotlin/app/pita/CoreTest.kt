package app.pita

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.pita.core.*
import app.pita.data.Listen
import app.pita.design.*
import app.pita.lyrics.*
import app.pita.player.*
import app.pita.provider.*
import app.pita.streak.StreakRules
import app.pita.ui.*
import kotlinx.serialization.json.*
import kotlin.test.*

fun track(id: String, ms: Long = 200_000) = Track("audius", id, "Lagu $id", "Artis", durationMs = ms)
private const val MIN = 60_000L

class LyricsTest {
    @Test fun lrcBasicMultiStampAndOffset() {
        val l = LrcParser.parse("[ar:Seseorang]\n[offset:500]\n[00:10.00][00:30.5]Ulang\n[00:20.250]Tengah\n[00:25.00]")!!
        assertTrue(l.synced); assertEquals(LyricTiming.Line, l.timing)
        assertEquals(listOf(9_500L, 19_750L, 24_500L, 30_000L), l.lines.map { it.startMs })
        assertEquals("Ulang", l.lines[3].text)
    }
    @Test fun lrcWordLevel() {
        val l = LrcParser.parse("[00:01.00]<00:01.00>Satu <00:01.50>dua <00:02.00>tiga")!!
        assertEquals(LyricTiming.Word, l.timing); assertEquals("Satu dua tiga", l.lines[0].text)
        assertEquals(listOf(1000L, 1500L, 2000L), l.lines[0].words.map { it.startMs })
        assertEquals(l.lines.map { it.words }, LrcParser.parse(l.toLrc())!!.lines.map { it.words })
    }
    @Test fun plainTextIsNeverCalledSynced() {
        val l = LrcParser.parse("Baris satu\n\nBaris dua")!!
        assertFalse(l.synced); assertEquals(LyricTiming.None, l.timing); assertEquals(-1, l.indexAt(5000)); assertEquals(3, l.lines.size)
        assertNull(LrcParser.parse("  \n "))
    }
    @Test fun lyricsfileWords() {
        val y = "version: '1.0'\nmetadata:\n  title: X\nlines:\n- text: It's a test\n  start_ms: 1000\n  end_ms: 3000\n  words:\n  - text: It's\n    start_ms: 1000\n  - text: a\n    start_ms: 1500\n  - text: test\n    start_ms: 2000\n- text: 'don''t: stop'\n  start_ms: 4000\n"
        val l = LyricsfileParser.parse(y)!!
        assertEquals(2, l.lines.size); assertEquals(listOf("It's ", "a ", "test"), l.lines[0].words.map { it.text }); assertEquals(3000, l.lines[0].endMs)
        assertEquals("don't: stop", l.lines[1].text); assertEquals(LyricTiming.Word, l.timing)
        assertNull(LyricsfileParser.parse("version: '1.0'\nlines: []\n"))
    }
    @Test fun sungProgressFollowsWords() {
        val line = LyricLine(0, "ab cd", 2000, listOf(LyricWord(0, "ab "), LyricWord(1000, "cd")))
        assertEquals(0f, sungChars(line, 2000, 0)); assertEquals(1.5f, sungChars(line, 2000, 500)); assertEquals(3f, sungChars(line, 2000, 1000)); assertEquals(5f, sungChars(line, 2000, 2500))
    }
    @Test fun wrongDurationIsRejected() {
        fun row(d: Double, synced: Boolean) = buildJsonObject { put("duration", d); if (synced) put("syncedLyrics", "[00:01.00]a") else put("plainLyrics", "a") }
        assertNull(LrclibClient.pick(listOf(row(260.0, true)), track("a", 200_000)))
        assertEquals(201.0, LrclibClient.pick(listOf(row(200.0, false), row(201.0, true), row(300.0, true)), track("a", 200_000))!!["duration"]!!.jsonPrimitive.double)
        assertEquals("Judul", LrclibClient.cleanTitle("Judul (Official Video)")); assertEquals("In The System", LrclibClient.cleanTitle("1. In The System"))
    }
    @Test fun interludesAreInserted() {
        val l = Lyrics(listOf(LyricLine(9000, "a", 10_000), LyricLine(20_000, "b")), true)
        assertEquals(listOf("", "a", "", "b"), displayLines(l).map { it.text })
    }
}

class StreakTest {
    private val g = StreakRules.GOAL_MS
    @Test fun todayUnfinishedKeepsStreak() {
        val s = StreakRules.compute(mapOf(8L to g, 9L to g, 10L to 1000L), 10)
        assertEquals(2, s.current); assertFalse(s.todayDone)
        assertEquals(3, StreakRules.compute(mapOf(8L to g, 9L to g, 10L to g), 10).current)
    }
    @Test fun missedDayBreaks() {
        val s = StreakRules.compute(mapOf(5L to g, 6L to g, 7L to g, 9L to g), 10)
        assertEquals(1, s.current); assertEquals(3, s.best); assertEquals(4, s.totalDays)
        assertEquals(0, StreakRules.compute(mapOf(8L to g), 10).current)
        assertEquals(0, StreakRules.compute(mapOf(9L to g - 1), 10).current)
    }
    @Test fun dayUsesOffsetOfListening() {
        val t = 1_798_300_800_000L // 2026-12-26T16:00Z
        assertEquals(StreakRules.dayOf(t, 0) , StreakRules.dayOf(t, 7 * 3600))
        assertEquals(StreakRules.dayOf(t, 0) + 1, StreakRules.dayOf(t, 9 * 3600))
        assertEquals(-1, StreakRules.dayOf(-1, 0))
        assertEquals(t + 60 * MIN, StreakRules.nextMidnight(t, 7 * 3600))
    }
    @Test fun crossingDateLineWestDoesNotBreak() { assertEquals(2, StreakRules.compute(mapOf(10L to g, 11L to g), 10).current) }
    @Test fun farFutureDaysFromWrongClockIgnored() { assertEquals(1, StreakRules.compute(mapOf(10L to g, 400L to g), 10).current) }
}

class TrackerTest {
    private var wall = 1_798_300_800_000L; private var mono = 0L; private var n = 0
    private val out = LinkedHashMap<String, Listen>()
    private val t = ListenTracker("dev", { wall }, { mono }, { 0 }, { "id${n++}" }) { out[it.id] = it }
    private fun pass(ms: Long, step: Long = 5000) { var left = ms; while (left > 0) { val d = minOf(step, left); wall += d; mono += d; left -= d; t.tick() } }

    @Test fun countsOnlyPlayingTime() {
        t.update(track("a"), true); pass(60_000); t.update(track("a"), false); pass(300_000); t.update(track("a"), true); pass(30_000); t.update(track("b"), true)
        assertEquals(1, out.size); assertEquals(90_000, out.values.single().ms)
    }
    @Test fun skippedTracksAreNotHistory() { t.update(track("a"), true); pass(3000); t.update(track("b"), true); pass(3000); t.update(null, false); assertTrue(out.isEmpty()) }
    @Test fun sleepingLaptopDoesNotCount() { t.update(track("a"), true); wall += 8 * 3_600_000; mono += 8 * 3_600_000; t.update(track("a"), false); assertTrue(out.values.sumOf { it.ms } <= ListenTracker.MAX_GAP_MS) }
    @Test fun wallClockJumpDoesNotCount() { t.update(track("a"), true); pass(20_000); wall += 3_600_000; pass(20_000); t.update(null, false); assertEquals(40_000, out.values.sumOf { it.ms }) }
    @Test fun midnightSplitsIntoTwoDays() {
        wall = StreakRules.nextMidnight(wall, 0) - 60_000
        t.update(track("a", 600_000), true); pass(180_000, 7000); t.update(null, false)
        val l = out.values.toList(); assertEquals(2, l.size); assertEquals(l[0].day + 1, l[1].day)
        assertEquals(60_000, l[0].ms); assertEquals(120_000, l[1].ms); assertTrue(l[1].continued)
    }
    @Test fun repeatStartsNewEntry() { t.update(track("a"), true); pass(20_000); t.restarted(); pass(20_000); t.update(null, false); assertEquals(listOf(20_000L, 20_000L), out.values.map { it.ms }) }
}

class QueueTest {
    private val abcd = "abcd".map { track(it.toString()) }
    private fun q(shuffler: (List<Int>) -> List<Int> = { it.reversed() }) = QueueModel(shuffler).apply { set(abcd, 1) }
    @Test fun nextPrevRepeat() {
        val q = q(); assertEquals(2, q.peekNext(true)); assertEquals(0, q.peekPrevious()); q.jump(3); assertNull(q.peekNext(true))
        q.repeat = RepeatMode.All; assertEquals(0, q.peekNext(true)); q.repeat = RepeatMode.One; assertEquals(3, q.peekNext(true)); assertNull(q.peekNext(false))
    }
    @Test fun shuffleVisitsEveryTrackOnce() {
        val q = q(); q.setShuffle(true); val seen = mutableListOf(q.index); while (true) { val n = q.peekNext(true) ?: break; q.jump(n); seen += n }
        assertEquals(listOf(1, 3, 2, 0), seen); q.setShuffle(false); assertEquals(1, q.peekNext(true))
    }
    @Test fun editingKeepsCurrentTrack() {
        val q = q(); q.move(1, 3); assertEquals("b", q.current!!.id); assertEquals("acdb", q.items.joinToString("") { it.id })
        assertFalse(q.remove(0)); assertEquals("b", q.current!!.id); q.add(track("x"), true); assertEquals("x", q.items[q.peekNext(false)!!].id)
        q.setShuffle(true); q.add(track("y"), true); assertEquals("y", q.items[q.peekNext(false)!!].id); q.move(0, 2); assertEquals("b", q.current!!.id)
        assertTrue(q.remove(q.index)); assertEquals(4, q.items.size)
        val one = QueueModel(); one.add(track("a"), false); assertEquals(0, one.index); one.remove(0); assertNull(one.current)
    }
}

class ProviderTest {
    @Test fun audiusHidesWhatCannotPlay() {
        fun t(id: String, extra: String) = """{"id":"$id","title":"T","duration":60,"user":{"name":"U"},"artwork":{"150x150":"s","480x480":"m","1000x1000":"l"},"is_streamable":true$extra}"""
        val l = AudiusProvider.parse("""{"data":[${t("a", "")},${t("b", ",\"is_stream_gated\":true")},${t("c", ",\"access\":{\"stream\":false}")},${t("d", ",\"is_delete\":true")},{"id":"e"},${t("a", "")}]}""")
        assertEquals(listOf("a"), l.map { it.id }); assertEquals(60_000, l[0].durationMs); assertEquals("l", l[0].artworkLarge)
    }
    @Test fun audiusPutsVerifiedArtistsFirst() {
        fun u(id: String, songs: Int, ok: Boolean) = """{"id":"$id","name":"Nama","track_count":$songs,"is_verified":$ok}"""
        val l = AudiusProvider.parseArtists("""{"data":[${u("fans", 3, false)},${u("kosong", 0, true)},${u("resmi", 1, true)}]}""")
        assertEquals(listOf("resmi", "fans"), l.map { it.id })
    }
    @Test fun jamendoBadKeyIsExplained() { assertFailsWith<PitaError.NeedsConfig> { JamendoProvider.parse("""{"headers":{"status":"failed","code":5},"results":[]}""") } }
}

class DesignTest {
    @Test fun everySlotStaysInside() { for (r in BundleRatio.entries) for (s in BundleDesign.stagger(r)) assertEquals(s, s.clamp()); for ((_, l) in BundleDesign.arrangements) { assertEquals(4, l.size); l.forEach { s -> assertTrue(s.x >= 0 && s.y >= 0 && s.x + s.w <= 1.001f && s.y + s.h <= 1.001f) } } }
    @Test fun clampAndArrangeKeepTracks() {
        val d = BundleDesign.fresh("x").withSlot(2) { it.copy(track = track("a"), x = 5f, w = .01f) }
        assertTrue(d.slots[2].x + d.slots[2].w <= 1f); assertEquals(Slot.MIN, d.slots[2].w)
        assertEquals("a", d.arranged(BundleDesign.arrangements[1].second).slots[2].track!!.id)
        assertEquals(d, PitaJson.decodeFromString(BundleDesign.serializer(), PitaJson.encodeToString(BundleDesign.serializer(), d)))
        assertEquals(0f, d.copy(photoX = .4f).boundPhoto().photoX)
    }
    @Test fun snapping() { assertEquals(.06f, Snap.edge(.065f, .3f, emptyList()).value, 1e-4f); assertNull(Snap.edge(.2f, .23f, emptyList()).guide); assertEquals(.25f, Snap.edge(.2525f, .4f, listOf(.25f)).value, 1e-4f) }
    private fun ratio(a: Color, b: Color): Float { val x = a.luminance() + .05f; val y = b.luminance() + .05f; return maxOf(x, y) / minOf(x, y) }
    @Test fun textContrastMeetsAA() {
        Spools.forEach { assertTrue(ratio(it.front, it.ink) >= 4.5f, "${it.name} ${ratio(it.front, it.ink)}") }
        for (c in listOf(Siang, Malam)) for (bg in listOf(c.ground, c.surface, c.raised)) { assertTrue(ratio(c.ink, bg) >= 7f); assertTrue(ratio(c.soft, bg) >= 4.5f) }
    }
}
