package app.pita.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import app.pita.design.*
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

private fun designWidth(r: BundleRatio) = if (r == BundleRatio.Wide) 640f else 360f

fun photoUri(path: String) = "file://" + (if (path.startsWith("/")) "" else "/") + path.replace('\\', '/')

/** Satu-satunya cara desain Ikat digambar: dipakai di editor, di Jelajah, dan saat diekspor. */
@Composable
fun BundleCanvas(d: BundleDesign, modifier: Modifier = Modifier, onSlot: ((Int) -> Unit)? = null) =
    ScaledCanvas(d.ratio.w, d.ratio.h, designWidth(d.ratio), modifier) { BundleContent(d, onSlot) }

@Composable
fun BundleContent(d: BundleDesign, onSlot: ((Int) -> Unit)? = null, hidePlaceholders: Boolean = false) {
    val g = Spools[d.ground % Spools.size]
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(g.front)) {
        val w = maxWidth; val h = maxHeight
        d.photo?.let { path ->
            val load = LocalArtLoad.current; val ctx = LocalPlatformContext.current; val uri = photoUri(path)
            val req = remember(uri, load) { ImageRequest.Builder(ctx).data(uri).apply { if (load != null) forExport() }.build() }
            if (load != null) DisposableEffect(uri) { load.begin(uri); onDispose { load.end(uri) } }
            AsyncImage(req, null, Modifier.fillMaxSize().graphicsLayer {
                scaleX = d.photoZoom; scaleY = d.photoZoom
                translationX = d.photoX * size.width; translationY = d.photoY * size.height
            }.then(if (d.blur > 0.01f) Modifier.blur((d.blur * 24).dp) else Modifier), contentScale = ContentScale.Crop, onSuccess = { load?.end(uri) }, onError = { load?.end(uri) })
            Box(Modifier.fillMaxSize().background(g.front.copy(alpha = d.veil)))
        }
        if (d.ribbon) Box(Modifier.fillMaxSize().drawBehind {
            // Pita mengikat keempat card: melewati pusat masing-masing, masuk dari atas dan keluar di bawah.
            val c = d.slots.map { Offset((it.x + it.w / 2) * size.width, (it.y + it.h / 2) * size.height) }
            val pts = listOf(Offset(c.first().x * .4f, -size.height * .08f)) + c + Offset((c.last().x + size.width) / 2, size.height * 1.08f)
            val n = pts.size - 1
            drawRibbon(0f, 1f, 200, size.width * .075f, if (d.photo != null) g.front else g.back, g.back.copy(alpha = if (d.photo != null) 1f else .55f), twist = { it * 13f }) { t ->
                val f = (t * n).coerceAtMost(n - .0001f); val i = f.toInt(); val u = f - i
                val a = pts[(i - 1).coerceAtLeast(0)]; val b = pts[i]; val e = pts[i + 1]; val z = pts[(i + 2).coerceAtMost(n)]
                cubic(b, b + (e - a) / 6f, e - (z - b) / 6f, e, u)
            }
        })
        if (d.showTitle) Box(Modifier.padding(start = w * .06f, top = h * .05f, end = w * .06f)) {
            // Di atas foto, judul selalu punya alas warna sendiri supaya terbaca di foto apa pun.
            T(d.name, LocalType.current.title.let { if (d.name.length > 15) it.copy(fontSize = 20.sp, lineHeight = 23.sp) else it }, g.ink, (if (d.photo != null) Modifier.clip(RoundedCornerShape(4.dp)).background(g.front) else Modifier).padding(horizontal = if (d.photo != null) 10.dp else 0.dp, vertical = 4.dp), lines = 2)
        }
        d.slots.forEachIndexed { i, s ->
            if (s.track == null && hidePlaceholders) return@forEachIndexed
            Box(Modifier.offset(w * s.x, h * s.y).size(w * s.w, h * s.h).then(if (onSlot != null) Modifier.clip(RoundedCornerShape(10.dp)).tap(if (s.track != null) "Putar ${s.track.title}" else "Pilih lagu") { onSlot(i) } else Modifier)) { SlotCard(s, i) }
        }
    }
}

