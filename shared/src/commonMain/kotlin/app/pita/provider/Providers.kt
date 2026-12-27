package app.pita.provider

import app.pita.BuildConfig
import app.pita.core.*
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.*

/** Hasil resolusi audio siap putar dari provider. */
sealed interface ResolvedStream {
    /** URI langsung sederhana tanpa header khusus (Audius, Jamendo, berkas lokal). */
    data class Uri(val uri: String) : ResolvedStream

    /** Stream HTTP langsung dengan header wajib dan opsi chunking Range (YouTube Music). */
    data class Direct(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val profileId: String = "",
        val contentLength: Long? = null,
        val mimeType: String? = null,
        val requireBoundedRange: Boolean = false,
        val rangeChunkSizeBytes: Long = 512L * 1024L,
        val useRangeChunks: Boolean = false,
        val itag: Int? = null,
        val sabrFallback: ((startMs: Long, positionMs: () -> Long) -> Flow<ByteArray>)? = null,
    ) : ResolvedStream

    /** Stream audio SABR/UMP berbasis Flow byte dari InnerTubeX. */
    data class Sabr(
        val profileId: String = "",
        val mimeType: String = "audio/mp4",
        val contentLength: Long? = null,
        val open: (startMs: Long, positionMs: () -> Long) -> Flow<ByteArray>,
    ) : ResolvedStream
}

/** Satu rak di halaman Jelajah. */
data class Shelf(val provider: String, val id: String, val title: String)

sealed interface ProviderStatus {
    data object Ready : ProviderStatus
    data class NeedsConfig(val how: String) : ProviderStatus
}

/**
 * Kontrak sumber musik. Menambah sumber baru cukup membuat satu kelas dan mendaftarkannya di [ProviderRegistry].
 * Metadata tidak pernah dianggap berarti bisa diputar: [streamUri] mengembalikan null bila audio tidak tersedia
 * secara statis (misalnya YouTube Music yang di-resolve secara dinamis lewat [resolve]).
 */
interface MusicProvider {
    val id: String
    val name: String
    val about: String
    val status: ProviderStatus
    val shelves: List<Shelf>
    val hasArtists: Boolean get() = false
    suspend fun shelf(shelfId: String, offset: Int = 0, limit: Int = PAGE): List<Track>
    suspend fun search(query: String, offset: Int = 0, limit: Int = PAGE): List<Track>
    suspend fun searchArtists(query: String): List<Artist> = emptyList()
    suspend fun artistProfile(artistId: String): ArtistProfile? = null
    fun streamUri(track: Track): String?
    suspend fun resolve(track: Track, excludedClients: Set<String> = emptySet(), preferMp4: Boolean = false): ResolvedStream =
        streamUri(track)?.let(ResolvedStream::Uri) ?: throw PitaError.NotPlayable("Audio untuk \"${track.title}\" tidak tersedia di perangkat ini.")

    companion object { const val PAGE = 24 }
}

class AudiusProvider(private val http: HttpClient, private val base: String = "https://api.audius.co/v1") : MusicProvider {
    override val id = "audius"
    override val name = "Audius"
    override val about = "Katalog terbuka dari artis yang mengunggah sendiri. Lagu penuh, tanpa akun. Bukan katalog label besar."
    override val status = ProviderStatus.Ready
    override val shelves = listOf(
        Shelf(id, "trending", "Ramai minggu ini"),
        Shelf(id, "fresh", "Baru dirilis"),
        Shelf(id, "underground", "Belum banyak yang tahu"),
        Shelf(id, "mood:Peaceful", "Tenang"),
        Shelf(id, "mood:Energizing", "Bertenaga"),
        Shelf(id, "mood:Melancholy", "Sendu"),
        Shelf(id, "genre:Lo-Fi", "Lo-fi"),
        Shelf(id, "genre:Electronic", "Elektronik"),
        Shelf(id, "genre:Hip-Hop/Rap", "Hip-hop"),
        Shelf(id, "genre:Acoustic", "Akustik"),
    )

