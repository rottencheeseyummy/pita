package app.pita.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import app.pita.*
import app.pita.account.SyncStatus
import app.pita.core.*
import app.pita.player.PlayerState
import app.pita.provider.ProviderStatus
import kotlinx.coroutines.delay

private val placeIcon = mapOf(Place.Explore to Icons.Explore, Place.Search to Icons.Search, Place.Library to Icons.Library, Place.Streak to Icons.Streak, Place.Bundle to Icons.Bundle)

/** Tema aplikasi sesuai pengaturan; dipakai juga oleh jendela island Windows. */
@Composable
fun PitaSkin(graph: AppGraph, content: @Composable () -> Unit) {
    val s by graph.settings.collectAsState(); val sys = isSystemInDarkTheme()
    val reduced = when (s.motion) { MotionChoice.System -> remember { graph.platform.reducedMotion() }; MotionChoice.Full -> false; MotionChoice.Reduced -> true }
    PitaTheme(when (s.theme) { ThemeChoice.System -> sys; ThemeChoice.Light -> false; ThemeChoice.Dark -> true }, remember(reduced) { Motion(reduced) }, content)
}

@Composable
fun PitaApp(model: PitaModel) = PitaSkin(model.graph) {
    val c = LocalColors.current; val motion = LocalMotion.current
    val state by model.player.state.collectAsState()
    val safe = WindowInsets.safeDrawing.asPaddingValues(); val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    var island by remember { mutableStateOf(Rect.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.ground)) {
        val wide = maxWidth >= 760.dp
        val hasTrack = state.track != null
        val side = safe.calculateStartPadding(dir); val end = safe.calculateEndPadding(dir)
        val room by androidx.compose.animation.core.animateDpAsState(if (hasTrack) 68.dp else 10.dp, if (motion.reduced) androidx.compose.animation.core.snap() else tween(320))
        val pad = PaddingValues(top = safe.calculateTopPadding() + room, bottom = if (wide) 24.dp + safe.calculateBottomPadding() else 100.dp + safe.calculateBottomPadding())
        Row(Modifier.fillMaxSize().padding(start = side, end = end)) {
            if (wide) Rail(model, safe)
            AnimatedContent(model.place, Modifier.weight(1f).fillMaxHeight(), transitionSpec = {
                if (motion.reduced) fadeIn(tween(90)) togetherWith fadeOut(tween(90)) else {
                    val d = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    (slideInHorizontally(motion.settle()) { it / 8 * d } + fadeIn(tween(220))) togetherWith (slideOutHorizontally(motion.settle()) { -it / 8 * d } + fadeOut(tween(120)))
                }
            }) { p ->
                when (p) {
                    Place.Explore -> ExploreScreen(model, state, pad)
                    Place.Search -> SearchScreen(model, state, pad)
                    Place.Library -> LibraryScreen(model, state, pad)
                    Place.Streak -> StreakScreen(model, pad)
                    Place.Bundle -> BundleScreen(model, pad)
                }
            }
        }
        // Isi yang bergulir tidak boleh terbaca di balik status bar atau di sekitar island.
        Box(Modifier.fillMaxWidth().height(safe.calculateTopPadding()).background(c.ground))
        val typing = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
        if (!wide && !typing) NavRibbon(model, Modifier.align(Alignment.BottomCenter), safe.calculateBottomPadding())
        if (hasTrack) Island(model, state, Modifier.align(Alignment.TopCenter).padding(top = safe.calculateTopPadding() + 6.dp, start = side + 14.dp, end = end + 14.dp)) { island = it }

        val open by animateFloatAsState(if (model.playerOpen && hasTrack) 1f else 0f, motion.settle())
        if (open > .002f) Box(
            Modifier.fillMaxSize().graphicsLayer { if (motion.reduced) alpha = open.coerceIn(0f, 1f) else { clip = true; shape = MorphShape(island, open.coerceIn(0f, 1f)) } }
                .pointerInput(Unit) { var sum = 0f; detectVerticalDragGestures(onDragStart = { sum = 0f }) { _, d -> sum += d; if (sum > 110.dp.toPx()) { model.playerOpen = false; sum = 0f } } },
        ) { PlayerScreen(model, state, safe) }

        SheetHost(model, state, wide, safe)
        AnimatedVisibility(model.toast != null, Modifier.align(Alignment.BottomCenter).padding(bottom = safe.calculateBottomPadding() + if (wide) 24.dp else 104.dp, start = 16.dp, end = 16.dp), enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
            var last by remember { mutableStateOf("") }; model.toast?.let { last = it }
            Box(Modifier.widthIn(max = 520.dp).clip(RoundedCornerShape(10.dp)).background(c.ink).padding(horizontal = 18.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) { T(last, LocalType.current.small, c.ground) }
        }
    }
}

/** Pemutar penuh tumbuh dari bentuk island, jadi jelas dari mana asalnya dan ke mana kembali. */
private class MorphShape(val from: Rect, val p: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val f = if (from == Rect.Zero) Rect(size.width * .3f, 0f, size.width * .7f, 48f) else from
        fun l(a: Float, b: Float) = a + (b - a) * p
        return Outline.Rounded(RoundRect(l(f.left, 0f), l(f.top, 0f), l(f.right, size.width), l(f.bottom, size.height), CornerRadius(l(f.height / 2, 0f))))
    }
}

