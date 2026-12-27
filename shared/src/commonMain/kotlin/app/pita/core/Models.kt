package app.pita.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val PitaJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

/** Satu lagu dari provider mana pun. `key` stabil lintas perangkat (kecuali berkas lokal). */
@Serializable
data class Track(
    val provider: String,
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val artwork: String? = null,
    val artworkLarge: String? = null,
    val durationMs: Long = 0,
    val genre: String? = null,
    val mood: String? = null,
    val plays: Long? = null,
    val released: String? = null,
    val description: String? = null,
    val permalink: String? = null,
    val license: String? = null,
    /** URI audio langsung bila provider memberikannya di metadata (Jamendo, berkas lokal). */
    val audioUri: String? = null,
    /** ID halaman artis pada provider bila tersedia (mis. YouTube Music channel/browseId). */
    val artistId: String? = null,
    val downloadAllowed: Boolean = false,
) {
    val key: String get() = "$provider:$id"
    val canDownload: Boolean get() = provider == "ytmusic" || (downloadAllowed && (provider == "jamendo" || provider == "audius"))
}

/** Ringkasan artis dari provider untuk pencarian dan kartu artis. */
@Serializable
data class Artist(
    val provider: String,
    val id: String,
    val name: String,
    val artwork: String? = null,
    val subtitle: String? = null,
) {
    val key: String get() = "$provider:$id"
}

/** Detail halaman artis beserta daftar lagu yang bisa langsung diputar. */
data class ArtistProfile(
    val artist: Artist,
    val description: String? = null,
    val subscribers: String? = null,
    val tracks: List<Track> = emptyList(),
)

/** Kesalahan yang bisa dijelaskan ke pengguna. Pesan ditulis untuk dibaca, bukan untuk log. */
sealed class PitaError(message: String) : Exception(message) {
    class Offline : PitaError("Tidak ada koneksi. Periksa internet, lalu coba lagi.")
    class RateLimited(val retryAfterSec: Long) : PitaError("Server sedang membatasi permintaan. Coba lagi dalam $retryAfterSec detik.")
    class Server(val code: Int) : PitaError("Server musik bermasalah (kode $code). Coba lagi sebentar lagi.")
    class NeedsConfig(what: String) : PitaError(what)
    class NotPlayable(why: String) : PitaError(why)
    class SignInExpired : PitaError("Sesi Google berakhir. Masuk lagi untuk melanjutkan sinkronisasi.")
}

fun Throwable.friendly(): String = when (this) {
    is PitaError -> message!!
    else -> "Ada yang gagal: ${message?.take(120) ?: this::class.simpleName}"
}

fun formatTime(ms: Long): String {
    val s = (ms.coerceAtLeast(0)) / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = (s % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
}

/** Hash yang sama di semua platform, dipakai untuk memilih warna pita sebuah lagu. */
fun stableHash(s: String): Int {
    var h = 0x811C9DC5.toInt()
    for (c in s) { h = h xor c.code; h *= 0x01000193 }
    return h and 0x7FFFFFFF
}
