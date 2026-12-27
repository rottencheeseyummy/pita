# Sumber musik dan lirik

Ringkasan ini dibuat dari dokumentasi resmi yang dibaca pada Desember 2026. Syarat bisa berubah dan ini bukan nasihat hukum.

## Yang dipakai

| Sumber | Isi | Kunci | Batas |
|---|---|---|---|
| **YouTube Music (InnerTubeX)** | Katalog lengkap lagu, artis, tangga lagu, halaman artis, dan lirik cadangan lewat library [InnerTubeX](https://github.com/MetrolistGroup/innertubex) (`v0.14.0`, ekosistem MetrolistGroup/Metrolist) | Tidak perlu | Berlisensi **GPL-3.0**. Menggunakan API internal YouTube Music yang dapat berubah sewaktu-waktu dan memiliki batas ketentuan layanan YouTube. |
| **Audius** | Lagu penuh yang diunggah artisnya sendiri | Tidak perlu | Bukan katalog label besar. Lagu berbayar atau terkunci disaring. Syarat API hanya mengizinkan cache per sesi, jadi Pita tidak menyimpan audio atau sampulnya di disk. |
| **Jamendo** | Musik berlisensi Creative Commons | Perlu client ID | Non-komersial. Lisensi dan tautan asal ditampilkan di detail lagu. |
| **Berkas lokal** | Musik milik pengguna | Tidak perlu | Android membaca MediaStore, Windows membaca folder pilihan pengguna. |
| **LRCLIB** | Lirik biasa, per baris, dan sebagian per kata | Tidak perlu | Dari komunitas. Banyak lagu Audius tidak ada di sana. Judul, artis, dan durasi dikirim ke LRCLIB, dan bisa dimatikan di Pengaturan. |

Artinya katalog Pita **tidak** selengkap Spotify. Lagu terbaru dari label besar tidak ada, kecuali pengguna punya berkasnya.

## Yang diperiksa tetapi tidak dipakai

| Referensi | Alasan |
|---|---|
| **YouTube / YouTube Music** | Kebijakan developer YouTube melarang memisahkan audio dari video, memutar di latar belakang, dan menyimpan salinan. Tiga hal itu inti dari aplikasi ini. |
| **Metrolist** | GPL-3.0: memakai kodenya mewajibkan Pita ikut GPL-3.0. Sumbernya juga YouTube Music. Tidak ada kodenya yang disalin. |
| **YouTube.js, ytmusicapi, InnerTubeX** | Library tidak resmi yang memakai API internal. Lisensi librarynya tidak memberi hak atas musiknya. |
| **SDK Audius** | Untuk JavaScript. Pita memanggil REST API resmi yang sama secara langsung. |

## Menambah sumber

Buat kelas yang memenuhi `MusicProvider` di [Providers.kt](../shared/src/commonMain/kotlin/app/pita/provider/Providers.kt), lalu daftarkan di `ProviderRegistry.default`. Tampilan, antrean, streak, dan sinkron tidak perlu diubah. `ProviderStatus` membuat sumber yang belum dikonfigurasi tampil apa adanya di aplikasi.

## Rujukan

- [YouTube API Services Developer Policies](https://developers.google.com/youtube/terms/developer-policies)
- [Audius API Terms](https://audius.co/legal/api-terms) dan [dokumentasi API](https://docs.audius.org/api)
- [Jamendo API Terms](https://devportal.jamendo.com/api_terms_of_use)
- [LRCLIB](https://lrclib.net/docs)
