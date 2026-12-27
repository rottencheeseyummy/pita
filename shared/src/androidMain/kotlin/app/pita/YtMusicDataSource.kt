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
import java.io.IOException
import app.pita.core.PitaError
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
    private var reader: AudioRangeReader? = null
    private var sabrSkip = 0L
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var sabrThread: Thread? = null
    @Volatile private var sabrQueue: LinkedBlockingQueue<ByteArray>? = null
    private var sabrBuf: ByteArray? = null
    private var sabrOffset: Int = 0
    @Volatile private var sabrClosed: Boolean = false
    @Volatile private var sabrErr: Throwable? = null
    @Volatile private var sabrDone: Boolean = false
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        val vid = uri.host?.takeIf { it.isNotBlank() } ?: uri.path?.trim('/') ?: throw IOException("Video ID kosong")
        currentUri = uri
        transferInitializing(dataSpec)
        val length = dataSpec.length.takeIf { it != C.LENGTH_UNSET.toLong() }
        val resolved = try {
            runBlocking(Dispatchers.IO) { ytMusic.resolveVideo(vid) }
        } catch (e: PitaError) {
            throw IOException(e.message, e)
        }
        val sabr = when (resolved) {
            is ResolvedStream.Direct -> {
                val direct = AudioRangeReader(okHttp, resolved, dataSpec.position,
                    length?.let { dataSpec.position + it - 1 }) { ytMusic.refreshAudio(vid, it, false) }
                reader = direct
                direct.open()
            }
            is ResolvedStream.Sabr -> resolved
            is ResolvedStream.Uri -> throw IOException("URI tidak terduga dari YouTube Music")
        }
        bytesRemaining = if (sabr != null) {
            sabrSkip = dataSpec.position
            startSabr(sabr.open)
            length ?: C.LENGTH_UNSET.toLong()
        } else reader?.remaining ?: C.LENGTH_UNSET.toLong()

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun startSabr(open: (Long, () -> Long) -> kotlinx.coroutines.flow.Flow<ByteArray>) {
        val q = LinkedBlockingQueue<ByteArray>(32)
        sabrQueue = q
        sabrClosed = false
        sabrDone = false
        sabrErr = null
        sabrBuf = null
        sabrOffset = 0
        sabrThread = thread(isDaemon = true, name = "pita-sabr-android") {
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
                if (!sabrClosed && sabrQueue === q) sabrErr = t
            } finally {
                if (sabrQueue === q) sabrDone = true
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val size = if (bytesRemaining < 0) length else minOf(length.toLong(), bytesRemaining).toInt()
        val q = sabrQueue
        val read = if (q != null) readSabr(q, buffer, offset, size)
            else reader?.read(buffer, offset, size) ?: C.RESULT_END_OF_INPUT
        if (read < 0) return C.RESULT_END_OF_INPUT
        if (bytesRemaining > 0) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    private fun readSabr(q: LinkedBlockingQueue<ByteArray>, buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            val b = sabrBuf
            if (b != null && sabrOffset < b.size) {
                if (sabrSkip > 0) {
                    val skip = minOf(sabrSkip, (b.size - sabrOffset).toLong())
                    sabrSkip -= skip
                    sabrOffset += skip.toInt()
                    continue
                }
                val n = minOf(length, b.size - sabrOffset)
                System.arraycopy(b, sabrOffset, buffer, offset, n)
                sabrOffset += n
                return n
            }
            sabrBuf = null
            sabrOffset = 0
            val next = q.poll(100, TimeUnit.MILLISECONDS)
            if (next != null) {
                sabrBuf = next
            } else if (sabrDone && q.isEmpty()) {
                sabrErr?.let { throw IOException(it.message ?: "SABR gagal", it) }
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        sabrClosed = true
        sabrThread?.interrupt()
        sabrThread = null
        sabrQueue?.clear()
        sabrQueue = null
        sabrBuf = null
        reader?.close()
        reader = null
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
