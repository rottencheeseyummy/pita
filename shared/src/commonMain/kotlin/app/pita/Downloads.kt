package app.pita

import app.pita.core.*
import app.pita.data.Store
import app.pita.provider.ProviderRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** Saved audio is device-wide. Keep paths out of account history and liked-track metadata. */
@Serializable
data class SavedSong(val track: Track, val uri: String, val name: String, val bytes: Long)

interface SongStorage {
    suspend fun save(track: Track, providers: ProviderRegistry, progress: (Long, Long?) -> Unit): SavedSong
    suspend fun exists(song: SavedSong): Boolean
}

data class Transfer(val track: Track, val label: String = "Menunggu", val percent: Int? = null)

class Downloads(
    private val scope: CoroutineScope,
    private val store: Store,
    private val providers: ProviderRegistry,
    private val storage: SongStorage,
) {
    private val queue = Mutex()
    private val index = Mutex()
    private val jobs = mutableMapOf<String, Job>()
    private val _songs = MutableStateFlow<Map<String, SavedSong>>(emptyMap())
    val songs = _songs.asStateFlow()
    private val _active = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    val active = _active.asStateFlow()
    fun uri(track: Track) = songs.value[track.key]?.uri

    suspend fun restore() = index.withLock {
        val json = store.get("downloads") ?: return@withLock
        val list = runCatching { PitaJson.decodeFromString<List<SavedSong>>(json) }.getOrNull() ?: return@withLock
        _songs.value = list.associateBy { it.track.key }
    }

    suspend fun refresh() {
        val missing = songs.value.values.filterNot { storage.exists(it) }
        if (missing.isNotEmpty()) index.withLock {
            // Leave the persisted index intact if the storage volume is temporarily unmounted.
            _songs.update { saved -> saved.filterValues { it !in missing } }
        }
    }

    fun start(track: Track, message: (String) -> Unit) {
        val key = track.key
        if (!track.canDownload || key in jobs) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                queue.withLock {
                    if (songs.value[key]?.let { storage.exists(it) } == true) {
                        message("Sudah tersimpan di Music/Pita.")
                        return@withLock
                    }
                    fun report(transfer: Transfer) = _active.update { it + (key to transfer) }
                    report(Transfer(track, "Menyiapkan..."))
                    val song = storage.save(track, providers) { bytes, total ->
                        val pct = total?.takeIf { it > 0 }?.let { (bytes * 100 / it).coerceIn(0, 99).toInt() }
                        report(Transfer(track, pct?.let { "$it%" } ?: "${bytes / 1024} KB", pct))
                    }
                    withContext(NonCancellable) {
                        index.withLock {
                            val next = linkedMapOf(key to song).apply { putAll(songs.value - key) }
                            store.put("downloads", PitaJson.encodeToString(next.values.toList()))
                            _songs.value = next
                        }
                    }
                    message("Tersimpan di Music/Pita - ${track.title}")
                }
            } catch (e: CancellationException) {
                message("Unduhan dibatalkan.")
                throw e
            } catch (e: PitaError) {
                message(e.message.orEmpty())
            } catch (_: Exception) {
                message("Unduhan gagal. Periksa koneksi dan ruang penyimpanan, lalu coba lagi.")
            }
        }
        jobs[key] = job
        job.invokeOnCompletion {
            jobs.remove(key)
            _active.update { it - key }
        }
        _active.update { it + (key to Transfer(track)) }
        job.start()
    }

    fun cancel(track: Track) { jobs[track.key]?.cancel() }
}
