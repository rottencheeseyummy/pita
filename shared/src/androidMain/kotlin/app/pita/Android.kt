package app.pita

import android.Manifest
import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.provider.Settings as SysSettings
import androidx.activity.ComponentActivity
import androidx.activity.result.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.*
import app.pita.account.*
import app.pita.core.*
import app.pita.player.PlayerState
import app.pita.player.RepeatMode
import app.pita.provider.LocalLibrary
import com.google.android.gms.auth.api.identity.*
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.common.api.Scope
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import app.pita.player.Player as PitaPlayer

/** Tempat singgah Activity yang sedang aktif, untuk dialog sistem (izin, pemilih foto, persetujuan Google). */
class ActivityBridge {
    private var activity: ComponentActivity? = null
    private var perm: ActivityResultLauncher<String>? = null; private var photo: ActivityResultLauncher<PickVisualMediaRequest>? = null; private var consent: ActivityResultLauncher<IntentSenderRequest>? = null
    private var permResult: CompletableDeferred<Boolean>? = null; private var photoResult: CompletableDeferred<Uri?>? = null; private var consentResult: CompletableDeferred<ActivityResult>? = null

    fun attach(a: ComponentActivity) {
        activity = a
        perm = a.registerForActivityResult(ActivityResultContracts.RequestPermission()) { permResult?.complete(it) }
        photo = a.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { photoResult?.complete(it) }
        consent = a.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { consentResult?.complete(it) }
    }
    fun detach(a: Activity) { if (activity === a) activity = null }
    fun current(): Activity = activity ?: throw PitaError.NeedsConfig("Buka Pita dulu, lalu coba lagi.")
    suspend fun permission(p: String): Boolean { val d = CompletableDeferred<Boolean>(); permResult = d; current(); perm!!.launch(p); return d.await() }
    suspend fun pickPhoto(): Uri? { val d = CompletableDeferred<Uri?>(); photoResult = d; current(); photo!!.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)); return d.await() }
    suspend fun consent(i: PendingIntent): ActivityResult { val d = CompletableDeferred<ActivityResult>(); consentResult = d; current(); consent!!.launch(IntentSenderRequest.Builder(i.intentSender).build()); return d.await() }
}

/** Dipasang oleh Application; service pemutar dan Activity memakai graf yang sama. */
object PitaAndroid {
    lateinit var platform: AndroidPlatform; private set
    val graph: AppGraph by lazy { AppGraph(platform) }
    fun install(ctx: Context, roots: List<Int>, notifIcon: Int) { platform = AndroidPlatform(ctx.applicationContext, roots, notifIcon) }
}

class AndroidPlatform(val ctx: Context, roots: List<Int>, val notifIcon: Int) : Platform {
    override val desktop = false
    override val dataDir: String = ctx.filesDir.absolutePath
    val bridge = ActivityBridge()