@Composable
private fun NavRibbon(model: PitaModel, modifier: Modifier, bottom: Dp) {
    val c = LocalColors.current; val motion = LocalMotion.current; val sp = Spools[model.place.ordinal]
    val i = model.place.ordinal.toFloat()
    // Dua tepi penanda bergerak dengan kelenturan berbeda, jadi pitanya tertarik lalu menyusul.
    val a by animateFloatAsState(i, if (motion.reduced) tween(80) else spring(.9f, 260f)); val b by animateFloatAsState(i + 1, if (motion.reduced) tween(80) else spring(.75f, 620f))
    val color by animateColorAsState(sp.front, motion.quick())
    Row(modifier.fillMaxWidth().background(c.raised).drawBehind {
        val w = size.width / 5; val l = minOf(a, b - .6f) * w; val r = maxOf(b, a + .6f) * w
        drawPath(swallowtail(l + 5.dp.toPx(), 0f, r - l - 10.dp.toPx(), 72.dp.toPx(), 9.dp.toPx(), down = true), color)
    }.padding(bottom = bottom).height(80.dp).selectableGroup()) {
        Place.entries.forEach { p ->
            val on = p == model.place; val ink = if (on) sp.ink else c.ink
            Column(Modifier.weight(1f).fillMaxHeight().tap(role = Role.Tab, tint = ink) { model.place = p }.semantics { selected = on }.padding(top = 13.dp), Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
                Glyph(placeIcon.getValue(p), ink, 23.dp); T(p.label, LocalType.current.small.copy(fontSize = 12.sp), ink, lines = 1)
            }
        }
    }
}

