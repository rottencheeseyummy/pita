package app.pita

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import app.pita.provider.ResolvedStream
import app.pita.provider.YouTubeMusicProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * DataSource Media3 untuk URI `pita-ytmusic://<videoId>`.
 * Menyelesaikan URL audio secara dinamis ketika lagu mulai diputar, membawa header khusus,
 * memecah permintaan Range terbatas agar tidak terkena 403, dan mendukung fallback SABR.
 */
@UnstableApi
class YtMusicDataSource(
    private val ytMusic: YouTubeMusicProvider,
    private val okHttp: OkHttpClient,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val ytMusic: YouTubeMusicProvider,
        private val okHttp: OkHttpClient,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = YtMusicDataSource(ytMusic, okHttp)
    }

    private var currentUri: Uri? = null
    private var videoId: String? = null
    private var direct: ResolvedStream.Direct? = null
    private var position: Long = 0
    private var endPos: Long = C.LENGTH_UNSET.toLong()
    private var totalLength: Long = C.LENGTH_UNSET.toLong()
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var activeResp: Response? = null
    private var activeIn: InputStream? = null
    private var sabrQueue: LinkedBlockingQueue<ByteArray>? = null
    private var sabrBuf: ByteArray? = null
    private var sabrOffset: Int = 0
    @Volatile private var sabrClosed: Boolean = false
    @Volatile private var sabrErr: Throwable? = null
    private var sabrDone: Boolean = false
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        val vid = uri.host?.takeIf { it.isNotBlank() } ?: uri.path?.trim('/') ?: throw IOException("Video ID kosong")
        currentUri = uri
        videoId = vid
        position = dataSpec.position
        endPos = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length - 1 else C.LENGTH_UNSET.toLong()
        transferInitializing(dataSpec)

        val resolved = runBlocking(Dispatchers.IO) { ytMusic.resolveVideo(vid) }
        when (resolved) {
            is ResolvedStream.Direct -> {
                direct = resolved
                totalLength = resolved.contentLength ?: C.LENGTH_UNSET.toLong()
                val ok = openDirectChunk(vid, resolved, retried = false)
                if (!ok) throw IOException("Gagal membuka stream YouTube Music.")
                bytesRemaining = when {
                    dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                    totalLength != C.LENGTH_UNSET.toLong() -> (totalLength - position).coerceAtLeast(0)
                    else -> C.LENGTH_UNSET.toLong()
                }
            }
            is ResolvedStream.Sabr -> {
                totalLength = resolved.contentLength ?: C.LENGTH_UNSET.toLong()
                startSabr(resolved.open)
                bytesRemaining = C.LENGTH_UNSET.toLong()
            }
            is ResolvedStream.Uri -> throw IOException("URI tidak terduga dari YouTube Music")
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun openDirectChunk(vid: String, s: ResolvedStream.Direct, retried: Boolean): Boolean {
        closeActiveHttp()
        val chunkSize = s.rangeChunkSizeBytes.coerceIn(64L * 1024L, 2L * 1024L * 1024L)
        val wantChunk = s.requireBoundedRange || s.useRangeChunks
        val chunkEnd = when {
            wantChunk && endPos != C.LENGTH_UNSET.toLong() -> minOf(position + chunkSize - 1, endPos)
            wantChunk && totalLength != C.LENGTH_UNSET.toLong() -> minOf(position + chunkSize - 1, totalLength - 1)
            wantChunk -> position + chunkSize - 1
            endPos != C.LENGTH_UNSET.toLong() -> endPos
            else -> -1L
        }
        val req = Request.Builder().url(s.url).apply {
            s.headers.forEach { (k, v) -> header(k, v) }
            if (chunkEnd >= position) header("Range", "bytes=$position-$chunkEnd")
            else if (position > 0) header("Range", "bytes=$position-")
        }.build()

        val resp = okHttp.newCall(req).execute()
        if (resp.code == 403 || resp.code == 410) {
            resp.close()
            if (!retried) {
                val refreshed = runCatching {
                    runBlocking(Dispatchers.IO) {
                        ytMusic.invalidate(vid)
                        ytMusic.resolveVideo(vid, excludedClients = setOfNotNull(s.profileId.ifBlank { null }), forceRefresh = true)
                    }
                }.getOrNull()
                if (refreshed is ResolvedStream.Direct) {
                    direct = refreshed
                    if (totalLength == C.LENGTH_UNSET.toLong()) {
                        totalLength = refreshed.contentLength ?: C.LENGTH_UNSET.toLong()
                    }
                    return openDirectChunk(vid, refreshed, retried = true)
                } else if (refreshed is ResolvedStream.Sabr) {
                    direct = null
                    startSabr(refreshed.open)
                    return true
                }
            }
            val fallback = s.sabrFallback
            if (fallback != null && position == 0L) {
                direct = null
                startSabr(fallback)
                return true
            }
            throw IOException("YouTube Music menolak akses stream (HTTP ${resp.code})")
        }
        if (resp.code == 416) {
            resp.close()
            return false
        }
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            throw IOException("HTTP $code dari server audio")
        }
        if (totalLength == C.LENGTH_UNSET.toLong()) {
            totalLength = resp.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                ?: resp.header("Content-Length")?.toLongOrNull()?.takeIf { resp.code == 200 }
                ?: C.LENGTH_UNSET.toLong()
        }
        activeResp = resp
        activeIn = resp.body.byteStream()
        return true
    }

    private fun startSabr(open: (Long, () -> Long) -> kotlinx.coroutines.flow.Flow<ByteArray>) {
        val q = LinkedBlockingQueue<ByteArray>(32)
        sabrQueue = q
        sabrClosed = false
        sabrDone = false
        sabrErr = null
        sabrBuf = null
        sabrOffset = 0
        thread(isDaemon = true, name = "pita-sabr-android") {
            try {
                runBlocking(Dispatchers.IO) {
                    open(0L) { 0L }.collect { bytes ->
                        if (sabrClosed) return@collect
                        if (bytes.isNotEmpty()) {
                            while (!sabrClosed && !q.offer(bytes, 100, TimeUnit.MILLISECONDS)) {
                                // Tunggu ruang kosong di antrean bounded.
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!sabrClosed) sabrErr = t
            } finally {
                sabrDone = true
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val q = sabrQueue
        if (q != null) return readSabr(q, buffer, offset, length)
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) minOf(length.toLong(), bytesRemaining).toInt() else length
        var input = activeIn ?: return C.RESULT_END_OF_INPUT
        var read = input.read(buffer, offset, toRead)
        if (read < 0) {
            val s = direct ?: return C.RESULT_END_OF_INPUT
            val vid = videoId ?: return C.RESULT_END_OF_INPUT
            if (s.requireBoundedRange || s.useRangeChunks) {
                if (totalLength != C.LENGTH_UNSET.toLong() && position >= totalLength) return C.RESULT_END_OF_INPUT
                if (!openDirectChunk(vid, s, retried = false)) return C.RESULT_END_OF_INPUT
                input = activeIn ?: return C.RESULT_END_OF_INPUT
                read = input.read(buffer, offset, toRead)
                if (read < 0) return C.RESULT_END_OF_INPUT
            } else {
                if (bytesRemaining != C.LENGTH_UNSET.toLong() && bytesRemaining > 0) throw EOFException()
                return C.RESULT_END_OF_INPUT
            }
        }
        position += read
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    private fun readSabr(q: LinkedBlockingQueue<ByteArray>, buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val b = sabrBuf
            if (b != null && sabrOffset < b.size) {
                val n = minOf(length, b.size - sabrOffset)
                System.arraycopy(b, sabrOffset, buffer, offset, n)
                sabrOffset += n
                bytesTransferred(n)
                return n
            }
            sabrBuf = null
            sabrOffset = 0
            sabrErr?.let { throw IOException(it.message ?: "SABR gagal", it) }
            val next = q.poll(100, TimeUnit.MILLISECONDS)
            if (next != null) {
                sabrBuf = next
            } else if (sabrDone) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    override fun getUri(): Uri? = currentUri

    private fun closeActiveHttp() {
        runCatching { activeIn?.close() }
        runCatching { activeResp?.close() }
        activeIn = null
        activeResp = null
    }

    override fun close() {
        sabrClosed = true
        sabrQueue?.clear()
        sabrQueue = null
        sabrBuf = null
        closeActiveHttp()
        direct = null
        currentUri = null
        videoId = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
