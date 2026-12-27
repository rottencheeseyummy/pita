package app.pita.lyrics

import app.pita.core.*
import app.pita.data.Store
import app.pita.provider.LocalLibrary
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.math.abs
import kotlin.time.Clock

sealed interface LyricsState {
    data object Loading : LyricsState
    data class Ready(val lyrics: Lyrics) : LyricsState
    /** Tidak ada lirik: jujur ditampilkan, disertai jalan untuk menambah sendiri. */
    data object Missing : LyricsState
    data class Failed(val message: String) : LyricsState
    data object Disabled : LyricsState
}

/** Klien LRCLIB: satu permintaan pada satu waktu, jeda kecil, dan menghormati Retry-After. */
class LrclibClient(private val http: HttpClient, private val base: String = "https://lrclib.net/api") {
    private val gate = Mutex()
    private var blockedUntil = 0L

    suspend fun find(track: Track): Lyrics? = gate.withLock {
        val now = Clock.System.now().toEpochMilliseconds()
        if (now < blockedUntil) throw PitaError.RateLimited((blockedUntil - now) / 1000 + 1)
        try {
            exact(track) ?: run { delay(250); search(track) }
        } catch (e: PitaError.RateLimited) {
            blockedUntil = now + e.retryAfterSec * 1300
            throw e
        }
    }

    private suspend fun exact(t: Track): Lyrics? {
        val res = httpCall {
            http.get("$base/get") {
                parameter("track_name", cleanTitle(t.title)); parameter("artist_name", t.artist)
                t.album?.let { parameter("album_name", it) }
                if (t.durationMs > 0) parameter("duration", t.durationMs / 1000)
            }
        }
        return if (res.status.value != 200) null else record(PitaJson.parseToJsonElement(res.bodyAsText()).jsonObject)
    }

    private suspend fun search(t: Track): Lyrics? {
        val res = httpCall { http.get("$base/search") { parameter("track_name", cleanTitle(t.title)); parameter("artist_name", t.artist) } }
        if (res.status.value != 200) return null
        val rows = (PitaJson.parseToJsonElement(res.bodyAsText()) as? JsonArray).orEmpty().map { it.jsonObject }
        return pick(rows, t)?.let(::record)
    }

    companion object {
        /** Membuang embel-embel yang mengganggu pencocokan: "(Official Video)", "[Lyrics]", nomor urut. */
        fun cleanTitle(s: String) = s
            .replace(Regex("""(?i)[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|remaster|prod\.?)[^)\]]*[)\]]"""), "")
            .replace(Regex("""^\d{1,2}[.\-)]\s+"""), "").trim().ifEmpty { s }

        /** Hanya menerima durasi yang berdekatan; versi lain dari lagu yang sama akan meleset waktunya. */
        fun pick(rows: List<JsonObject>, t: Track): JsonObject? {
            fun d(o: JsonObject) = (o["duration"] as? JsonPrimitive)?.doubleOrNull ?: -1.0
            fun has(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
            return rows.filter { t.durationMs <= 0 || abs(d(it) - t.durationMs / 1000.0) <= 3 }
                .maxByOrNull { o -> (if ((o["hasWordSync"] as? JsonPrimitive)?.booleanOrNull == true) 4 else 0) + (if (has(o, "syncedLyrics")) 2 else 0) + (if (has(o, "plainLyrics")) 1 else 0) }
        }

        fun record(o: JsonObject): Lyrics? {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            if ((o["instrumental"] as? JsonPrimitive)?.booleanOrNull == true) return Lyrics(emptyList(), synced = false, instrumental = true, source = "LRCLIB")
            if ((o["hasWordSync"] as? JsonPrimitive)?.booleanOrNull == true) s("lyricsfile")?.let { LyricsfileParser.parse(it, "LRCLIB") }?.let { return it }
            return (s("syncedLyrics") ?: s("plainLyrics"))?.let { LrcParser.parse(it, "LRCLIB") }
        }
    }
}

class LyricsRepository(
    private val client: LrclibClient,
    private val store: Store,
    private val library: LocalLibrary,
    private val fallback: (suspend (Track) -> Lyrics?)? = null,
) {
    /** Urutan: lirik buatan pengguna, .lrc di sebelah berkas, cache, lalu LRCLIB (+ cadangan provider bila diizinkan). */
    suspend fun load(track: Track, onlineAllowed: Boolean): LyricsState {
        store.lyrics(track.key)?.let { (body, _) -> return LyricsState.Ready(PitaJson.decodeFromString(Lyrics.serializer(), body)) }
        library.sidecarLyrics(track)?.let { LrcParser.parse(it, "Berkas .lrc") }?.let { return LyricsState.Ready(it) }
        if (!onlineAllowed) return LyricsState.Disabled
        return try {
            val found = runCatching { client.find(track) }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                fallback?.invoke(track) ?: throw e
            } ?: fallback?.invoke(track) ?: return LyricsState.Missing
            store.putLyrics(track.key, PitaJson.encodeToString(Lyrics.serializer(), found), user = false)
            LyricsState.Ready(found)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { LyricsState.Failed(e.friendly()) }
    }

    suspend fun saveUser(track: Track, lyrics: Lyrics) =
        store.putLyrics(track.key, PitaJson.encodeToString(Lyrics.serializer(), lyrics.copy(source = "Dibuat olehmu")), user = true)

    suspend fun reset(track: Track) = store.deleteLyrics(track.key)
}
