package app.pita.ui

import androidx.compose.runtime.*
import app.pita.AppGraph
import app.pita.core.*
import app.pita.design.BundleDesign
import app.pita.lyrics.*
import app.pita.provider.*
import kotlinx.coroutines.*

enum class Place(val label: String) { Explore("Jelajah"), Search("Cari"), Library("Koleksi"), Streak("Streak"), Bundle("Ikat") }
enum class PlayerTab(val label: String) { Song("Lagu"), Lyrics("Lirik"), Queue("Antrean") }

sealed interface Sheet {
    data class Detail(val track: Track) : Sheet
    data class Artist(val artist: app.pita.core.Artist) : Sheet
    data object Settings : Sheet
    data class PickTrack(val slot: Int, val onPick: (Track) -> Unit) : Sheet
}

class ShelfState(val shelf: Shelf, private val provider: MusicProvider, private val scope: CoroutineScope) {
    var tracks by mutableStateOf<List<Track>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var offset = 0; private var end = false

    fun more() {
        if (loading || end || error != null) return
        loading = true
        scope.launch {
            try {
                val page = provider.shelf(shelf.id, offset)
                offset += MusicProvider.PAGE; end = page.isEmpty() || offset >= 240
                val seen = tracks.mapTo(HashSet()) { it.key }
                tracks = tracks + page.filter { it.key !in seen }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.friendly() }
            finally { loading = false }
        }
    }
    fun retry() { error = null; more() }
}

@Stable
class PitaModel(val graph: AppGraph) {
    private val scope = graph.scope
    val player get() = graph.player
    var place by mutableStateOf(Place.Explore)
    var playerOpen by mutableStateOf(false)
    var playerTab by mutableStateOf(PlayerTab.Song)
    var sheet by mutableStateOf<Sheet?>(null)
    var editing by mutableStateOf<BundleDesign?>(null)
    var toast by mutableStateOf<String?>(null); private set
    private var toastJob: Job? = null

    val shelves: List<ShelfState> = graph.providers.providers.flatMap { p -> p.shelves.map { ShelfState(it, p, scope) } }
    var shelfIndex by mutableStateOf(0)

    var designs by mutableStateOf<List<BundleDesign>>(emptyList()); private set
    val pinned get() = designs.firstOrNull { it.id == graph.settings.value.pinnedDesign }

    var query by mutableStateOf("")
    var results by mutableStateOf<List<SearchSection>?>(null); private set
    var searching by mutableStateOf(false); private set
    private var searchJob: Job? = null

    var lyrics by mutableStateOf<LyricsState>(LyricsState.Loading); private set
    private var lyricsKey: String? = null
    private var lyricsJob: Job? = null

    var artistProfile by mutableStateOf<ArtistProfile?>(null); private set
    var artistLoading by mutableStateOf(false); private set
    var artistError by mutableStateOf<String?>(null); private set
    private var artistJob: Job? = null

    fun openArtist(artist: Artist) {
        sheet = Sheet.Artist(artist)
        artistJob?.cancel()
        artistProfile = null
        artistError = null
        artistLoading = true
        artistJob = scope.launch {
            try {
                val p = graph.providers.byId(artist.provider)?.artistProfile(artist.id)
                if (p == null) artistError = "Halaman artis tidak ditemukan."
                else artistProfile = p
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                artistError = e.friendly()
            } finally {
                artistLoading = false
            }
        }
    }

    fun openArtistOf(track: Track) {
        val aid = track.artistId ?: return
        openArtist(Artist(provider = track.provider, id = aid, name = track.artist, artwork = track.artwork))
    }

    // Disimpan di sini, bukan di layar: login berlangsung di browser dan harus bertahan walau Pengaturan ditutup.
    var signingIn by mutableStateOf(false); private set
    var signInError by mutableStateOf<String?>(null); private set
    var adoptable by mutableStateOf(0)
    private var signInJob: Job? = null

    fun signIn() {
        if (signingIn) return
        signingIn = true; signInError = null
        signInJob = scope.launch {
            try {
                adoptable = graph.account.signIn()
                if (adoptable == 0) say("Masuk sebagai ${graph.account.account.value?.name}.")
            } catch (e: CancellationException) { throw e } catch (e: Exception) { signInError = e.friendly() } finally { signingIn = false }
        }
    }
    fun cancelSignIn() { signInJob?.cancel() }

    init { scope.launch { loadDesigns() } }

    fun say(text: String?) {
        if (text == null) return
        toastJob?.cancel(); toast = text
        toastJob = scope.launch { delay(4200); toast = null }
    }

    /** Menutup lapisan teratas. False bila tidak ada yang bisa ditutup. */
    fun back(): Boolean {
        when {
            sheet != null -> sheet = null
            playerOpen && playerTab != PlayerTab.Song -> playerTab = PlayerTab.Song
            playerOpen -> playerOpen = false
            editing != null -> closeEditor()
            place != Place.Explore -> place = Place.Explore
            else -> return false
        }
        return true
    }
    val canGoBack get() = sheet != null || playerOpen || editing != null || place != Place.Explore

    fun play(tracks: List<Track>, at: Int = 0) { if (tracks.isNotEmpty()) player.play(tracks, at) }

    fun search(q: String, now: Boolean = false) {
        query = q; searchJob?.cancel()
        if (q.isBlank()) { results = null; searching = false; return }
        searchJob = scope.launch {
            if (!now) delay(380)
            searching = true
            try { results = graph.providers.search(q.trim()) } finally { searching = false }
        }
    }

    fun loadLyrics(track: Track?, force: Boolean = false) {
        if (track == null || (track.key == lyricsKey && !force)) return
        lyricsKey = track.key; lyrics = LyricsState.Loading; lyricsJob?.cancel()
        lyricsJob = scope.launch { lyrics = graph.lyrics.load(track, graph.settings.value.onlineLyrics) }
    }
    fun saveLyrics(track: Track, l: Lyrics) { scope.launch { graph.lyrics.saveUser(track, l); if (lyricsKey == track.key) lyrics = LyricsState.Ready(l.copy(source = "Dibuat olehmu")) } }
    fun resetLyrics(track: Track) { scope.launch { graph.lyrics.reset(track); loadLyrics(track, true) } }

    suspend fun loadDesigns() { designs = graph.store.designs().mapNotNull { (_, b) -> runCatching { PitaJson.decodeFromString(BundleDesign.serializer(), b) }.getOrNull() } }
    fun saveDesign(d: BundleDesign, pin: Boolean? = null) {
        scope.launch {
            graph.store.putDesign(d.id, PitaJson.encodeToString(BundleDesign.serializer(), d), graph.now()); loadDesigns()
            if (pin != null) graph.update { it.copy(pinnedDesign = if (pin) d.id else it.pinnedDesign.takeIf { p -> p != d.id }) }
        }
    }
    fun deleteDesign(id: String) { scope.launch { graph.store.deleteDesign(id); graph.update { if (it.pinnedDesign == id) it.copy(pinnedDesign = null) else it }; loadDesigns() } }
    /** Editor tidak membuang pekerjaan: menutup berarti menyimpan. */
    fun closeEditor() { editing?.let { d -> if (d.tracks.isNotEmpty() || d.photo != null) saveDesign(d) }; editing = null }

    fun run(block: suspend () -> Unit) = scope.launch { try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { say(e.friendly()) } }
}