    override suspend fun shelf(shelfId: String, offset: Int, limit: Int): List<Track> = when {
        shelfId == "trending" -> fetch("tracks/trending", offset, limit, "time" to "week")
        shelfId == "underground" -> fetch("tracks/trending/underground", offset, limit)
        shelfId == "fresh" -> fetch("tracks/search", offset, limit, "query" to "", "sort_method" to "recent")
        shelfId.startsWith("mood:") -> fetch("tracks/search", offset, limit, "query" to "", "mood" to shelfId.drop(5), "sort_method" to "popular")
        shelfId.startsWith("genre:") -> fetch("tracks/trending", offset, limit, "time" to "week", "genre" to shelfId.drop(6))
        else -> emptyList()
    }

    override suspend fun search(query: String, offset: Int, limit: Int) = fetch("tracks/search", offset, limit, "query" to query)

    override val hasArtists = true

    /** Akun terverifikasi didahulukan supaya akun resmi tidak tertutup akun penggemar bernama sama. */
    override suspend fun searchArtists(query: String): List<Artist> {
        val res = httpCall { http.get("$base/users/search") { parameter("query", query); parameter("limit", PAGE_ARTISTS); parameter("app_name", APP_NAME) } }
        return parseArtists(res.bodyAsText())
    }

    override suspend fun artistProfile(artistId: String): ArtistProfile? = coroutineScope {
        val path = "users/${artistId.encodeURLPathPart()}"
        val songs = async { fetch("$path/tracks", 0, 100, "sort" to "plays") }
        val body = httpCall { http.get("$base/$path") { parameter("app_name", APP_NAME) } }.bodyAsText()
        val o = PitaJson.parseToJsonElement(body).jsonObject["data"] as? JsonObject ?: run { songs.cancel(); return@coroutineScope null }
        val a = artist(o) ?: run { songs.cancel(); return@coroutineScope null }
        ArtistProfile(a, (o["bio"] as? JsonPrimitive)?.contentOrNull, a.subtitle, songs.await())
    }

    override fun streamUri(track: Track) = "$base/tracks/${track.id.encodeURLPathPart()}/stream?app_name=$APP_NAME"

    private suspend fun fetch(path: String, offset: Int, limit: Int, vararg q: Pair<String, String>): List<Track> {
        val res = httpCall {
            http.get("$base/$path") {
                q.forEach { (k, v) -> parameter(k, v) }
                parameter("offset", offset); parameter("limit", limit); parameter("app_name", APP_NAME)
            }
        }
        return parse(res.bodyAsText())
    }