@Composable
private fun SlotCard(s: Slot, i: Int) {
    val sp = Spools[s.spool % Spools.size]; val t = s.track
    if (t == null) {
        Column(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(sp.front).drawBehind { drawRoundRect(sp.ink, Offset(6.dp.toPx(), 6.dp.toPx()), Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()), CornerRadius(6.dp.toPx()), Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))) }, Arrangement.Center, Alignment.CenterHorizontally) {
            Glyph(Icons.Plus, sp.ink, 22.dp); T("Lagu ${i + 1}", LocalType.current.small, sp.ink, lines = 1)
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val bw = maxWidth; val bh = maxHeight; val broad = bw > bh * 1.35f; val small = minOf(maxWidth, maxHeight) < 78.dp
        val title = if (small || bw < 210.dp) LocalType.current.strong else LocalType.current.heading
        @Composable fun words(m: Modifier, ink: Color, lines: Int = 2) = Column(m, Arrangement.Center) { T(t.title, title, ink, lines = lines); T(t.artist, LocalType.current.small, ink, lines = 1) }
        when (s.style) {
            CardStyle.Label -> if (broad) Row(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(sp.front)) {
                Art(t, Modifier.fillMaxHeight().width(minOf(bh, bw * .44f)), true, 0.dp); words(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 12.dp), sp.ink)
            } else Column(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(sp.front)) {
                Art(t, Modifier.weight(1f).fillMaxWidth(), true, 0.dp); words(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), sp.ink, 1)
            }
            CardStyle.Poster -> Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))) {
                Art(t, Modifier.fillMaxSize(), true, 0.dp)
                words(Modifier.align(Alignment.BottomStart).padding(end = 18.dp).drawBehind { drawPath(swallowtail(0f, 0f, size.width + 14.dp.toPx(), size.height, 8.dp.toPx()), sp.front) }.padding(start = 12.dp, end = 10.dp, top = 6.dp, bottom = 7.dp), sp.ink, 1)
            }
            CardStyle.Disc -> {
                val side = minOf(maxWidth, maxHeight)
                if (broad) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) { Disc(t, sp, side); words(Modifier.offset(x = (-14).dp).weight(1f).drawBehind { drawPath(swallowtail(0f, 0f, size.width + 14.dp.toPx(), size.height, 8.dp.toPx()), sp.front) }.padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 7.dp), sp.ink, 1) }
                else Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f)) { Art(t, Modifier.fillMaxHeight().aspectRatio(1f, true).border(4.dp, sp.front, CircleShape).clip(CircleShape), true, 200.dp) }
                    words(Modifier.clip(RoundedCornerShape(6.dp)).background(sp.front).padding(horizontal = 10.dp, vertical = 5.dp), sp.ink, 1)
                }
            }
            CardStyle.Strip -> Row(Modifier.fillMaxSize().drawBehind { drawPath(swallowtail(0f, 0f, size.width, size.height, size.height * .22f), sp.front) }.padding(8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Art(t, (if (broad) Modifier.fillMaxHeight().aspectRatio(1f) else Modifier.size(bw * .34f)), true, 6.dp); words(Modifier.weight(1f).padding(end = bh * .16f), sp.ink)
            }
        }
    }
}

@Composable private fun Disc(t: app.pita.core.Track, sp: Spool, side: Dp) = Art(t, Modifier.size(side).border(4.dp, sp.front, CircleShape).clip(CircleShape), true, side / 2)

