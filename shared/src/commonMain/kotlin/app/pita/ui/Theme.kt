package app.pita.ui

import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.pita.core.Track
import app.pita.core.stableHash
import app.pita.res.*
import org.jetbrains.compose.resources.Font

/** Satu gulung pita: sisi depan, sisi belakang yang terlihat saat pita terpuntir, dan tinta yang terbaca di sisi depan. */
@Immutable
data class Spool(val name: String, val front: Color, val back: Color, val ink: Color)

val Spools = listOf(
    Spool("Ceri", Color(0xFFD42A55), Color(0xFF8E1235), Color.White),
    Spool("Kunyit", Color(0xFFF5A81B), Color(0xFFC27A04), Color(0xFF1D1503)),
    Spool("Kobalt", Color(0xFF2B55DB), Color(0xFF17338F), Color.White),
    Spool("Zamrud", Color(0xFF0B7F5B), Color(0xFF07573E), Color.White),
    Spool("Bata", Color(0xFFC44815), Color(0xFF8A2F0A), Color.White),
    Spool("Lila", Color(0xFFAE97EE), Color(0xFF7E62CC), Color(0xFF160F2B)),
)

/** Lagu yang sama selalu mendapat warna pita yang sama, di semua perangkat. */
fun spoolOf(track: Track?): Spool = if (track == null) Spools[0] else Spools[stableHash(track.key) % Spools.size]

@Immutable
data class PitaColors(val ground: Color, val surface: Color, val raised: Color, val ink: Color, val soft: Color, val line: Color, val dark: Boolean)

val Siang = PitaColors(Color(0xFFDFE7EA), Color(0xFFF1F5F6), Color(0xFFFFFFFF), Color(0xFF14201F), Color(0xFF4A5B5D), Color(0xFFC0CDD1), false)
val Malam = PitaColors(Color(0xFF10191C), Color(0xFF19262A), Color(0xFF223237), Color(0xFFEAF1F1), Color(0xFFA3B5B8), Color(0xFF33464C), true)

@Immutable
data class PitaType(val hero: TextStyle, val title: TextStyle, val heading: TextStyle, val body: TextStyle, val strong: TextStyle, val small: TextStyle, val lyric: TextStyle, val number: TextStyle)

/** Semua animasi mengambil spesifikasinya dari sini, jadi "kurangi animasi" berlaku di seluruh aplikasi sekaligus. */
@Immutable
data class Motion(val reduced: Boolean) {
    fun <T> settle(): FiniteAnimationSpec<T> = if (reduced) tween(120) else spring(dampingRatio = .82f, stiffness = 320f)
    fun <T> quick(): FiniteAnimationSpec<T> = if (reduced) tween(80) else tween(200, easing = FastOutSlowInEasing)
    fun <T> unroll(): FiniteAnimationSpec<T> = if (reduced) snap() else tween(420, easing = CubicBezierEasing(.2f, .8f, .2f, 1f))
}

val LocalColors = staticCompositionLocalOf { Siang }
val LocalType = staticCompositionLocalOf<PitaType> { error("PitaTheme belum dipasang") }
val LocalMotion = staticCompositionLocalOf { Motion(false) }

@Composable
fun PitaTheme(dark: Boolean, motion: Motion, content: @Composable () -> Unit) {
    val wide = FontFamily(Font(Res.font.anybody_wide, FontWeight.ExtraBold))
    val lyric = FontFamily(Font(Res.font.anybody_lyric, FontWeight.Bold))
    val text = FontFamily(Font(Res.font.hanken_regular, FontWeight.Normal), Font(Res.font.hanken_medium, FontWeight.Medium), Font(Res.font.hanken_bold, FontWeight.Bold))
    val trim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)
    val type = remember(wide, lyric, text) {
        PitaType(
            hero = TextStyle(fontFamily = wide, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp, lineHeight = 42.sp, letterSpacing = (-.02).em, lineHeightStyle = trim),
            title = TextStyle(fontFamily = wide, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, lineHeight = 30.sp, letterSpacing = (-.015).em, lineHeightStyle = trim),
            heading = TextStyle(fontFamily = wide, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, lineHeight = 22.sp, lineHeightStyle = trim),
            body = TextStyle(fontFamily = text, fontSize = 16.sp, lineHeight = 23.sp, lineHeightStyle = trim),
            strong = TextStyle(fontFamily = text, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 20.sp, lineHeightStyle = trim),
            small = TextStyle(fontFamily = text, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp, lineHeightStyle = trim),
            lyric = TextStyle(fontFamily = lyric, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 38.sp, letterSpacing = (-.01).em, lineHeightStyle = trim),
            number = TextStyle(fontFamily = wide, fontWeight = FontWeight.ExtraBold, fontSize = 120.sp, lineHeight = 116.sp, letterSpacing = (-.04).em, lineHeightStyle = trim),
        )
    }
    CompositionLocalProvider(LocalColors provides if (dark) Malam else Siang, LocalType provides type, LocalMotion provides motion, content = content)
}
