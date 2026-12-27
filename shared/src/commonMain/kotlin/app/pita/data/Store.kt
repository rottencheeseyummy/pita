package app.pita.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.pita.core.PitaJson
import app.pita.core.Track
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * Satu potongan mendengarkan. Hanya bertambah: `ms` tidak pernah turun dan `redacted` tidak pernah kembali false,
 * jadi penggabungan dari perangkat mana pun, dalam urutan apa pun, selalu menghasilkan data yang sama.
 */
@Serializable
data class Listen(
    val id: String,
    val device: String,
    val at: Long,
    val day: Long,
    val offset: Int,
    val ms: Long,
    val track: Track? = null,
    val redacted: Boolean = false,
    /** True untuk lanjutan lewat tengah malam: menambah menit, tidak dihitung sebagai putaran baru. */
    val continued: Boolean = false,
)

@Serializable
data class LikeMark(val track: Track, val liked: Boolean, val at: Long)

/** Tanda hapus. `eraseBefore` membuang semuanya, `redactBefore` membuang judul lagu tetapi menit per hari tetap ada. */
@Serializable
data class Marks(val redactBefore: Long = 0, val eraseBefore: Long = 0) {
    fun merge(o: Marks) = Marks(maxOf(redactBefore, o.redactBefore), maxOf(eraseBefore, o.eraseBefore))
}

/** Penyimpanan lokal. Setiap baris riwayat dan suka dimiliki oleh `owner`: "" untuk tanpa akun, atau id akun Google. */
class Store(path: String, private val io: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)) {
    private val db: SQLiteConnection = BundledSQLiteDriver().open(path)
    private val _version = MutableStateFlow(0L)
    /** Naik setiap riwayat/suka berubah; UI memuat ulang ringkasannya. */
    val version: StateFlow<Long> = _version