@Composable
fun BundleScreen(model: PitaModel, pad: PaddingValues) {
    if (model.editing != null) { BundleEditor(model, pad); return }
    val pinned = model.graph.settings.collectAsState().value.pinnedDesign
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cols = (maxWidth / 260.dp).toInt().coerceIn(1, 5)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad).padding(horizontal = 20.dp), Arrangement.spacedBy(18.dp)) {
            ScreenHead("Ikat", model)
            T("Ikat empat lagu jadi satu gambar. Pasang di Jelajah, atau bagikan.", color = LocalColors.current.soft)
            Btn("Buat ikatan baru", Icons.Plus, Spools[4].front, Spools[4].ink) { model.editing = BundleDesign.fresh(Uuid.random().toHexString()) }
            if (model.designs.isEmpty()) Sample(model)
            model.designs.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
                    row.forEach { d ->
                        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
                            BundleCanvas(d, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).tap("Ubah ${d.name}") { model.editing = d })
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { T(d.name, LocalType.current.strong, lines = 1); T(if (d.id == pinned) "Terpasang di Jelajah" else "${d.tracks.size} dari 4 lagu", LocalType.current.small, LocalColors.current.soft) }
                                IconBtn(Icons.Trash, "Hapus ${d.name}", size = 20.dp) { model.deleteDesign(d.id); model.say("\"${d.name}\" dihapus.") }
                            }
                        }
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Layar kosong memperlihatkan hasil jadi: contoh hidup dari lagu yang sudah dimuat, bisa langsung disunting. */
@Composable
private fun Sample(model: PitaModel) {
    val songs = model.shelves.flatMap { it.tracks }.filter { it.artwork != null }.distinctBy { it.key }.take(4)
    if (songs.size < 4) return
    val d = remember(songs) { BundleDesign.fresh("contoh").let { f -> f.copy(slots = f.slots.mapIndexed { i, s -> s.copy(track = songs[i]) }) } }
    Column(Modifier.widthIn(max = 340.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        BundleCanvas(d, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).tap("Sunting contoh ini") { model.editing = d.copy(id = Uuid.random().toHexString()) })
        T("Contoh dari lagu di Jelajah. Ketuk untuk menyuntingnya.", LocalType.current.small, LocalColors.current.soft)
    }
}

private enum class EditTab(val label: String) { Card("Card"), Ground("Latar"), Layout("Susunan") }

