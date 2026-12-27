package app.pita

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import app.pita.account.*
import app.pita.core.*
import app.pita.player.*
import app.pita.provider.LocalLibrary
import app.pita.ui.*
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.WString
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.imageio.ImageIO


/** Jembatan ke pita_engine.dll (lihat folder native/). */
@Suppress("FunctionName")
interface Engine : Library {
    fun pita_init(): Int
    fun pita_load(url: WString, title: WString, artist: WString, art: WString, startMs: Long, play: Int): Int
    fun pita_play(): Int
    fun pita_pause(): Int
    fun pita_stop(): Int
    fun pita_seek(ms: Long): Int
    fun pita_position(): Long
    fun pita_duration(): Long
    fun pita_state(): Int
    fun pita_sync_smtc(canNext: Int, canPrev: Int): Int
    fun pita_poll_event(): Long
    fun pita_reduced_motion(): Int
    fun pita_set_volume(v: Double): Int

    companion object {
        /** Null bila DLL tidak ada; aplikasi tetap terbuka dan menjelaskan masalahnya. */
        val instance: Engine? by lazy {
            val dirs = listOfNotNull(System.getProperty("compose.application.resources.dir"), "native/target/release", "../native/target/release")
            dirs.map { File(it, "pita_engine.dll") }.firstOrNull { it.exists() }?.let { f -> runCatching { Native.load(f.absolutePath, Engine::class.java).takeIf { it.pita_init() == 0 }?.also { e -> System.getProperty("pita.volume")?.toDoubleOrNull()?.let(e::pita_set_volume) } }.getOrNull() }
        }
    }
}

class DesktopPlayer(private val graph: AppGraph, private val engine: Engine?) : Player {
    private val q = QueueModel()
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state
    private var wantPlay = false; private var error: String? = null; private var loaded = false; private var skips = 0
    private var pendingSeek: Pair<Long, Long>? = null
    private var loadJob: Job? = null
    private val proxy = DesktopAudioProxy(graph.ytMusic)

    init {
        graph.scope.launch {
            restore()
            var n = 0
            while (true) {
                // Saat diam cukup dicek jarang; tombol media tetap terasa langsung.
                delay(if (wantPlay) 100 else 220)
                pump(); if (++n % 10 == 0) { if (loaded) engine?.pita_sync_smtc(flag(q.peekNext(false) != null), flag(q.index >= 0)); graph.tracker.tick() }
                if (n % 50 == 0 && wantPlay) persist()
            }
        }
    }

    private fun flag(b: Boolean) = if (b) 1 else 0

    private fun pump() {
        val e = engine ?: return
        while (true) {
            val ev = e.pita_poll_event(); if (ev == 0L) break
            when ((ev ushr 40).toInt()) {
                1 -> advance()
                2 -> failed((ev and 0xFFFFFFFFFFL).toInt())
                3 -> { skips = 0; error = null }
                10 -> resume(); 11 -> pause(); 12 -> next(); 13 -> previous(); 14 -> pause(); 15 -> seekTo(ev and 0xFFFFFFFFFFL)
            }
        }
        publish()
    }

    private fun publish() {
        val s = engine?.pita_state() ?: 0
        val t = q.current
        val dur = (engine?.pita_duration() ?: 0).takeIf { loaded && it > 0 } ?: t?.durationMs ?: 0
        _state.value = PlayerState(q.items, q.index, wantPlay, wantPlay && (s == 1 || s == 2 || (!loaded && error == null)), dur, q.shuffle, q.repeat, error)
        graph.tracker.update(t, s == 3 && loaded)
    }

