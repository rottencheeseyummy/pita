package app.pita

import androidx.compose.ui.graphics.ImageBitmap
import app.pita.account.*
import app.pita.core.*
import app.pita.data.Marks
import app.pita.data.Store
import app.pita.lyrics.*
import app.pita.player.*
import app.pita.provider.*
import app.pita.streak.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Semua yang berbeda antara Android dan Windows. Sisanya kode bersama. */
interface Platform {
    val desktop: Boolean
    val dataDir: String
    val httpEngine: HttpClientEngine
    val library: LocalLibrary
    val songStorage: SongStorage
    /** Blur latar editor: Android 12+ dan Windows. */
    val blurSupported: Boolean
    fun googleAuth(http: HttpClient): GoogleAuth
    fun createPlayer(graph: AppGraph): Player
    fun reducedMotion(): Boolean
    fun uptimeMs(): Long
    fun openUrl(url: String)
    /** Membuka pemilih foto sistem lalu menyalin foto ke folder aplikasi. Null bila dibatalkan. */
    suspend fun pickImage(): String?
    /** Keduanya mengembalikan kalimat hasil untuk pengguna, atau null bila tidak perlu ditampilkan. */
    suspend fun share(image: ImageBitmap, name: String): String?
    suspend fun save(image: ImageBitmap, name: String): String?
}

@Serializable enum class ThemeChoice(val label: String) { System("Ikuti sistem"), Light("Siang"), Dark("Malam") }
@Serializable enum class MotionChoice(val label: String) { System("Ikuti sistem"), Full("Penuh"), Reduced("Dikurangi") }

@Serializable
data class Settings(
    val theme: ThemeChoice = ThemeChoice.System, val motion: MotionChoice = MotionChoice.System,
    val onlineLyrics: Boolean = true, val floatingIsland: Boolean = true, val keepPlayingOnClose: Boolean = true,
    /** Id desain Ikat yang dipasang di Jelajah. */
    val pinnedDesign: String? = null,
)

class AppGraph(val platform: Platform) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> println("Pita: ${e::class.simpleName}: ${e.message}") })
    val http = pitaHttp(platform.httpEngine)
    val store = Store("${platform.dataDir}/pita.db")
    val providers = ProviderRegistry.default(http, platform.library)
    val downloads = Downloads(scope, store, providers, platform.songStorage)
    fun playbackUri(track: Track) = downloads.uri(track) ?: providers.streamUri(track)
    val local = providers.byId("local") as LocalProvider
    val ytMusic = providers.byId(YouTubeMusicProvider.PROVIDER_ID) as YouTubeMusicProvider
    val lyrics = LyricsRepository(LrclibClient(http), store, platform.library) { t ->
        if (t.provider == YouTubeMusicProvider.PROVIDER_ID) ytMusic.lyrics(t.id) else null
    }

    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings

    private var deviceId = Uuid.random().toHexString().take(12)
    private val auth = platform.googleAuth(http)
    private val drive = DriveClient(http) { auth.freshToken() }
    lateinit var account: AccountManager; private set
    lateinit var tracker: ListenTracker; private set
    lateinit var player: Player; private set
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready

    private val _streak = MutableStateFlow(StreakSummary.Empty)
    val streak: StateFlow<StreakSummary> = _streak
    private val _liked = MutableStateFlow<List<Track>>(emptyList())
    val liked: StateFlow<List<Track>> = _liked

    fun now() = Clock.System.now().toEpochMilliseconds()

    init {
        // Sampul hanya disimpan di memori selama sesi: ketentuan API Audius melarang cache yang bertahan setelah sesi.
        // Klien HTTP yang sama dipakai supaya sertifikat tambahan di Android lama juga berlaku untuk gambar.
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx).components { add(KtorNetworkFetcherFactory(http)) }.diskCache(null)
                .memoryCache { MemoryCache.Builder().maxSizeBytes(if (platform.desktop) 72L shl 20 else 48L shl 20).build() }.build()
        }
        scope.launch {
            deviceId = store.get("device") ?: deviceId.also { store.put("device", it) }
            store.get("settings")?.let { s -> runCatching { _settings.value = PitaJson.decodeFromString(Settings.serializer(), s) } }
            account = AccountManager(auth, drive, SyncEngine(drive, store, deviceId), store, scope)
            tracker = ListenTracker(deviceId, ::now, platform::uptimeMs) { l -> scope.launch { store.record(account.owner, l); account.requestSync() } }
            account.restore()
            downloads.restore()
            scope.launch { downloads.refresh() }
            player = platform.createPlayer(this@AppGraph)
            _ready.value = true
            combine(store.version, account.account) { _, _ -> }.conflate().collect { refresh() }
        }
        // Pergantian hari ketika aplikasi terbuka terus.
        scope.launch { while (true) { delay(60_000); if (_ready.value) refresh() } }
    }

    private suspend fun refresh() {
        val o = account.owner; val t = now()
        _streak.value = StreakRules.compute(store.perDay(o), StreakRules.dayOf(t, StreakRules.offsetSec(t)))
        _liked.value = store.likeMarks(o).filter { it.liked }.map { it.track }
    }

    fun update(f: (Settings) -> Settings) {
        _settings.update(f)
        scope.launch { store.put("settings", PitaJson.encodeToString(Settings.serializer(), _settings.value)) }
    }

    fun toggleLike(t: Track) {
        val on = _liked.value.none { it.key == t.key }
        scope.launch { store.setLiked(account.owner, t, on, now()); account.requestSync() }
    }

    /** Menghapus judul lagu dari riwayat; menit per hari (dan streak) tetap ada. */
    fun redactHistory() = scope.launch { store.mark(account.owner, Marks(redactBefore = now())); account.requestSync(0) }
    fun eraseHistory() = scope.launch { store.mark(account.owner, Marks(eraseBefore = now())); account.requestSync(0) }
    fun redactOne(id: String) = scope.launch { store.redact(account.owner, id); account.requestSync() }
}
