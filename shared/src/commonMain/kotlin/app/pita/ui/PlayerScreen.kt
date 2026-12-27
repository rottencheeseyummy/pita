package app.pita.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import app.pita.core.*
import app.pita.player.*
import app.pita.player.RepeatMode
import androidx.compose.ui.graphics.drawscope.rotate
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

/**
 * Posisi lagu halus berbasis jam monotonik lokal yang disinkronkan berkala ke pemutar.
 * Menghindari panggilan IPC/JNA setiap frame dan menghilangkan gerak patah-patah saat clock
 * WinRT/Media3 memperbarui posisi secara bertahap.
 */
@Composable
fun rememberPosition(player: Player, playing: Boolean, key: Any?, smooth: Boolean = true): State<Long> {
    val pos = remember { mutableLongStateOf(player.positionMs()) }
    LaunchedEffect(player, playing, key, smooth) {
        var anchorMs = player.positionMs()
        var anchorMark = kotlin.time.TimeSource.Monotonic.markNow()
        var lastSync = anchorMark
        pos.longValue = anchorMs
        if (!playing) {
            while (true) {
                delay(350)
                pos.longValue = player.positionMs()
            }
        }
        if (!smooth) {
            while (true) {
                delay(200)
                pos.longValue = player.positionMs()
            }
        }
        while (true) {
            withFrameNanos {
                val now = kotlin.time.TimeSource.Monotonic.markNow()
                val elapsed = anchorMark.elapsedNow().inWholeMilliseconds
                var predicted = anchorMs + elapsed
                // Sinkronkan ulang ke pemutar tiap ~250ms agar tidak banyak panggilan JNA/Binder.
                if ((now - lastSync).inWholeMilliseconds >= 250L) {
                    lastSync = now
                    val raw = player.positionMs()
                    val drift = raw - predicted
                    when {
                        kotlin.math.abs(drift) > 180L -> {
                            // Seek, jeda buffering, atau loncatan nyata: langsung ikuti pemutar.
                            anchorMs = raw
                            anchorMark = now
                            predicted = raw
                        }
                        else -> {
                            // Koreksi drift sangat halus supaya lirik tidak pernah mundur atau tersendat.
                            anchorMs = maxOf(pos.longValue, predicted + (drift * 0.25).toLong())
                            anchorMark = now
                            predicted = anchorMs
                        }
                    }
                }
                if (predicted >= 0L) pos.longValue = predicted
            }
        }
    }
    return pos
}

/** Seekbar berupa pita: bagian yang sudah lewat tergulung lebar dan terpuntir, sisanya masih tipis. */
@Composable
fun SeekRibbon(player: Player, state: PlayerState, pos: State<Long>, spool: Spool, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val amp by animateFloatAsState(if (state.playing && !motion.reduced) 1f else .25f, motion.settle())
    var drag by remember { mutableStateOf<Float?>(null) }
    val dur = state.durationMs.coerceAtLeast(1)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val durNow by rememberUpdatedState(dur)
    Column(modifier) {
        val spoken by remember(state.track?.key) { derivedStateOf { pos.value / 5000 } }
        Box(
            Modifier.fillMaxWidth().height(60.dp)
                .semantics {
                    contentDescription = "Posisi lagu"; stateDescription = "${formatTime(spoken * 5000)} dari ${formatTime(dur)}"
                    progressBarRangeInfo = ProgressBarRangeInfo(spoken * 5000f, 0f..dur.toFloat())
                    setProgress { player.seekTo(it.toLong()); true }
                }
                .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionLeft || e.key == Key.DirectionRight)) { player.seekTo((player.positionMs() + if (e.key == Key.DirectionRight) 5000 else -5000).coerceIn(0, durNow)); true } else false }
                .focusable(interactionSource = source)
                .pointerInput(player) { detectTapGestures { player.seekTo((it.x / size.width * durNow).toLong().coerceIn(0, durNow)) } }
                .pointerInput(player) {
                    detectHorizontalDragGestures(onDragEnd = { drag?.let { player.seekTo((it * durNow).toLong()) }; drag = null }, onDragCancel = { drag = null }) { ch, _ -> ch.consume(); drag = (ch.position.x / size.width).coerceIn(0f, 1f) }
                }
                .drawBehind {
                    val p = drag ?: (pos.value.toFloat() / dur).coerceIn(0f, 1f)
                    val phase = if (motion.reduced) 0f else pos.value / 700f
                    val pad = 12.dp.toPx(); val a = 9.dp.toPx() * amp; val waves = size.width / 150.dp.toPx()
                    fun at(t: Float) = Offset(pad + t * (size.width - 2 * pad), size.height / 2 + a * sin(t * waves * 2 * PI.toFloat() - phase))
                    drawRibbon(p, 1f, 48, 4.dp.toPx(), spool.ink.copy(alpha = .38f), spool.ink) { at(it) }
                    drawRibbon(0f, p, 72, 17.dp.toPx(), spool.ink, spool.back, twist = { it * waves * 4.4f - phase * .6f }) { at(it) }
                    val h = at(p); drawCircle(spool.ink, (if (drag != null) 14 else 10).dp.toPx(), h); drawCircle(spool.front, 4.dp.toPx(), h)
                    if (focused) drawCircle(spool.ink, 16.dp.toPx(), h, style = Stroke(2.dp.toPx()))
                },
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clearAndSetSemantics { }, Arrangement.SpaceBetween) {
            val shown by remember(dur) { derivedStateOf { formatTime(drag?.let { (it * dur).toLong() } ?: pos.value) } }
            T(shown, LocalType.current.small, spool.ink); T(formatTime(state.durationMs), LocalType.current.small, spool.ink)
        }
    }
}