    /** Android 7.1 ke bawah belum mengenal sertifikat akar ISRG yang dipakai banyak server musik, jadi ditambahkan sendiri. */
    val okHttp: OkHttpClient = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).apply {
        if (Build.VERSION.SDK_INT < 26) {
            val f = CertificateFactory.getInstance("X.509")
            val certs = HandshakeCertificates.Builder().addPlatformTrustedCertificates().apply { roots.forEach { r -> ctx.resources.openRawResource(r).use { addTrustedCertificate(f.generateCertificate(it) as X509Certificate) } } }.build()
            sslSocketFactory(certs.sslSocketFactory(), certs.trustManager)
        }
    }.build()
    override val httpEngine = OkHttp.create { preconfigured = okHttp }
    override val library = AndroidLibrary(ctx, bridge)
    override val songStorage: SongStorage = AndroidSongs(ctx, bridge, okHttp)
    override val blurSupported = Build.VERSION.SDK_INT >= 31
    override fun googleAuth(http: HttpClient): GoogleAuth = AndroidGoogleAuth(ctx, bridge)
    override fun createPlayer(graph: AppGraph): PitaPlayer = AndroidPlayer(ctx, graph)
    override fun reducedMotion() = SysSettings.Global.getFloat(ctx.contentResolver, SysSettings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    override fun uptimeMs() = SystemClock.elapsedRealtime()
    override fun openUrl(url: String) { if (url.startsWith("https://")) runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }

    override suspend fun pickImage(): String? {
        // Photo Picker sistem: pengguna memilih satu foto, tanpa izin galeri.
        val uri = bridge.pickPhoto() ?: return null
        return withContext(Dispatchers.IO) {
            val f = File(ctx.filesDir, "photos/${UUID.randomUUID()}.img"); f.parentFile!!.mkdirs()
            (ctx.contentResolver.openInputStream(uri) ?: throw PitaError.NotPlayable("Foto itu tidak bisa dibuka.")).use { i -> f.outputStream().use(i::copyTo) }; f.absolutePath
        }
    }
    private fun Bitmap.soft() = if (Build.VERSION.SDK_INT >= 26 && config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) else this

    override suspend fun share(image: ImageBitmap, name: String): String? {
        val f = withContext(Dispatchers.IO) { File(ctx.cacheDir, "share/$name.png").apply { parentFile!!.mkdirs(); outputStream().use { image.asAndroidBitmap().soft().compress(Bitmap.CompressFormat.PNG, 100, it) } } }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri(name, uri) }
        bridge.current().startActivity(Intent.createChooser(send, "Bagikan gambar")); return null
    }
    override suspend fun save(image: ImageBitmap, name: String): String {
        val bmp = image.asAndroidBitmap().soft(); val file = "$name-${System.currentTimeMillis() / 1000}.png"
        if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED && !bridge.permission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return "Izin menyimpan belum diberikan. Pakai Bagikan sebagai gantinya."
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= 29) {
                val r = ctx.contentResolver
                val u = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, file); put(MediaStore.Images.Media.MIME_TYPE, "image/png"); put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Pita"); put(MediaStore.Images.Media.IS_PENDING, 1) }) ?: error("galeri menolak")
                r.openOutputStream(u)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }; r.update(u, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } else {
                @Suppress("DEPRECATION") val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Pita/$file"); f.parentFile!!.mkdirs()
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }; MediaScannerConnection.scanFile(ctx, arrayOf(f.path), null, null)
            }
        }
        return "Tersimpan di galeri, album Pita."
    }
}

class AndroidLibrary(private val ctx: Context, private val bridge: ActivityBridge) : LocalLibrary {
    override val accessLabel = "Izinkan akses musik"
    private val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private fun granted() = ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    override suspend fun requestAccess() = granted() || bridge.permission(perm)

    override suspend fun scan(): List<Track>? = withContext(Dispatchers.IO) {
        if (!granted()) return@withContext null
        val c = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION)
        val out = ArrayList<Track>()
        ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE")?.use { q ->
            while (q.moveToNext()) {
                val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), q.getLong(4)).toString()
                out += Track("local", q.getLong(0).toString(), q.getString(1) ?: continue, q.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "Artis tidak diketahui", q.getString(3), art, art, q.getLong(5),
                    audioUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, q.getLong(0)).toString())
            }
        }
        out
    }
}

/** Login lewat Google Play services. Token diminta ulang tanpa interaksi selama izin masih berlaku, jadi tidak ada token yang disimpan. */
class AndroidGoogleAuth(private val ctx: Context, private val bridge: ActivityBridge) : GoogleAuth {
    override val unavailable: String?
        get() = when {
            BuildConfig.GOOGLE_ANDROID_ENABLED != "true" -> "Login Google belum dikonfigurasi pada build ini (panduan ada di docs/SETUP.md). Riwayat dan streak tetap berjalan di perangkat ini."
            GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(ctx) != ConnectionResult.SUCCESS -> "Perangkat ini tidak punya Google Play services, jadi login Google tidak tersedia. Riwayat dan streak tetap berjalan di perangkat ini."
            else -> null
        }
    private var token: String? = null; private var until = 0L
    private val prefs = ctx.getSharedPreferences("google", Context.MODE_PRIVATE)
    private fun request() = AuthorizationRequest.builder().setRequestedScopes(GOOGLE_SCOPES.map(::Scope)).apply { prefs.getString("email", null)?.let { setAccount(Account(it, "com.google")) } }.build()
    private suspend fun <T> com.google.android.gms.tasks.Task<T>.await(): T = suspendCancellableCoroutine { c -> addOnSuccessListener { c.resumeWith(Result.success(it)) }; addOnFailureListener { c.resumeWith(Result.failure(PitaError.NeedsConfig("Google menolak permintaan login: ${it.message?.take(100)}"))) } }
    private fun keep(r: AuthorizationResult): String { token = r.accessToken ?: throw PitaError.SignInExpired(); until = SystemClock.elapsedRealtime() + 45 * 60_000; return token!! }

