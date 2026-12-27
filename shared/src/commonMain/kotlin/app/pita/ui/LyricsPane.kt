package app.pita.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.*
import app.pita.core.*
import app.pita.lyrics.*
import app.pita.player.PlayerState
import kotlinx.coroutines.delay

/** Baris kosong sintetis untuk intro dan jeda panjang, supaya layar tidak terasa macet saat tidak ada vokal. */
fun displayLines(l: Lyrics): List<LyricLine> {
    if (!l.synced) return l.lines
    val out = ArrayList<LyricLine>()
    val src = l.lines.filterIndexed { i, x -> x.text.isNotBlank() || l.endOf(i) - x.startMs >= 3500 }
    src.firstOrNull()?.let { if (it.startMs >= 4000 && it.text.isNotBlank()) out += LyricLine(0, "", it.startMs) }
    src.forEachIndexed { i, x ->
        val next = src.getOrNull(i + 1)
        out += if (x.text.isBlank()) x.copy(endMs = next?.startMs ?: x.endMs) else x
        val end = x.endMs
        if (x.text.isNotBlank() && end != null && next != null && next.text.isNotBlank() && next.startMs - end >= 5000) out += LyricLine(end, "", next.startMs)
    }
    return out
}

/** Posisi karakter (pecahan) yang sudah dinyanyikan pada [ms] untuk baris dengan waktu per kata. */
fun sungChars(line: LyricLine, end: Long, ms: Long): Float {
    var at = 0
    line.words.forEachIndexed { i, w ->
        val stop = line.words.getOrNull(i + 1)?.startMs ?: end
        if (ms < w.startMs) return at.toFloat()
        if (ms < stop) return at + w.text.length * ((ms - w.startMs).toFloat() / (stop - w.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
        at += w.text.length
    }
    return at.toFloat()
}

@Composable
fun LyricsPane(model: PitaModel, track: Track, state: PlayerState, pos: State<Long>, spool: Spool, big: Boolean) {
    var editor by remember(track.key) { mutableStateOf<Lyrics?>(null) }
    var editing by remember(track.key) { mutableStateOf(false) }
    if (editing) { LyricEditor(model, track, state, pos, spool, editor) { editing = false }; return }
    val ink = spool.ink
    when (val l = model.lyrics) {
        LyricsState.Loading -> Center { T("Mencari lirik...", LocalType.current.heading, ink) }
        LyricsState.Disabled -> Empty(ink, "Lirik online dimatikan", "Nyalakan untuk mencari lirik di LRCLIB. Judul, artis, dan durasi lagu akan dikirim ke sana.") {
            Btn("Nyalakan", fill = ink, ink = spool.front) { model.graph.update { it.copy(onlineLyrics = true) }; model.loadLyrics(track, true) }
            Btn("Tulis sendiri", Icons.Edit, spool.back, Color.White) { editor = null; editing = true }
        }
        is LyricsState.Failed -> Empty(ink, "Lirik belum bisa diambil", l.message) { Btn("Coba lagi", fill = ink, ink = spool.front) { model.loadLyrics(track, true) } }
        LyricsState.Missing -> Empty(ink, "Belum ada lirik untuk lagu ini", "LRCLIB belum punya lirik yang durasinya cocok. Kamu bisa menempel lirik atau berkas LRC, lalu menyelaraskannya sambil mendengarkan.") {
            Btn("Tambah lirik", Icons.Edit, ink, spool.front) { editor = null; editing = true }
        }
        is LyricsState.Ready -> when {
            l.lyrics.instrumental -> Empty(ink, "Instrumental", "Lagu ini tidak punya vokal. Nikmati saja.") {}
            else -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { if (l.lyrics.synced) SyncedLyrics(model, l.lyrics, pos, spool, big) else PlainLyrics(l.lyrics, ink) }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    T(when (l.lyrics.timing) { LyricTiming.Word -> "Sinkron per kata"; LyricTiming.Line -> "Sinkron per baris"; LyricTiming.None -> "Tanpa waktu" } + " - ${l.lyrics.source}", LocalType.current.small, ink, Modifier.weight(1f), lines = 1)
                    IconBtn(Icons.Edit, if (l.lyrics.synced) "Ubah lirik" else "Selaraskan lirik", ink, size = 20.dp) { editor = l.lyrics; editing = true }
                }
            }
        }
    }
}

