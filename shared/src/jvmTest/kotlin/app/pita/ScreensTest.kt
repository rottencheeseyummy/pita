package app.pita

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import app.pita.core.*
import app.pita.data.Listen
import app.pita.design.*
import app.pita.lyrics.*
import app.pita.streak.StreakRules
import app.pita.ui.*
import kotlinx.coroutines.*
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test

private data class Quad(val n: String, val w: Int, val h: Int, val c: @androidx.compose.runtime.Composable () -> Unit)

/** Merender layar asli dengan katalog asli ke build/screens. Hanya jalan dengan -Dpita.screens=1. */
class ScreensTest {
    @Test fun render() {
        if (System.getProperty("pita.screens") == null) return
        val data = File("build/screens-data").apply { deleteRecursively(); mkdirs() }; System.setProperty("pita.data", data.absolutePath)
        val out = File("build/screens").apply { mkdirs() }
        runBlocking(Dispatchers.Main) {
            val g = AppGraph(DesktopPlatform()); while (!g.ready.value) delay(20)
            val today = StreakRules.dayOf(g.now(), StreakRules.offsetSec(g.now()))
            val songs = g.providers.byId("audius")!!.shelf("trending")
            (0..16L).filter { it != 7L && it != 12L }.forEach { d -> g.store.record("", Listen("s$d", "x", g.now() - d * 86_400_000, today - d, 25_200, if (d == 0L) 7 * 60_000 else 14 * 60_000, songs[(d % songs.size).toInt()])) }
            songs.take(4).forEach { g.toggleLike(it) }
            val m = PitaModel(g)
            suspend fun shot(name: String, w: Int, h: Int, k: Float, wait: Long = 1500) {
                val sc = ImageComposeScene(w, h, Density(k), coroutineContext) { PitaApp(m) }
                try { val t0 = System.nanoTime(); while (System.nanoTime() - t0 < wait * 1_000_000) { sc.render(System.nanoTime()); delay(30) }
                    File(out, "$name.png").writeBytes(sc.render(System.nanoTime()).encodeToData(EncodedImageFormat.PNG)!!.bytes) } finally { sc.close() }
            }
            val only = System.getProperty("pita.screens"); fun on(n: String) = only == "1" || n in only
            if (on("explore")) { shot("explore-phone", 1080, 2220, 2.75f, 5000); shot("explore-wide", 1180, 780, 1f, 3000) }
            val words = Lyrics(listOf(LyricLine(0, "Benang merah di jemari", 4000, listOf(LyricWord(0, "Benang "), LyricWord(700, "merah "), LyricWord(1500, "di "), LyricWord(1900, "jemari"))), LyricLine(4000, "Kita ikat pelan sebelum pagi datang membawa hujan", 9000, listOf(LyricWord(4000, "Kita "), LyricWord(4400, "ikat "), LyricWord(5000, "pelan "), LyricWord(5600, "sebelum "), LyricWord(6400, "pagi "), LyricWord(6900, "datang "), LyricWord(7400, "membawa "), LyricWord(8200, "hujan"))), LyricLine(9000, "Satu simpul untuk pulang", 12000), LyricLine(12000, "Satu lagi untuk tinggal", 15000), LyricLine(15000, "Biar panjang jalannya", 18000)), true)
            g.lyrics.saveUser(songs[1], words)
            m.play(songs, 1); m.player.pause(); delay(300)
            if (on("light")) { g.update { it.copy(theme = ThemeChoice.Light) }; shot("light-phone", 1080, 2220, 2.75f, 4000); m.place = Place.Streak; shot("light-streak", 1080, 2220, 2.75f); g.update { it.copy(theme = ThemeChoice.Dark) } }
            if (on("card")) {
                val s = g.streak.value; val b = BundleDesign.fresh("d2").let { d -> d.copy(name = "Pulang", photo = File("src/commonMain/composeResources/drawable/icon.png").absolutePath, slots = d.slots.mapIndexed { i, x -> x.copy(track = songs[i]) }) }
                // Jalur ekspor yang sama dengan tombol Bagikan.
                for ((n, w, h, c) in listOf<Quad>(Quad("card-streak", 1080, 1350) { StreakCard(s, Spools[3], songs[0]) }, Quad("card-ikat", 1080, 1350) { BundleContent(b, hidePlaceholders = true) })) {
                    var sh: Shot? = null
                    val sc = ImageComposeScene(400, 300, Density(1f), coroutineContext) { PitaSkin(g) { sh = rememberShot(w, h); sh!!.Render(content = c) } }
                    val tick = launch { while (true) { sc.render(System.nanoTime()); delay(16) } }
                    delay(200); val img = sh!!.take(); tick.cancel(); sc.close()
                    javax.imageio.ImageIO.write(img.toAwtImage(), "png", File(out, "$n.png")); check(img.width == w && img.height == h)
                }
            }
            if (on("streak")) { m.place = Place.Streak; shot("streak-phone", 1080, 2220, 2.75f); shot("streak-wide", 1180, 780, 1f) }
            if (on("library")) { m.place = Place.Library; shot("library-phone", 1080, 2220, 2.75f) }
            if (on("search")) { m.place = Place.Search; m.search("skrillex", true); delay(2500); shot("search-phone", 1080, 2220, 2.75f, 2500) }
            if (on("settings")) { m.sheet = Sheet.Settings; shot("settings-phone", 1080, 2220, 2.75f); m.sheet = null }
            if (on("player")) {
                m.playerOpen = true; m.playerTab = PlayerTab.Song; shot("player-phone", 1080, 2220, 2.75f, 2500)
                m.player.toggle(); delay(1500); m.player.seekTo(5200); m.playerTab = PlayerTab.Lyrics
                shot("lyrics-phone", 1080, 2220, 2.75f, 1500); m.player.seekTo(4800); shot("player-wide", 1180, 780, 1f, 1500)
                m.playerTab = PlayerTab.Queue; shot("queue-phone", 1080, 2220, 2.75f); m.player.pause(); m.playerOpen = false; m.playerTab = PlayerTab.Song
            }
            if (on("lirik-lama")) {
                // Lirik harus terus berjalan jauh melewati 15 detik, selama audionya memang berjalan.
                System.setProperty("pita.volume", "0")
                val t = songs[1]; g.lyrics.saveUser(t, Lyrics((0L..40L).map { LyricLine(it * 3000, "Baris ke ${it + 1}") }, true)); m.loadLyrics(t, true)
                m.place = Place.Library; m.playerOpen = true; m.playerTab = PlayerTab.Lyrics; m.play(songs, 1)
                val from = System.currentTimeMillis(); while (m.player.positionMs() < 1000) { check(System.currentTimeMillis() - from < 20_000) { "audio tidak mulai" }; delay(100) }
                var last = m.player.positionMs()
                repeat(7) { n -> shot("lirik-${n + 1}", 1080, 2220, 2.75f, 6000); val now = m.player.positionMs(); println("LIRIK posisi $now, baris ${now / 3000 + 1}, putar ${m.player.state.value.playing}, tunggu ${m.player.state.value.buffering}"); check(now - last > 4500) { "posisi macet di $now" }; last = now }
                check(last > 40_000); m.player.pause(); m.playerOpen = false; m.playerTab = PlayerTab.Song
            }
            if (on("bundle")) {
                m.place = Place.Bundle; m.editing = BundleDesign.fresh("d1").let { d -> d.copy(name = "Empat lagu jam dua pagi", slots = d.slots.mapIndexed { i, s -> s.copy(track = songs[i + 2]) }) }
                shot("bundle-phone", 1080, 2220, 2.75f, 2500); shot("bundle-wide", 1180, 780, 1f, 1500)
                m.saveDesign(m.editing!!, true); m.closeEditor(); m.place = Place.Explore; delay(400); shot("pinned-phone", 1080, 2220, 2.75f, 2500)
            }
            g.platform.let { (it as DesktopPlatform).player.shutdown() }
        }
    }
}
