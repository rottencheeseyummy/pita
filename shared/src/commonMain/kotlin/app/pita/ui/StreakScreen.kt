package app.pita.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import app.pita.core.Track
import app.pita.streak.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.*

private val Hari = listOf("Sen", "Sel", "Rab", "Kam", "Jum", "Sab", "Min")
private fun weekday(day: Long) = ((day + 3) % 7).toInt()

/** Hari ini sebagai pita yang digulung: penuh ketika target harian tercapai. */
@Composable
fun SpoolRing(progress: Float, spool: Spool, rest: Color, modifier: Modifier = Modifier, animate: Boolean = true) {
    val still = LocalMotion.current.reduced || !animate
    val p = remember { Animatable(if (still) progress else 0f) }
    LaunchedEffect(progress) { if (still) p.snapTo(progress) else p.animateTo(progress, tween(900)) }
    Box(modifier.aspectRatio(1f).drawBehind {
        val c = Offset(size.width / 2, size.height / 2); val r0 = size.width * .15f; val r1 = size.width * .41f; val w = size.width * .115f; val turns = 2.25f
        fun at(t: Float): Offset { val a = -PI.toFloat() / 2 + t * turns * 2 * PI.toFloat(); val r = r0 + (r1 - r0) * t; return c + Offset(cos(a) * r, sin(a) * r) }
        drawRibbon(0f, 1f, 160, w * .22f, rest, rest) { at(it) }
        if (p.value > 0f) drawRibbon(0f, p.value, 200, w, spool.front, spool.back, twist = { t -> .75f * sin(t * 17f) }) { at(it) }
        drawCircle(rest, r0 * .5f, c)
    })
}

/** Enam minggu terakhir. Hari berurutan yang terpenuhi menyatu jadi satu pita tanpa putus. */
@Composable
fun WeeksRibbon(s: StreakSummary, weeks: Int, spool: Spool, ink: Color, soft: Color, rest: Color, modifier: Modifier = Modifier) {
    val first = s.today - weekday(s.today) - 7L * (weeks - 1)
    fun ok(d: Long) = (s.perDay[d] ?: 0) >= StreakRules.GOAL_MS
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth()) { Hari.forEach { T(it, LocalType.current.small, soft, Modifier.weight(1f), align = TextAlign.Center) } }
        repeat(weeks) { w ->
            Row(Modifier.fillMaxWidth().height(40.dp).drawBehind {
                val cw = size.width / 7; val h = 30.dp.toPx(); val y = (size.height - h) / 2
                for (i in 0..6) {
                    val d = first + w * 7 + i; if (d > s.today) continue
                    val frac = ((s.perDay[d] ?: 0).toFloat() / StreakRules.GOAL_MS).coerceIn(0f, 1f)
                    if (ok(d)) {
                        val l = if (ok(d - 1)) 0f else cw * .12f; val r = if (ok(d + 1)) cw else cw * .88f
                        drawPath(if (ok(d + 1)) swallowtail(i * cw + l, y, r - l + 1f, h, 0f) else swallowtail(i * cw + l, y, r - l, h, 6.dp.toPx()), spool.front)
                    } else {
                        if (d == s.today) drawRoundRect(ink, Offset(i * cw + cw * .1f, 1.dp.toPx()), Size(cw * .8f, size.height - 2.dp.toPx()), CornerRadius(8.dp.toPx()), androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                        drawRect(rest, Offset(i * cw + cw * .2f, y + h - 3.dp.toPx()), Size(cw * .6f, 3.dp.toPx()))
                        if (frac > 0) drawRect(spool.front, Offset(i * cw + cw * .2f, y + h - 3.dp.toPx()), Size(cw * .6f * frac, 3.dp.toPx()))
                    }
                }
            }) {
                repeat(7) { i ->
                    val d = first + w * 7 + i; val future = d > s.today
                    val label = kotlinx.datetime.LocalDate.fromEpochDays(d.toInt()).day.toString()
                    Box(Modifier.weight(1f).fillMaxHeight().clearAndSetSemantics { if (!future) contentDescription = "${dayLabel(d, s.today)}: ${(s.perDay[d] ?: 0) / 60000} menit" + if (ok(d)) ", tercapai" else "" }, Alignment.Center) {
                        T(label, LocalType.current.small, if (ok(d) && !future) spool.ink else if (future) soft.copy(alpha = .5f) else ink)
                    }
                }
            }
        }
    }
}