    private fun load(play: Boolean, at: Long = 0) {
        val t = q.current ?: return
        loadJob?.cancel()
        error = null; loaded = false; wantPlay = play; pendingSeek = null
        val e = engine
        if (e == null) { error = "Mesin audio Windows tidak ditemukan. Pasang ulang Pita."; wantPlay = false; publish(); return }
        if (t.provider == app.pita.provider.YouTubeMusicProvider.PROVIDER_ID && graph.downloads.uri(t) == null) {
            publish(); persist()
            loadJob = graph.scope.launch {
                try {
                    val resolved = withContext(Dispatchers.IO) { graph.ytMusic.resolveVideo(t.id, preferMp4 = true) }
                    val localUrl = proxy.register(t.id, resolved)
                    if (q.current?.key != t.key) return@launch
                    val r = e.pita_load(WString(localUrl), WString(t.title), WString(t.artist), WString(t.artwork.orEmpty()), at, flag(wantPlay))
                    if (r != 0) failed(r) else loaded = true
                } catch (x: CancellationException) {
                    throw x
                } catch (x: PitaError) {
                    error = x.message; wantPlay = false
                } catch (x: Exception) {
                    error = x.friendly(); wantPlay = false
                }
                publish()
            }
            return
        }
        try {
            val r = e.pita_load(WString(graph.playbackUri(t)), WString(t.title), WString(t.artist), WString(t.artwork.orEmpty()), at, flag(play))
            if (r != 0) failed(r) else loaded = true
        } catch (x: PitaError) { error = x.message; wantPlay = false }
        publish(); persist()
    }

    private fun advance() {
        if (q.repeat == app.pita.player.RepeatMode.One) graph.tracker.restarted()
        val n = q.peekNext(true)
        if (n == null) { wantPlay = false; engine?.pita_pause(); engine?.pita_seek(0) } else { q.jump(n); load(true) }
    }

    private fun failed(code: Int) {
        loaded = false
        error = when (code) { 2 -> "Koneksi terputus saat memuat lagu."; 3, 4 -> "Format lagu ini tidak bisa diputar di Windows."; else -> "Lagu ini gagal dimuat." }
        // Lewati lagu yang rusak, tetapi jangan menghabiskan antrean ketika internet mati.
        if (wantPlay && code != 2 && skips < 2) q.peekNext(false)?.let { skips++; q.jump(it); load(true); return }
        wantPlay = false; publish()
    }

    override fun positionMs(): Long {
        val p = if (loaded) engine?.pita_position() ?: 0 else 0
        // Setelah seek, WinRT sempat melaporkan posisi lama; pakai target sampai menyusul.
        pendingSeek?.let { (target, until) -> if (System.currentTimeMillis() < until && kotlin.math.abs(p - target) > 1500) return target; pendingSeek = null }
        return p
    }

    override fun play(tracks: List<Track>, startIndex: Int) { q.set(tracks, startIndex); skips = 0; load(true) }
    private fun resume() { if (q.current == null) return; if (!loaded) load(true, positionMs().takeIf { it > 0 } ?: resumeAt) else { wantPlay = true; engine?.pita_play() }; resumeAt = 0; publish() }
    override fun toggle() { if (wantPlay) pause() else resume() }
    override fun pause() { wantPlay = false; engine?.pita_pause(); publish(); persist() }
    override fun seekTo(ms: Long) {
        if (!loaded) { resumeAt = ms; return }
        val v = ms.coerceIn(0, _state.value.durationMs.coerceAtLeast(0)); pendingSeek = v to System.currentTimeMillis() + 1500; engine?.pita_seek(v)
    }
    override fun next() { q.peekNext(false)?.let { q.jump(it); load(true) } }
    override fun previous() { if (positionMs() > 4000) seekTo(0) else { val p = q.peekPrevious(); if (p != null) { q.jump(p); load(true) } else seekTo(0) } }
    override fun jumpTo(index: Int) { q.jump(index); load(true) }
    override fun playNext(track: Track) { val empty = q.items.isEmpty(); q.add(track, true); if (empty) load(true) else publish(); persist() }
    override fun addToQueue(track: Track) { val empty = q.items.isEmpty(); q.add(track, false); if (empty) load(true) else publish(); persist() }
    override fun removeAt(index: Int) {
        if (q.remove(index)) { if (q.current == null) { engine?.pita_stop(); loaded = false; wantPlay = false; publish() } else load(wantPlay) } else publish()
        persist()
    }
    override fun move(from: Int, to: Int) { q.move(from, to); publish(); persist() }
    override fun setShuffle(on: Boolean) { q.setShuffle(on); publish() }
    override fun setRepeat(mode: app.pita.player.RepeatMode) { q.repeat = mode; publish() }
    override fun retry() { skips = 0; load(true) }