@Composable
private fun Rail(model: PitaModel, safe: PaddingValues) {
    val c = LocalColors.current; val motion = LocalMotion.current; val sp = Spools[model.place.ordinal]
    val y by animateFloatAsState(model.place.ordinal.toFloat(), motion.settle()); val color by animateColorAsState(sp.front, motion.quick())
    Column(Modifier.width(196.dp).fillMaxHeight().background(c.surface).verticalScroll(rememberScrollState()).padding(top = safe.calculateTopPadding() + 18.dp, bottom = 16.dp)) {
        T("Pita", LocalType.current.hero, modifier = Modifier.padding(start = 24.dp, bottom = 18.dp))
        Column(Modifier.drawBehind { drawPath(swallowtail(0f, y * 52.dp.toPx() + 3.dp.toPx(), size.width - 14.dp.toPx(), 46.dp.toPx(), 12.dp.toPx()), color) }.selectableGroup()) {
            Place.entries.forEach { p ->
                val on = p == model.place; val ink = if (on) sp.ink else c.ink
                Row(Modifier.fillMaxWidth().height(52.dp).tap(role = Role.Tab, tint = ink) { model.place = p }.semantics { selected = on }.padding(start = 24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Glyph(placeIcon.getValue(p), ink, 22.dp); T(p.label, LocalType.current.strong, ink) }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth().height(52.dp).tap { model.sheet = Sheet.Settings }.padding(start = 24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Glyph(Icons.Settings, c.ink, 22.dp); T("Pengaturan", LocalType.current.strong) }
    }
}

/**
 * "Simpul": island di dalam aplikasi. Diletakkan di bawah status bar dan cutout karena area itu milik sistem
 * dan sentuhannya tidak sampai ke aplikasi. Ketuk = pemutar penuh; tahan atau arahkan kursor = kontrol cepat.
 */
@Composable
fun Island(model: PitaModel, state: PlayerState, modifier: Modifier = Modifier, floating: Boolean = false, onOpen: () -> Unit = { model.playerOpen = true }, onBounds: (Rect) -> Unit) {
    val t = state.track ?: return
    val sp = spoolOf(t); val motion = LocalMotion.current
    val hover = remember { MutableInteractionSource() }; val hovered by hover.collectIsHoveredAsState()
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) { if (model.graph.platform.desktop) { delay(if (hovered) 260 else 450); expanded = hovered } }
    LaunchedEffect(expanded) { if (expanded && !model.graph.platform.desktop) { delay(7000); expanded = false } }
    val pos = rememberPosition(model.player, state.playing, t.key, smooth = false)
    val front by animateColorAsState(sp.front, motion.quick())
    val r by animateDpAsState(if (expanded) 22.dp else 25.dp, motion.settle())
    Box(modifier.hoverable(hover).drawBehind {
        // Ekor pita di kiri dan kanan simpul.
        val h = 26.dp.toPx(); val y = 25.dp.toPx() - h / 2; val e = 13.dp.toPx()
        drawPath(swallowtail(size.width - 18.dp.toPx(), y, 18.dp.toPx() + e, h, 7.dp.toPx()), sp.back)
        scale(-1f, 1f) { drawPath(swallowtail(size.width - 18.dp.toPx(), y, 18.dp.toPx() + e, h, 7.dp.toPx()), sp.back) }
    }) {
        Column(
            Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) }.clip(RoundedCornerShape(r)).background(front).then(if (motion.reduced) Modifier else Modifier.animateContentSize(spring(.78f, 420f)))
                .tap("Buka pemutar", tint = sp.ink, onLong = { expanded = !expanded }, onLongLabel = "Kontrol cepat", onClick = onOpen)
                .drawBehind { val p = (pos.value.toFloat() / state.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f); drawRect(sp.ink, Offset(0f, size.height - 3.dp.toPx()), Size(size.width * p, 3.dp.toPx())) }
                .width(if (expanded) 340.dp else 268.dp).padding(horizontal = 7.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(50.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Art(t, Modifier.size(36.dp), corner = 18.dp)
                AnimatedContent(t, Modifier.weight(1f), transitionSpec = { if (motion.reduced) fadeIn(tween(80)) togetherWith fadeOut(tween(80)) else (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut()) }, contentKey = { it.key }) { x ->
                    Column { T(x.title, LocalType.current.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), sp.ink, lines = 1); T(state.error ?: x.artist, LocalType.current.small.copy(fontSize = 11.sp, lineHeight = 14.sp), sp.ink, lines = 1) }
                }
                if (!expanded) IconBtn(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Jeda" else "Putar", sp.ink, size = 20.dp, box = 44.dp) { model.player.toggle() }
            }
            if (expanded) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                val liked by model.graph.liked.collectAsState(); val on = liked.any { it.key == t.key }
                IconBtn(if (on) Icons.HeartFull else Icons.Heart, if (on) "Batal suka" else "Suka", sp.ink) { model.graph.toggleLike(t) }
                IconBtn(Icons.Prev, "Sebelumnya", sp.ink) { model.player.previous() }
                PlayKnot(state, sp.ink, sp.front, 50.dp) { model.player.toggle() }
                IconBtn(Icons.Next, "Berikutnya", sp.ink, enabled = state.hasNext) { model.player.next() }
                IconBtn(Icons.Lyrics, "Lirik", sp.ink) { model.playerTab = PlayerTab.Lyrics; onOpen() }
            }
        }
    }
}

@Composable
private fun SheetHost(model: PitaModel, state: PlayerState, wide: Boolean, safe: PaddingValues) {
    val sheet = model.sheet; val motion = LocalMotion.current; val c = LocalColors.current
    var last by remember { mutableStateOf<Sheet?>(null) }; if (sheet != null) last = sheet
    AnimatedVisibility(sheet != null, enter = fadeIn(tween(160)), exit = fadeOut(tween(160))) {
        Box(Modifier.fillMaxSize().background(Color(0xB30A1214)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Tutup") { model.sheet = null })
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            sheet != null, Modifier.align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter),
            enter = if (motion.reduced) fadeIn(tween(80)) else if (wide) slideInHorizontally(motion.settle()) { it } else slideInVertically(motion.settle()) { it },
            exit = if (motion.reduced) fadeOut(tween(80)) else if (wide) slideOutHorizontally(motion.quick()) { it } else slideOutVertically(motion.quick()) { it },
        ) {
            val m = if (wide) Modifier.width(440.dp).fillMaxHeight() else Modifier.fillMaxWidth().heightIn(max = maxHeight * .88f)
            Box(m.clip(if (wide) RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp) else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(c.surface).pointerInput(Unit) { }.semantics { paneTitle = "Panel" }) {
                val inner = Modifier.padding(horizontal = 20.dp).padding(top = if (wide) safe.calculateTopPadding() + 10.dp else 10.dp)
                when (val s = last) {
                    is Sheet.Detail -> DetailSheet(model, state, s.track, inner, safe)
                    is Sheet.Artist -> ArtistSheet(model, state, s.artist, inner, safe)
                    Sheet.Settings -> SettingsSheet(model, inner, safe)
                    is Sheet.PickTrack -> PickSheet(model, state, s, inner, safe)
                    null -> {}
                }
            }
        }
    }
}