    init {
        db.execSQL("PRAGMA journal_mode=WAL")
        db.execSQL("PRAGMA synchronous=NORMAL")
        val v = db.prepare("PRAGMA user_version").use { it.step(); it.getLong(0) }
        if (v < 1) {
            db.execSQL("CREATE TABLE listens(owner TEXT NOT NULL, id TEXT NOT NULL, device TEXT NOT NULL, at INTEGER NOT NULL, day INTEGER NOT NULL, off INTEGER NOT NULL, ms INTEGER NOT NULL, track_key TEXT, track TEXT, redacted INTEGER NOT NULL DEFAULT 0, continued INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(owner,id))")
            db.execSQL("CREATE INDEX listens_day ON listens(owner, day)")
            db.execSQL("CREATE INDEX listens_at ON listens(owner, at DESC)")
            db.execSQL("CREATE TABLE likes(owner TEXT NOT NULL, key TEXT NOT NULL, track TEXT NOT NULL, liked INTEGER NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(owner,key))")
            db.execSQL("CREATE TABLE lyrics(key TEXT PRIMARY KEY, body TEXT NOT NULL, user INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE designs(id TEXT PRIMARY KEY, body TEXT NOT NULL, at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            db.execSQL("PRAGMA user_version = 1")
        }
    }

    private suspend fun <T> run(block: () -> T): T = withContext(io) { block() }
    private fun touch() = _version.update { it + 1 }

    private fun exec(sql: String, vararg a: Any?) = db.prepare(sql).use { s -> bind(s, a); s.step(); Unit }
    private fun <T> query(sql: String, vararg a: Any?, map: (SQLiteStatement) -> T): List<T> =
        db.prepare(sql).use { s -> bind(s, a); buildList { while (s.step()) add(map(s)) } }

    private fun bind(s: SQLiteStatement, a: Array<out Any?>) = a.forEachIndexed { i, v ->
        when (v) {
            null -> s.bindNull(i + 1)
            is Long -> s.bindLong(i + 1, v)
            is Int -> s.bindLong(i + 1, v.toLong())
            is Boolean -> s.bindLong(i + 1, if (v) 1 else 0)
            else -> s.bindText(i + 1, v.toString())
        }
    }

    private inline fun tx(block: () -> Unit) {
        db.execSQL("BEGIN IMMEDIATE")
        try { block(); db.execSQL("COMMIT") } catch (e: Throwable) { runCatching { db.execSQL("ROLLBACK") }; throw e }
    }

    // --- Pengaturan ---
    suspend fun get(k: String): String? = run { query("SELECT v FROM kv WHERE k=?", k) { it.getText(0) }.firstOrNull() }
    suspend fun put(k: String, v: String?) = run {
        if (v == null) exec("DELETE FROM kv WHERE k=?", k) else exec("INSERT INTO kv VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", k, v)
    }

    // --- Riwayat ---
    private fun marksOf(owner: String): Marks =
        query("SELECT v FROM kv WHERE k=?", "marks:$owner") { it.getText(0) }.firstOrNull()?.let { PitaJson.decodeFromString(Marks.serializer(), it) } ?: Marks()

    suspend fun marks(owner: String): Marks = run { marksOf(owner) }

    private fun upsert(owner: String, l: Listen) {
        val t = if (l.redacted) null else l.track
        exec(
            """INSERT INTO listens(owner,id,device,at,day,off,ms,track_key,track,redacted,continued) VALUES(?,?,?,?,?,?,?,?,?,?,?)
               ON CONFLICT(owner,id) DO UPDATE SET ms=MAX(ms,excluded.ms), redacted=MAX(redacted,excluded.redacted),
               track=CASE WHEN MAX(redacted,excluded.redacted)=1 THEN NULL ELSE COALESCE(track,excluded.track) END,
               track_key=CASE WHEN MAX(redacted,excluded.redacted)=1 THEN NULL ELSE COALESCE(track_key,excluded.track_key) END""",
            owner, l.id, l.device, l.at, l.day, l.offset, l.ms, t?.key, t?.let { PitaJson.encodeToString(Track.serializer(), it) }, l.redacted, l.continued,
        )
    }

    private fun applyMarks(owner: String, m: Marks) {
        exec("INSERT INTO kv VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", "marks:$owner", PitaJson.encodeToString(Marks.serializer(), m))
        if (m.eraseBefore > 0) exec("DELETE FROM listens WHERE owner=? AND at<=?", owner, m.eraseBefore)
        if (m.redactBefore > 0) exec("UPDATE listens SET track=NULL, track_key=NULL, redacted=1 WHERE owner=? AND at<=?", owner, m.redactBefore)
    }

    suspend fun record(owner: String, l: Listen) = run { upsert(owner, l); touch() }

    /** Menggabungkan data dari perangkat lain. Idempoten: memanggilnya dua kali tidak menggandakan apa pun. */
    suspend fun merge(owner: String, listens: List<Listen>, likes: List<LikeMark>, marks: Marks) = run {
        tx {
            listens.forEach { upsert(owner, it) }
            likes.forEach { putLike(owner, it) }
            applyMarks(owner, marksOf(owner).merge(marks))
        }
        touch()
    }

    private fun row(s: SQLiteStatement) = Listen(
        s.getText(0), s.getText(1), s.getLong(2), s.getLong(3), s.getLong(4).toInt(), s.getLong(5),
        if (s.isNull(6)) null else PitaJson.decodeFromString(Track.serializer(), s.getText(6)), s.getLong(7) == 1L, s.getLong(8) == 1L,
    )
    private val cols = "id,device,at,day,off,ms,track,redacted,continued"

    suspend fun history(owner: String, limit: Int = 200): List<Listen> = run {
        query("SELECT $cols FROM listens WHERE owner=? AND track IS NOT NULL AND continued=0 ORDER BY at DESC LIMIT ?", owner, limit, map = ::row)
    }
    suspend fun listensOf(owner: String, device: String): List<Listen> = run { query("SELECT $cols FROM listens WHERE owner=? AND device=? ORDER BY at", owner, device, map = ::row) }
    suspend fun perDay(owner: String): Map<Long, Long> = run { query("SELECT day, SUM(ms) FROM listens WHERE owner=? GROUP BY day", owner) { it.getLong(0) to it.getLong(1) }.toMap() }
    suspend fun topTracks(owner: String, sinceDay: Long, limit: Int): List<Pair<Track, Long>> = run {
        query("SELECT track, SUM(ms) s FROM listens WHERE owner=? AND day>=? AND track IS NOT NULL GROUP BY track_key ORDER BY s DESC LIMIT ?", owner, sinceDay, limit) {
            PitaJson.decodeFromString(Track.serializer(), it.getText(0)) to it.getLong(1)
        }
    }
    suspend fun count(owner: String): Int = run { query("SELECT COUNT(*) FROM listens WHERE owner=?", owner) { it.getLong(0).toInt() }.first() }

    suspend fun redact(owner: String, listenId: String) = run { exec("UPDATE listens SET track=NULL, track_key=NULL, redacted=1 WHERE owner=? AND id=?", owner, listenId); touch() }
    suspend fun mark(owner: String, m: Marks) = run { tx { applyMarks(owner, marksOf(owner).merge(m)) }; touch() }

    /** Memindahkan riwayat tanpa akun ke akun yang baru masuk (hanya bila pengguna setuju). */
    suspend fun adoptLocal(owner: String) = run {
        tx {
            exec("UPDATE OR IGNORE listens SET owner=? WHERE owner=''", owner); exec("DELETE FROM listens WHERE owner=''")
            exec("UPDATE OR IGNORE likes SET owner=? WHERE owner=''", owner); exec("DELETE FROM likes WHERE owner=''")
        }
        touch()
    }
    suspend fun forgetOwner(owner: String) = run {
        tx { exec("DELETE FROM listens WHERE owner=?", owner); exec("DELETE FROM likes WHERE owner=?", owner); exec("DELETE FROM kv WHERE k=? OR k LIKE ? OR k LIKE ?", "marks:$owner", "seen:$owner:%", "sent:$owner:%") }
        touch()
    }

    // --- Suka ---
    private fun putLike(owner: String, l: LikeMark) = exec(
        "INSERT INTO likes VALUES(?,?,?,?,?) ON CONFLICT(owner,key) DO UPDATE SET track=excluded.track, liked=excluded.liked, at=excluded.at WHERE excluded.at>likes.at",
        owner, l.track.key, PitaJson.encodeToString(Track.serializer(), l.track), l.liked, l.at,
    )
    suspend fun setLiked(owner: String, t: Track, liked: Boolean, at: Long) = run { putLike(owner, LikeMark(t, liked, at)); touch() }
    suspend fun likeMarks(owner: String): List<LikeMark> = run {
        query("SELECT track,liked,at FROM likes WHERE owner=? ORDER BY at DESC", owner) { LikeMark(PitaJson.decodeFromString(Track.serializer(), it.getText(0)), it.getLong(1) == 1L, it.getLong(2)) }
    }

    // --- Lirik ---
    suspend fun lyrics(key: String): Pair<String, Boolean>? = run { query("SELECT body,user FROM lyrics WHERE key=?", key) { it.getText(0) to (it.getLong(1) == 1L) }.firstOrNull() }
    suspend fun putLyrics(key: String, body: String, user: Boolean) = run { exec("INSERT INTO lyrics VALUES(?,?,?) ON CONFLICT(key) DO UPDATE SET body=excluded.body, user=excluded.user", key, body, user) }
    suspend fun deleteLyrics(key: String) = run { exec("DELETE FROM lyrics WHERE key=?", key) }

    // --- Desain Ikat ---
    suspend fun designs(): List<Pair<String, String>> = run { query("SELECT id,body FROM designs ORDER BY at DESC") { it.getText(0) to it.getText(1) } }
    suspend fun putDesign(id: String, body: String, at: Long) = run { exec("INSERT INTO designs VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET body=excluded.body, at=excluded.at", id, body, at) }
    suspend fun deleteDesign(id: String) = run { exec("DELETE FROM designs WHERE id=?", id) }

    fun close() = db.close()
}