    private var resumeAt = 0L
    @Serializable private data class Saved(val queue: List<Track>, val index: Int, val at: Long)
    private fun persist() { val s = Saved(q.items.take(500), q.index, positionMs()); graph.scope.launch { graph.store.put("queue", PitaJson.encodeToString(Saved.serializer(), s)) } }
    private suspend fun restore() {
        val s = graph.store.get("queue")?.let { runCatching { PitaJson.decodeFromString(Saved.serializer(), it) }.getOrNull() } ?: return
        if (s.queue.isNotEmpty() && q.items.isEmpty()) { q.set(s.queue, s.index); resumeAt = s.at; publish() }
    }
    fun shutdown() { loadJob?.cancel(); proxy.stop(); graph.tracker.update(null, false); engine?.pita_stop() }
}

/** Folder musik di Windows, dipilih pengguna. */
class DesktopLibrary(private val dir: File) : LocalLibrary {
    private val pref = File(dir, "music-folder.txt")
    private val art = File(dir, "art")
    override val accessLabel = "Pilih folder musik"
    private fun root(): File? = pref.takeIf { it.exists() }?.readText()?.let(::File)?.takeIf { it.isDirectory }

    override suspend fun scan(): List<Track>? = withContext(Dispatchers.IO) {
        val r = root() ?: return@withContext null
        r.walkTopDown().onFail { _, _ -> }.filter { it.isFile && it.extension.lowercase() in EXT }.take(5000).map { f ->
            val tag = runCatching { AudioTags.read(f) }.getOrNull() ?: AudioTags.Tags()
            val parts = f.nameWithoutExtension.split(" - ", limit = 2)
            val cover = tag.cover?.let { b -> art.mkdirs(); File(art, "${stableHash(f.path)}.img").also { if (!it.exists() || it.length() != b.size.toLong()) it.writeBytes(b) }.toURI().toASCIIString().replace("file:/", "file:///") }
            Track("local", stableHash(f.path).toString(16) + f.length().toString(16), tag.title ?: parts.last().trim(), tag.artist ?: if (parts.size > 1) parts[0].trim() else "Artis tidak diketahui", tag.album, cover, cover, audioUri = f.toURI().toASCIIString().replace("file:/", "file:///"))
        }.sortedBy { it.title.lowercase() }.toList()
    }

    override suspend fun requestAccess(): Boolean {
        val pick = withContext(Dispatchers.Main) {
            javax.swing.JFileChooser(root() ?: File(System.getProperty("user.home"), "Music")).apply { fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Pilih folder musik" }.let { if (it.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) it.selectedFile else null }
        } ?: return root() != null
        pref.writeText(pick.absolutePath); return true
    }

    override suspend fun sidecarLyrics(track: Track): String? = withContext(Dispatchers.IO) {
        if (track.provider != "local") return@withContext null
        val f = runCatching { File(URI(track.audioUri!!)) }.getOrNull() ?: return@withContext null
        File(f.parentFile, f.nameWithoutExtension + ".lrc").takeIf { it.exists() && it.length() < 500_000 }?.readText()
    }
    private companion object { val EXT = setOf("mp3", "m4a", "aac", "flac", "wav", "wma", "ogg", "opus", "webm") }
}

/** Pembaca tag kecil: ID3v2 (MP3) dan Vorbis comment (FLAC). Format lain memakai nama berkas. */
object AudioTags {
    data class Tags(var title: String? = null, var artist: String? = null, var album: String? = null, var cover: ByteArray? = null)

