package app.pita

import app.pita.core.PitaError
import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Proxy HTTP loopback lokal khusus Windows supaya WinRT MediaPlayer (pita_engine.dll)
 * bisa memutar stream YouTube Music yang membutuhkan:
 * - header User-Agent/Origin khusus untuk googlevideo.com,
 * - chunking Range terbatas (menghindari batas 403 di >1 MB),
 * - streaming Flow byte SABR/UMP, dan
 * - auto-refresh URL saat kedaluwarsa.
 */
class DesktopAudioProxy(
    private val ytMusic: YouTubeMusicProvider,
    private val okHttp: OkHttpClient = OkHttpClient.Builder().followRedirects(true).build(),
) {
    private val secret: String = ByteArray(18).also { SecureRandom().nextBytes(it) }.let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
    private val entries = ConcurrentHashMap<String, Entry>()
    private var server: HttpServer? = null
    private var port: Int = 0
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "pita-audio-proxy").apply { isDaemon = true }
    }

    private class Entry(val videoId: String, @Volatile var stream: ResolvedStream)

    @Synchronized
    private fun ensureStarted(): Int {
        if (server == null) {
            val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            s.executor = executor
            s.createContext("/s/$secret/") { ex -> handle(ex) }
            s.start()
            server = s
            port = s.address.port
        }
        return port
    }

    /** Mendaftarkan stream dan mengembalikan URL lokal loopback dengan ekstensi yang sesuai untuk Media Foundation. */
    fun register(videoId: String, stream: ResolvedStream): String {
        val p = ensureStarted()
        val ext = when {
            (stream as? ResolvedStream.Direct)?.mimeType?.contains("webm", true) == true -> "webm"
            (stream as? ResolvedStream.Sabr)?.mimeType?.contains("webm", true) == true -> "webm"
            else -> "m4a"
        }
        entries[videoId] = Entry(videoId, stream)
        return "http://127.0.0.1:$p/s/$secret/$videoId.$ext"
    }

    fun stop() {
        server?.stop(0)
        server = null
        executor.shutdownNow()
        entries.clear()
    }

    private fun handle(ex: HttpExchange) {
        try {
            val method = ex.requestMethod.uppercase()
            if (method != "GET" && method != "HEAD") {
                ex.sendResponseHeaders(405, -1)
                return
            }
            val name = ex.requestURI.path.substringAfterLast('/')
            val videoId = name.substringBeforeLast('.')
            val entry = entries[videoId]
            if (entry == null) {
                ex.sendResponseHeaders(404, -1)
                return
            }
            val rangeHeader = ex.requestHeaders.getFirst("Range")
            when (val stream = entry.stream) {
                is ResolvedStream.Direct -> serveDirect(ex, entry, stream, rangeHeader, method == "HEAD")
                is ResolvedStream.Sabr -> serveSabr(ex, stream, method == "HEAD")
                is ResolvedStream.Uri -> {
                    ex.responseHeaders.add("Location", stream.uri)
                    ex.sendResponseHeaders(302, -1)
                }
            }
        } catch (_: Exception) {
            // A failed upstream request must not be reported as a successful empty track.
            if (ex.responseCode == -1) runCatching { ex.sendResponseHeaders(502, -1) }
        } finally {
            runCatching { ex.close() }
        }
    }

    private fun serveDirect(
        ex: HttpExchange,
        entry: Entry,
        initial: ResolvedStream.Direct,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val range = rangeHeader?.let { Regex("""bytes=(\d*)-(\d*)""", RegexOption.IGNORE_CASE).matchEntire(it.trim()) }
        var total = initial.contentLength?.takeIf { it > 0 }
        fun unsatisfied() {
            total?.let { ex.responseHeaders.set("Content-Range", "bytes */$it") }
            ex.sendResponseHeaders(416, -1)
        }
        val suffix = range?.groupValues?.get(1) == ""
        val endValue = range?.groupValues?.get(2)?.toLongOrNull()
        if (rangeHeader != null && (range == null || (suffix && (total == null || endValue == null || endValue == 0L)))) {
            return unsatisfied()
        }
        val start = if (suffix) (total!! - endValue!!).coerceAtLeast(0L)
            else range?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val end = if (suffix) null else endValue
        if ((end != null && end < start) || (total != null && start >= total)) return unsatisfied()

        AudioRangeReader(okHttp, initial, start, end) { old ->
            ytMusic.refreshAudio(entry.videoId, old, true)
        }.use { reader ->
            if (!headOnly || total == null) {
                val fallback = reader.open()
                if (fallback != null) {
                    entry.stream = fallback
                    return serveSabr(ex, fallback, headOnly)
                }
                if (reader.stream !== initial) entry.stream = reader.stream
                total = reader.total
            }
            val length = reader.remaining
            if (length == 0L && range != null) return unsatisfied()
            val mime = reader.stream.mimeType?.substringBefore(';')?.trim()?.ifBlank { null } ?: "audio/mp4"
            ex.responseHeaders.set("Content-Type", mime)
            ex.responseHeaders.set("Accept-Ranges", "bytes")
            val partial = range != null && length != null
            if (partial) {
                ex.responseHeaders.set("Content-Range", "bytes $start-${start + length!! - 1}/${total ?: "*"}")
            }
            if (headOnly && length != null) ex.responseHeaders.set("Content-Length", length.toString())
            ex.sendResponseHeaders(if (partial) 206 else 200, if (headOnly) -1 else length ?: 0L)
            if (headOnly) return
            val out = ex.responseBody
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = reader.read(buffer, 0, buffer.size)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.flush()
        }
    }

    private fun serveSabr(ex: HttpExchange, stream: ResolvedStream.Sabr, headOnly: Boolean) {
        val contentType = stream.mimeType.substringBefore(';').trim().ifBlank { "audio/mp4" }
        ex.responseHeaders.set("Content-Type", contentType)
        ex.responseHeaders.set("Accept-Ranges", "none")
        if (headOnly) {
            stream.contentLength?.let { ex.responseHeaders.set("Content-Length", it.toString()) }
            ex.sendResponseHeaders(200, -1L)
            return
        }
        ex.sendResponseHeaders(200, 0L)
        streamSabrBytes(stream, ex.responseBody)
    }

    private fun streamSabrBytes(stream: ResolvedStream.Sabr, out: java.io.OutputStream) =
        streamSabrFlow(stream.open, out)

    private fun streamSabrFlow(
        open: (startMs: Long, positionMs: () -> Long) -> kotlinx.coroutines.flow.Flow<ByteArray>,
        out: java.io.OutputStream,
    ) {
        try {
            runBlocking {
                open(0L) { 0L }.collect { chunk ->
                    out.write(chunk)
                    out.flush()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: PitaError) {
            // Selesai atau dibatalkan oleh pemutar.
        }
    }
}
