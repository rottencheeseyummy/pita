package app.pita

import app.pita.core.pitaHttp
import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.test.Test
import kotlin.test.assertTrue

class YtMusicLiveTest {
    @Test
    fun endToEndSearchArtistAndProxyStream() = runBlocking {
        if (System.getProperty("pita.live") != "1") return@runBlocking
        val http = pitaHttp(OkHttp.create())
        val yt = YouTubeMusicProvider(http)
        val proxy = DesktopAudioProxy(yt)
        val client = OkHttpClient()
        try {
            val songs = yt.search("Tulus Hati-Hati di Jalan")
            println("Search songs: ${songs.size}, first=${songs.firstOrNull()?.let { "${it.title} - ${it.artist} (${it.id}, artistId=${it.artistId}, dur=${it.durationMs}ms)" }}")
            assertTrue(songs.isNotEmpty(), "Search songs should not be empty")

            val artists = yt.searchArtists("Lana Del Rey")
            println("Search artists: ${artists.size}, first=${artists.firstOrNull()?.let { "${it.name} (${it.id}) ${it.subtitle}" }}")
            assertTrue(artists.isNotEmpty(), "Search artists should not be empty")

            val profile = yt.artistProfile(artists.first().id)
            println("Artist profile: ${profile?.artist?.name}, subs=${profile?.subscribers}, tracks=${profile?.tracks?.size}")
            assertTrue((profile?.tracks?.size ?: 0) >= 5, "Artist profile should have tracks")

            val first = requireNotNull(profile).tracks.first { it.artist.contains("Lana Del Rey", ignoreCase = true) }
            val home = yt.shelf("home")
            println("Home shelf tracks: ${home.size}")
            assertTrue(home.isNotEmpty(), "Home shelf should not be empty")

            val charts = yt.shelf("charts")
            println("Charts shelf tracks: ${charts.size}")
            assertTrue(charts.isNotEmpty(), "Charts shelf should not be empty")

            val resolved = yt.resolveVideo(first.id, preferMp4 = true)
            println("Resolved stream type: ${resolved::class.simpleName}")
            val localUrl = proxy.register(first.id, resolved)

            // Test fetching via local loopback proxy (HEAD + start + past 1MB + EOF)
            val total = if (resolved is ResolvedStream.Direct) resolved.contentLength else null
            client.newCall(Request.Builder().url(localUrl).header("Range", "bytes=0-1500000").build()).execute().use { r ->
                val bytes = r.body.bytes()
                println("Proxy 0..1.5MB: HTTP ${r.code} type=${r.header("Content-Type")} got=${bytes.size} cr=${r.header("Content-Range")}")
                assertTrue(r.isSuccessful, "Proxy start read failed: HTTP ${r.code}")
                assertTrue(bytes.size > 1_100_000, "Expected >1.1MB read past YouTube cutoff, got ${bytes.size}")
            }
            if (total != null && total > 65536) {
                val tailStart = total - 65536
                client.newCall(Request.Builder().url(localUrl).header("Range", "bytes=$tailStart-${total - 1}").build()).execute().use { r ->
                    val bytes = r.body.bytes()
                    println("Proxy EOF tail: HTTP ${r.code} got=${bytes.size}")
                    assertTrue(r.isSuccessful && bytes.isNotEmpty(), "Proxy EOF read failed: HTTP ${r.code}")
                }
            }

            val lyr = yt.lyrics(first.id)
            println("Lyrics fallback: found=${lyr != null} synced=${lyr?.synced} lines=${lyr?.lines?.size}")

            // Uji pemutaran nyata di WinRT MediaPlayer (pita_engine.dll) bila DLL tersedia.
            val eng = Engine.instance
            if (eng != null) {
                eng.pita_set_volume(0.0)
                val loadRc = eng.pita_load(com.sun.jna.WString(localUrl), com.sun.jna.WString(first.title), com.sun.jna.WString(first.artist), com.sun.jna.WString(""), 0L, 1)
                println("pita_load rc=$loadRc")
                var opened = false
                var failedCode: Long? = null
                repeat(40) {
                    val ev = eng.pita_poll_event()
                    if (ev != 0L) {
                        val kind = (ev ushr 40).toInt()
                        println("pita_event kind=$kind data=${ev and 0xFFFFFFFFFFL}")
                        if (kind == 3) opened = true
                        if (kind == 2) failedCode = ev and 0xFFFFFFFFFFL
                    }
                    if (opened || failedCode != null) return@repeat
                    kotlinx.coroutines.delay(200)
                }
                val dur = eng.pita_duration()
                val st = eng.pita_state()
                eng.pita_stop()
                println("WinRT result: opened=$opened failed=$failedCode state=$st durationMs=$dur")
            } else {
                println("pita_engine.dll not found in test path, skipping WinRT check")
            }
        } finally {
            proxy.stop()
            http.close()
        }
    }
}
