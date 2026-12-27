package app.pita

import app.pita.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.net.URI
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal class DesktopSongs(
    private val folder: File,
    client: OkHttpClient = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build(),
) : SongFiles(client, folder) {
    override fun publish(temp: File, track: Track, format: AudioFormat): SavedSong {
        val name = songName(track, format)
        var next = name
        var i = 1
        while (true) {
            val file = File(folder, next)
            try {
                Files.move(temp.toPath(), file.toPath())
                return SavedSong(track, file.toPath().toUri().toASCIIString(), file.name, file.length())
            } catch (_: FileAlreadyExistsException) {
                next = "${name.substringBeforeLast('.')} (${++i}).${format.ext}"
            }
        }
    }

    override suspend fun exists(song: SavedSong) = withContext(Dispatchers.IO) {
        runCatching { File(URI(song.uri)).let { it.isFile && it.length() == song.bytes } }.getOrDefault(false)
    }
}
