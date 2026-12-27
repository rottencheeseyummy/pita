package app.pita.lyrics

import kotlinx.serialization.Serializable

@Serializable
data class LyricWord(val startMs: Long, val text: String)

@Serializable
data class LyricLine(val startMs: Long, val text: String, val endMs: Long? = null, val words: List<LyricWord> = emptyList())

enum class LyricTiming { Word, Line, None }

@Serializable
data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val instrumental: Boolean = false, val source: String = "") {
    val timing: LyricTiming get() = when {
        !synced -> LyricTiming.None
        lines.any { it.words.isNotEmpty() } -> LyricTiming.Word
        else -> LyricTiming.Line
    }

    /** Indeks baris aktif pada [ms], atau -1 sebelum baris pertama. */
    fun indexAt(ms: Long): Int {
        if (!synced) return -1
        var lo = 0; var hi = lines.size - 1; var r = -1
        while (lo <= hi) { val m = (lo + hi) / 2; if (lines[m].startMs <= ms) { r = m; lo = m + 1 } else hi = m - 1 }
        return r
    }

    fun endOf(i: Int): Long = lines[i].endMs ?: lines.getOrNull(i + 1)?.startMs ?: (lines[i].startMs + 5000)

    fun toLrc(): String = lines.joinToString("\n") { l ->
        if (!synced) l.text else {
            val body = if (l.words.isEmpty()) l.text else l.words.joinToString("") { "<${stamp(it.startMs)}>${it.text}" }
            "[${stamp(l.startMs)}]$body"
        }
    }

    companion object {
        fun stamp(ms: Long): String {
            val cs = ms / 10
            return "${(cs / 6000).toString().padStart(2, '0')}:${(cs / 100 % 60).toString().padStart(2, '0')}.${(cs % 100).toString().padStart(2, '0')}"
        }
    }
}

/** Membaca LRC biasa, LRC dengan banyak stempel per baris, offset, dan LRC "enhanced" (<mm:ss.xx> per kata). */
object LrcParser {
    private val stamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val wordStamp = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val tag = Regex("""^\[([a-zA-Z#]+):(.*)]$""")

    fun parse(text: String, source: String = ""): Lyrics? {
        var offset = 0L
        val out = ArrayList<LyricLine>()
        val plain = ArrayList<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim().trimStart('\uFEFF')
            tag.matchEntire(line)?.let { m ->
                if (m.groupValues[1].equals("offset", true)) offset = m.groupValues[2].trim().toLongOrNull() ?: 0
                null
            }
            if (tag.matches(line)) continue
            val stamps = ArrayList<Long>()
            var pos = 0
            while (true) {
                val m = stamp.find(line, pos) ?: break
                if (m.range.first != pos) break
                stamps += ms(m); pos = m.range.last + 1
            }
            if (stamps.isEmpty()) { plain += line; continue }
            val body = line.substring(pos)
            val marks = wordStamp.findAll(body).toList()
            val words = marks.mapIndexedNotNull { i, m ->
                val end = marks.getOrNull(i + 1)?.range?.first ?: body.length
                val w = body.substring(m.range.last + 1, end)
                if (w.isBlank()) null else LyricWord(ms(m), w)
            }
            val clean = if (words.isEmpty()) wordStamp.replace(body, "").trim() else words.joinToString("") { it.text }.trim()
            // Stempel kata bersifat absolut; hanya sah untuk kemunculan pertama baris yang berulang.
            stamps.forEachIndexed { i, s -> out += LyricLine(s, clean, words = if (i == 0) words else emptyList()) }
        }
        if (out.isNotEmpty()) {
            // LRC: offset positif berarti lirik muncul lebih cepat.
            val lines = out.map { l -> l.copy(startMs = (l.startMs - offset).coerceAtLeast(0), words = l.words.map { it.copy(startMs = (it.startMs - offset).coerceAtLeast(0)) }) }
                .sortedBy { it.startMs }
            return Lyrics(lines, synced = true, source = source)
        }
        val body = plain.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        return if (body.isEmpty()) null else Lyrics(body.map { LyricLine(0, it) }, synced = false, source = source)
    }

    private fun ms(m: MatchResult): Long {
        val (a, b, c) = m.destructured
        val frac = if (c.isEmpty()) 0 else c.padEnd(3, '0').toLong()
        return a.toLong() * 60_000 + b.toLong() * 1000 + frac
    }
}