    companion object {
        fun parse(body: String): List<Track> {
            val data = PitaJson.parseToJsonElement(body).jsonObject["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { runCatching { track(it.jsonObject) }.getOrNull() }.distinctBy { it.key }
        }

        private const val PAGE_ARTISTS = 20

        /** Akun tanpa lagu dibuang; halamannya akan kosong. */
        fun parseArtists(body: String): List<Artist> =
            (PitaJson.parseToJsonElement(body).jsonObject["data"] as? JsonArray).orEmpty().map { it.jsonObject }
                .filter { ((it["track_count"] as? JsonPrimitive)?.intOrNull ?: 0) > 0 && (it["is_deactivated"] as? JsonPrimitive)?.booleanOrNull != true }
                .sortedByDescending { (it["is_verified"] as? JsonPrimitive)?.booleanOrNull == true }
                .mapNotNull(::artist).take(12)

        private fun artist(o: JsonObject): Artist? {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val pic = o["profile_picture"] as? JsonObject
            return Artist("audius", s("id") ?: return null, s("name") ?: return null, (pic?.get("480x480") as? JsonPrimitive)?.contentOrNull,
                if (s("is_verified") == "true") "Terverifikasi" else null)
        }

        private fun track(o: JsonObject): Track? {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull
            // Lagu berbayar/terkunci, dihapus, atau tidak bisa di-stream tidak ditampilkan sebagai lagu yang bisa diputar.
            if (b("is_stream_gated") == true || b("is_streamable") == false || b("is_delete") == true || b("is_available") == false) return null
            if (((o["access"] as? JsonObject)?.get("stream") as? JsonPrimitive)?.booleanOrNull == false) return null
            val art = o["artwork"] as? JsonObject
            fun a(k: String) = (art?.get(k) as? JsonPrimitive)?.contentOrNull
            val user = o["user"] as? JsonObject
            return Track(
                provider = "audius",
                id = s("id") ?: return null,
                title = s("title") ?: return null,
                artist = (user?.get("name") as? JsonPrimitive)?.contentOrNull ?: "Artis tidak diketahui",
                artwork = a("480x480") ?: a("150x150"),
                artworkLarge = a("1000x1000") ?: a("480x480"),
                durationMs = (o["duration"] as? JsonPrimitive)?.longOrNull?.times(1000) ?: 0,
                genre = s("genre"), mood = s("mood"),
                plays = (o["play_count"] as? JsonPrimitive)?.longOrNull,
                released = (s("release_date") ?: s("created_at"))?.take(10),
                description = s("description"),
                permalink = s("permalink")?.let { "https://audius.co$it" },
                license = s("license"),
                downloadAllowed = b("is_download_gated") != true &&
                    (((o["access"] as? JsonObject)?.get("download") as? JsonPrimitive)?.booleanOrNull
                        ?: (b("is_downloadable") == true)),
                artistId = (user?.get("id") as? JsonPrimitive)?.contentOrNull,
            )
        }
    }
}

class JamendoProvider(private val http: HttpClient, private val clientId: String) : MusicProvider {
    override val id = "jamendo"
    override val name = "Jamendo"
    override val about = "Musik berlisensi Creative Commons. Hanya untuk pemakaian non-komersial."
    override val status = if (clientId.isBlank()) ProviderStatus.NeedsConfig("Isi jamendo.clientId di pita.local.properties, lalu build ulang.") else ProviderStatus.Ready
    override val shelves = if (clientId.isBlank()) emptyList() else listOf(
        Shelf(id, "popularity_week", "Jamendo minggu ini"),
        Shelf(id, "releasedate_desc", "Baru di Jamendo"),
    )

    override suspend fun shelf(shelfId: String, offset: Int, limit: Int) = fetch(offset, limit, "order" to shelfId)
    override suspend fun search(query: String, offset: Int, limit: Int) = fetch(offset, limit, "search" to query, "order" to "relevance")
    override fun streamUri(track: Track) = track.audioUri

    private suspend fun fetch(offset: Int, limit: Int, vararg q: Pair<String, String>): List<Track> {
        if (clientId.isBlank()) throw PitaError.NeedsConfig("Jamendo belum dikonfigurasi.")
        val body = httpCall {
            http.get("https://api.jamendo.com/v3.0/tracks/") {
                parameter("client_id", clientId); parameter("format", "json"); parameter("include", "musicinfo")
                parameter("audioformat", "mp32"); parameter("offset", offset); parameter("limit", limit)
                q.forEach { (k, v) -> parameter(k, v) }
            }
        }.bodyAsText()
        return parse(body)
    }