@Composable
private fun SheetHead(model: PitaModel, title: String) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    T(title, LocalType.current.title, modifier = Modifier.weight(1f).semantics { heading() }); IconBtn(Icons.Close, "Tutup") { model.sheet = null }
}

@Composable
private fun PickSheet(model: PitaModel, state: PlayerState, s: Sheet.PickTrack, modifier: Modifier, safe: PaddingValues) {
    val liked by model.graph.liked.collectAsState()
    fun done(t: Track) { s.onPick(t); model.sheet = null }
    LazyColumn(modifier.fillMaxHeight(), contentPadding = PaddingValues(bottom = safe.calculateBottomPadding() + 20.dp)) {
        item { SheetHead(model, "Lagu untuk card ${s.slot + 1}"); SearchField(model) }
        if (model.query.isBlank()) {
            val quick = (listOfNotNull(state.track) + state.queue + liked).distinctBy { it.key }.take(40)
            if (quick.isNotEmpty()) item { T("Dari antrean dan yang disukai", LocalType.current.heading, modifier = Modifier.padding(vertical = 10.dp)) }
            else item { T("Cari judul atau artis di atas.", color = LocalColors.current.soft, modifier = Modifier.padding(vertical = 12.dp)) }
            items(quick.size) { i -> TrackRow(quick[i]) { done(quick[i]) } }
        } else searchResults(model, state) { l, i -> done(l[i]) }
    }
}

@Composable
private fun DetailSheet(model: PitaModel, state: PlayerState, t: Track, modifier: Modifier, safe: PaddingValues) {
    val g = model.graph; val c = LocalColors.current; val liked by g.liked.collectAsState(); val on = liked.any { it.key == t.key }; val sp = spoolOf(t)
    val prov = g.providers.byId(t.provider)
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = safe.calculateBottomPadding() + 24.dp), Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) { Art(t, Modifier.size(148.dp), large = true, corner = 12.dp); IconBtn(Icons.Close, "Tutup") { model.sheet = null } }
        Column { T(t.title, LocalType.current.title, modifier = Modifier.semantics { heading() }); T(t.artist, color = c.soft) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.track?.key != t.key) Btn("Putar", Icons.Play, sp.front, sp.ink) { model.play(listOf(t)); model.sheet = null }
            DownloadAction(model, t)
            GhostBtn("Putar berikutnya", Icons.PlayNext) { model.player.playNext(t); model.say("Diputar setelah lagu ini."); model.sheet = null }
            GhostBtn("Tambah ke antrean", Icons.Plus) { model.player.addToQueue(t); model.say("Masuk antrean."); model.sheet = null }
            GhostBtn(if (on) "Batal suka" else "Suka", if (on) Icons.HeartFull else Icons.Heart) { g.toggleLike(t) }
            if (t.artistId != null) GhostBtn("Lagu artis", Icons.Search) { model.openArtistOf(t) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            @Composable fun fact(k: String, v: String?) { if (!v.isNullOrBlank()) Row { T(k, LocalType.current.small, c.soft, Modifier.width(112.dp)); T(v, LocalType.current.small) } }
            val saved by g.downloads.songs.collectAsState()
            saved[t.key]?.let { fact("Tersimpan", "Music/Pita/${it.name}") }
            if (!t.canDownload && t.provider != "local" && saved[t.key] == null) fact("Unduhan", "Tidak disediakan oleh sumber lagu.")
            fact("Album", t.album); fact("Durasi", if (t.durationMs > 0) formatTime(t.durationMs) else null); fact("Genre", t.genre); fact("Suasana", t.mood); fact("Rilis", t.released)
            fact("Diputar", t.plays?.let { "${it.toString().reversed().chunked(3).joinToString(".").reversed()} kali di ${prov?.name}" }); fact("Lisensi", t.license); fact("Sumber", prov?.name ?: t.provider)
        }
        t.description?.let { T(it.take(900), color = c.soft) }
        t.permalink?.let { u -> GhostBtn("Buka di ${prov?.name}", Icons.Link) { g.platform.openUrl(u) } }
    }
}