@Composable
private fun BundleEditor(model: PitaModel, pad: PaddingValues) {
    val d = model.editing ?: return
    var sel by remember { mutableStateOf<Int?>(0) }; var tab by remember { mutableStateOf(EditTab.Card) }
    val undo = remember { mutableStateListOf<BundleDesign>() }
    fun change(f: (BundleDesign) -> BundleDesign) { model.editing?.let { undo += it; if (undo.size > 40) undo.removeAt(0); model.editing = f(it) } }
    fun live(f: (BundleDesign) -> BundleDesign) { model.editing = model.editing?.let(f) }
    fun mark() { model.editing?.let { undo += it } }
    fun pick(i: Int) { model.sheet = Sheet.PickTrack(i) { t -> change { it.withSlot(i) { s -> s.copy(track = t) } } } }
    val shot = rememberShot(d.ratio.w, d.ratio.h)
    val pinned = model.graph.settings.collectAsState().value.pinnedDesign == d.id

    val panel: @Composable (Modifier) -> Unit = { m ->
        Column(m, Arrangement.spacedBy(14.dp)) {
            Segments(EditTab.entries.map { it to it.label }, tab, Spools[4]) { tab = it }
            when (tab) {
                EditTab.Card -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { d.slots.forEachIndexed { i, s -> SlotChip(i, s, sel == i) { sel = i } } }
                    val i = sel
                    if (i == null) T("Ketuk salah satu card di kanvas.", color = LocalColors.current.soft) else {
                        val s = d.slots[i]
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Btn(if (s.track == null) "Pilih lagu" else "Ganti lagu", Icons.Search) { pick(i) }
                            if (s.track != null) GhostBtn("Kosongkan") { change { it.withSlot(i) { x -> x.copy(track = null) } } }
                        }
                        Segments(CardStyle.entries.map { it to it.label }, s.style, Spools[s.spool % Spools.size], Modifier.horizontalScroll(rememberScrollState())) { v -> change { it.withSlot(i) { x -> x.copy(style = v) } } }
                        SpoolPicker(s.spool) { v -> change { it.withSlot(i) { x -> x.copy(spool = v) } } }
                        // Alternatif untuk seret, supaya bisa dipakai dengan keyboard dan pembaca layar.
                        T("Geser halus dan ukuran", LocalType.current.small, LocalColors.current.soft)
                        FlowRow {
                            fun nudge(f: (Slot) -> Slot) = change { it.withSlot(i, f) }
                            IconBtn(Icons.Back, "Geser kiri", size = 20.dp) { nudge { it.copy(x = it.x - .02f) } }
                            IconBtn(Icons.Fwd, "Geser kanan", size = 20.dp) { nudge { it.copy(x = it.x + .02f) } }
                            IconBtn(Icons.Up, "Geser naik", size = 20.dp) { nudge { it.copy(y = it.y - .02f) } }
                            IconBtn(Icons.DownArrow, "Geser turun", size = 20.dp) { nudge { it.copy(y = it.y + .02f) } }
                            IconBtn(Icons.Plus, "Perbesar", size = 20.dp) { nudge { it.copy(w = it.w * 1.08f, h = it.h * 1.08f) } }
                            IconBtn(Icons.Minus, "Perkecil", size = 20.dp) { nudge { it.copy(w = it.w / 1.08f, h = it.h / 1.08f) } }
                        }
                    }
                }
                EditTab.Ground -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn(if (d.photo == null) "Pilih foto" else "Ganti foto", Icons.Photo) { model.run { model.graph.platform.pickImage()?.let { p -> sel = null; change { it.copy(photo = p, photoZoom = 1f, photoX = 0f, photoY = 0f) } } } }
                        if (d.photo != null) GhostBtn("Lepas foto") { change { it.copy(photo = null) } }
                    }
                    if (d.photo != null) {
                        T("Seret kanvas untuk menggeser foto, cubit atau pakai pengatur untuk memperbesar.", LocalType.current.small, LocalColors.current.soft)
                        Slide(d.photoZoom, "Perbesaran foto", range = 1f..3f, spool = Spools[d.ground]) { v -> live { it.copy(photoZoom = v).boundPhoto() } }
                        Slide(d.veil, "Lapisan warna agar card terbaca", range = 0f..0.9f, spool = Spools[d.ground]) { v -> live { it.copy(veil = v) } }
                        if (model.graph.platform.blurSupported) Slide(d.blur, "Keburaman foto", spool = Spools[d.ground]) { v -> live { it.copy(blur = v) } }
                        else T("Efek buram perlu Android 12 atau lebih baru.", LocalType.current.small, LocalColors.current.soft)
                    }
                    T("Warna dasar", LocalType.current.small, LocalColors.current.soft); SpoolPicker(d.ground) { v -> change { it.copy(ground = v) } }
                    Toggle(d.ribbon, "Pita pengikat", spool = Spools[d.ground]) { v -> change { it.copy(ribbon = v) } }
                }
                EditTab.Layout -> {
                    Segments(BundleRatio.entries.map { it to it.label }, d.ratio, Spools[d.ground]) { v -> change { it.copy(ratio = v).let { n -> if ((v == BundleRatio.Wide) != (d.ratio == BundleRatio.Wide)) n.arranged(BundleDesign.stagger(v)) else n } } }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { BundleDesign.arrangements.forEach { (n, l) -> GhostBtn(n) { change { it.arranged(l) } } } }
                    Toggle(d.showTitle, "Tampilkan judul", spool = Spools[d.ground]) { v -> change { it.copy(showTitle = v) } }
                    if (d.showTitle) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(LocalColors.current.raised).padding(14.dp)) { Field(d.name, "Judul ikatan", Modifier.fillMaxWidth()) { v -> live { it.copy(name = v.take(40)) } } }
                }
            }
            Toggle(pinned, "Pasang di Jelajah", "Card di gambar bisa langsung diputar dari sana", Spools[d.ground]) { model.saveDesign(d, it); model.say(if (it) "Terpasang di Jelajah." else "Dilepas dari Jelajah.") }
            ShareButtons(model, shot, "pita-ikat")
        }
    }
    shot.Render(designWidth(d.ratio)) { BundleContent(d, hidePlaceholders = true) }

    Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.Back, "Simpan dan tutup editor") { model.closeEditor() }
            T(d.name.ifBlank { "Tanpa judul" }, LocalType.current.heading, modifier = Modifier.weight(1f), lines = 1)
            IconBtn(Icons.Undo, "Urungkan", enabled = undo.isNotEmpty()) { model.editing = undo.removeAt(undo.lastIndex) }
            IconBtn(Icons.Reset, "Reset desain") { change { BundleDesign.fresh(it.id) }; model.say("Desain direset. Tekan Urungkan untuk membatalkan.") }
            Spacer(Modifier.width(6.dp)); Btn("Simpan", Icons.Check) { model.saveDesign(d); model.say("Tersimpan.") }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val mw = maxWidth; val mh = maxHeight
            val canvas: @Composable (Modifier) -> Unit = { m -> EditableCanvas(d, sel, { sel = it }, ::pick, ::mark, ::live, m) }
            if (maxWidth > 760.dp) Row(Modifier.fillMaxSize(), Arrangement.spacedBy(28.dp)) {
                Box(Modifier.weight(1.2f).fillMaxHeight(), Alignment.Center) { canvas(Modifier.aspectRatio(d.ratio.aspect, matchHeightConstraintsFirst = mh * d.ratio.aspect < mw * .54f)) }
                panel(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(bottom = 20.dp))
            } else Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(mh * .52f), Alignment.Center) { canvas(Modifier.aspectRatio(d.ratio.aspect, matchHeightConstraintsFirst = mh * .52f * d.ratio.aspect < mw)) }
                panel(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 14.dp, bottom = 16.dp))
            }
        }
    }
}