@Composable
fun StreakScreen(model: PitaModel, pad: PaddingValues) {
    val s by model.graph.streak.collectAsState(); val c = LocalColors.current; val spool = Spools[3]
    var card by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > 820.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad).padding(horizontal = 20.dp), Arrangement.spacedBy(22.dp)) {
            ScreenHead("Streak", model)
            val top: @Composable (Modifier) -> Unit = { m ->
                Row(m, Arrangement.spacedBy(18.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { }) {
                        T("${s.current}", LocalType.current.number)
                        T(if (s.current == 0) "hari. Mulai hari ini." else "hari berturut-turut", LocalType.current.heading)
                        Spacer(Modifier.height(8.dp))
                        T(when { s.todayDone -> "Hari ini sudah tergulung penuh."; s.current > 0 -> "Dengarkan ${s.remainingMinutes} menit lagi hari ini supaya pitanya tidak putus."; else -> "Dengarkan ${s.remainingMinutes} menit hari ini untuk membuka gulungan pertama." }, color = c.soft)
                    }
                    SpoolRing(s.todayProgress, spool, c.line, Modifier.weight(.85f).widthIn(max = 260.dp).semantics { contentDescription = "Target hari ini ${(s.todayProgress * 100).toInt()} persen" })
                }
            }
            val weeks: @Composable (Modifier) -> Unit = { m -> WeeksRibbon(s, 6, spool, c.ink, c.soft, c.line, m.widthIn(max = 560.dp)) }
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) { top(Modifier.weight(1f)); weeks(Modifier.weight(1f)) } else { top(Modifier); weeks(Modifier.fillMaxWidth()) }
            Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                Column { T("${s.best}", LocalType.current.title); T("hari terpanjang", LocalType.current.small, c.soft) }
                Column { T("${s.totalDays}", LocalType.current.title); T("hari tercapai", LocalType.current.small, c.soft) }
                Column { T("${s.perDay.values.sum() / 60000}", LocalType.current.title); T("menit total", LocalType.current.small, c.soft) }
            }
            Btn(if (card) "Tutup kartu" else "Buat kartu streak", Icons.Share, spool.front, spool.ink) { card = !card }
            if (card) StreakCardMaker(model, s)
            Column(Modifier.widthIn(max = 620.dp).padding(bottom = 12.dp), Arrangement.spacedBy(6.dp)) {
                T("Aturannya", LocalType.current.heading)
                T("Satu hari terhitung setelah 10 menit musik benar-benar berbunyi. Jeda dan melompat posisi tidak dihitung.", color = c.soft)
                T("Hari mengikuti jam perangkat saat kamu mendengarkan, lalu dikunci. Pindah zona waktu tidak mengubah hari yang sudah lewat, dan lagu yang melewati tengah malam dibagi ke dua hari.", color = c.soft)
                T("Hari ini yang belum penuh tidak memutus streak. Streak putus bila satu hari penuh terlewat.", color = c.soft)
            }
        }
    }
}

@Composable
private fun StreakCardMaker(model: PitaModel, s: StreakSummary) {
    var spool by remember { mutableIntStateOf(3) }; var showTop by remember { mutableStateOf(false) }
    var top by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(showTop) { if (showTop) top = model.graph.store.topTracks(model.graph.account.owner, s.today - 6, 1).firstOrNull()?.first }
    val shot = rememberShot(1080, 1350)
    Column(Modifier.widthIn(max = 380.dp), Arrangement.spacedBy(14.dp)) {
        ScaledCanvas(1080, 1350, 360f, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))) { StreakCard(s, Spools[spool], top.takeIf { showTop }) }
        SpoolPicker(spool) { spool = it }
        Toggle(showTop, "Sertakan lagu teratas", "Lagu yang paling lama kamu dengarkan 7 hari terakhir", Spools[spool]) { showTop = it }
        ShareButtons(model, shot, "pita-streak-${s.current}")
        T("Kartu dibuat di perangkat ini dan hanya terkirim kalau kamu membagikannya.", LocalType.current.small, LocalColors.current.soft)
        shot.Render { StreakCard(s, Spools[spool], top.takeIf { showTop }) }
    }
}

@Composable
fun SpoolPicker(value: Int, onPick: (Int) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
    val c = LocalColors.current
    Spools.forEachIndexed { i, s ->
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).tap(role = Role.RadioButton) { onPick(i) }.semantics { contentDescription = "Warna ${s.name}"; selected = i == value }.padding(6.dp).drawBehind {
            drawRibbon(0f, 1f, 24, size.height * .62f, s.front, s.back, twist = { it * 4.4f }) { t -> Offset(size.width * t, size.height * .45f) }
            if (i == value) drawRect(c.ink, Offset(0f, size.height - 3.dp.toPx()), Size(size.width, 3.dp.toPx()))
        })
    }
}