@Composable
private fun ArtistSheet(model: PitaModel, state: PlayerState, artist: Artist, modifier: Modifier, safe: PaddingValues) {
    val c = LocalColors.current
    val prof = model.artistProfile?.takeIf { it.artist.key == artist.key }
    val shown = prof?.artist ?: artist
    val sp = Spools[stableHash(artist.key) % Spools.size]
    LazyColumn(modifier.fillMaxHeight(), contentPadding = PaddingValues(bottom = safe.calculateBottomPadding() + 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.SpaceBetween, Alignment.Top) {
                Art(Track(shown.provider, shown.id, shown.name, shown.name, artwork = shown.artwork, artworkLarge = shown.artwork), Modifier.size(116.dp), large = true, corner = 58.dp)
                IconBtn(Icons.Close, "Tutup") { model.sheet = null }
            }
            T(shown.name, LocalType.current.title, modifier = Modifier.semantics { heading() })
            (prof?.subscribers ?: shown.subtitle)?.let { T(it, LocalType.current.small, c.soft, modifier = Modifier.padding(top = 2.dp)) }
            prof?.description?.takeIf { it.isNotBlank() }?.let { T(it.take(500), LocalType.current.small, c.soft, modifier = Modifier.padding(top = 8.dp), lines = 4) }
            Spacer(Modifier.height(12.dp))
            if (prof != null && prof.tracks.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Putar semua", Icons.Play, sp.front, sp.ink) { model.play(prof.tracks); model.sheet = null }
                    GhostBtn("Acak", Icons.Shuffle) { model.play(prof.tracks.shuffled()); model.sheet = null }
                }
                T("Lagu (${prof.tracks.size})", LocalType.current.heading, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp).semantics { heading() })
            }
        }
        when {
            model.artistLoading -> item { T("Memuat lagu artis...", color = c.soft, modifier = Modifier.padding(vertical = 16.dp)) }
            model.artistError != null -> item { Notice("Belum bisa memuat artis", model.artistError!!, action = "Coba lagi") { model.openArtist(artist) } }
            prof == null || prof.tracks.isEmpty() -> item { T("Belum ada lagu yang ditemukan untuk artis ini.", color = c.soft, modifier = Modifier.padding(vertical = 12.dp)) }
            else -> items(prof.tracks.size) { i ->
                val t = prof.tracks[i]
                TrackRow(t, active = state.track?.key == t.key, onLong = { model.sheet = Sheet.Detail(t) }, trailing = {
                    if (t.durationMs > 0) T(formatTime(t.durationMs), LocalType.current.small, c.soft)
                    MoreBtn(model, t)
                }) { model.play(prof.tracks, i); model.sheet = null }
            }
        }
    }
}