/** Foto tidak boleh digeser sampai tepinya terlihat. */
fun BundleDesign.boundPhoto(): BundleDesign { val m = (photoZoom - 1) / 2; return copy(photoX = photoX.coerceIn(-m, m), photoY = photoY.coerceIn(-m, m)) }

@Composable
private fun SlotChip(i: Int, s: Slot, on: Boolean, onClick: () -> Unit) {
    val c = LocalColors.current; val sp = Spools[s.spool % Spools.size]
    Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(sp.front).border(if (on) 3.dp else 0.dp, if (on) c.ink else Color.Transparent, RoundedCornerShape(12.dp)).tap(role = Role.Tab, tint = sp.ink, onClick = onClick).semantics { contentDescription = "Card ${i + 1}: ${s.track?.title ?: "kosong"}"; selected = on }, Alignment.Center) {
        if (s.track != null) Art(s.track, Modifier.size(42.dp), corner = 6.dp) else T("${i + 1}", LocalType.current.heading, sp.ink)
    }
}

@Composable
private fun EditableCanvas(d: BundleDesign, sel: Int?, onSel: (Int?) -> Unit, onPick: (Int) -> Unit, mark: () -> Unit, live: ((BundleDesign) -> BundleDesign) -> Unit, modifier: Modifier) {
    val now by rememberUpdatedState(d); val selNow by rememberUpdatedState(sel)
    var guideX by remember { mutableStateOf<Float?>(null) }; var guideY by remember { mutableStateOf<Float?>(null) }
    val c = LocalColors.current
    BoxWithConstraints(modifier.shadow(10.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat(); val dens = LocalDensity.current
        BundleCanvas(d, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSel(null) } }
            .pointerInput(d.photo) { if (d.photo != null) detectTransformGestures { _, pan, zoom, _ -> live { it.copy(photoZoom = (it.photoZoom * zoom).coerceIn(1f, 3f), photoX = it.photoX + pan.x / w, photoY = it.photoY + pan.y / h).boundPhoto() } } }
            .drawWithContent { drawContent(); guideX?.let { drawLine(c.ink, Offset(it * size.width, 0f), Offset(it * size.width, size.height), 1.5.dp.toPx()) }; guideY?.let { drawLine(c.ink, Offset(0f, it * size.height), Offset(size.width, it * size.height), 1.5.dp.toPx()) } }) {
            d.slots.indices.sortedBy { it == sel }.forEach { i ->
                val s = d.slots[i]; val on = sel == i
                key(i) {
                    Box(
                        Modifier.offset { IntOffset((s.x * w).roundToInt(), (s.y * h).roundToInt()) }.size(with(dens) { (s.w * w).toDp() }, with(dens) { (s.h * h).toDp() })
                            .semantics { contentDescription = "Card ${i + 1}, ${s.track?.title ?: "kosong"}"; selected = on; onClick("Pilih card") { onSel(i); true } }
                            .drawWithContent { if (on) { drawRoundRect(Color.White, style = Stroke(4.dp.toPx()), cornerRadius = CornerRadius(8.dp.toPx())); drawRoundRect(Color(0xFF14201F), style = Stroke(2.dp.toPx()), cornerRadius = CornerRadius(8.dp.toPx())) } }
                            .pointerInput(i) { detectTapGestures(onDoubleTap = { onPick(i) }) { if (selNow == i && now.slots[i].track == null) onPick(i) else onSel(i) } }
                            .pointerInput(i, w, h) {
                                var x = 0f; var y = 0f
                                detectDragGestures(onDragStart = { onSel(i); mark(); x = now.slots[i].x; y = now.slots[i].y }, onDragEnd = { guideX = null; guideY = null }, onDragCancel = { guideX = null; guideY = null }) { ch, a ->
                                    ch.consume(); x += a.x / w; y += a.y / h
                                    val cur = now.slots[i]; val others = now.slots.filterIndexed { j, _ -> j != i }
                                    val sx = Snap.edge(x, cur.w, others.flatMap { listOf(it.x, it.x + it.w) }); val sy = Snap.edge(y, cur.h, others.flatMap { listOf(it.y, it.y + it.h) })
                                    guideX = sx.guide; guideY = sy.guide
                                    live { it.withSlot(i) { q -> q.copy(x = sx.value, y = sy.value) } }
                                }
                            },
                    )
                    if (on) Box(
                        Modifier.offset { val r = with(dens) { 22.dp.roundToPx() }; IntOffset(((s.x + s.w) * w).roundToInt().coerceAtMost(w.toInt() - r / 2) - r, ((s.y + s.h) * h).roundToInt().coerceAtMost(h.toInt() - r / 2) - r) }.size(44.dp)
                            .pointerInput(i, w, h) {
                                detectDragGestures(onDragStart = { mark() }) { ch, a -> ch.consume(); live { it.withSlot(i) { q -> q.copy(w = (q.w + a.x / w).coerceIn(Slot.MIN, 1f - q.x), h = (q.h + a.y / h).coerceIn(Slot.MIN_H, 1f - q.y)) } } }
                            }.semantics { contentDescription = "Ubah ukuran card ${i + 1}" }, Alignment.Center,
                    ) { Box(Modifier.size(28.dp).clip(CircleShape).background(Color.White).border(2.dp, Color(0xFF14201F), CircleShape), Alignment.Center) { Glyph(Icons.Resize, Color(0xFF14201F), 14.dp) } }
                }
            }
        }
    }
}