    fun read(f: File): Tags? = java.io.RandomAccessFile(f, "r").use { r ->
        val head = ByteArray(4); if (r.length() < 32) return null; r.readFully(head)
        when {
            head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> id3(r, head[3].toInt())
            String(head, Charsets.ISO_8859_1) == "fLaC" -> flac(r)
            else -> null
        }
    }

    private fun id3(r: java.io.RandomAccessFile, ver: Int): Tags {
        r.readByte(); r.readByte()
        fun sync() = (0..3).fold(0) { a, _ -> (a shl 7) or (r.readByte().toInt() and 0x7F) }
        val end = sync().toLong() + 10; val t = Tags(); val idLen = if (ver == 2) 3 else 4
        while (r.filePointer < minOf(end, r.length()) - 10) {
            val id = ByteArray(idLen).also { r.readFully(it) }.toString(Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val size = when (ver) { 2 -> (r.readUnsignedByte() shl 16) or r.readUnsignedShort(); 4 -> sync(); else -> r.readInt() }
            if (ver > 2) r.readShort()
            if (size <= 0 || r.filePointer + size > r.length()) break
            val wanted = id in setOf("TIT2", "TPE1", "TALB", "APIC", "TT2", "TP1", "TAL", "PIC")
            if (!wanted || size > 12_000_000) { r.seek(r.filePointer + size); continue }
            val b = ByteArray(size).also { r.readFully(it) }
            when (id) { "TIT2", "TT2" -> t.title = text(b); "TPE1", "TP1" -> t.artist = text(b); "TALB", "TAL" -> t.album = text(b); "APIC" -> t.cover = pic(b) }
        }
        return t
    }
    private fun text(b: ByteArray): String? = String(b, 1, b.size - 1, when (b[0].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }).trim('\u0000', ' ').replace('\u0000', '/').ifBlank { null }
    private fun pic(b: ByteArray): ByteArray? {
        var i = 1; while (i < b.size && b[i] != 0.toByte()) i++
        i += 2
        val wide = b[0].toInt() == 1 || b[0].toInt() == 2
        if (wide) { while (i + 1 < b.size && !(b[i] == 0.toByte() && b[i + 1] == 0.toByte())) i += 2; i += 2 } else { while (i < b.size && b[i] != 0.toByte()) i++; i++ }
        return if (i < b.size) b.copyOfRange(i, b.size) else null
    }
    private fun flac(r: java.io.RandomAccessFile): Tags {
        val t = Tags()
        while (true) {
            val h = r.readUnsignedByte(); val size = (r.readUnsignedByte() shl 16) or r.readUnsignedShort()
            if (h and 0x7F == 4 && size < 4_000_000) {
                val b = java.nio.ByteBuffer.wrap(ByteArray(size).also { r.readFully(it) }).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                fun str() = ByteArray(b.int).also { b.get(it) }.toString(Charsets.UTF_8)
                str(); repeat(b.int) { val (k, v) = str().split('=', limit = 2).let { it[0].uppercase() to it.getOrElse(1) { "" } }; when (k) { "TITLE" -> t.title = v; "ARTIST" -> t.artist = v; "ALBUM" -> t.album = v } }
            } else if (h and 0x7F == 6 && size < 12_000_000) {
                val b = java.nio.ByteBuffer.wrap(ByteArray(size).also { r.readFully(it) })
                b.int; b.position(b.position() + 4 + b.getInt(b.position())); b.position(b.position() + 4 + b.getInt(b.position())); b.position(b.position() + 16)
                t.cover = ByteArray(b.int).also { b.get(it) }
            } else r.seek(r.filePointer + size)
            if (h and 0x80 != 0) return t
        }
    }
}

/** Login Google untuk aplikasi desktop: browser sistem, PKCE, dan alamat loopback. Refresh token dienkripsi DPAPI. */
class DesktopGoogleAuth(private val http: HttpClient, dir: File, private val browse: (String) -> Unit = { Desktop.getDesktop().browse(URI(it)) }) : GoogleAuth {
    private val vault = File(dir, "google.bin")
    private var token: String? = null; private var until = 0L
    private val gate = Mutex()
    override val unavailable: String? get() = if (BuildConfig.GOOGLE_DESKTOP_CLIENT_ID.isBlank()) "Login Google belum dikonfigurasi pada build ini. Isi google.desktop.clientId di pita.local.properties (panduan ada di docs/SETUP.md). Riwayat dan streak tetap berjalan di perangkat ini." else null

