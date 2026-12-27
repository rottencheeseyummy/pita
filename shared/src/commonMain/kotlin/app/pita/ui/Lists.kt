package app.pita.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.pita.core.*
import app.pita.data.Listen
import app.pita.player.PlayerState
import app.pita.provider.ProviderStatus
import kotlinx.datetime.LocalDate
import kotlin.math.sin

@Composable
fun ScreenHead(title: String, model: PitaModel?, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        T(title, LocalType.current.hero, modifier = Modifier.weight(1f).semantics { heading() })
        model?.let { IconBtn(Icons.Settings, "Pengaturan dan akun") { it.sheet = Sheet.Settings } }
    }

/** Tombol "lainnya" untuk baris lagu. */
@Composable fun MoreBtn(model: PitaModel, t: Track) = IconBtn(Icons.More, "Detail ${t.title}", size = 20.dp) { model.sheet = Sheet.Detail(t) }

@Composable
fun SearchField(model: PitaModel, modifier: Modifier = Modifier) {
    val spool = Spools[1]; val still = LocalMotion.current.reduced
    Column(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Glyph(Icons.Search)
            Field(model.query, "Judul atau artis", Modifier.weight(1f), style = LocalType.current.title, keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { model.search(model.query, true) })) { model.search(it) }
            if (model.query.isNotEmpty()) IconBtn(Icons.Close, "Hapus pencarian") { model.search("") }
        }
        val grow by androidx.compose.animation.core.animateFloatAsState(if (model.query.isEmpty()) .12f else (.12f + model.query.length / 24f).coerceAtMost(1f), LocalMotion.current.settle())
        val busy = if (model.searching && !still) rememberTicker() else null
        Box(Modifier.fillMaxWidth().height(22.dp).drawBehind {
            val ph = (busy?.value ?: 0L) / 180f
            drawRibbon(0f, grow, 90, 9.dp.toPx(), spool.front, spool.back, twist = { it * 22f + ph }) { t -> Offset(t * size.width, size.height / 2 + 3.dp.toPx() * sin(t * 26f + ph)) }
        })
    }
}

@Composable
fun rememberTicker(): State<Long> {
    val t = remember { mutableLongStateOf(0) }
    LaunchedEffect(Unit) { val s = withFrameMillis { it }; while (true) withFrameMillis { t.longValue = it - s } }
    return t
}

@Composable
fun SearchScreen(model: PitaModel, state: PlayerState, pad: PaddingValues) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = pad) {
        item { ScreenHead("Cari", model); SearchField(model) }
        searchResults(model, state) { list, i -> model.play(list, i) }
    }
}

fun LazyListScope.searchResults(model: PitaModel, state: PlayerState, onPick: (List<Track>, Int) -> Unit) {
    val res = model.results
    if (res == null) {
        item {
            Column(Modifier.padding(top = 16.dp), Arrangement.spacedBy(14.dp)) {
                T("Yang bisa dicari", LocalType.current.heading)
                model.graph.providers.providers.forEach { p ->
                    Column { T(p.name, LocalType.current.strong); T(p.about, LocalType.current.small, LocalColors.current.soft); (p.status as? ProviderStatus.NeedsConfig)?.let { T("Belum aktif. ${it.how}", LocalType.current.small, LocalColors.current.soft) } }
                }
            }
        }
        return
    }
    res.forEach { sec ->
        item { T(sec.provider.name, LocalType.current.heading, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() }) }
        if (sec.artists.isNotEmpty()) {
            item(key = "artists-${sec.provider.id}") {
                Column(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
                    T("Artis", LocalType.current.small, LocalColors.current.soft)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                        sec.artists.forEach { a ->
                            Column(
                                Modifier.width(96.dp).clip(RoundedCornerShape(12.dp)).tap("Buka artis ${a.name}") { model.openArtist(a) }.padding(4.dp),
                                Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
                            ) {
                                Art(Track(a.provider, a.id, a.name, a.name, artwork = a.artwork, artworkLarge = a.artwork), Modifier.size(72.dp), corner = 36.dp)
                                T(a.name, LocalType.current.small, lines = 1, align = androidx.compose.ui.text.style.TextAlign.Center)
                                a.subtitle?.let { T(it, LocalType.current.small.copy(fontSize = androidx.compose.ui.unit.TextUnit(11f, androidx.compose.ui.unit.TextUnitType.Sp)), LocalColors.current.soft, lines = 1, align = androidx.compose.ui.text.style.TextAlign.Center) }
                            }
                        }
                    }
                }
            }
        }
        when {
            sec.error != null -> item { T(sec.error, color = LocalColors.current.soft) }
            sec.tracks.isEmpty() -> item { T(if (sec.provider.id == "local") "Tidak ada berkas yang cocok di perangkat ini." else "Tidak ada yang cocok. Coba judul lebih pendek atau nama artisnya saja.", color = LocalColors.current.soft) }
            else -> items(sec.tracks.size) { i ->
                val t = sec.tracks[i]
                TrackRow(t, active = state.track?.key == t.key, onLong = { model.sheet = Sheet.Detail(t) }, trailing = { if (t.durationMs > 0) T(formatTime(t.durationMs), LocalType.current.small, LocalColors.current.soft); MoreBtn(model, t) }) { onPick(sec.tracks, i) }
            }
        }
    }
}

