package app.pita.account

import app.pita.core.*
import app.pita.data.*
import io.ktor.client.HttpClient
import io.ktor.client.request.*
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.HttpResponse
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.time.Clock

@Serializable
data class Account(val id: String, val name: String, val email: String, val picture: String? = null)

const val SCOPE_DRIVE = "https://www.googleapis.com/auth/drive.appdata"
val GOOGLE_SCOPES = listOf("openid", "email", "profile", SCOPE_DRIVE)

/** Login Google per platform. Token tidak pernah masuk ke log atau database aplikasi. */
interface GoogleAuth {
    /** Null bila siap dipakai; selain itu alasan yang bisa dibaca pengguna. */
    val unavailable: String?
    /** Membuka persetujuan Google dan mengembalikan access token. */
    suspend fun signIn(): String
    /** Token segar tanpa interaksi. Melempar [PitaError.SignInExpired] bila perlu masuk lagi. */
    suspend fun freshToken(): String
    suspend fun signOut()
}

/** File di appDataFolder Drive milik pengguna: tersembunyi, hanya bisa dibaca aplikasi ini. */
class DriveClient(private val http: HttpClient, private val token: suspend () -> String) {
    @Serializable data class Meta(val id: String, val name: String, val md5Checksum: String? = null)
    @Serializable private data class Listing(val files: List<Meta> = emptyList(), val nextPageToken: String? = null)

    private suspend fun send(method: HttpMethod, url: String, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse {
        val t = token()
        val res = httpCall { http.request(url) { this.method = method; header("Authorization", "Bearer $t"); block() } }
        if (res.status.value == 401) throw PitaError.SignInExpired()
        if (res.status.value == 403) {
            if ("rateLimit" in res.bodyAsText() || "RateLimit" in res.bodyAsText()) throw PitaError.RateLimited(60)
            throw PitaError.NeedsConfig("Google menolak akses Drive. Pastikan izin data aplikasi dicentang dan Drive API aktif.")
        }
        return res
    }

    suspend fun me(): Account {
        val o = PitaJson.parseToJsonElement(send(HttpMethod.Get, "https://openidconnect.googleapis.com/v1/userinfo").bodyAsText()).jsonObject
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        return Account(s("sub") ?: throw PitaError.SignInExpired(), s("name") ?: s("email") ?: "Akun Google", s("email").orEmpty(), s("picture"))
    }

    suspend fun list(): List<Meta> {
        val out = ArrayList<Meta>(); var page: String? = null
        do {
            val body = send(HttpMethod.Get, "https://www.googleapis.com/drive/v3/files") {
                parameter("spaces", "appDataFolder"); parameter("pageSize", 1000); parameter("fields", "nextPageToken,files(id,name,md5Checksum)")
                page?.let { parameter("pageToken", it) }
            }.bodyAsText()
            val l = PitaJson.decodeFromString(Listing.serializer(), body); out += l.files; page = l.nextPageToken
        } while (page != null)
        return out
    }

    suspend fun read(id: String): String? = send(HttpMethod.Get, "https://www.googleapis.com/drive/v3/files/$id") { parameter("alt", "media") }.takeIf { it.status.isSuccess() }?.bodyAsText()

    suspend fun write(existing: String?, name: String, content: String) {
        if (existing != null) {
            val r = send(HttpMethod.Patch, "https://www.googleapis.com/upload/drive/v3/files/$existing") { parameter("uploadType", "media"); contentType(ContentType.Application.Json); setBody(content) }
            if (r.status.isSuccess()) return
        }
        val b = "pita-batas-7f3a"
        val meta = """{"name":"$name","parents":["appDataFolder"]}"""
        val body = "--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$b\r\nContent-Type: application/json\r\n\r\n$content\r\n--$b--"
        val r = send(HttpMethod.Post, "https://www.googleapis.com/upload/drive/v3/files") {
            parameter("uploadType", "multipart"); setBody(io.ktor.http.content.TextContent(body, ContentType.parse("multipart/related; boundary=$b")))
        }
        if (!r.status.isSuccess()) throw PitaError.Server(r.status.value)
    }

    suspend fun delete(id: String) { send(HttpMethod.Delete, "https://www.googleapis.com/drive/v3/files/$id") }
}

@Serializable
data class SyncFile(val v: Int = 1, val device: String, val listens: List<Listen> = emptyList(), val likes: List<LikeMark> = emptyList(), val marks: Marks = Marks())

/**
 * Sinkronisasi tanpa server. Setiap perangkat hanya menulis berkasnya sendiri dan membaca milik perangkat lain,
 * jadi dua perangkat tidak pernah saling menimpa. Penggabungan ada di [Store.merge] dan idempoten.
 */
class SyncEngine(private val drive: DriveClient, private val store: Store, private val device: String) {
    suspend fun sync(owner: String) {
        val files = drive.list().filter { it.name.startsWith(PREFIX) }
        val mine = files.filter { deviceOf(it.name) == device }
        // Berkas milik sendiri dibaca juga bila perangkat ini belum pernah menulisnya (masuk lagi setelah keluar,
        // atau data lokal dihapus). Tanpa ini, langkah tulis di bawah akan mengosongkan riwayat di Drive.
        val lost = mine.filter { store.get("sent:$owner:${it.name}") == null }
        for (f in files - mine.toSet() + lost) {
            val seen = "seen:$owner:${f.id}"
            if (f.md5Checksum != null && store.get(seen) == f.md5Checksum) continue
            val body = drive.read(f.id) ?: continue
            val s = runCatching { PitaJson.decodeFromString(SyncFile.serializer(), body) }.getOrNull() ?: continue
            store.merge(owner, s.listens, s.likes, s.marks)
            f.md5Checksum?.let { store.put(seen, it) }
        }
        // Setelah digabung, tulis ulang berkas milik perangkat ini yang isinya berubah.
        val marks = store.marks(owner)
        val byMonth = store.listensOf(owner, device).groupBy { monthOf(it.day) }
        val out = byMonth.mapKeys { "$PREFIX$device.${it.key}.json" }.mapValues { SyncFile(device = device, listens = it.value) }.toMutableMap()
        out["$PREFIX$device.meta.json"] = SyncFile(device = device, likes = store.likeMarks(owner), marks = marks)
        for ((name, data) in out) {
            val content = PitaJson.encodeToString(SyncFile.serializer(), data)
            val sent = "sent:$owner:$name"; val hash = "${content.length}:${stableHash(content)}"
            val remote = mine.firstOrNull { it.name == name }
            if (remote != null && store.get(sent) == hash) continue
            drive.write(remote?.id, name, content); store.put(sent, hash)
        }
        // Bulan yang sudah dikosongkan pengguna tidak boleh tertinggal di Drive.
        mine.filter { it.name !in out }.forEach { drive.delete(it.id) }
    }