    override suspend fun signIn(): String {
        prefs.edit().remove("email").apply()
        val client = Identity.getAuthorizationClient(bridge.current())
        var r = client.authorize(request()).await()
        if (r.hasResolution()) {
            val a = bridge.consent(r.pendingIntent!!)
            if (a.resultCode != Activity.RESULT_OK) throw PitaError.NeedsConfig("Login dibatalkan.")
            r = client.getAuthorizationResultFromIntent(a.data)
        }
        if (SCOPE_DRIVE !in r.grantedScopes) throw PitaError.NeedsConfig("Izin data aplikasi di Drive tidak diberikan, jadi riwayat tidak bisa disinkronkan.")
        @Suppress("DEPRECATION") r.toGoogleSignInAccount()?.email?.let { prefs.edit().putString("email", it).apply() }
        return keep(r)
    }
    override suspend fun freshToken(): String {
        token?.takeIf { SystemClock.elapsedRealtime() < until }?.let { return it }
        val r = Identity.getAuthorizationClient(ctx).authorize(request()).await()
        if (r.hasResolution()) throw PitaError.SignInExpired()
        return keep(r)
    }
    override suspend fun signOut() { token = null; until = 0; prefs.edit().clear().apply() }
}

private const val EXTRA_TRACK = "pita.track"
fun Track.toItem(uri: String): MediaItem = MediaItem.Builder().setMediaId(key).setUri(uri)
    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(uri)).build())
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).setArtworkUri(artwork?.let(Uri::parse)).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(Bundle().apply { putString(EXTRA_TRACK, PitaJson.encodeToString(Track.serializer(), this@toItem)) }).build()).build()
fun MediaItem.track(): Track? = mediaMetadata.extras?.getString(EXTRA_TRACK)?.let { runCatching { PitaJson.decodeFromString(Track.serializer(), it) }.getOrNull() }

@Serializable internal data class SavedQueue(val queue: List<Track>, val index: Int, val at: Long)

/**
 * Service pemutar. Media3 mengurus notifikasi, layar kunci, tombol headset/Bluetooth, audio focus, dan
 * jeda otomatis saat headset dicabut. Tetap berjalan ketika UI ditutup, selama musik masih memutar.
 */
