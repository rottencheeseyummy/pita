package app.pita.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import app.pita.core.Track
import app.pita.player.PlayerState
import kotlin.math.PI
import kotlin.math.sin

/**
 * Jelajah adalah satu pita panjang yang berkelok turun. Lagu tergantung di sepanjang pita, urutannya
 * bolak-balik kiri-kanan mengikuti arah pita, dan tiap gulungan (rak) punya warna sendiri.
 */
@Composable
fun ExploreScreen(model: PitaModel, state: PlayerState, pad: PaddingValues) {
    val shelf = model.shelves.getOrNull(model.shelfIndex)
    val spool = Spools[model.shelfIndex % Spools.size]
    val list = remember(shelf) { LazyListState() }
    LaunchedEffect(shelf) { if (shelf != null && shelf.tracks.isEmpty()) shelf.more() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < 560.dp
        val margin = if (narrow) 30.dp else 54.dp
        val cols = ((maxWidth - margin * 2) / (if (narrow) 150.dp else 186.dp)).toInt().coerceIn(2, 7)
        val rows = shelf?.tracks.orEmpty().chunked(cols)
        val seen = remember(shelf) { HashSet<Int>() }
        val nearEnd by remember(shelf) { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 3 } }
        LaunchedEffect(nearEnd, shelf?.tracks?.size) { if (nearEnd && shelf?.tracks?.isNotEmpty() == true) shelf.more() }
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = pad) {
            item { ShelfTails(model) }
            model.pinned?.let { d -> item(key = "pinned") { PinnedBundle(model, d, if (narrow) 18.dp else 54.dp) } }
            item {
                Row(Modifier.fillMaxWidth().padding(start = margin * .6f, end = margin * .6f, top = 18.dp, bottom = 2.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    T(shelf?.shelf?.title.orEmpty(), LocalType.current.hero.let { if (narrow) it else it.copy(fontSize = 56.sp, lineHeight = 60.sp) }, modifier = Modifier.weight(1f).semantics { heading() })
                    if (rows.isNotEmpty()) Box(Modifier.size(60.dp).clip(RoundedCornerShape(18.dp)).background(spool.front).tap(tint = spool.ink) { model.play(shelf!!.tracks) }.semantics { contentDescription = "Putar semua" }, Alignment.Center) { Glyph(Icons.Play, spool.ink, 28.dp) }
                }
            }
            items(rows.size) { i ->
                RibbonRow(rows[i], i, cols, margin, spool, state, list, i == rows.lastIndex, seen.add(i)) { t -> if (t.second) model.sheet = Sheet.Detail(t.first) else model.play(shelf!!.tracks, shelf.tracks.indexOfFirst { it.key == t.first.key }) }
            }
            item {
                val err = shelf?.error
                if (err != null) Notice("Rak ini belum terbuka", err, action = "Coba lagi") { shelf.retry() }
                else if (shelf?.loading == true) LoadingRibbon(spool)
                else if (shelf != null && rows.isEmpty()) Notice("Rak ini kosong", "Sumbernya belum punya lagu untuk rak ini. Coba gulungan lain.")
            }
        }
    }
}