@Composable private fun Center(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(24.dp), Alignment.Center) { content() }

@Composable
private fun Empty(ink: Color, title: String, body: String, actions: @Composable FlowRowScope.() -> Unit) = Center {
    Column(Modifier.widthIn(max = 420.dp), Arrangement.spacedBy(10.dp)) {
        T(title, LocalType.current.title, ink); T(body, color = ink)
        FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(10.dp), Arrangement.spacedBy(10.dp), content = actions)
    }
}

@Composable
private fun PlainLyrics(l: Lyrics, ink: Color) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(24.dp)) {
    itemsIndexed(l.lines) { _, x -> T(x.text.ifBlank { " " }, LocalType.current.body.copy(fontSize = 20.sp, lineHeight = 32.sp), ink) }
}

@Composable
private fun SyncedLyrics(model: PitaModel, l: Lyrics, pos: State<Long>, spool: Spool, big: Boolean) {
    val lines = remember(l) { displayLines(l) }
    val shown = remember(lines) { Lyrics(lines, true) }
    val active by remember(shown) { derivedStateOf { shown.indexAt(pos.value) } }
    val list = rememberLazyListState(); val motion = LocalMotion.current
    var follow by remember(l) { mutableStateOf(true) }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var touched by remember { mutableIntStateOf(0) }
    LaunchedEffect(dragging) { if (dragging) { follow = false; touched++ } }
    LaunchedEffect(touched, dragging) { if (!follow && !dragging) { delay(5000); follow = true } }
    LaunchedEffect(active, follow) {
        if (!follow || active < 0) return@LaunchedEffect
        if (motion.reduced) {
            list.scrollToItem(active)
            return@LaunchedEffect
        }
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == active }
        if (item != null) {
            // Pusatkan baris aktif secara halus tanpa memaksa snap kaku ke atas.
            val targetOffset = ((info.viewportEndOffset - info.viewportStartOffset - item.size) * 0.36f).toInt()
            val delta = (item.offset - targetOffset).toFloat()
            if (kotlin.math.abs(delta) > 2f) {
                list.animateScrollBy(delta, tween(340, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)))
            }
        } else {
            list.animateScrollToItem(active)
        }
    }
    val style = LocalType.current.lyric.let { if (big) it.copy(fontSize = 38.sp, lineHeight = 48.sp) else it }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(l) { awaitPointerEventScope { while (true) { if (awaitPointerEvent().type == PointerEventType.Scroll) { follow = false; touched++ } } } }) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = maxHeight * .32f, bottom = maxHeight * .6f), verticalArrangement = Arrangement.spacedBy(if (big) 14.dp else 10.dp)) {
            itemsIndexed(lines, key = { i, line -> "${i}_${line.startMs}" }) { i, line ->
                val on = i == active
                val alpha by animateFloatAsState(if (on) 1f else if (i < active) .55f else .78f, motion.quick())
                if (line.text.isBlank()) Interlude(line, on, pos, spool)
                else LyricRow(line, shown.endOf(i), on, pos, style, spool, Modifier.graphicsLayer { this.alpha = alpha }) { model.player.seekTo(line.startMs) }
            }
        }
        if (!follow) Btn("Kembali ke baris aktif", Icons.Lyrics, spool.ink, spool.front, Modifier.align(Alignment.BottomCenter).padding(12.dp)) { follow = true }
    }
}