@UnstableApi
class PitaPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        val p = PitaAndroid.platform; val g = PitaAndroid.graph
        val baseSource = DefaultDataSource.Factory(this, OkHttpDataSource.Factory(p.okHttp).setUserAgent("$APP_NAME/$APP_VERSION"))
        val ytFactory = YtMusicDataSource.Factory(g.ytMusic, p.okHttp)
        val source = androidx.media3.datasource.DataSource.Factory {
            val base = baseSource.createDataSource()
            val yt = ytFactory.createDataSource()
            object : androidx.media3.datasource.DataSource {
                private var active: androidx.media3.datasource.DataSource = base
                override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                    base.addTransferListener(transferListener)
                    yt.addTransferListener(transferListener)
                }
                override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                    active = if (dataSpec.uri.scheme == app.pita.provider.YouTubeMusicProvider.URI_SCHEME) yt else base
                    return active.open(dataSpec)
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)
                override fun getUri(): Uri? = active.uri
                override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
                override fun close() = active.close()
            }
        }
        val exo = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(source))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(30_000, 60_000, 1500, 3000).build()).build()
        exo.addListener(object : androidx.media3.common.Player.Listener {
            private var skips = 0
            private fun track() { scope.launch { g.ready.first { it }; g.tracker.update(exo.currentMediaItem?.track(), exo.isPlaying) } }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) skips = 0; track(); if (!isPlaying) persist(exo) }
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (reason == androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) scope.launch { g.ready.first { it }; g.tracker.restarted() }
                track(); persist(exo)
            }
            override fun onPlayerError(e: PlaybackException) {
                // Berkas rusak dilewati; koneksi mati tidak, supaya antrean tidak habis percuma.
                val network = e.errorCode in 2000..2002
                if (!network && skips < 2 && exo.hasNextMediaItem()) { skips++; exo.seekToNextMediaItem(); exo.prepare(); exo.play() }
            }
        })
        scope.launch { g.ready.first { it }; var n = 0; while (true) { delay(5000); if (exo.isPlaying) { g.tracker.tick(); if (++n % 6 == 0) persist(exo) } } }

        val open = packageManager.getLaunchIntentForPackage(packageName)!!.putExtra("player", true)
        session = MediaSession.Builder(this, exo).setSessionActivity(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setBitmapLoader(CacheBitmapLoader(DataSourceBitmapLoader.Builder(this).setDataSourceFactory(source).build()))
            .setCallback(object : MediaSession.Callback {
                // Dipanggil sistem ketika tombol putar ditekan setelah aplikasi mati atau ponsel dinyalakan ulang.
                override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val f = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    scope.launch { val q = saved(g); if (q == null) f.setException(UnsupportedOperationException()) else f.set(MediaSession.MediaItemsWithStartPosition(items(g, q.queue), q.index.coerceIn(q.queue.indices), q.at)) }
                    return f
                }
                override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, l: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(l.map { i -> i.track()?.let { t -> runCatching { t.toItem(g.playbackUri(t)) }.getOrNull() } ?: i }.toMutableList())
            }).build()
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(p.notifIcon) })
    }

    private fun persist(exo: ExoPlayer) {
        val s = SavedQueue((0 until minOf(exo.mediaItemCount, 500)).mapNotNull { exo.getMediaItemAt(it).track() }, exo.currentMediaItemIndex, exo.currentPosition)
        if (s.queue.isNotEmpty()) PitaAndroid.graph.scope.launch { PitaAndroid.graph.store.put("queue", PitaJson.encodeToString(SavedQueue.serializer(), s)) }
    }

    override fun onGetSession(c: MediaSession.ControllerInfo) = session
    override fun onTaskRemoved(rootIntent: Intent?) { if (session?.player?.playWhenReady != true || session?.player?.mediaItemCount == 0) stopSelf() }
    override fun onDestroy() {
        session?.run { persist(player as ExoPlayer); PitaAndroid.graph.let { if (it.ready.value) it.tracker.update(null, false) }; player.release(); release() }
        session = null; scope.cancel(); super.onDestroy()
    }

    companion object {
        internal suspend fun saved(g: AppGraph): SavedQueue? = g.store.get("queue")?.let { runCatching { PitaJson.decodeFromString(SavedQueue.serializer(), it) }.getOrNull() }?.takeIf { it.queue.isNotEmpty() }
        internal fun items(g: AppGraph, q: List<Track>) = q.mapNotNull { t -> runCatching { t.toItem(g.playbackUri(t)) }.getOrNull() }
    }
}

/** Sisi UI: pengendali yang tersambung ke [PitaPlaybackService]. */
class AndroidPlayer(private val ctx: Context, private val graph: AppGraph) : PitaPlayer {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state
    private var c: MediaController? = null
    private var queue: List<Track> = emptyList()
    private val ready = CompletableDeferred<MediaController>()

    init {
        val f = MediaController.Builder(ctx, SessionToken(ctx, ComponentName(ctx, PitaPlaybackService::class.java))).buildAsync()
        f.addListener({
            runCatching { f.get() }.onSuccess { m -> c = m; m.addListener(object : androidx.media3.common.Player.Listener { override fun onEvents(p: androidx.media3.common.Player, e: androidx.media3.common.Player.Events) { if (e.contains(androidx.media3.common.Player.EVENT_TIMELINE_CHANGED)) readQueue(m); publish(m) } }); readQueue(m); publish(m); ready.complete(m); restore(m) }
                .onFailure { _state.value = PlayerState(error = "Pemutar gagal dimulai. Tutup lalu buka lagi Pita.") }
        }, ContextCompat.getMainExecutor(ctx))
    }
    private fun with(f: (MediaController) -> Unit) { val m = c; if (m != null) f(m) else graph.scope.launch { f(ready.await()) } }
    private fun readQueue(m: MediaController) { queue = (0 until m.mediaItemCount).mapNotNull { m.getMediaItemAt(it).track() } }
    private fun restore(m: MediaController) { if (m.mediaItemCount == 0) graph.scope.launch { PitaPlaybackService.saved(graph)?.let { q -> if (m.mediaItemCount == 0) { m.setMediaItems(PitaPlaybackService.items(graph, q.queue), q.index.coerceIn(q.queue.indices), q.at) } } } }