/**
 * Membaca subset YAML yang dipakai "lyricsfile" LRCLIB (lines[].text/start_ms/end_ms/words[]).
 * Sengaja bukan parser YAML umum: bentuk lain menghasilkan null dan pemanggil jatuh kembali ke LRC.
 */
object LyricsfileParser {
    fun parse(yaml: String, source: String = ""): Lyrics? {
        class L(var text: String = "", var start: Long = -1, var end: Long? = null, val words: ArrayList<Pair<String, Long>> = ArrayList())
        val lines = ArrayList<L>()
        var inLines = false; var lineIndent = -1; var inWords = false
        var wText: String? = null; var wStart = -1L
        fun flushWord() { val t = wText; if (t != null && wStart >= 0) lines.lastOrNull()?.words?.add(t to wStart); wText = null; wStart = -1 }
        for (raw in yaml.lineSequence()) {
            if (raw.isBlank()) continue
            val indent = raw.length - raw.trimStart().length
            var s = raw.trim()
            if (indent == 0 && !s.startsWith("- ")) { flushWord(); inLines = s.startsWith("lines:"); continue }
            if (!inLines) continue
            val item = s.startsWith("- ")
            if (item) {
                if (lineIndent < 0) lineIndent = indent
                if (indent == lineIndent) { flushWord(); inWords = false; lines += L() } else if (inWords) { flushWord(); wText = "" }
                s = s.drop(2).trim()
            }
            val colon = s.indexOf(':'); if (colon < 0) continue
            val key = s.substring(0, colon); val v = s.substring(colon + 1).trim()
            val cur = lines.lastOrNull() ?: continue
            if (key == "words") { inWords = true; continue }
            if (inWords) when (key) { "text" -> wText = scalar(v); "start_ms" -> wStart = v.toLongOrNull() ?: -1 }
            else when (key) { "text" -> cur.text = scalar(v); "start_ms" -> cur.start = v.toLongOrNull() ?: -1; "end_ms" -> cur.end = v.toLongOrNull() }
        }
        flushWord()
        val ok = lines.filter { it.start >= 0 }
        if (ok.isEmpty()) return null
        return Lyrics(ok.map { l -> LyricLine(l.start, l.text, l.end, joinWords(l.text, l.words)) }.sortedBy { it.startMs }, synced = true, source = source)
    }

    /** Mengembalikan spasi asli antar kata dengan mencocokkan kata ke teks baris. */
    private fun joinWords(text: String, words: List<Pair<String, Long>>): List<LyricWord> {
        var pos = 0
        val out = ArrayList<LyricWord>()
        words.forEachIndexed { i, (w, start) ->
            val t = w.trim()
            val at = text.indexOf(t, pos).takeIf { it >= 0 } ?: return emptyList()
            val next = words.getOrNull(i + 1)?.first?.trim()?.let { text.indexOf(it, at + t.length) }?.takeIf { it >= 0 } ?: text.length
            out += LyricWord(start, text.substring(if (i == 0) 0 else at, next)); pos = next
        }
        return out
    }

    private fun scalar(v: String): String = when {
        v.length >= 2 && v.startsWith('"') && v.endsWith('"') -> {
            val b = StringBuilder(); var i = 1
            while (i < v.length - 1) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length - 1) {
                    when (val n = v[++i]) {
                        'n' -> b.append(' '); 't' -> b.append(' ')
                        'u' -> { v.substring(i + 1, minOf(i + 5, v.length)).toIntOrNull(16)?.let { b.append(it.toChar()) }; i += 4 }
                        'x' -> { v.substring(i + 1, minOf(i + 3, v.length)).toIntOrNull(16)?.let { b.append(it.toChar()) }; i += 2 }
                        else -> b.append(n)
                    }
                } else b.append(c)
                i++
            }
            b.toString()
        }
        v.length >= 2 && v.startsWith('\'') && v.endsWith('\'') -> v.substring(1, v.length - 1).replace("''", "'")
        else -> v
    }
}