@Composable
private fun SettingsSheet(model: PitaModel, modifier: Modifier, safe: PaddingValues) {
    val g = model.graph; val s by g.settings.collectAsState(); val c = LocalColors.current; val sp = Spools[0]
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = safe.calculateBottomPadding() + 28.dp), Arrangement.spacedBy(12.dp)) {
        SheetHead(model, "Pengaturan")
        AccountPart(model)
        Head("Tampilan")
        T("Tema", LocalType.current.small, c.soft); Segments(ThemeChoice.entries.map { it to it.label }, s.theme, sp, base = c.ground) { v -> g.update { it.copy(theme = v) } }
        T("Animasi", LocalType.current.small, c.soft); Segments(MotionChoice.entries.map { it to it.label }, s.motion, sp, base = c.ground) { v -> g.update { it.copy(motion = v) } }
        Head("Pemutaran dan lirik")
        Toggle(s.onlineLyrics, "Cari lirik online", "Mengirim judul, artis, dan durasi lagu ke LRCLIB", sp) { v -> g.update { it.copy(onlineLyrics = v) } }
        if (g.platform.desktop) {
            Toggle(s.floatingIsland, "Island di atas desktop", "Muncul saat jendela Pita diminimalkan atau ditutup", sp) { v -> g.update { it.copy(floatingIsland = v) } }
            Toggle(s.keepPlayingOnClose, "Tetap memutar saat jendela ditutup", "Keluar sepenuhnya lewat ikon di area notifikasi", sp) { v -> g.update { it.copy(keepPlayingOnClose = v) } }
        } else T("Di luar aplikasi, status lagu tampil lewat kontrol media Android: panel notifikasi, layar kunci, dan headset. Bentuk island dari pabrikan bergantung pada ponselnya.", LocalType.current.small, c.soft)
        Head("Sumber musik")
        g.providers.providers.forEach { p -> Column { T(p.name, LocalType.current.strong); T((p.status as? ProviderStatus.NeedsConfig)?.let { "Belum aktif. ${it.how}" } ?: p.about, LocalType.current.small, c.soft) } }
        Head("Riwayat dan privasi")
        T("Riwayat disimpan di perangkat ini. Kalau kamu masuk dengan Google, salinannya ada di folder aplikasi pada Drive milikmu sendiri. Pita tidak punya server.", LocalType.current.small, c.soft)
        var ask by remember { mutableIntStateOf(0) }
        if (ask == 0) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { GhostBtn("Hapus daftar lagu") { ask = 1 }; GhostBtn("Hapus semuanya") { ask = 2 } }
        else {
            T(if (ask == 1) "Judul lagu dihapus permanen di semua perangkat. Menit per hari dan streak tetap ada." else "Riwayat, menit, dan streak dihapus permanen di semua perangkat.", LocalType.current.small)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn(if (ask == 1) "Hapus daftar lagu" else "Hapus semuanya", Icons.Trash, sp.front, sp.ink) { if (ask == 1) g.redactHistory() else g.eraseHistory(); model.say("Riwayat dihapus."); ask = 0 }; GhostBtn("Batal") { ask = 0 } }
        }
        T("Pita $APP_VERSION", LocalType.current.small, c.soft, Modifier.padding(top = 10.dp))
    }
}

@Composable private fun Head(t: String) = T(t, LocalType.current.heading, modifier = Modifier.padding(top = 14.dp).semantics { heading() })

@Composable
private fun AccountPart(model: PitaModel) {
    val g = model.graph; val a = g.account; val c = LocalColors.current; val sp = Spools[2]
    val acc by a.account.collectAsState(); val st by a.status.collectAsState(); val expired by a.needsSignIn.collectAsState()
    val offer = model.adoptable; val busy = model.signingIn; var leaving by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.ground).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        val me = acc
        if (me == null) {
            T("Riwayat di semua perangkat", LocalType.current.heading)
            T("Masuk dengan Google untuk menyamakan riwayat, lagu yang disukai, dan streak antara Android dan Windows.", LocalType.current.small, c.soft)
            val why = a.unavailable
            if (why != null) T(why, LocalType.current.small) else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(if (busy) "Menunggu Google..." else "Masuk dengan Google", fill = sp.front, ink = sp.ink, enabled = !busy) { model.signIn() }
                    if (busy) GhostBtn("Batal") { model.cancelSignIn() }
                }
                model.signInError?.let { T("Belum berhasil masuk. $it", LocalType.current.small, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        } else {
            T(me.name, LocalType.current.heading); T(me.email, LocalType.current.small, c.soft)
            T(when (val x = st) { SyncStatus.Idle -> "Menunggu sinkronisasi"; SyncStatus.Running -> "Menyinkronkan..."; is SyncStatus.Done -> "Tersinkron"; is SyncStatus.Waiting -> x.why }, LocalType.current.small, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (offer > 0) {
                T("Ada $offer catatan mendengarkan di perangkat ini dari sebelum kamu masuk. Gabungkan ke akun ini?", LocalType.current.small)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Gabungkan", fill = sp.front, ink = sp.ink) { model.adoptable = 0; model.run { a.adoptLocal() } }; GhostBtn("Biarkan terpisah") { model.adoptable = 0; a.requestSync(0) } }
            } else if (leaving) {
                T("Ada riwayat yang belum terkirim ke Drive. Kalau keluar sekarang, bagian itu hilang.", LocalType.current.small)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Btn("Tetap keluar", fill = Spools[0].front, ink = Spools[0].ink) { leaving = false; model.run { a.signOut(true) } }; GhostBtn("Batal") { leaving = false } }
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (expired) Btn("Masuk lagi", fill = sp.front, ink = sp.ink, enabled = !busy) { model.signIn() } else GhostBtn("Sinkronkan", Icons.Reset) { a.requestSync(0) }
                GhostBtn("Keluar") { model.run { if (!a.signOut(false)) leaving = true else model.say("Sudah keluar. Riwayat akun dihapus dari perangkat ini.") } }
            }
        }
    }
}