    private fun publish(m: MediaController) {
        val e = m.playerError
        val msg = e?.let { if (it.errorCode == 2000) "Audio gagal dimuat. Coba putar lagi." else if (it.errorCode in 2001..2002) "Koneksi terputus saat memuat lagu." else if (it.errorCode in 3000..4999) "Format lagu ini tidak bisa diputar di perangkat ini." else "Lagu ini gagal dimuat." }
        val i = if (m.mediaItemCount == 0) -1 else m.currentMediaItemIndex
        _state.value = PlayerState(queue, i, m.playWhenReady && e == null && m.playbackState != androidx.media3.common.Player.STATE_ENDED, m.playbackState == androidx.media3.common.Player.STATE_BUFFERING && m.playWhenReady,
            m.duration.takeIf { it > 0 } ?: queue.getOrNull(i)?.durationMs ?: 0, m.shuffleModeEnabled, when (m.repeatMode) { androidx.media3.common.Player.REPEAT_MODE_ALL -> RepeatMode.All; androidx.media3.common.Player.REPEAT_MODE_ONE -> RepeatMode.One; else -> RepeatMode.Off }, msg)
    }

    override fun positionMs() = c?.currentPosition ?: 0
    override fun play(tracks: List<Track>, startIndex: Int) = with { m ->
        val ok = tracks.filter { runCatching { graph.playbackUri(it) }.isSuccess }; val at = ok.indexOf(tracks.getOrNull(startIndex)).coerceAtLeast(0)
        if (ok.isEmpty()) _state.update { it.copy(error = "Audio lagu ini tidak tersedia di perangkat ini.") } else { m.setMediaItems(PitaPlaybackService.items(graph, ok), at, 0); m.prepare(); m.play() }
    }
    override fun toggle() = with { m -> if (m.playWhenReady && m.playbackState != androidx.media3.common.Player.STATE_ENDED && m.playerError == null) m.pause() else start(m) }
    private fun start(m: MediaController) { if (m.playbackState == androidx.media3.common.Player.STATE_IDLE) m.prepare(); if (m.playbackState == androidx.media3.common.Player.STATE_ENDED) m.seekTo(0); m.play() }
    override fun pause() = with { it.pause() }
    override fun seekTo(ms: Long) = with { it.seekTo(ms) }
    override fun next() = with { it.seekToNextMediaItem(); start(it) }
    override fun previous() = with { it.seekToPrevious() }
    override fun jumpTo(index: Int) = with { it.seekTo(index, 0); start(it) }
    private fun add(t: Track, next: Boolean) = with { m -> val i = PitaPlaybackService.items(graph, listOf(t)); val empty = m.mediaItemCount == 0; if (next && !empty) m.addMediaItems(m.currentMediaItemIndex + 1, i) else m.addMediaItems(i); if (empty) start(m) }
    override fun playNext(track: Track) = add(track, true)
    override fun addToQueue(track: Track) = add(track, false)
    override fun removeAt(index: Int) = with { it.removeMediaItem(index) }
    override fun move(from: Int, to: Int) = with { it.moveMediaItem(from, to) }
    override fun setShuffle(on: Boolean) = with { it.shuffleModeEnabled = on }
    override fun setRepeat(mode: RepeatMode) = with { it.repeatMode = when (mode) { RepeatMode.Off -> androidx.media3.common.Player.REPEAT_MODE_OFF; RepeatMode.All -> androidx.media3.common.Player.REPEAT_MODE_ALL; RepeatMode.One -> androidx.media3.common.Player.REPEAT_MODE_ONE } }
    override fun retry() = with { it.prepare(); it.play() }
}
