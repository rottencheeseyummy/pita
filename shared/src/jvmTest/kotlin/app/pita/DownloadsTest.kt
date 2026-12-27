package app.pita

import app.pita.core.*
import app.pita.data.Store
import app.pita.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.test.*

class DownloadsTest {
    private val registry = ProviderRegistry(emptyList())
    private val song = Track("audius", "xyz", "../Demo: track?", "Pita", downloadAllowed = true)
    private val mp3 = "ID3".toByteArray() + ByteArray(140000) { it.toByte() }

    private fun mock(bytes: ByteArray, code: Int = 200, check: (Request) -> Unit = {}) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            check(req)
            Response.Builder().request(req).code(code).protocol(Protocol.HTTP_1_1)
                .message("mock").body(bytes.toResponseBody()).build()
        }.build()

    private fun storageTest(block: suspend CoroutineScope.(File) -> Unit) = runBlocking {
        val folder = Files.createTempDirectory("pita-download-").toFile()
        try { block(folder) } finally { folder.deleteRecursively() }
    }

    @Test fun savesWithoutOverwritingAndDetectsRemoval() = storageTest { dir ->
        val requests = mutableListOf<String>()
        val storage = DesktopSongs(dir, mock(mp3) { requests += it.url.encodedPath })
        val first = storage.save(song, registry) { _, _ -> }
        val second = storage.save(song.copy(id = "abc"), registry) { _, _ -> }
        assertEquals(listOf("/v1/tracks/xyz/download", "/v1/tracks/abc/download"), requests)
        assertNotEquals(first.name, second.name)
        assertTrue(storage.exists(first))
        val file = File(URI(first.uri))
        assertEquals(dir.canonicalFile, file.canonicalFile.parentFile)
        assertContentEquals(mp3, file.readBytes())
        assertTrue(file.delete())
        assertFalse(storage.exists(first))
        assertTrue(storage.exists(second))
    }

    @Test fun incompleteAndRejectedDownloadsLeaveNoFiles() = storageTest { dir ->
        for (client in listOf(mock(mp3, 403), mock("<html>No file</html>".toByteArray()), mock(byteArrayOf()))) {
            assertFailsWith<Exception> { DesktopSongs(dir, client).save(song, registry) { _, _ -> } }
        }
        assertFailsWith<CancellationException> {
            DesktopSongs(dir, mock(mp3)).save(song, registry) { _, _ -> throw CancellationException() }
        }
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun downloadsSurviveRestartWithoutDuplicateRequests() = storageTest { dir ->
        var calls = 0
        val storage = DesktopSongs(dir, mock(mp3) { calls++ })
        val db = Store(File(dir, "test.db").path)
        try {
            val downloads = Downloads(this, db, registry, storage)
            downloads.start(song) {}
            downloads.start(song) {}
            withTimeout(5000) { downloads.active.first { it.isEmpty() } }
            val restored = Downloads(this, db, registry, storage)
            restored.restore()
            assertNotNull(restored.uri(song))
            assertEquals(downloads.uri(song), restored.uri(song))
            restored.start(song) {}
            withTimeout(5000) { restored.active.first { it.isEmpty() } }
            assertEquals(1, calls)
            File(URI(restored.uri(song)!!)).delete()
            restored.refresh()
            assertNull(restored.uri(song))
        } finally { db.close() }
    }

    @Test fun restrictedOrLocalSongsCannotStartNetworkRequests() = storageTest { dir ->
        val storage = DesktopSongs(dir, mock(mp3) { fail("Unexpected request") })
        for (track in listOf(song.copy(downloadAllowed = false), song.copy(provider = "local"))) {
            assertFailsWith<PitaError.NotPlayable> { storage.save(track, registry) { _, _ -> } }
        }
        val jamendo = JamendoProvider.parse("""{"results":[{"id":"1","name":"demo","audio":"url","audiodownload":"file","audiodownload_allowed":false}]}""")
        assertFalse(jamendo.single().canDownload)
        val audius = AudiusProvider.parse("""{"data":[{"id":"1","title":"demo","access":{"download":true}},{"id":"2","title":"demo","is_download_gated":true,"is_downloadable":true}]}""")
        assertEquals(listOf(true, false), audius.map { it.canDownload })
    }

    @Test fun directAndSabrWriteExactBytesAndRejectTruncation() = runBlocking {
        val sabr = ResolvedStream.Sabr(contentLength = mp3.size.toLong()) { _, _ -> flowOf(mp3) }
        val direct = ResolvedStream.Direct("https://example.invalid/audio", contentLength = mp3.size.toLong())
        for (stream in listOf(direct, sabr)) {
            val output = ByteArrayOutputStream()
            var written = 0L
            writeStream(mock(mp3), stream, 90000, output, { n, _ -> written = n }) { null }
            assertContentEquals(mp3, output.toByteArray())
            assertEquals(mp3.size.toLong(), written)
        }
        assertFailsWith<PitaError.NotPlayable> {
            writeStream(mock(mp3), sabr.copy(contentLength = 9999999), 0, ByteArrayOutputStream(), { _, _ -> }) { null }
        }
        Unit
    }

    @Test fun cancellingBeforeWorkerStartsReleasesQueueSlot() = storageTest { dir ->
        val db = Store(":memory:")
        try {
            val downloads = Downloads(this, db, registry, DesktopSongs(dir, mock(mp3)))
            downloads.start(song) {}
            downloads.cancel(song)
            withTimeout(3000) { downloads.active.first { it.isEmpty() } }
            assertTrue(dir.listFiles()!!.isEmpty())
            downloads.start(song) {}
            withTimeout(3000) { downloads.active.first { it.isEmpty() } }
            assertNotNull(downloads.uri(song))
        } finally { db.close() }
    }

    @Test fun fileFormatComesFromBytes() = storageTest { dir ->
        val file = File(dir, "sample.part")
        for ((ext, head) in mapOf("m4a" to "....ftypM4A ", "flac" to "fLaC", "ogg" to "OggS", "wav" to "RIFF....WAVE")) {
            file.writeBytes(head.toByteArray() + ByteArray(100))
            assertEquals(ext, file.audioFormat().ext)
        }
        file.writeBytes(byteArrayOf(26, 69, -33, -93) + ByteArray(100))
        assertEquals("webm", file.audioFormat().ext)
    }
}