    @Serializable private data class Tok(val access_token: String? = null, val refresh_token: String? = null, val expires_in: Long = 0, val error: String? = null, val scope: String = "")

    override suspend fun signIn(): String = withContext(Dispatchers.IO) {
        val rnd = SecureRandom(); fun rand(n: Int) = ByteArray(n).also(rnd::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val verifier = rand(48); val state = rand(16)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val done = CompletableDeferred<String>()
        // Halaman browser baru dijawab setelah token ditukar, supaya tidak menulis "berhasil" untuk login yang gagal.
        val outcome = CompletableDeferred<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val q = ex.requestURI.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
            val ok = q["state"] == state && q["code"] != null
            if (ok) done.complete(q["code"]!!) else if (q["state"] == state && q["error"] != null) done.completeExceptionally(PitaError.NeedsConfig("Login dibatalkan di halaman Google."))
            val failed = if (done.isCompleted) runBlocking { withTimeoutOrNull(40_000) { outcome.await() } ?: if (outcome.isCompleted) null else "Google terlalu lama menjawab." } else "Halaman ini hanya untuk login Pita."
            val msg = (failed?.let { "Belum berhasil masuk. $it\n\nKembali ke Pita untuk mencoba lagi." } ?: "Izin diterima. Kembali ke Pita, halaman ini boleh ditutup.").toByteArray()
            ex.responseHeaders.add("Content-Type", "text/plain; charset=utf-8"); ex.sendResponseHeaders(200, msg.size.toLong()); ex.responseBody.use { it.write(msg) }
        }
        server.start()
        try {
            val redirect = "http://127.0.0.1:${server.address.port}"
            val url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=${BuildConfig.GOOGLE_DESKTOP_CLIENT_ID.encodeURLParameter()}&redirect_uri=${redirect.encodeURLParameter()}&response_type=code" +
                "&scope=${GOOGLE_SCOPES.joinToString(" ").encodeURLParameter()}&code_challenge=$challenge&code_challenge_method=S256&state=$state&access_type=offline&prompt=consent"
            browse(url)
            val code = withTimeoutOrNull(600_000) { done.await() } ?: throw PitaError.NeedsConfig("Login tidak selesai dalam 10 menit. Coba lagi.")
            val t = try { exchange("code" to code, "code_verifier" to verifier, "redirect_uri" to redirect, "grant_type" to "authorization_code") }
            catch (e: PitaError.Server) { throw PitaError.NeedsConfig("Google menolak login ini (kode ${e.code}). Periksa client ID dan secret di pita.local.properties.") }
            if (SCOPE_DRIVE !in t.scope) throw PitaError.NeedsConfig("Izin data aplikasi di Drive tidak dicentang, jadi riwayat tidak bisa disinkronkan. Coba masuk lagi dan centang izinnya.")
            vault.writeBytes(Crypt32Util.cryptProtectData((t.refresh_token ?: throw PitaError.SignInExpired()).toByteArray()))
            keep(t).also { outcome.complete(null) }
        } catch (e: Exception) { outcome.complete(e.friendly()); throw e } finally { server.stop(1) }
    }