@Composable
fun Transport(player: Player, state: PlayerState, spool: Spool, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val on = spool.ink
        IconBtn(Icons.Shuffle, "Acak", if (state.shuffle) spool.front else on, if (state.shuffle) Modifier.clip(RoundedCornerShape(24.dp)).background(on) else Modifier, selected = state.shuffle) { player.setShuffle(!state.shuffle) }
        IconBtn(Icons.Prev, "Sebelumnya", on, size = 30.dp, box = 56.dp) { player.previous() }
        PlayKnot(state, on, spool.front, 76.dp) { player.toggle() }
        IconBtn(Icons.Next, "Berikutnya", on, size = 30.dp, box = 56.dp, enabled = state.hasNext) { player.next() }
        val rep = state.repeat != RepeatMode.Off
        IconBtn(if (state.repeat == RepeatMode.One) Icons.RepeatOne else Icons.Repeat, when (state.repeat) { RepeatMode.Off -> "Ulangi: mati"; RepeatMode.All -> "Ulangi: semua"; RepeatMode.One -> "Ulangi: satu lagu" }, if (rep) spool.front else on, if (rep) Modifier.clip(RoundedCornerShape(24.dp)).background(on) else Modifier) {
            player.setRepeat(RepeatMode.entries[(state.repeat.ordinal + 1) % 3])
        }
    }

/** Tombol putar berbentuk simpul: persegi saat jeda, membulat saat memutar. */
@Composable
fun PlayKnot(state: PlayerState, fill: Color, ink: Color, size: Dp, onClick: () -> Unit) {
    val r by animateFloatAsState(if (state.playing) .5f else .28f, LocalMotion.current.settle())
    val spin = if (state.buffering && !LocalMotion.current.reduced) rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing))) else null
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * r)).background(fill).tap(tint = ink, onClick = onClick)
            .semantics { contentDescription = if (state.playing) "Jeda" else "Putar"; if (state.buffering) stateDescription = "Memuat" },
        Alignment.Center,
    ) {
        if (state.buffering) Box(Modifier.fillMaxSize().padding(5.dp).drawBehind { rotate(spin?.value ?: 0f) { drawArc(ink, -90f, 100f, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round)) } })
        Glyph(if (state.playing) Icons.Pause else Icons.Play, ink, size * .42f)
    }
}