/** Jeda tanpa vokal: pita pendek yang habis tepat saat baris berikutnya mulai. */
@Composable
private fun Interlude(line: LyricLine, on: Boolean, pos: State<Long>, spool: Spool) {
    val end = line.endMs ?: (line.startMs + 4000)
    val h by animateDpAsState(if (on) 40.dp else 10.dp, LocalMotion.current.settle())
    Box(Modifier.fillMaxWidth().height(h).semantics { contentDescription = "Jeda instrumental" }.drawBehind {
        if (!on) { drawCircle(spool.ink.copy(alpha = .6f), 3.dp.toPx(), Offset(8.dp.toPx(), size.height / 2)); return@drawBehind }
        val left = 1f - ((pos.value - line.startMs).toFloat() / (end - line.startMs)).coerceIn(0f, 1f)
        val w = minOf(size.width, 220.dp.toPx()); val ph = pos.value / 500f
        drawRibbon(0f, left, 50, 14.dp.toPx(), spool.ink, spool.back, twist = { it * 7f + ph * .5f }) { t -> Offset(6.dp.toPx() + t * w, size.height / 2 + 6.dp.toPx() * kotlin.math.sin(t * 9f - ph)) }
    })
}

/**
 * Pita terbentang di belakang baris aktif. Dengan data per kata, ujung pita berada tepat di suku yang sedang dinyanyikan;
 * dengan data per baris, pita dibentangkan sekali saat baris mulai dan tidak berpura-pura tahu waktu tiap kata.
 */
@Composable
private fun LyricRow(line: LyricLine, end: Long, on: Boolean, pos: State<Long>, style: TextStyle, spool: Spool, modifier: Modifier, onClick: () -> Unit) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val motion = LocalMotion.current
    val head = remember { Animatable(0f) }; val tail = remember { Animatable(0f) }
    val byWord = line.words.isNotEmpty()
    LaunchedEffect(on) {
        if (on) { tail.snapTo(0f); if (byWord) head.snapTo(1f) else { head.snapTo(0f); head.animateTo(1f, motion.unroll()) } }
        else if (head.value > 0f) { tail.animateTo(1f, motion.unroll()); head.snapTo(0f); tail.snapTo(0f) }
    }
    val text = remember(line) { if (byWord) line.words.joinToString("") { it.text } else line.text }
    val area = remember { Path() }
    val padPx = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    val insetY = with(androidx.compose.ui.platform.LocalDensity.current) { 1.dp.toPx() }
    val metrics = remember(layout, padPx) {
        val lay = layout ?: return@remember null
        val rects = Array(lay.lineCount) { i ->
            Rect(lay.getLineLeft(i) - padPx, lay.getLineTop(i), lay.getLineRight(i) + padPx, lay.getLineBottom(i))
        }
        val total = rects.sumOf { it.width.toDouble() }.toFloat()
        val prefix = FloatArray(rects.size)
        var acc = 0f
        for (i in rects.indices) { prefix[i] = acc; acc += rects[i].width }
        Triple(rects, total, prefix)
    }
    BasicText(
        text,
        modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).tap("Lompat ke baris ini", tint = spool.ink, onClick = onClick).semantics { selected = on }.padding(horizontal = 10.dp, vertical = 3.dp).drawWithContent {
            drawContent()
            val lay = layout ?: return@drawWithContent
            val (rects, total, prefix) = metrics ?: return@drawWithContent
            if (head.value <= 0f) return@drawWithContent
            val headPx: Float = if (byWord && on) {
                val c = sungChars(line, end, pos.value)
                val i = c.toInt().coerceIn(0, text.length)
                val vl = lay.getLineForOffset(i)
                val a = lay.getHorizontalPosition(i, true)
                val stop = (i + 1).coerceAtMost(text.length)
                val b = if (stop > i && lay.getLineForOffset(stop) == vl) lay.getHorizontalPosition(stop, true) else lay.getLineRight(vl)
                prefix[vl] + (a + (b - a) * (c - i)) - rects[vl].left + if (c <= 0f) 0f else padPx * .6f
            } else {
                total * head.value
            }
            val tailPx = total * tail.value
            area.reset()
            var x = 0f
            for (r in rects) {
                val a = (tailPx - x).coerceIn(0f, r.width)
                val b = (headPx - x).coerceIn(0f, r.width)
                if (b > a) area.addRect(Rect(r.left + a, r.top + insetY, r.left + b, r.bottom - insetY))
                x += r.width
            }
            drawPath(area, spool.ink)
            clipPath(area) { drawText(lay, spool.front) }
        },
        style.merge(color = spool.ink), onTextLayout = { layout = it },
    )
}