    suspend fun wipeRemote() = drive.list().filter { it.name.startsWith(PREFIX) }.forEach { drive.delete(it.id) }

    companion object {
        const val PREFIX = "pita."
        fun deviceOf(name: String) = name.removePrefix(PREFIX).substringBefore('.')
        fun monthOf(day: Long): String { val d = kotlinx.datetime.LocalDate.fromEpochDays(day.toInt()); return d.toString().take(7) }
    }
}

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Running : SyncStatus
    data class Done(val at: Long) : SyncStatus
    data class Waiting(val why: String) : SyncStatus
}

class AccountManager(
    private val auth: GoogleAuth, private val drive: DriveClient, private val engine: SyncEngine,
    private val store: Store, private val scope: CoroutineScope,
) {
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status
    private val _needsSignIn = MutableStateFlow(false)
    val needsSignIn: StateFlow<Boolean> = _needsSignIn
    val unavailable get() = auth.unavailable
    val owner get() = _account.value?.id ?: ""
    private val lock = Mutex()
    private var pending: Job? = null

    suspend fun restore() {
        _account.value = store.get(KEY)?.let { runCatching { PitaJson.decodeFromString(Account.serializer(), it) }.getOrNull() }
        if (_account.value != null) requestSync(0)
    }

    /** Mengembalikan jumlah riwayat tanpa akun yang bisa digabungkan, supaya UI bertanya dulu. */
    suspend fun signIn(): Int {
        auth.unavailable?.let { throw PitaError.NeedsConfig(it) }
        auth.signIn()
        val me = drive.me()
        store.put(KEY, PitaJson.encodeToString(Account.serializer(), me))
        _account.value = me; _needsSignIn.value = false
        val local = store.count("")
        if (local == 0) requestSync(0)
        return local
    }

    suspend fun adoptLocal() { store.adoptLocal(owner); requestSync(0) }

    /**
     * Keluar dan menghapus riwayat akun dari perangkat ini. Mencoba mengirim yang tersisa lebih dulu; bila gagal dan
     * [force] false, tidak terjadi apa-apa dan hasilnya false supaya UI bisa memperingatkan.
     */
    suspend fun signOut(force: Boolean): Boolean {
        pending?.cancel()
        val id = owner
        syncOnce()
        if (_status.value !is SyncStatus.Done && !force) return false
        lock.withLock {
            store.forgetOwner(id)
            store.put(KEY, null); _account.value = null; _status.value = SyncStatus.Idle; _needsSignIn.value = false
        }
        runCatching { auth.signOut() }
        return true
    }

    suspend fun wipeRemote() = lock.withLock { engine.wipeRemote() }

    /** Menunda sebentar agar banyak perubahan jadi satu pengiriman; gagal koneksi diulang dengan jeda makin panjang. */
    fun requestSync(delayMs: Long = 45_000) {
        if (_account.value == null) return
        if (delayMs > 0 && pending?.isActive == true) return
        pending?.cancel()
        pending = scope.launch {
            delay(delayMs)
            var wait = 30_000L
            while (isActive && syncOnce() == Retry) { delay(wait); wait = (wait * 2).coerceAtMost(30 * 60_000L) }
        }
    }

    private suspend fun syncOnce(): Any = lock.withLock {
        val id = owner.ifEmpty { return@withLock Unit }
        _status.value = SyncStatus.Running
        try {
            engine.sync(id); _status.value = SyncStatus.Done(Clock.System.now().toEpochMilliseconds()); Unit
        } catch (e: CancellationException) { _status.value = SyncStatus.Idle; throw e }
        catch (e: PitaError.SignInExpired) { _needsSignIn.value = true; _status.value = SyncStatus.Waiting(e.friendly()); Unit }
        catch (e: PitaError.NeedsConfig) { _status.value = SyncStatus.Waiting(e.friendly()); Unit }
        catch (e: Exception) { _status.value = SyncStatus.Waiting("${e.friendly()} Riwayat tetap aman di perangkat dan akan dikirim ulang otomatis."); Retry }
    }

    private object Retry
    private companion object { const val KEY = "account" }
}