@Composable
fun PlayerScreen(model: PitaModel, state: PlayerState, insets: PaddingValues) {
    val track = state.track ?: return
    val base = spoolOf(track); val motion = LocalMotion.current
    val front by animateColorAsState(base.front, motion.quick()); val back by animateColorAsState(base.back, motion.quick()); val ink by animateColorAsState(base.ink, motion.quick())
    val spool = Spool(base.name, front, back, ink)
    val pos = rememberPosition(model.player, state.playing && !state.buffering, track.key, !motion.reduced)
    LaunchedEffect(track.key) { model.loadLyrics(track) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(front).drawBehind {
            // Satu lengkung pita raksasa di belakang semuanya; puntirannya bergeser pelan mengikuti waktu lagu.
            val ph = if (motion.reduced) 0f else pos.value / 9000f
            drawRibbon(0f, 1f, 42, size.minDimension * .30f, lerp(front, back, .38f), lerp(front, back, .20f), twist = { it * 5f + ph }) { t ->
                cubic(Offset(size.width * 1.1f, -size.height * .05f), Offset(-size.width * .1f, size.height * .22f), Offset(size.width * 1.1f, size.height * .55f), Offset(-size.width * .2f, size.height * .80f), t)
            }
        },
    ) {
        val wide = maxWidth >= 760.dp && maxWidth > maxHeight * .95f
        val short = maxHeight < 520.dp
        Column(Modifier.fillMaxSize().padding(insets)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                IconBtn(Icons.Down, "Tutup pemutar", ink) { model.playerOpen = false }
                val tabs = if (wide) listOf(PlayerTab.Lyrics, PlayerTab.Queue) else PlayerTab.entries.toList()
                val cur = if (wide && model.playerTab == PlayerTab.Song) PlayerTab.Lyrics else model.playerTab
                Segments(tabs.map { it to it.label }, cur, Spool("", ink, back, front), ink = ink, base = back.copy(alpha = .75f)) { model.playerTab = it }
                IconBtn(Icons.More, "Detail lagu", ink) { model.sheet = Sheet.Detail(track) }
            }
            state.error?.let { err ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(ink).padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    T(err, LocalType.current.small, front, Modifier.weight(1f)); Btn("Coba lagi", fill = front, ink = ink) { model.player.retry() }
                }
            }
            if (wide) Row(Modifier.weight(1f).padding(horizontal = 32.dp, vertical = if (short) 0.dp else 12.dp), Arrangement.spacedBy(40.dp)) {
                Column(Modifier.weight(.85f).fillMaxHeight(), Arrangement.spacedBy(if (short) 6.dp else 14.dp, Alignment.CenterVertically)) {
                    TiedArt(track, spool, Modifier.weight(1f, false).aspectRatio(1f, matchHeightConstraintsFirst = true).align(Alignment.CenterHorizontally))
                    Title(model, track, ink, short); SeekRibbon(model.player, state, pos, spool); Transport(model.player, state, spool, Modifier.fillMaxWidth())
                }
                Box(Modifier.weight(1.15f).fillMaxHeight()) { if (model.playerTab == PlayerTab.Queue) QueuePane(model, state, spool) else LyricsPane(model, track, state, pos, spool, big = true) }
            } else {
                AnimatedContent(model.playerTab, Modifier.weight(1f).fillMaxWidth(), transitionSpec = {
                    if (motion.reduced) fadeIn(tween(90)) togetherWith fadeOut(tween(90)) else {
                        val d = if (targetState.ordinal > initialState.ordinal) 1 else -1
                        (slideInHorizontally(motion.settle()) { it / 3 * d } + fadeIn(tween(180))) togetherWith (slideOutHorizontally(motion.settle()) { -it / 3 * d } + fadeOut(tween(120)))
                    }
                }) { tab ->
                    when (tab) {
                        PlayerTab.Song -> Column(Modifier.fillMaxSize().padding(horizontal = 26.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
                            TiedArt(track, spool, Modifier.weight(1f, false).aspectRatio(1f, matchHeightConstraintsFirst = false).align(Alignment.CenterHorizontally)); Title(model, track, ink, false)
                        }
                        PlayerTab.Lyrics -> LyricsPane(model, track, state, pos, spool, big = false)
                        PlayerTab.Queue -> QueuePane(model, state, spool)
                    }
                }
                Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 14.dp, top = 6.dp), Arrangement.spacedBy(8.dp)) {
                    SeekRibbon(model.player, state, pos, spool); Transport(model.player, state, spool, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** Sampul terselip di antara dua ujung pita yang menyembul di kiri atas dan kanan bawah. */
@Composable
private fun TiedArt(track: Track, spool: Spool, modifier: Modifier) =
    Box(modifier.padding(10.dp).drawBehind {
        val w = size.width * .13f; val o = 9.dp.toPx()
        drawPath(swallowtail(size.width * .1f, -o, w, size.height + o * 3.2f, o, down = true), spool.back)
    }) { Art(track, Modifier.fillMaxSize(), large = true, corner = 8.dp) }

@Composable
private fun Title(model: PitaModel, track: Track, ink: Color, short: Boolean) {
    val liked by model.graph.liked.collectAsState()
    val on = liked.any { it.key == track.key }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            T(track.title, if (short) LocalType.current.heading else LocalType.current.title, ink, Modifier.semantics { heading() }, lines = if (short) 1 else 3)
            val artistMod = if (track.artistId != null) Modifier.clip(RoundedCornerShape(6.dp)).tap("Buka artis ${track.artist}", tint = ink) { model.openArtistOf(track) } else Modifier
            T(track.artist, LocalType.current.body, ink, artistMod, lines = 1)
        }
        DownloadAction(model, track, ink)
        IconBtn(if (on) Icons.HeartFull else Icons.Heart, if (on) "Batal suka" else "Suka", ink, size = 28.dp, box = 52.dp, selected = on) { model.graph.toggleLike(track) }
    }
}

@Composable
fun QueuePane(model: PitaModel, state: PlayerState, spool: Spool) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (state.index - 1).coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(state.queue) { i, t ->
            val now = i == state.index
            Box(Modifier.animateItem().clip(RoundedCornerShape(12.dp)).background(if (now) spool.ink else Color.Transparent)) {
                val ink = if (now) spool.front else spool.ink
                TrackRow(t, ink = ink, soft = ink, sub = if (now) "Sedang diputar - ${t.artist}" else t.artist, trailing = {
                    if (i > 0) IconBtn(Icons.Up, "Naikkan ${t.title}", ink, size = 18.dp, box = 40.dp) { model.player.move(i, i - 1) }
                    if (i < state.queue.lastIndex) IconBtn(Icons.DownArrow, "Turunkan ${t.title}", ink, size = 18.dp, box = 40.dp) { model.player.move(i, i + 1) }
                    IconBtn(Icons.Close, "Keluarkan ${t.title} dari antrean", ink, size = 18.dp, box = 40.dp) { model.player.removeAt(i) }
                }) { model.player.jumpTo(i) }
            }
        }
    }
}