    private suspend fun exchange(vararg p: Pair<String, String>): Tok {
        val res = httpCall(0) {
            http.submitForm("https://oauth2.googleapis.com/token", Parameters.build {
                append("client_id", BuildConfig.GOOGLE_DESKTOP_CLIENT_ID); if (BuildConfig.GOOGLE_DESKTOP_CLIENT_SECRET.isNotBlank()) append("client_secret", BuildConfig.GOOGLE_DESKTOP_CLIENT_SECRET)
                p.forEach { (k, v) -> append(k, v) }
            })
        }
        return PitaJson.decodeFromString(Tok.serializer(), res.bodyAsText())
    }
    private fun keep(t: Tok): String { token = t.access_token ?: throw PitaError.SignInExpired(); until = System.currentTimeMillis() + (t.expires_in - 90) * 1000; return token!! }

    override suspend fun freshToken(): String = gate.withLock {
        token?.takeIf { System.currentTimeMillis() < until }?.let { return it }
        val refresh = withContext(Dispatchers.IO) { runCatching { String(Crypt32Util.cryptUnprotectData(vault.readBytes())) }.getOrNull() } ?: throw PitaError.SignInExpired()
        // Google menjawab 400 invalid_grant bila token dicabut atau kedaluwarsa.
        val t = try { exchange("refresh_token" to refresh, "grant_type" to "refresh_token") } catch (e: PitaError.Server) { if (e.code == 400) throw PitaError.SignInExpired() else throw e }
        keep(t)
    }
    override suspend fun signOut() { token = null; vault.delete() }
}

class DesktopPlatform : Platform {
    override val desktop = true
    override val dataDir: String = (System.getProperty("pita.data") ?: "${System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")}\\Pita\\data").also { File(it).mkdirs() }
    override val httpEngine = OkHttp.create()
    override val library = DesktopLibrary(File(dataDir))
    override val songStorage: SongStorage = DesktopSongs(File(System.getProperty("user.home"), "Music/Pita"))
    override val blurSupported = true
    lateinit var player: DesktopPlayer; private set
    override fun googleAuth(http: HttpClient) = DesktopGoogleAuth(http, File(dataDir))
    override fun createPlayer(graph: AppGraph): Player = DesktopPlayer(graph, Engine.instance).also { player = it }
    override fun reducedMotion() = Engine.instance?.pita_reduced_motion() == 1
    override fun uptimeMs() = System.nanoTime() / 1_000_000
    override fun openUrl(url: String) { if (url.startsWith("https://")) runCatching { Desktop.getDesktop().browse(URI(url)) } }

    private suspend fun dialog(title: String, mode: Int, name: String? = null): File? = withContext(Dispatchers.Main) {
        val d = FileDialog(null as Frame?, title, mode); if (name != null) d.file = name; d.isVisible = true
        d.file?.let { File(d.directory, it) }
    }
    override suspend fun pickImage(): String? {
        val src = dialog("Pilih foto latar", FileDialog.LOAD, "*.jpg;*.jpeg;*.png;*.webp") ?: return null
        return withContext(Dispatchers.IO) { val out = File(dataDir, "photos/${UUID.randomUUID()}.${src.extension.ifBlank { "jpg" }}"); out.parentFile.mkdirs(); src.copyTo(out); out.absolutePath }
    }
    override suspend fun share(image: ImageBitmap, name: String): String {
        val img = image.toAwtImage()
        withContext(Dispatchers.Main) {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(object : Transferable {
                override fun getTransferDataFlavors() = arrayOf(DataFlavor.imageFlavor)
                override fun isDataFlavorSupported(f: DataFlavor) = f == DataFlavor.imageFlavor
                override fun getTransferData(f: DataFlavor): Any = img
            }, null)
        }
        return "Gambar disalin. Tempel di chat atau dokumen dengan Ctrl+V."
    }
    override suspend fun save(image: ImageBitmap, name: String): String? {
        val f = dialog("Simpan gambar", FileDialog.SAVE, "$name.png")?.let { if (it.extension.lowercase() == "png") it else File(it.path + ".png") } ?: return null
        withContext(Dispatchers.IO) { ImageIO.write(image.toAwtImage(), "png", f) }
        return "Tersimpan di ${f.name}."
    }
}