private enum class CollectionTab(val label: String) { Liked("Disukai"), Downloads("Unduhan"), History("Riwayat"), Local("Di perangkat") }

private val Bulan = listOf("Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September", "Oktober", "November", "Desember")
fun dayLabel(day: Long, today: Long): String = when (day) {
    today -> "Hari ini"; today - 1 -> "Kemarin"
    else -> LocalDate.fromEpochDays(day.toInt()).let { "${it.day} ${Bulan[it.month.ordinal]} ${it.year}" }
}

@Composable
fun LibraryScreen(model: PitaModel, state: PlayerState, pad: PaddingValues) {
    val g = model.graph
    val saved by g.downloads.songs.collectAsState()
    val transfers by g.downloads.active.collectAsState()
    var tab by remember { mutableStateOf(CollectionTab.Liked) }
    val liked by g.liked.collectAsState(); val version by g.store.version.collectAsState(); val acc by g.account.account.collectAsState(); val streak by g.streak.collectAsState()
    val history by produceState<List<Listen>>(emptyList(), version, acc) { value = g.store.history(g.account.owner) }
    var local by remember { mutableStateOf<List<Track>?>(null) }; var scanned by remember { mutableStateOf(false) }
    LaunchedEffect(tab, saved) { if (tab == CollectionTab.Local) { local = g.local.all(true); scanned = true } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = pad) {
        item {
            ScreenHead("Koleksi", model)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Segments(CollectionTab.entries.map { it to it.label }, tab, Spools[2]) { tab = it }
            }
            Spacer(Modifier.height(14.dp))
        }
        when (tab) {
            CollectionTab.Liked -> if (liked.isEmpty()) item { Notice("Belum ada yang disukai", "Ketuk hati di pemutar, dan lagunya tersimpan di sini.", Modifier.padding(top = 8.dp), "Jelajahi lagu") { model.place = Place.Explore } }
            else {
                item { Btn("Putar semua", Icons.Play) { model.play(liked) }; Spacer(Modifier.height(8.dp)) }
                items(liked.size) { i -> val t = liked[i]; TrackRow(t, active = state.track?.key == t.key, onLong = { model.sheet = Sheet.Detail(t) }, trailing = { MoreBtn(model, t) }) { model.play(liked, i) } }
            }
            CollectionTab.Downloads -> {
                downloadHeader(model)
                items(transfers.values.toList(), key = { "transfer-" + it.track.key }) { transfer ->
                    TrackRow(transfer.track, sub = transfer.label, trailing = {
                        IconBtn(Icons.Close, "Batalkan unduhan") { g.downloads.cancel(transfer.track) }
                    }) { model.sheet = Sheet.Detail(transfer.track) }
                }
                val songs = saved.values.map { it.track }
                itemsIndexed(songs, key = { _, track -> track.key }) { i, track ->
                    TrackRow(track, active = state.track?.key == track.key,
                        onLong = { model.sheet = Sheet.Detail(track) }, trailing = { MoreBtn(model, track) }
                    ) { model.play(songs, i) }
                }
            }
            CollectionTab.History -> if (history.isEmpty()) item { Notice("Riwayat masih kosong", "Lagu yang kamu dengarkan lebih dari 5 detik muncul di sini.") }
            else history.groupBy { it.day }.forEach { (day, rows) ->
                item { T(dayLabel(day, streak.today), LocalType.current.heading, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                items(rows.size) { i ->
                    val l = rows[i]; val t = l.track!!
                    TrackRow(t, active = state.track?.key == t.key, sub = "${t.artist} - didengarkan ${formatTime(l.ms)}", onLong = { model.sheet = Sheet.Detail(t) }, trailing = { IconBtn(Icons.Close, "Hapus ${t.title} dari riwayat", size = 18.dp) { g.redactOne(l.id) } }) { model.play(listOf(t)) }
                }
            }
            CollectionTab.Local -> {
                val files = local
                when {
                    !scanned -> item { T("Memindai...", color = LocalColors.current.soft) }
                    files == null -> item { Notice("Putar musik milikmu", "Pita bisa memutar lagu yang sudah ada di perangkat ini. Berkasnya tidak diunggah ke mana pun.", action = g.platform.library.accessLabel) { model.run { if (g.platform.library.requestAccess()) local = g.local.all(true) else model.say("Akses belum diberikan.") } } }
                    else -> {
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (files.isNotEmpty()) Btn("Putar semua", Icons.Play) { model.play(files) }
                                GhostBtn("Pindai ulang", Icons.Reset) { model.run { local = g.local.all(true); model.say("${local?.size ?: 0} lagu ditemukan.") } }
                                if (g.platform.desktop) GhostBtn("Ganti folder") { model.run { if (g.platform.library.requestAccess()) local = g.local.all(true) } }
                            }
                            Spacer(Modifier.height(8.dp))
                            if (files.isEmpty()) T("Tidak ada berkas audio yang ditemukan.", color = LocalColors.current.soft)
                        }
                        items(files.size) { i -> val t = files[i]; TrackRow(t, active = state.track?.key == t.key, onLong = { model.sheet = Sheet.Detail(t) }, trailing = { MoreBtn(model, t) }) { model.play(files, i) } }
                    }
                }
            }
        }
    }
}
