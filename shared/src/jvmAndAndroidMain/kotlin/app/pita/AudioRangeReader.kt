package app.pita

import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import app.pita.core.PitaError
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

internal fun YouTubeMusicProvider.refreshAudio(id: String, old: ResolvedStream.Direct, mp4: Boolean) =
    try {
        runBlocking {
            invalidate(id)
            resolveVideo(id, setOfNotNull(old.profileId.ifBlank { null }), preferMp4 = mp4, forceRefresh = true)
        }
    } catch (e: PitaError) {
        if (old.sabrFallback == null) throw IOException(e.message, e)
        null
    }

/** A single player request. Only bytes returned to the player advance the resume offset. */
internal class AudioRangeReader(
    private val client: OkHttpClient,
    initial: ResolvedStream.Direct,
    start: Long,
    private val lastByte: Long?,
    private val refresh: (ResolvedStream.Direct) -> ResolvedStream?,
) : Closeable {
    var stream = initial
        private set
    var total = initial.contentLength?.takeIf { it > 0 }
        private set
    private var position = start
    private var response: Response? = null
    private var responseEnd: Long? = null
    private var refreshed = false
    private var attempts = 0
    private var finished = false
    private var started = false

    private val end get() = listOfNotNull(lastByte, total?.minus(1)).minOrNull()
    val remaining get() = end?.let { (it - position + 1).coerceAtLeast(0) }

    /** Resolve fallback before the player commits its MIME type and content length. */
    fun open(): ResolvedStream.Sabr? {
        val fallback = connect()
        started = true
        return fallback
    }

    private fun connect(): ResolvedStream.Sabr? {
        while (!finished && remaining != 0L) {
            val size = stream.rangeChunkSizeBytes.coerceIn(65536L, 2L * 1024 * 1024)
            val limit = minOf(position + size - 1, end ?: Long.MAX_VALUE)
            val request = Request.Builder().url(stream.url).apply {
                stream.headers.forEach { (name, value) -> header(name, value) }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=$position-$limit")
            }.build()
            val r = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                retry(e)
                continue
            }
            when (r.code) {
                403, 410 -> {
                    r.close()
                    if (!refreshed) {
                        refreshed = true
                        val next = refresh(stream)
                        if (next is ResolvedStream.Direct) {
                            if ((started || position > 0) &&
                                (stream.itag != next.itag || stream.mimeType != next.mimeType ||
                                    (total != null && next.contentLength != null && total != next.contentLength))
                            ) throw IOException("Format audio berubah saat menyambung kembali.")
                            stream = next
                            total = next.contentLength?.takeIf { it > 0 } ?: total
                            continue
                        }
                        if (next is ResolvedStream.Sabr && !started && position == 0L) return next
                    }
                    if (!started && position == 0L) stream.sabrFallback?.let {
                        return ResolvedStream.Sabr(stream.profileId, stream.mimeType ?: "audio/mp4", open = it)
                    }
                    throw IOException("Tautan audio ditolak (HTTP ${r.code}).")
                }
                408, 500, 502, 503, 504 -> {
                    r.close()
                    retry(IOException("Server audio bermasalah (HTTP ${r.code})."))
                    continue
                }
                416 -> {
                    r.close()
                    val length = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    if (length == position && (total == null || total == length)) {
                        total = length
                        finished = true
                        return null
                    }
                    throw IOException("Posisi audio di luar batas.")
                }
                206 -> {
                    val match = range.matchEntire(r.header("Content-Range").orEmpty())
                    val first = match?.groupValues?.get(1)?.toLongOrNull()
                    val last = match?.groupValues?.get(2)?.toLongOrNull()
                    val length = match?.groupValues?.get(3)?.toLongOrNull()
                    if (first != position || last == null || last < position ||
                        (length != null && (last >= length || (total != null && total != length)))) {
                        r.close()
                        throw IOException("Rentang audio tidak cocok.")
                    }
                    total = length ?: total
                    responseEnd = minOf(last, limit)
                }
                200 -> {
                    if (position != 0L) {
                        r.close()
                        throw IOException("Server tidak mendukung melanjutkan audio.")
                    }
                    total = total ?: r.body.contentLength().takeIf { it >= 0 }
                    responseEnd = end
                }
                else -> {
                    r.close()
                    throw IOException("Server audio merespons HTTP ${r.code}.")
                }
            }
            response = r
            return null
        }
        return null
    }

    fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (!finished && remaining != 0L) {
            if (response == null) connect()
            val active = response ?: return -1
            val count = minOf(length.toLong(), remaining ?: Long.MAX_VALUE,
                responseEnd?.let { it - position + 1 } ?: Long.MAX_VALUE).toInt()
            if (count <= 0) return -1
            val n = try {
                active.body.byteStream().read(bytes, offset, count)
            } catch (e: IOException) {
                retry(e)
                continue
            }
            if (n <= 0) {
                if (responseEnd == null && active.code == 200 && position > 0) {
                    finished = true
                    return -1
                }
                retry(EOFException("Audio terputus sebelum akhir rentang."))
                continue
            }
            position += n
            if (position > (responseEnd ?: Long.MAX_VALUE)) {
                attempts = 0
                closeResponse()
            }
            return n
        }
        return -1
    }

    private fun retry(error: IOException) {
        closeResponse()
        if (attempts >= 2 || Thread.currentThread().isInterrupted ||
            (error is InterruptedIOException && error !is SocketTimeoutException)) throw error
        try {
            Thread.sleep(200L shl attempts++)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    private fun closeResponse() {
        response?.close()
        response = null
    }

    override fun close() {
        finished = true
        closeResponse()
    }

    private companion object {
        val range = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    }
}