/** Dua langkah: tempel teks (atau LRC), lalu ketuk sekali di awal tiap baris sambil lagu berjalan. */
@Composable
private fun LyricEditor(model: PitaModel, track: Track, state: PlayerState, pos: State<Long>, spool: Spool, initial: Lyrics?, close: () -> Unit) {
    var text by remember { mutableStateOf(initial?.toLrc().orEmpty()) }
    var tapping by remember { mutableStateOf<List<String>?>(null) }
    val stamps = remember { mutableStateListOf<Long>() }
    val ink = spool.ink
    val rows = tapping
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
        if (rows == null) {
            T("Tempel lirik biasa atau LRC. Lirik ini disimpan di perangkatmu saja.", LocalType.current.small, ink)
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalColors.current.raised).verticalScroll(rememberScrollState()).padding(16.dp)) {
                Field(text, "Satu baris lirik per baris teks", Modifier.fillMaxWidth().heightIn(min = 160.dp), single = false) { text = it }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val parsed = remember(text) { LrcParser.parse(text) }
                Btn("Simpan", Icons.Check, ink, spool.front, enabled = parsed != null) { model.saveLyrics(track, parsed!!); close() }
                Btn("Selaraskan", Icons.Lyrics, spool.back, Color.White, enabled = parsed != null) { stamps.clear(); tapping = parsed!!.lines.map { it.text }.filter { it.isNotBlank() }; model.player.seekTo(0); if (!state.playing) model.player.toggle() }
                if (initial != null) Btn("Pulihkan asli", Icons.Reset, spool.back, Color.White) { model.resetLyrics(track); close() }
                Btn("Batal", fill = spool.back, ink = Color.White, onClick = close)
            }
        } else {
            val i = stamps.size
            T("Ketuk tombol tepat saat baris ini mulai dinyanyikan.", LocalType.current.small, ink)
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.CenterStart) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    rows.getOrNull(i - 1)?.let { T(it, LocalType.current.heading, ink.copy(alpha = .6f), lines = 2) }
                    T(rows.getOrNull(i) ?: "Semua baris sudah diselaraskan.", LocalType.current.lyric, ink)
                    rows.getOrNull(i + 1)?.let { T(it, LocalType.current.heading, ink.copy(alpha = .75f), lines = 2) }
                }
            }
            T("$i dari ${rows.size} baris", LocalType.current.small, ink)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (i < rows.size) Btn("Baris ini mulai", Icons.Check, ink, spool.front, Modifier.heightIn(min = 64.dp)) { stamps += maxOf(pos.value, stamps.lastOrNull() ?: 0) }
                else Btn("Simpan", Icons.Check, ink, spool.front) { model.saveLyrics(track, Lyrics(rows.mapIndexed { k, t -> LyricLine(stamps[k], t) }, true)); close() }
                Btn("Mundur satu", Icons.Reset, spool.back, Color.White, enabled = i > 0) { stamps.removeAt(stamps.lastIndex); model.player.seekTo(((stamps.lastOrNull() ?: 0) - 1500).coerceAtLeast(0)) }
                Btn("Batal", fill = spool.back, ink = Color.White) { tapping = null }
            }
        }
    }
}
