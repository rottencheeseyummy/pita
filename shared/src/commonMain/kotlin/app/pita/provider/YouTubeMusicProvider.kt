package app.pita.provider

import app.pita.core.*
import app.pita.lyrics.LyricLine as PitaLyricLine
import app.pita.lyrics.LyricTiming
import app.pita.lyrics.Lyrics as PitaLyrics
import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.ExtractedStream
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeLocale
import com.metrolist.innertubex.pages.*
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * Sumber musik YouTube Music melalui library InnerTubeX (dari ekosistem MetrolistGroup/Metrolist).
 * Mendukung pencarian lagu & artis lengkap, halaman artis dengan daftar lagu teratas, rak Jelajah
 * (Untukmu, Tangga lagu, Pop Indonesia, dll.), lirik cadangan, dan resolusi stream audio Direct/SABR.
 */
@OptIn(ExperimentalSabrApi::class)
class YouTubeMusicProvider(
    private val http: HttpClient,
    locale: YouTubeLocale = YouTubeLocale(gl = "ID", hl = "id"),
) : MusicProvider {
    override val id = PROVIDER_ID
    override val name = "YouTube Music"
    override val about = "Katalog lengkap lagu dan artis lewat InnerTubeX (Metrolist). Tidak perlu akun."
    override val status = ProviderStatus.Ready
    override val hasArtists = true

    override val shelves = listOf(
        Shelf(id, "home", "Untukmu"),
        Shelf(id, "charts", "Tangga lagu"),
        Shelf(id, "query:pop indonesia terbaru", "Pop Indonesia"),
        Shelf(id, "query:indie indonesia", "Indie lokal"),
        Shelf(id, "query:global top hits", "Hits dunia"),
        Shelf(id, "query:lofi chill beats", "Lo-fi santai"),
        Shelf(id, "query:dangdut koplo hits", "Koplo & dangdut"),
        Shelf(id, "query:rock klasik", "Rock klasik"),
        Shelf(id, "query:kpop hits", "K-Pop"),
        Shelf(id, "query:hip hop rap hits", "Hip-hop"),
    )

    // Klien Ktor khusus dengan ContentNegotiation JSON yang dibutuhkan InnerTubeX.
    private val ytHttp: HttpClient = http.config {
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 25_000
        }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true })
        }
    }

    val innerTube = InnerTube(httpClient = ytHttp).also { it.locale = locale }
    private val configStore = RemotePlayerConfigStore(ytHttp, PlayerConfigRepository.disabled())
    private val cipherService = YouTubeCipherService(ytHttp, configStore)
    private val configParser = YtConfigParserImpl(ytHttp, innerTube, configStore)
    private val extractor = InnerTubeExtractor(
        configParser = configParser,
        cipherService = cipherService,
        innerTube = innerTube,
    )

    // Cache continuation pencarian agar gulir ke bawah di rak Jelajah tetap hemat permintaan.
    private val cacheLock = Mutex()
    private val shelfContinuations = HashMap<String, PageContinuation?>()
    private val streamCache = HashMap<String, CachedStream>()

    private data class CachedStream(val stream: ExtractedStream, val cachedAtMs: Long) {
        fun usable(nowMs: Long): Boolean {
            val exp = stream.expiresAt?.toEpochMilliseconds()
            return if (exp != null) nowMs + 60_000L < exp else (nowMs - cachedAtMs) < 4 * 60_000L
        }
    }

    /** Klien HTTP siap pakai untuk mengunduh chunk media Direct/SABR dari googlevideo. */
    val mediaHttp: HttpClient get() = ytHttp

    override suspend fun shelf(shelfId: String, offset: Int, limit: Int): List<Track> = try {
        when {
            shelfId == "home" -> {
                if (offset > 0) return emptyList()
                val home = runCatching { innerTube.home() }.getOrNull()
                val fromHome = home?.sections?.flatMap { it.items }?.mapNotNull { it.toTrack() }?.distinctBy { it.key }.orEmpty()
                if (fromHome.size >= 12) fromHome else search("top music indonesia", 0, limit)
            }
            shelfId == "charts" -> {
                if (offset > 0) return emptyList()
                val charts = runCatching { innerTube.charts() }.getOrNull()
                val fromCharts = charts?.sections?.flatMap { it.items }?.mapNotNull { it.toTrack() }?.distinctBy { it.key }.orEmpty()
                if (fromCharts.size >= 8) fromCharts else search("lagu viral indonesia", 0, limit)
            }
            shelfId.startsWith("query:") -> {
                val q = shelfId.removePrefix("query:")
                if (offset == 0) {
                    val page = innerTube.searchPage(q, SearchFilter.SONGS)
                    cacheLock.withLock { shelfContinuations[shelfId] = page.continuation }
                    page.items.mapNotNull { it.toTrack() }.distinctBy { it.key }
                } else {
                    val cont = cacheLock.withLock { shelfContinuations[shelfId] } ?: return emptyList()
                    val more = innerTube.moreSearchResults(cont)
                    cacheLock.withLock { shelfContinuations[shelfId] = more.continuation }
                    more.items.mapNotNull { it.toTrack() }.distinctBy { it.key }
                }
            }
            else -> emptyList()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw wrapError(e)
    }

    override suspend fun search(query: String, offset: Int, limit: Int): List<Track> = try {
        val page = innerTube.searchPage(query, SearchFilter.SONGS)
        page.items.mapNotNull { it.toTrack() }.distinctBy { it.key }.take(limit.coerceAtLeast(1))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw wrapError(e)
    }

    override suspend fun searchArtists(query: String): List<Artist> = try {
        val page = innerTube.searchPage(query, SearchFilter.ARTISTS)
        page.items.filterIsInstance<ArtistItem>().map { it.toArtist() }.distinctBy { it.key }.take(12)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun artistProfile(artistId: String): ArtistProfile? = try {
        val page = innerTube.artistPage(artistId) ?: return null
        val directSongs = page.sections.flatMap { it.items }.filterIsInstance<SongItem>()
        // Muat daftar "Lagu teratas" penuh dari playlist bawaan halaman artis agar katalognya super lengkap.
        val topMoreId = page.sections
            .firstOrNull { sec -> sec.items.any { it is SongItem } && sec.more != null }
            ?.more?.id
        val extraSongs = if (topMoreId != null) {
            runCatching {
                innerTube.playlistPage(topMoreId)?.items?.items?.filterIsInstance<SongItem>().orEmpty()
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val tracks = (extraSongs + directSongs)
            .distinctBy { it.id }
            .map { song ->
                val t = song.toTrack()
                if (t.artistId == null) t.copy(artistId = artistId) else t
            }
        ArtistProfile(
            artist = page.artist.toArtist().let { if (it.subtitle == null) it.copy(subtitle = page.subscriberCountText) else it },
            description = page.description,
            subscribers = page.subscriberCountText,
            tracks = tracks,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw wrapError(e)
    }

    /** Tidak mengembalikan URI statis karena stream YouTube berbatas waktu dan membutuhkan header / chunking / SABR. */
    override fun streamUri(track: Track): String? = null

    /** URI internal stabil untuk Media3 (Android) supaya antrean tersimpan tidak pernah kedaluwarsa. */
    fun placeholderUri(videoId: String): String = "$URI_SCHEME://$videoId"

    override suspend fun resolve(track: Track, excludedClients: Set<String>, preferMp4: Boolean): ResolvedStream =
        resolveVideo(track.id, excludedClients, preferMp4)

    suspend fun resolveVideo(
        videoId: String,
        excludedClients: Set<String> = emptySet(),
        preferMp4: Boolean = false,
        forceRefresh: Boolean = false,
    ): ResolvedStream {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        if (!forceRefresh && excludedClients.isEmpty()) {
            val hit = cacheLock.withLock { streamCache[videoId]?.takeIf { it.usable(nowMs) }?.stream }
            if (hit != null) return hit.toResolved()
        }
        val extracted = retryAudioLookup { try {
            val hints = ContentHints(
                wantVideo = false,
                sabrFirst = false,
            ).withStreamCapabilities(
                allowHls = false, // Both players consume audio bytes, not HLS playlists.
                allowSabr = true,
                allowBoundedRange = true,
                allowProgressive = true,
                allowWebmVideo = !preferMp4,
            )
            extractor.extract(
                videoId = videoId,
                hints = hints,
                excludedClients = excludedClients,
                audioQuality = AudioQuality.HIGH,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: StreamResolveException) {
            if (e.reason == StreamResolveException.Reason.NETWORK) throw PitaError.Offline()
            throw PitaError.NotPlayable(friendlyStreamReason(e))
        } catch (e: Exception) {
            throw wrapError(e)
        } ?: throw PitaError.NotPlayable("Audio untuk lagu ini tidak tersedia saat ini.") }

        cacheLock.withLock {
            if (streamCache.size > 64) streamCache.clear()
            streamCache[videoId] = CachedStream(extracted, nowMs)
        }
        return extracted.toResolved()
    }

    suspend fun invalidate(videoId: String) {
        cacheLock.withLock { streamCache.remove(videoId) }
    }

    /** Lirik cadangan langsung dari YouTube Music bila LRCLIB tidak menemukan lagu tersebut. */
    suspend fun lyrics(videoId: String): PitaLyrics? = coroutineScope {
        try {
            val syncedDeferred = async { runCatching { innerTube.syncedLyricsForVideo(videoId) }.getOrNull() }
            val plainDeferred = async { runCatching { innerTube.lyricsForVideo(videoId) }.getOrNull() }
            val synced = syncedDeferred.await()
            if (synced != null && synced.lines.isNotEmpty()) {
                return@coroutineScope PitaLyrics(
                    lines = synced.lines.map { PitaLyricLine(it.startMillis, it.text, it.endMillis.takeIf { e -> e > it.startMillis }) },
                    synced = true,
                    source = "YouTube Music",
                )
            }
            val plain = plainDeferred.await()
            if (plain != null && plain.text.isNotBlank()) {
                val lines = plain.text.lines().map { PitaLyricLine(0, it.trim()) }
                if (lines.any { it.text.isNotEmpty() }) {
                    return@coroutineScope PitaLyrics(lines = lines, synced = false, source = "YouTube Music")
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun ExtractedStream.toResolved(): ResolvedStream {
        val bootstrap = sabrBootstrap
        if (bootstrap != null && (audioUrl.isBlank() || audioUrl.startsWith("sabr://"))) {
            return ResolvedStream.Sabr(
                profileId = profileId,
                mimeType = mimeType ?: "audio/mp4",
                contentLength = contentLengthBytes,
                open = { startMs, pos ->
                    SabrAudioStream(
                        httpClient = ytHttp,
                        bootstrap = bootstrap,
                        initialPlayerTimeMs = startMs,
                        playbackPositionMs = pos,
                    ).bytes()
                },
            )
        }
        return ResolvedStream.Direct(
            url = audioUrl,
            itag = itag,
            headers = headers,
            profileId = profileId,
            contentLength = contentLengthBytes,
            mimeType = mimeType,
            requireBoundedRange = requireBoundedRange,
            rangeChunkSizeBytes = rangeChunkSizeBytes.takeIf { it > 0 } ?: DEFAULT_CHUNK_BYTES,
            useRangeChunks = useRangeChunks,
            sabrFallback = bootstrap?.let { b ->
                { startMs, pos ->
                    SabrAudioStream(
                        httpClient = ytHttp,
                        bootstrap = b,
                        initialPlayerTimeMs = startMs,
                        playbackPositionMs = pos,
                    ).bytes()
                }
            },
        )
    }

    private fun YTItem.toTrack(): Track? = when (this) {
        is SongItem -> toTrack()
        else -> null
    }

    private fun SongItem.toTrack(): Track = Track(
        provider = PROVIDER_ID,
        id = id,
        title = title,
        artist = artists.joinToString(", ") { it.name }.ifBlank { "Artis tidak diketahui" },
        artistId = artists.firstOrNull { !it.id.isNullOrBlank() }?.id,
        album = album?.name,
        artwork = upscaleThumb(thumbnail, 544),
        artworkLarge = upscaleThumb(thumbnail, 1080),
        durationMs = (durationSeconds ?: 0) * 1000L,
        permalink = "https://music.youtube.com/watch?v=$id",
    )

    private fun ArtistItem.toArtist(): Artist = Artist(
        provider = PROVIDER_ID,
        id = id,
        name = title,
        artwork = upscaleThumb(thumbnail, 544),
        subtitle = subtitle,
    )

    private fun friendlyStreamReason(e: StreamResolveException): String = when (e.reason) {
        StreamResolveException.Reason.AGE_RESTRICTED -> "Lagu ini dibatasi usia di YouTube Music."
        StreamResolveException.Reason.NETWORK -> "Koneksi terputus saat mengambil audio dari YouTube Music."
        StreamResolveException.Reason.UNAVAILABLE -> "Lagu ini tidak tersedia di wilayahmu."
        StreamResolveException.Reason.EXPLICIT_UNSUPPORTED -> "Lagu ini membutuhkan akun untuk diputar."
        else -> "Audio dari YouTube Music belum bisa dimuat (${e.reason.name.lowercase()})."
    }

    private fun wrapError(e: Exception): PitaError = when (e) {
        is PitaError -> e
        is kotlinx.io.IOException -> PitaError.Offline()
        else -> {
            val msg = e.message.orEmpty()
            if (msg.contains("429")) PitaError.RateLimited(30)
            else if (msg.contains("Unable to resolve host", true) || msg.contains("Failed to connect", true) || msg.contains("timeout", true)) PitaError.Offline()
            else PitaError.NotPlayable(msg.take(120).ifBlank { "Gagal terhubung ke YouTube Music." })
        }
    }

    companion object {
        const val PROVIDER_ID = "ytmusic"
        const val URI_SCHEME = "pita-ytmusic"
        const val DEFAULT_CHUNK_BYTES = 512L * 1024L

        private val THUMB_SIZE_RE = Regex("""=w\d+-h\d+""")

        /** Memperbesar resolusi sampul googleusercontent supaya tajam di pemutar penuh dan desktop. */
        fun upscaleThumb(url: String?, size: Int): String? {
            if (url.isNullOrBlank()) return null
            if (!url.contains("googleusercontent.com")) return url
            return if (THUMB_SIZE_RE.containsMatchIn(url)) {
                url.replace(THUMB_SIZE_RE, "=w$size-h$size")
            } else {
                url
            }
        }
    }
}


internal suspend fun <T> retryAudioLookup(block: suspend () -> T): T {
    try {
        return block()
    } catch (_: PitaError.Offline) {
        kotlinx.coroutines.delay(500)
        return block()
    }
}