    companion object {
        fun parse(body: String): List<Track> {
            val root = PitaJson.parseToJsonElement(body).jsonObject
            val head = root["headers"]?.jsonObject
            if ((head?.get("code") as? JsonPrimitive)?.intOrNull == 5) throw PitaError.NeedsConfig("Client ID Jamendo ditolak. Periksa jamendo.clientId.")
            return root["results"]?.jsonArray.orEmpty().mapNotNull { e ->
                val o = e.jsonObject
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                Track(
                    provider = "jamendo", id = s("id") ?: return@mapNotNull null, title = s("name") ?: return@mapNotNull null,
                    artist = s("artist_name") ?: "Artis tidak diketahui", album = s("album_name"),
                    artwork = s("image"), artworkLarge = s("album_image") ?: s("image"),
                    durationMs = (s("duration")?.toLongOrNull() ?: 0) * 1000, released = s("releasedate"),
                    downloadAllowed = (o["audiodownload_allowed"] as? JsonPrimitive)?.booleanOrNull == true && s("audiodownload") != null,
                    permalink = s("shareurl"), license = s("license_ccurl"), audioUri = s("audio") ?: return@mapNotNull null,
                )
            }
        }
    }
}

/** Pemindai berkas audio di perangkat; implementasinya berbeda di Android (MediaStore) dan Windows (folder). */
interface LocalLibrary {
    /** Null bila izin/folder belum diberikan. */
    suspend fun scan(): List<Track>?
    /** Meminta izin atau folder ke pengguna. True bila sekarang ada akses. */
    suspend fun requestAccess(): Boolean
    /** Isi berkas .lrc di sebelah lagu, bila ada dan bisa dibaca. */
    suspend fun sidecarLyrics(track: Track): String? = null
    val accessLabel: String
}

class LocalProvider(private val library: LocalLibrary) : MusicProvider {
    override val id = "local"
    override val name = "Berkas di perangkat"
    override val about = "Musik milikmu sendiri: hasil beli, rip CD, atau rekaman. Tetap bisa diputar tanpa internet."
    override val status = ProviderStatus.Ready
    override val shelves = emptyList<Shelf>()
    private var cache: List<Track>? = null

    suspend fun all(refresh: Boolean = false): List<Track>? {
        if (refresh || cache == null) cache = library.scan()
        return cache
    }

    override suspend fun shelf(shelfId: String, offset: Int, limit: Int) = all().orEmpty().drop(offset).take(limit)
    override suspend fun search(query: String, offset: Int, limit: Int): List<Track> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        return all().orEmpty().filter { t ->
            val hay = "${t.title} ${t.artist} ${t.album.orEmpty()}".lowercase()
            words.all { it in hay }
        }.drop(offset).take(limit)
    }
    override fun streamUri(track: Track) = track.audioUri
}

data class SearchSection(val provider: MusicProvider, val tracks: List<Track>, val error: String? = null, val artists: List<Artist> = emptyList())

class ProviderRegistry(val providers: List<MusicProvider>) {
    fun byId(id: String) = providers.firstOrNull { it.id == id }
    fun canPlay(track: Track): Boolean = when (val p = byId(track.provider)) {
        null -> false
        is YouTubeMusicProvider -> true
        else -> p.streamUri(track) != null
    }
    fun streamUri(track: Track): String {
        val p = byId(track.provider) ?: throw PitaError.NotPlayable("Audio untuk \"${track.title}\" tidak tersedia di perangkat ini.")
        if (p is YouTubeMusicProvider) return p.placeholderUri(track.id)
        return p.streamUri(track) ?: throw PitaError.NotPlayable("Audio untuk \"${track.title}\" tidak tersedia di perangkat ini.")
    }
    suspend fun resolve(track: Track, excludedClients: Set<String> = emptySet(), preferMp4: Boolean = false): ResolvedStream =
        byId(track.provider)?.resolve(track, excludedClients, preferMp4)
            ?: throw PitaError.NotPlayable("Audio untuk \"${track.title}\" tidak tersedia di perangkat ini.")

    /** Mencari di semua provider sekaligus; satu provider gagal tidak menggagalkan yang lain. */
    suspend fun search(query: String): List<SearchSection> = coroutineScope {
        providers.filter { it.status == ProviderStatus.Ready }.map { p ->
            async {
                val artistsJob = if (p.hasArtists) async { runCatching { p.searchArtists(query) }.getOrDefault(emptyList()) } else null
                try {
                    val tracks = p.search(query)
                    SearchSection(p, tracks, artists = artistsJob?.await().orEmpty())
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SearchSection(p, emptyList(), e.friendly(), artistsJob?.await().orEmpty())
                }
            }
        }.awaitAll()
    }

    companion object {
        fun default(http: HttpClient, library: LocalLibrary) = ProviderRegistry(
            listOf(LocalProvider(library), YouTubeMusicProvider(http), AudiusProvider(http), JamendoProvider(http, BuildConfig.JAMENDO_CLIENT_ID)),
        )
    }
}
