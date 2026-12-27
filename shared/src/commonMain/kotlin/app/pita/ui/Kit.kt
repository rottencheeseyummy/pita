package app.pita.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.pita.core.Track
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.launch

@Composable
fun T(text: String, style: TextStyle = LocalType.current.body, color: Color = LocalColors.current.ink, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Unspecified) =
    BasicText(text, modifier, style.merge(color = color, textAlign = align), overflow = TextOverflow.Ellipsis, maxLines = lines)

@Composable
fun Glyph(icon: ImageVector, color: Color = LocalColors.current.ink, size: Dp = 24.dp, modifier: Modifier = Modifier) =
    Image(rememberVectorPainter(icon), null, modifier.size(size), colorFilter = ColorFilter.tint(color))

/** Respons sentuh, hover, dan fokus keyboard yang sama di seluruh aplikasi. */
class PressIndication(private val color: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color)
    override fun equals(other: Any?) = other is PressIndication && other.color == color
    override fun hashCode() = color.hashCode()

    private class Node(private val source: InteractionSource, private val color: Color) : Modifier.Node(), DrawModifierNode {
        private var pressed = 0; private var hovered = 0; private var focused = 0
        override fun onAttach() {
            coroutineScope.launch {
                source.interactions.collect {
                    when (it) {
                        is PressInteraction.Press -> pressed++
                        is PressInteraction.Release, is PressInteraction.Cancel -> pressed = (pressed - 1).coerceAtLeast(0)
                        is HoverInteraction.Enter -> hovered++
                        is HoverInteraction.Exit -> hovered = (hovered - 1).coerceAtLeast(0)
                        is FocusInteraction.Focus -> focused++
                        is FocusInteraction.Unfocus -> focused = (focused - 1).coerceAtLeast(0)
                    }
                    invalidateDraw()
                }
            }
        }
        override fun ContentDrawScope.draw() {
            drawContent()
            val a = if (pressed > 0) .16f else if (hovered > 0) .07f else 0f
            if (a > 0) drawRect(color.copy(alpha = a))
            if (focused > 0) { val w = 2.5f.dp.toPx(); drawRoundRect(color, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(8.dp.toPx()), Stroke(w)) }
        }
    }
}

fun Modifier.tap(label: String? = null, role: Role = Role.Button, tint: Color? = null, enabled: Boolean = true, onLong: (() -> Unit)? = null, onLongLabel: String? = null, onClick: () -> Unit) = composed {
    val c = tint ?: LocalColors.current.ink
    val source = remember { MutableInteractionSource() }
    combinedClickable(source, remember(c) { PressIndication(c) }, enabled = enabled, onClickLabel = label, role = role, onLongClick = onLong, onLongClickLabel = onLongLabel, onClick = onClick)
}

@Composable
fun IconBtn(icon: ImageVector, label: String, color: Color = LocalColors.current.ink, modifier: Modifier = Modifier, size: Dp = 24.dp, box: Dp = 48.dp, enabled: Boolean = true, selected: Boolean? = null, onClick: () -> Unit) =
    Box(
        modifier.size(box).clip(CircleShape).tap(tint = color, enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label; selected?.let { stateDescription = if (it) "Aktif" else "Tidak aktif" } }.alpha(if (enabled) 1f else .35f),
        Alignment.Center,
    ) { Glyph(icon, color, size) }

@Composable
fun Btn(text: String, icon: ImageVector? = null, fill: Color = LocalColors.current.ink, ink: Color = LocalColors.current.ground, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).background(fill).tap(tint = ink, enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else .45f).padding(horizontal = 18.dp, vertical = 10.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) { icon?.let { Glyph(it, ink, 20.dp) }; T(text, LocalType.current.strong, ink, lines = 2) }

@Composable
fun GhostBtn(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val c = LocalColors.current
    Row(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).border(1.5.dp, c.line, RoundedCornerShape(10.dp)).tap(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else .45f).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) { icon?.let { Glyph(it, c.ink, 20.dp) }; T(text, LocalType.current.strong, c.ink, lines = 2) }
}

/** Pilihan tunggal berderet; penandanya potongan pita. */
@Composable
fun <V> Segments(options: List<Pair<V, String>>, value: V, spool: Spool, modifier: Modifier = Modifier, ink: Color = LocalColors.current.ink, base: Color = LocalColors.current.surface, onPick: (V) -> Unit) =
    Row(modifier.clip(RoundedCornerShape(12.dp)).background(base).padding(4.dp).selectableGroup(), Arrangement.spacedBy(2.dp)) {
        options.forEach { (v, label) ->
            val on = v == value
            val a by animateFloatAsState(if (on) 1f else 0f, LocalMotion.current.quick())
            Box(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp)).drawBehind { drawRect(spool.front, size = Size(size.width * a, size.height)) }
                    .tap(role = Role.RadioButton, tint = if (on) spool.ink else ink) { onPick(v) }.semantics { selected = on }.padding(horizontal = 14.dp, vertical = 9.dp),
                Alignment.Center,
            ) { T(label, LocalType.current.small, if (on) spool.ink else ink, lines = 1) }
        }
    }

@Composable
fun Toggle(on: Boolean, label: String, note: String? = null, spool: Spool, onChange: (Boolean) -> Unit) {
    val c = LocalColors.current
    val x by animateDpAsState(if (on) 22.dp else 0.dp, LocalMotion.current.settle())
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).tap(role = Role.Switch) { onChange(!on) }.semantics { toggleableState = androidx.compose.ui.state.ToggleableState(on) }.padding(vertical = 10.dp, horizontal = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(label, LocalType.current.strong); note?.let { T(it, LocalType.current.small, c.soft) } }
        Box(Modifier.size(52.dp, 30.dp).clip(CircleShape).background(if (on) spool.front else c.line).padding(4.dp)) {
            Box(Modifier.offset(x = x).size(22.dp).clip(CircleShape).background(if (on) spool.ink else c.raised))
        }
    }
}

