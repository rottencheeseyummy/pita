package app.pita

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.pita.core.PitaError
import app.pita.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.URI

@Suppress("DEPRECATION")
private fun musicDir() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Pita")

internal class AndroidSongs(
    private val ctx: Context,
    private val bridge: ActivityBridge,
    client: OkHttpClient,
) : SongFiles(client, if (Build.VERSION.SDK_INT >= 29) File(ctx.cacheDir, "downloads") else musicDir()) {
    override suspend fun requestAccess() {
        if (Build.VERSION.SDK_INT < 29) {
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(ctx, permission) != PackageManager.PERMISSION_GRANTED &&
                !bridge.permission(permission)) throw PitaError.NeedsConfig("Berikan izin penyimpanan untuk mengunduh lagu.")
        }
    }

    override fun publish(temp: File, track: Track, format: AudioFormat): SavedSong {
        if (Build.VERSION.SDK_INT < 29) {
            val saved = publishFile(temp, track, format)
            MediaScannerConnection.scanFile(ctx, arrayOf(File(URI(saved.uri)).path), arrayOf(format.mime), null)
            return saved
        }
        val resolver = ctx.contentResolver
        val name = songName(track, format)
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, format.mime)
            put(MediaStore.Audio.Media.TITLE, track.title)
            put(MediaStore.Audio.Media.ARTIST, track.artist)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Pita/")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore menolak berkas")
        try {
            val target = resolver.openOutputStream(uri) ?: throw IOException("Berkas tidak bisa ditulis")
            target.use { out -> temp.inputStream().use { it.copyTo(out) } }
            val actual = resolver.query(uri, arrayOf(MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) throw IOException("Gagal menyimpan berkas")
            return SavedSong(track, uri.toString(), actual, temp.length())
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    override suspend fun exists(song: SavedSong) = withContext(Dispatchers.IO) {
        runCatching {
            if (song.uri.startsWith("file:")) File(URI(song.uri)).length() == song.bytes
            else ctx.contentResolver.openAssetFileDescriptor(Uri.parse(song.uri), "r")?.use {
                it.length < 0 || it.length == song.bytes
            } == true
        }.getOrDefault(false)
    }
}