/** Gulungan rak: ekor pita yang menggantung dari palang. Yang dipilih menjulur lebih panjang. */
@Composable
private fun ShelfTails(model: PitaModel) {
    val c = LocalColors.current
    val scroll = rememberScrollState()
    Row(Modifier.fillMaxWidth().drawBehind { drawRect(c.ink, Offset(0f, 0f), Size(size.width, 3.dp.toPx())) }.horizontalScroll(scroll).padding(horizontal = 18.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        model.shelves.forEachIndexed { i, s ->
            val on = i == model.shelfIndex; val sp = Spools[i % Spools.size]
            val h by animateFloatAsState(if (on) 1f else 0f, LocalMotion.current.settle())
            Box(
                Modifier.height(84.dp).drawBehind { drawPath(swallowtail(0f, 0f, size.width, (52 + 30 * h).dp.toPx(), 9.dp.toPx(), down = true), sp.front) }
                    .tap(role = Role.Tab, tint = sp.ink) { model.shelfIndex = i }.semantics { selected = on }.padding(horizontal = 16.dp).padding(top = 14.dp),
                Alignment.TopCenter,
            ) { T(s.shelf.title, LocalType.current.strong, sp.ink, lines = 1) }
        }
    }
}

@Composable
private fun LoadingRibbon(spool: Spool) {
    val run = remember { Animatable(0f) }; val still = LocalMotion.current.reduced
    LaunchedEffect(still) { if (!still) while (true) { run.snapTo(0f); run.animateTo(1f, androidx.compose.animation.core.tween(1300)) } }
    Box(Modifier.fillMaxWidth().height(90.dp).semantics { contentDescription = "Memuat lagu"; liveRegion = LiveRegionMode.Polite }.drawBehind {
        val p = if (still) 1f else run.value
        drawRibbon((p * 1.4f - .4f).coerceAtLeast(0f), (p * 1.4f).coerceAtMost(1f), 80, 16.dp.toPx(), spool.front, spool.back, twist = { it * 10f }) { t -> Offset(size.width * t, size.height / 2 + 12.dp.toPx() * sin(t * 12f)) }
    })
}

@Composable
private fun RibbonRow(tracks: List<Track>, row: Int, cols: Int, margin: Dp, spool: Spool, state: PlayerState, list: LazyListState, last: Boolean, fresh: Boolean, onAct: (Pair<Track, Boolean>) -> Unit) {
    val motion = LocalMotion.current
    val ltr = row % 2 == 0
    val ground = LocalColors.current.ground
    val reveal = remember { Animatable(if (fresh && !motion.reduced) 0f else 1f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, androidx.compose.animation.core.tween(700)) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 16.dp
        val cell = (maxWidth - margin * 2 - gap * (cols - 1)) / cols
        val top = 30.dp
        val stop = if (last && tracks.size < cols) (tracks.size.toFloat() / cols) else 1f
        Box(Modifier.fillMaxWidth().drawBehind {
            val w = size.width; val h = size.height; val m = margin.toPx(); val edge = m * .42f
            val yc = top.toPx() + cell.toPx() * .5f; val wave = 7.dp.toPx(); val width = (if (cell < 160.dp) 24.dp else 32.dp).toPx()
            val drift = if (motion.reduced) 0f else (list.firstVisibleItemIndex * 90f + list.firstVisibleItemScrollOffset * .12f) / 60f
            fun fx(x: Float) = if (ltr) x else w - x
            val bend = .16f
            val at = { t: Float ->
                val p = when {
                    t < bend -> cubic(Offset(edge, 0f), Offset(edge, yc * .75f), Offset(edge + m * .3f, yc), Offset(m * 1.6f, yc), t / bend)
                    t > 1 - bend -> cubic(Offset(w - m * 1.6f, yc), Offset(w - edge - m * .3f, yc), Offset(w - edge, yc + (h - yc) * .3f), Offset(w - edge, h), (t - 1 + bend) / bend)
                    else -> { val u = (t - bend) / (1 - 2 * bend); Offset(m * 1.6f + u * (w - m * 3.2f), yc + wave * sin(u * PI.toFloat() * 2 * (cols - 1).coerceAtLeast(1))) }
                }
                Offset(fx(p.x), p.y)
            }
            val end = if (stop < 1f) bend + (1 - 2 * bend) * stop else if (last) 1 - bend * .5f else 1f
            drawRibbon(0f, end * reveal.value, 90, width, spool.front, spool.back, twist = { t ->
                // Sisi pita berganti di setiap tikungan, jadi baris ganjil memperlihatkan warna belakang.
                val flip = ((t - 1 + bend) / bend).coerceIn(0f, 1f)
                PI.toFloat() * (row % 2 + flip) + .55f * sin(t * 11f + drift) * (1 - flip)
            }, at = at)
            // Pangkal pita digunting ekor burung, sama seperti semua ujung pita lain di aplikasi.
            if (row == 0) drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(edge - width, -1f); lineTo(edge + width, -1f); lineTo(edge, width * .55f); close() }, ground)
        }.padding(start = margin, end = margin, top = top, bottom = 10.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap)) {
                val order = if (ltr) tracks else List((cols - tracks.size)) { null } + tracks.reversed()
                order.forEachIndexed { i, t ->
                    if (t == null) Spacer(Modifier.width(cell)) else {
                        val now = state.track?.key == t.key
                        Column(
                            Modifier.width(cell).offset(y = if ((i + row) % 2 == 0) (-7).dp else 7.dp).clip(RoundedCornerShape(12.dp))
                                .tap("Putar", onLong = { onAct(t to true) }, onLongLabel = "Detail lagu") { onAct(t to false) }.semantics(mergeDescendants = true) { if (now) stateDescription = "Sedang diputar" },
                        ) {
                            Box {
                                Art(t, Modifier.fillMaxWidth().aspectRatio(1f), corner = 12.dp)
                                if (now) Box(Modifier.align(Alignment.BottomStart).padding(8.dp).size(36.dp).clip(RoundedCornerShape(10.dp)).background(spool.front), Alignment.Center) { Glyph(if (state.playing) Icons.Pause else Icons.Play, spool.ink, 18.dp) }
                            }
                            Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).background(LocalColors.current.ground).padding(horizontal = 4.dp, vertical = 3.dp)) {
                                T(t.title, LocalType.current.strong, lines = 1); T(t.artist, LocalType.current.small, LocalColors.current.soft, lines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinnedBundle(model: PitaModel, d: app.pita.design.BundleDesign, side: Dp) =
    Column(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 12.dp), Arrangement.spacedBy(10.dp)) {
        BundleCanvas(d, Modifier.widthIn(max = if (d.ratio == app.pita.design.BundleRatio.Wide) 720.dp else 420.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)), onSlot = { i -> d.slots[i].track?.let { t -> model.play(d.tracks, d.tracks.indexOf(t)) } })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostBtn("Putar ikatan", Icons.Play, enabled = d.tracks.isNotEmpty()) { model.play(d.tracks) }
            GhostBtn("Ubah", Icons.Edit) { model.place = Place.Bundle; model.editing = d }
        }
    }