@Composable
fun Slide(value: Float, label: String, modifier: Modifier = Modifier, range: ClosedFloatingPointRange<Float> = 0f..1f, spool: Spool, onChange: (Float) -> Unit) {
    val c = LocalColors.current
    val cb by rememberUpdatedState(onChange)
    val v = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    val now by rememberUpdatedState(value)
    fun set(f: Float) = cb(range.start + f.coerceIn(0f, 1f) * (range.endInclusive - range.start))
    val step = (range.endInclusive - range.start) / 20
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(modifier) {
        T(label, LocalType.current.small, c.soft)
        Box(
            Modifier.fillMaxWidth().height(40.dp)
                .semantics { contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(value, range); setProgress { cb(it.coerceIn(range)); true } }
                .onKeyEvent { e -> if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionLeft || e.key == Key.DirectionRight)) { cb((now + if (e.key == Key.DirectionRight) step else -step).coerceIn(range)); true } else false }
                .focusable(interactionSource = source)
                .pointerInput(range) { detectTapGestures { set(it.x / size.width) } }
                .pointerInput(range) { detectHorizontalDragGestures { ch, _ -> ch.consume(); set(ch.position.x / size.width) } }
                .drawBehind {
                    val y = size.height / 2; val h = 8.dp.toPx(); val r = 11.dp.toPx(); val x = r + v * (size.width - 2 * r)
                    drawRoundRect(c.line, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
                    drawRoundRect(spool.front, Offset(0f, y - h / 2), Size(x, h), CornerRadius(h / 2))
                    drawCircle(c.ink, r, Offset(x, y)); drawCircle(c.raised, r * .45f, Offset(x, y))
                    if (focused) drawCircle(c.ink, r + 4.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
                },
        )
    }
}

@Composable
fun Field(value: String, hint: String, modifier: Modifier = Modifier, single: Boolean = true, style: TextStyle = LocalType.current.body, keyboard: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default, onChange: (String) -> Unit) {
    val c = LocalColors.current
    BasicTextField(
        value, onChange, modifier.semantics { contentDescription = hint }, textStyle = style.merge(color = c.ink), singleLine = single, cursorBrush = SolidColor(c.ink), keyboardOptions = keyboard, keyboardActions = actions,
        decorationBox = { inner -> Box { if (value.isEmpty()) T(hint, style, c.soft, lines = if (single) 1 else 4); inner() } },
    )
}

/** Gambar sampul dengan pengganti berpola pita bila lagu tidak punya sampul atau gambarnya gagal dimuat. */
@Composable
fun Art(track: Track, modifier: Modifier = Modifier, large: Boolean = false, corner: Dp = 10.dp) {
    val s = spoolOf(track)
    val url = if (large) track.artworkLarge ?: track.artwork else track.artwork
    Box(
        modifier.clip(RoundedCornerShape(corner)).background(s.front).drawBehind {
            drawRibbon(0f, 1f, 24, size.width * .34f, s.ink.copy(alpha = .9f), s.back, twist = { it * 6.2f + (track.key.length % 5) }) { t -> Offset(size.width * (t * 1.2f - .1f), size.height * (.5f + .22f * kotlin.math.sin(t * 6.28f))) }
        },
    ) {
        if (url != null) {
            val load = LocalArtLoad.current; val ctx = LocalPlatformContext.current
            val req = remember(url, load) { ImageRequest.Builder(ctx).data(url).apply { if (load != null) forExport() }.build() }
            if (load != null) DisposableEffect(url) { load.begin(url); onDispose { load.end(url) } }
            AsyncImage(req, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, onSuccess = { load?.end(url) }, onError = { load?.end(url) })
        }
    }
}

/** Dipakai saat mengekspor gambar: ekspor menunggu semua sampul selesai dimuat, dan memakai bitmap yang bisa disalin. */
class ArtLoad {
    private val waiting = HashSet<String>(); var started = false; private set
    fun begin(u: String) { waiting += u; started = true }
    fun end(u: String) { waiting -= u }
    val done get() = waiting.isEmpty()
}
val LocalArtLoad = staticCompositionLocalOf<ArtLoad?> { null }

@Composable
fun Notice(title: String, body: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) =
    Column(modifier.padding(24.dp).widthIn(max = 460.dp), Arrangement.spacedBy(8.dp)) {
        T(title, LocalType.current.heading); T(body, color = LocalColors.current.soft)
        action?.let { Spacer(Modifier.height(4.dp)); Btn(it, onClick = onAction) }
    }

@Composable
fun TrackRow(track: Track, modifier: Modifier = Modifier, active: Boolean = false, sub: String? = null, ink: Color = LocalColors.current.ink, soft: Color = LocalColors.current.soft, trailing: @Composable RowScope.() -> Unit = {}, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val s = spoolOf(track)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).tap("Putar", tint = ink, onLong = onLong, onLongLabel = "Detail lagu", onClick = onClick)
            .drawBehind { if (active) drawPath(swallowtail(0f, 0f, 7.dp.toPx(), size.height, 0f), s.front) }.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Art(track, Modifier.size(52.dp), corner = 7.dp)
        Column(Modifier.weight(1f)) {
            T(track.title, LocalType.current.strong, ink, lines = 1)
            T(sub ?: track.artist, LocalType.current.small, soft, lines = 1)
        }
        trailing()
    }
}
