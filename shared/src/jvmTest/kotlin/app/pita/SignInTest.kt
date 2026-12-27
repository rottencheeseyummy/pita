package app.pita

import app.pita.account.*
import app.pita.core.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import java.io.File
import java.net.URI
import java.net.URLDecoder
import kotlin.test.*

/** Login Windows dari ujung ke ujung dengan browser dan Google tiruan. Tidak ada permintaan ke internet. */
class SignInTest {
    private val dir = File("build/test-login").apply { deleteRecursively(); mkdirs() }
    private var page = ""
    private var opened: Thread? = null

    private fun auth(status: HttpStatusCode, token: String, reply: (state: String) -> String): DesktopGoogleAuth {
        val http = pitaHttp(MockEngine { respond(token, status, headersOf("Content-Type", "application/json")) })
        return DesktopGoogleAuth(http, dir) { url ->
            val q = URI(url).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            opened = Thread { page = URI(q.getValue("redirect_uri") + "/?" + reply(q.getValue("state"))).toURL().readText() }.also { it.start() }
        }
    }
    private val full = """{"access_token":"a","refresh_token":"r","expires_in":3600,"scope":"openid $SCOPE_DRIVE"}"""
    private fun seen(): String { opened!!.join(5000); return page }

    @Test fun successStoresEncryptedTokenAndSaysSo() = runBlocking {
        val a = auth(HttpStatusCode.OK, full) { "state=$it&code=c" }
        assertEquals("a", a.signIn()); assertTrue("Izin diterima" in seen())
        val stored = File(dir, "google.bin").readBytes(); assertNotEquals("r", stored.decodeToString())
    }
    @Test fun missingDriveScopeIsReportedInBrowserToo() = runBlocking {
        val a = auth(HttpStatusCode.OK, full.replace(SCOPE_DRIVE, "email")) { "state=$it&code=c" }
        val e = assertFailsWith<PitaError.NeedsConfig> { a.signIn() }
        assertTrue("tidak dicentang" in e.message!!); assertTrue("tidak dicentang" in seen()); assertFalse(File(dir, "google.bin").exists())
    }
    @Test fun rejectedClientIsNotCalledSuccess() = runBlocking {
        val a = auth(HttpStatusCode.BadRequest, "{}") { "state=$it&code=c" }
        assertFailsWith<PitaError.NeedsConfig> { a.signIn() }; assertTrue("Belum berhasil" in seen())
    }
    @Test fun denialAtGoogleEndsTheWait() = runBlocking {
        val a = auth(HttpStatusCode.OK, full) { "state=$it&error=access_denied" }
        assertFailsWith<PitaError.NeedsConfig> { a.signIn() }; assertTrue("dibatalkan" in seen())
    }
    @Test fun foreignStateIsIgnored() = runBlocking {
        val a = auth(HttpStatusCode.OK, full) { "state=palsu&code=c" }
        assertNull(withTimeoutOrNull(1500) { a.signIn() }); assertFalse(File(dir, "google.bin").exists())
    }
}
