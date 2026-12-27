package app.pita

import app.pita.account.*
import app.pita.core.*
import app.pita.data.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.http.content.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.security.MessageDigest
import kotlin.test.*

/** Drive tiruan di memori: cukup untuk list, baca, tulis, dan hapus seperti yang dipakai aplikasi. */
class FakeDrive {
    val files = LinkedHashMap<String, Pair<String, String>>(); private var n = 0
    var offline = false; var tokenOk = true; var writes = 0; var reads = 0
    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    val engine = MockEngine { r ->
        if (offline) throw java.io.IOException("mati")
        if (!tokenOk) return@MockEngine respond("", HttpStatusCode.Unauthorized)
        val path = r.url.encodedPath; val json = headersOf("Content-Type", "application/json"); val body = (r.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
        when {
            path.endsWith("/userinfo") -> respond("""{"sub":"u1","name":"Uji","email":"uji@contoh.test"}""", headers = json)
            r.method == HttpMethod.Get && path.endsWith("/files") -> respond(buildJsonObject { putJsonArray("files") { files.forEach { (id, f) -> addJsonObject { put("id", id); put("name", f.first); put("md5Checksum", md5(f.second)) } } } }.toString(), headers = json)
            r.method == HttpMethod.Get -> { reads++; respond(files.getValue(path.substringAfterLast('/')).second) }
            r.method == HttpMethod.Patch -> { writes++; val id = path.substringAfterLast('/'); files[id] = files.getValue(id).first to body; respond("{}", headers = json) }
            r.method == HttpMethod.Post -> { writes++; val parts = body.split("\r\n\r\n"); val name = Regex("\"name\":\"([^\"]+)").find(parts[1])!!.groupValues[1]; files["f${n++}"] = name to parts[2].substringBeforeLast("\r\n--"); respond("{}", headers = json) }
            r.method == HttpMethod.Delete -> { files.remove(path.substringAfterLast('/')); respond("", HttpStatusCode.NoContent) }
            else -> error(path)
        }
    }
}

class SyncTest {
    private val drive = FakeDrive(); private val client = DriveClient(pitaHttp(drive.engine)) { "token-uji" }
    private val dir = File("build/test-db").apply { deleteRecursively(); mkdirs() }
    private inner class Device(val id: String) { val store = Store(File(dir, "$id-${System.nanoTime()}.db").path); val engine = SyncEngine(client, store, id); suspend fun sync() = engine.sync("u1") }
    private fun listen(id: String, dev: String, day: Long = 20_800, ms: Long = 60_000, at: Long = day * 86_400_000 + 1000) = Listen(id, dev, at, day, 25_200, ms, track(id))

    @Test fun twoDevicesConvergeWithoutDuplicates() = runBlocking {
        val a = Device("aa"); val b = Device("bb")
        a.store.record("u1", listen("1", "aa")); b.store.record("u1", listen("2", "bb", day = 20_801)); b.store.setLiked("u1", track("z"), true, 5)
        a.sync(); b.sync(); a.sync(); b.sync(); a.sync()
        for (d in listOf(a, b)) { assertEquals(2, d.store.count("u1")); assertEquals(mapOf(20_800L to 60_000L, 20_801L to 60_000L), d.store.perDay("u1")); assertEquals(1, d.store.likeMarks("u1").size) }
        val w = drive.writes; val r = drive.reads; a.sync(); b.sync(); a.sync(); assertEquals(w, drive.writes, "sinkron tanpa perubahan tidak menulis"); assertTrue(drive.reads - r <= 1)
    }
    @Test fun growingListenNeverShrinks() = runBlocking {
        val a = Device("aa"); a.store.record("u1", listen("1", "aa", ms = 90_000)); a.store.record("u1", listen("1", "aa", ms = 30_000)); assertEquals(90_000, a.store.perDay("u1").values.single())
    }
    @Test fun signOutThenInRestoresHistory() = runBlocking {
        val a = Device("aa"); a.store.record("u1", listen("1", "aa")); a.sync(); a.store.forgetOwner("u1"); assertEquals(0, a.store.count("u1"))
        a.sync(); assertEquals(1, a.store.count("u1")); assertTrue(drive.files.values.any { "Lagu 1" in it.second })
    }
    @Test fun redactionReachesEveryDeviceAndDrive() = runBlocking {
        val a = Device("aa"); val b = Device("bb"); a.store.record("u1", listen("1", "aa")); a.sync(); b.sync(); assertEquals(1, b.store.history("u1").size)
        b.store.mark("u1", Marks(redactBefore = Long.MAX_VALUE / 2)); b.sync(); a.sync(); b.sync()
        assertTrue(a.store.history("u1").isEmpty()); assertEquals(60_000, a.store.perDay("u1").values.single()); assertTrue(drive.files.values.none { "Lagu 1" in it.second })
    }
    @Test fun eraseRemovesMinutesToo() = runBlocking {
        val a = Device("aa"); val b = Device("bb"); a.store.record("u1", listen("1", "aa")); a.sync(); b.sync(); b.store.mark("u1", Marks(eraseBefore = Long.MAX_VALUE / 2)); b.sync(); a.sync(); b.sync()
        assertTrue(a.store.perDay("u1").isEmpty() && b.store.perDay("u1").isEmpty()); assertTrue(drive.files.values.none { "Lagu 1" in it.second })
    }
    @Test fun accountsStaySeparateAndLocalIsAdoptedOnlyOnRequest() = runBlocking {
        val a = Device("aa"); a.store.record("", listen("1", "aa")); a.store.record("u2", listen("2", "aa")); a.sync(); assertEquals(0, a.store.count("u1"))
        a.store.adoptLocal("u1"); assertEquals(1, a.store.count("u1")); assertEquals(0, a.store.count("")); assertEquals(1, a.store.count("u2"))
    }
    @Test fun likeLastWriteWins() = runBlocking {
        val a = Device("aa"); val b = Device("bb"); a.store.setLiked("u1", track("z"), true, 10); b.store.setLiked("u1", track("z"), false, 20); a.sync(); b.sync(); a.sync()
        assertFalse(a.store.likeMarks("u1").single().liked); assertFalse(b.store.likeMarks("u1").single().liked)
    }

    private class FakeAuth : GoogleAuth { override val unavailable: String? = null; override suspend fun signIn() = "t"; override suspend fun freshToken() = "t"; override suspend fun signOut() {} }
    private suspend fun until(what: String, ok: () -> Boolean) = withTimeout(8000) { while (!ok()) delay(20) }.also { println("ok $what") }

    @Test fun managerHandlesOfflineExpiryAndSignOut() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default); val d = Device("aa")
        val m = AccountManager(FakeAuth(), client, d.engine, d.store, scope)
        d.store.record("", listen("1", "aa"))
        assertEquals(1, m.signIn()); m.adoptLocal(); until("sync") { m.status.value is SyncStatus.Done }
        drive.offline = true; d.store.record("u1", listen("2", "aa"))
        assertFalse(m.signOut(false), "tidak boleh keluar diam-diam dengan data belum terkirim"); assertNotNull(m.account.value); assertIs<SyncStatus.Waiting>(m.status.value)
        drive.offline = false; drive.tokenOk = false; m.requestSync(0); until("expired") { m.needsSignIn.value }
        drive.tokenOk = true; assertEquals(0, m.signIn()); until("resync") { m.status.value is SyncStatus.Done }
        assertTrue(m.signOut(false)); assertNull(m.account.value); assertEquals(0, d.store.count("u1")); assertTrue(drive.files.values.any { "Lagu 2" in it.second })
        scope.cancel()
    }
}
