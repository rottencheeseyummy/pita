package app.pita

import app.pita.core.PitaError
import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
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
        } catch (_: IOException) {
            // Klien (MediaPlayer) memutus koneksi saat seek atau ganti lagu — hal yang normal.
        } catch (e: Exception) {
            println("Pita proxy: ${e::class.simpleName}: ${e.message}")
            runCatching { ex.sendResponseHeaders(502, -1) }
        } finally {
            runCatching { ex.close() }
        }
    }

    private fun parseRange(header: String?, total: Long?): Pair<Long, Long?> {
        if (header.isNullOrBlank() || !header.startsWith("bytes=")) return 0L to total?.let { it - 1 }
        val spec = header.removePrefix("bytes=").substringBefore(',').trim()
        val start = spec.substringBefore('-').toLongOrNull() ?: 0L
        val end = spec.substringAfter('-', "").toLongOrNull() ?: total?.let { it - 1 }
        return start.coerceAtLeast(0L) to end
    }

    private fun serveDirect(
        ex: HttpExchange,
        entry: Entry,
        initial: ResolvedStream.Direct,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        var stream = initial
        val contentType = stream.mimeType?.substringBefore(';')?.trim()?.ifBlank { null } ?: "audio/mp4"
        var total = stream.contentLength ?: probeLength(stream)
        val (start, requestedEnd) = parseRange(rangeHeader, total)
        val end = when {
            requestedEnd != null && total != null -> requestedEnd.coerceAtMost(total - 1)
            requestedEnd != null -> requestedEnd
            total != null -> total - 1
            else -> null
        }
        val isPartial = !rangeHeader.isNullOrBlank()
        val respLen = if (end != null && end >= start) (end - start + 1) else -1L

        ex.responseHeaders.set("Content-Type", contentType)
        ex.responseHeaders.set("Accept-Ranges", "bytes")
        if (isPartial && total != null && end != null) {
            ex.responseHeaders.set("Content-Range", "bytes $start-$end/$total")
            ex.sendResponseHeaders(206, if (headOnly) -1L else respLen)
        } else if (headOnly) {
            if (total != null) ex.responseHeaders.set("Content-Length", total.toString())
            ex.sendResponseHeaders(200, -1L)
        } else {
            ex.sendResponseHeaders(200, if (respLen > 0) respLen else 0L)
        }
        if (headOnly) return

        val chunkSize = stream.rangeChunkSizeBytes.coerceIn(64L * 1024L, 2L * 1024L * 1024L)
        val out = ex.responseBody
        var pos = start
        var retriedRefresh = false
        val buf = ByteArray(32 * 1024)

        while (end == null || pos <= end) {
            val wantChunk = stream.requireBoundedRange || stream.useRangeChunks || total == null
            val chunkEnd = when {
                wantChunk && end != null -> minOf(pos + chunkSize - 1, end)
                wantChunk -> pos + chunkSize - 1
                else -> end
            }
            val req = Request.Builder().url(stream.url).apply {
                stream.headers.forEach { (k, v) -> header(k, v) }
                if (chunkEnd != null) header("Range", "bytes=$pos-$chunkEnd")
                else if (pos > 0) header("Range", "bytes=$pos-")
            }.build()

            val resp = okHttp.newCall(req).execute()
            if (resp.code == 403 || resp.code == 410) {
                resp.close()
                if (!retriedRefresh) {
                    retriedRefresh = true
                    val refreshed = runCatching {
                        runBlocking {
                            ytMusic.invalidate(entry.videoId)
                            ytMusic.resolveVideo(entry.videoId, excludedClients = setOfNotNull(stream.profileId.ifBlank { null }), preferMp4 = true, forceRefresh = true)
                        }
                    }.getOrNull()
                    if (refreshed is ResolvedStream.Direct) {
                        stream = refreshed
                        entry.stream = refreshed
                        if (total == null) total = refreshed.contentLength
                        continue
                    } else if (refreshed is ResolvedStream.Sabr) {
                        entry.stream = refreshed
                        streamSabrBytes(refreshed, out)
                        return
                    }
                }
                val fallback = stream.sabrFallback
                if (fallback != null && pos == 0L) {
                    streamSabrFlow(fallback, out)
                    return
                }
                throw IOException("Upstream returned HTTP ${resp.code}")
            }
            if (!resp.isSuccessful) {
                val code = resp.code
                resp.close()
                if (code == 416) break
                throw IOException("Upstream HTTP $code")
            }

            resp.use { r ->
                val body = r.body
                val input = body.byteStream()
                var got = 0L
                var sinceFlush = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    pos += n
                    got += n
                    sinceFlush += n
                    if (sinceFlush >= 64 * 1024L) {
                        out.flush()
                        sinceFlush = 0L
                    }
                }
                if (sinceFlush > 0L) out.flush()
                if (got == 0L) return
                if (!wantChunk) return
            }
        }
    }

    private fun probeLength(stream: ResolvedStream.Direct): Long? {
        return try {
            val req = Request.Builder().url(stream.url).apply {
                stream.headers.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=0-0")
            }.build()
            okHttp.newCall(req).execute().use { r ->
                r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { r.code == 200 }
            }
        } catch (_: Exception) {
            null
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
