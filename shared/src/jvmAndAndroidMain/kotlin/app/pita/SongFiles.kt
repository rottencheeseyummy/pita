package app.pita

import app.pita.core.*
import app.pita.provider.*
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.OutputStream

internal data class AudioFormat(val ext: String, val mime: String)

internal fun File.audioFormat(): AudioFormat {
    val h = ByteArray(12)
    inputStream().use { if (it.read(h) != h.size) throw IOException("Audio kosong") }
    val tag = String(h, Charsets.ISO_8859_1)
    return when {
        tag.startsWith("ftyp", 4) -> AudioFormat("m4a", "audio/mp4")
        tag.startsWith("\u001a\u0045\u00df\u00a3") -> AudioFormat("webm", "audio/webm")
        tag.startsWith("fLaC") -> AudioFormat("flac", "audio/flac")
        tag.startsWith("OggS") -> AudioFormat("ogg", "audio/ogg")
        tag.startsWith("RIFF") && tag.endsWith("WAVE") -> AudioFormat("wav", "audio/wav")
        tag.startsWith("ID3") || (h[0].toInt() == -1 && (h[1].toInt() and 224) == 224) ->
            AudioFormat("mp3", "audio/mpeg")
        else -> throw PitaError.NotPlayable("Sumber tidak memberikan berkas audio yang didukung.")
    }
}

internal fun songName(t: Track, format: AudioFormat): String {
    val stem = "${t.artist} - ${t.title}".map {
        if (it.code < 32 || it in "<>:\"/\\|?*") '_' else it
    }.joinToString("").take(110).trim(' ', '.').ifBlank { "Pita" }
    return "$stem.${format.ext}"
}

internal fun publishFile(temp: File, track: Track, format: AudioFormat): SavedSong {
    val name = songName(track, format)
    var file = File(temp.parentFile, name)
    var i = 1
    while (!file.createNewFile()) {
        file = File(temp.parentFile, "${name.substringBeforeLast('.')} (${++i}).${format.ext}")
    }
    try {
        // Reserve a unique name before moving the complete file into place.
        if (!temp.renameTo(file)) {
            temp.inputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        return SavedSong(track, file.toURI().toASCIIString().replace("file:/", "file:///"), file.name, file.length())
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

internal abstract class SongFiles(
    private val client: OkHttpClient,
    private val staging: File,
) : SongStorage {
    protected open suspend fun requestAccess() {}
    protected abstract fun publish(temp: File, track: Track, format: AudioFormat): SavedSong

    final override suspend fun save(
        track: Track,
        providers: ProviderRegistry,
        progress: (Long, Long?) -> Unit,
    ): SavedSong {
        if (!track.canDownload) throw PitaError.NotPlayable("Unduhan tidak tersedia untuk lagu ini.")
        requestAccess()
        var published: SavedSong? = null
        try {
            return withContext(Dispatchers.IO) {
                staging.mkdirs()
                val temp = File.createTempFile(".pita-", ".part", staging)
                try {
                    temp.outputStream().buffered().use { output ->
                        if (track.provider == YouTubeMusicProvider.PROVIDER_ID) {
                            val yt = providers.byId(track.provider) as YouTubeMusicProvider
                            val stream = yt.resolveVideo(track.id, preferMp4 = true)
                            writeStream(client, stream, track.durationMs, output, progress) {
                                yt.refreshAudio(track.id, it, true)
                            }
                        } else {
                            val url = when (track.provider) {
                                "audius" -> "https://api.audius.co/v1/tracks/".toHttpUrl().newBuilder()
                                    .addPathSegment(track.id).addPathSegment("download").addQueryParameter("app_name", APP_NAME)
                                "jamendo" -> "https://api.jamendo.com/v3.0/tracks/file/".toHttpUrl().newBuilder()
                                    .addQueryParameter("client_id", BuildConfig.JAMENDO_CLIENT_ID)
                                    .addQueryParameter("id", track.id).addQueryParameter("audioformat", "mp32")
                                    .addQueryParameter("action", "download")
                                else -> throw PitaError.NotPlayable("Sumber ini tidak mendukung unduhan.")
                            }
                            val request = Request.Builder().url(url.build()).build()
                            client.newCall(request).execute().use { response ->
                                if (response.code != 200) throw PitaError.NotPlayable("Sumber tidak menyediakan unduhan lagu ini (HTTP ${response.code}).")
                                val input = response.body.byteStream()
                                copyAudio(output, progress, { response.body.contentLength().takeIf { it >= 0 } }) {
                                    input.read(it)
                                }
                            }
                        }
                    }
                    val format = temp.audioFormat()
                    ensureActive()
                    publish(temp, track, format).also { published = it }
                } finally {
                    temp.delete()
                }
            }
        } catch (e: CancellationException) {
            // A late cancellation can race with dispatch back to the UI after the file was committed.
            return published ?: throw e
        }
    }
}

internal suspend fun writeStream(
    client: OkHttpClient,
    stream: ResolvedStream,
    duration: Long,
    output: OutputStream,
    progress: (Long, Long?) -> Unit,
    refresh: (ResolvedStream.Direct) -> ResolvedStream?,
) {
    val sabr = when (stream) {
        is ResolvedStream.Sabr -> stream
        is ResolvedStream.Direct -> AudioRangeReader(client, stream, 0, null, refresh).use { reader ->
            reader.open() ?: return copyAudio(output, progress, { reader.total }) { reader.read(it, 0, it.size) }
        }
        else -> throw IOException("Audio tidak tersedia")
    }
    val total = sabr.contentLength?.takeIf { it > 0 }
    var bytes = 0L
    sabr.open(0) { if (total == null) 0L else duration * bytes / total }.collect { chunk ->
        currentCoroutineContext().ensureActive()
        output.write(chunk)
        bytes += chunk.size
        progress(bytes, total)
    }
    checkLength(bytes, total)
}

private suspend fun copyAudio(
    output: OutputStream,
    progress: (Long, Long?) -> Unit,
    total: () -> Long?,
    read: (ByteArray) -> Int,
) {
    val buffer = ByteArray(64 * 1024)
    var bytes = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = read(buffer)
        if (count < 0) break
        output.write(buffer, 0, count)
        bytes += count
        progress(bytes, total())
    }
    checkLength(bytes, total())
}

private fun checkLength(bytes: Long, expected: Long?) {
    if (bytes <= 0L || (expected != null && bytes != expected))
        throw PitaError.NotPlayable("Unduhan belum lengkap. Coba lagi.")
}