@Composable
fun StreakCard(s: StreakSummary, spool: Spool, top: Track?) =
    Box(Modifier.fillMaxSize().background(spool.front).drawBehind {
        drawRibbon(0f, 1f, 120, size.width * .20f, spool.back, spool.back.copy(alpha = .5f), twist = { it * 6f + .4f }) { t ->
            cubic(Offset(size.width * 1.1f, size.height * .02f), Offset(-size.width * .5f, size.height * .1f), Offset(size.width * 1.5f, size.height * .75f), Offset(-size.width * .1f, size.height * .98f), t)
        }
    }.padding(26.dp)) {
        Column(Modifier.fillMaxSize(), Arrangement.SpaceBetween) {
            Column {
                T("${s.current}", LocalType.current.number.copy(fontSize = if (top == null) 136.sp else 96.sp, lineHeight = if (top == null) 124.sp else 90.sp), spool.ink)
                T("hari berturut-turut\nmendengarkan musik", LocalType.current.title.copy(fontSize = 21.sp, lineHeight = 25.sp), spool.ink)
            }
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                top?.let { t ->
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Art(t, Modifier.size(56.dp), corner = 7.dp); Column { T(t.title, LocalType.current.strong, spool.ink, lines = 1); T(t.artist, LocalType.current.small, spool.ink, lines = 1) } }
                }
                WeeksRibbon(s, 2, Spool("", spool.ink, spool.ink, spool.front), spool.ink, spool.ink, spool.ink.copy(alpha = .35f), Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { T("Pita", LocalType.current.heading, spool.ink); T("Terpanjang ${s.best} hari", LocalType.current.small, spool.ink) }
            }
        }
    }

// --- Ekspor gambar -------------------------------------------------------------------------------------------------

/** Menampilkan konten berukuran tetap ([designWidth] dp) yang diskalakan ke lebar yang tersedia, jadi pratinjau = hasil ekspor. */
@Composable
fun ScaledCanvas(w: Int, h: Int, designWidth: Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    BoxWithConstraints(modifier.aspectRatio(w.toFloat() / h)) {
        CompositionLocalProvider(LocalDensity provides Density(constraints.maxWidth / designWidth, 1f)) { Box(Modifier.fillMaxSize()) { content() } }
    }

class Shot(val w: Int, val h: Int, val layer: GraphicsLayer) {
    private val load = ArtLoad()
    internal var active by mutableStateOf(false)
    private var drawn = 0

    /** Konten hanya dikomposisi selama ekspor berlangsung. */
    @Composable
    fun Render(designWidth: Float = 360f, content: @Composable () -> Unit) {
        if (!active) return
        CompositionLocalProvider(LocalDensity provides Density(w / designWidth, 1f), LocalArtLoad provides load) {
            Layout({ Box(Modifier.fillMaxSize()) { content() } }, Modifier.clearAndSetSemantics { }.drawWithContent {
                layer.record(size = IntSize(w, h)) { this@drawWithContent.drawContent() }; drawn++
            }) { m, _ -> val p = m[0].measure(Constraints.fixed(w, h)); layout(0, 0) { p.place(0, 0) } }
        }
    }

    suspend fun take(): ImageBitmap {
        drawn = 0; active = true
        try {
            var waited = 0
            while (drawn < 2 && waited < 1500) { delay(20); waited += 20 }
            waited = 0
            while (!load.done && waited < 10_000) { delay(80); waited += 80 }
            val before = drawn
            waited = 0
            while (drawn <= before && waited < 600) { delay(40); waited += 40 }
            return layer.toImageBitmap()
        } finally { active = false }
    }
}

@Composable
fun rememberShot(w: Int, h: Int): Shot { val layer = rememberGraphicsLayer(); return remember(w, h) { Shot(w, h, layer) } }

@Composable
fun ShareButtons(model: PitaModel, shot: Shot, name: String) {
    val scope = rememberCoroutineScope(); var busy by remember { mutableStateOf(false) }
    fun go(f: suspend (ImageBitmap) -> String?) { if (busy) return; busy = true; scope.launchSafe(model) { try { model.say(f(shot.take())) } finally { busy = false } } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(if (model.graph.platform.desktop) "Salin gambar" else "Bagikan", Icons.Share, enabled = !busy) { go { model.graph.platform.share(it, name) } }
        GhostBtn("Simpan PNG", Icons.Save, enabled = !busy) { go { model.graph.platform.save(it, name) } }
    }
}

fun kotlinx.coroutines.CoroutineScope.launchSafe(model: PitaModel, block: suspend () -> Unit) {
    launch { try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { model.say("Gambar gagal dibuat: ${e.message?.take(80)}") } }
}
