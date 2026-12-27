# Pita

Pemutar musik untuk Android dan Windows 11. Satu pita dua sisi mengikat semuanya: lagu di Jelajah, garis waktu, lirik, streak, dan island.

![Jelajah, lirik, streak, dan Ikat di layar ponsel](docs/gambar/android.png)

## Unduh

Semua paket ada di [Releases](https://github.com/rottencheeseyummy/pita/releases/latest).

| Perangkat | Berkas |
|---|---|
| Kebanyakan HP Android | `Pita-1.0.3-arm64-v8a.apk` |
| HP Android 32-bit | `Pita-1.0.3-armeabi-v7a.apk` |
| Tidak yakin jenis HP-nya | `Pita-1.0.3-universal.apk` |
| Windows 11, dengan installer | `Pita-1.0.3.msi` |
| Windows 11, tanpa memasang | `Pita-1.0.3-windows-portable.zip` |

Android akan meminta izin memasang dari luar Play Store. Windows SmartScreen bisa memperingatkan karena installer belum bertanda tangan. Cocokkan berkas dengan `SHA256SUMS.txt` bila ingin memastikan isinya utuh.

![Pemutar dengan lirik per kata di Windows](docs/gambar/windows.png)

## Unduh lagu ke perangkat

1. Buka pemutar dan tekan ikon unduh di samping hati, atau pilih **Unduh lagu** di menu tiga titik.
2. Buka **Koleksi > Unduhan** untuk melihat progres, membatalkan unduhan, atau memutar lagu yang sudah tersimpan. Biarkan Pita terbuka sampai selesai.
3. Buka folder **Music/Pita** di penyimpanan internal Android atau **%USERPROFILE%\\Music\\Pita** di Windows untuk mengakses berkas. Gunakan pengelola berkas untuk menghapusnya.

Pita mendahulukan salinan lokal ketika lagu diputar lagi. Audio tetap dalam format yang diberikan sumber. Daftar unduhan berlaku untuk perangkat ini dan berkas audio tidak disinkronkan ke Drive. Sampul atau lirik daring mungkin masih memerlukan internet.

Ketersediaan unduhan tergantung sumber dan akses lagu. Gunakan fitur ini untuk musik yang boleh kamu simpan. Android 6 sampai 9 meminta izin penyimpanan saat pertama kali menyimpan lagu.

## Yang bisa dilakukan

- Memutar lagu penuh dari Audius, dan musik milikmu sendiri tanpa internet.
- Tetap memutar di latar belakang dan saat layar terkunci, dengan kontrol media sistem.
- Menampilkan lirik sinkron per baris, dan per kata bila datanya ada.
- Menghitung streak mendengarkan, dengan kartu yang bisa dibagikan.
- Menyusun empat lagu di atas foto sendiri lewat **Ikat**.
- Menyinkronkan riwayat lewat Google Drive milik pengguna. Login tidak wajib.

Katalognya **tidak** selengkap Spotify. Lagu label besar umumnya tidak ada di Audius.

## Dokumen

- [Setup, login Google, dan build](docs/SETUP.md)
- [Sumber musik, lisensi, dan batasnya](docs/SUMBER.md)
- [Privasi](docs/PRIVASI.md)
- [Ketentuan penggunaan](docs/KETENTUAN.md)

## Build dari kode

```powershell
.\gradlew :desktopApp:run
```

```powershell
.\gradlew :androidApp:installDebug
```

Perlu JDK 17 dan Android SDK. Tidak ada kunci yang wajib diisi.

## Konsep

"Pita" adalah pita kaset, pita suara, dan pita pengikat. Tiap lagu selalu mendapat satu dari enam warna gulungan (Ceri, Kunyit, Kobalt, Zamrud, Bata, Lila), dan layar pemutar memakai warna itu.

| Tempat | Isi |
|---|---|
| Jelajah | Pita yang merajut lagu dari baris ke baris, dengan label gunting untuk berpindah daftar |
| Cari | Semua sumber sekaligus, dengan status masing-masing |
| Koleksi | Disukai, riwayat, dan berkas di perangkat |
| Streak | Gulungan yang bertambah tiap hari, kalender, dan kartu untuk dibagikan |
| Ikat | Editor empat lagu di atas foto sendiri. Hasilnya bisa dipasang di Jelajah |

Animasi bisa dikurangi di Pengaturan, dan secara bawaan mengikuti setelan sistem.

## Kenapa Kotlin Compose Multiplatform

- Android memakai Media3 langsung, jadi notifikasi, layar kunci, headset, dan audio focus ditangani komponen resmi Android.
- Tampilan dan logika ditulis sekali untuk kedua platform.
- Windows tidak butuh Visual Studio. Audionya lewat DLL Rust kecil yang memakai `MediaPlayer` bawaan Windows, sekaligus menghubungkan kontrol media sistem.

Harganya: aplikasi Windows membawa JVM sendiri, sehingga lebih besar dan lebih boros memori daripada aplikasi native murni.

## Struktur

```
shared/       logika dan tampilan bersama
  provider/   sumber musik (MusicProvider)
  player/     antrean dan pencatat waktu dengar
  lyrics/     LRC, lirik per kata, LRCLIB
  streak/     aturan streak
  data/       SQLite
  account/    sinkron lewat Google Drive
  design/     model Ikat
  ui/         tampilan
androidApp/   paket Android
desktopApp/   paket Windows: jendela, tray, island mengambang
native/       mesin audio Windows (Rust)
```

## Aturan streak

- Satu hari terhitung setelah 10 menit benar-benar mendengarkan. Jeda dan lompat posisi tidak dihitung.
- Hari mengikuti jam perangkat saat lagu diputar dan tidak bergeser setelahnya, walau pindah zona waktu.
- Lagu yang melewati tengah malam dibagi ke dua hari.
- Hari ini yang belum penuh tidak memutus streak. Streak putus bila satu hari penuh terlewat.

## Sinkron dan privasi

- Data disimpan di perangkat. Bila login, salinannya masuk ke folder aplikasi di Google Drive milik pengguna. Tidak ada server Pita.
- Tiap perangkat hanya menulis berkasnya sendiri, lalu semuanya digabung. Penggabungan boleh diulang tanpa menghasilkan duplikat.
- Tanpa internet, catatan menunggu di perangkat dan dikirim saat tersambung lagi.
- Desain Ikat dan foto **tidak** disinkronkan.
- Tidak ada yang dibagikan otomatis. Kartu dan gambar hanya keluar lewat tombol Simpan atau Bagikan.

## Dukungan perangkat

Minimum Android 6 (API 23) dan Windows 11 64-bit. Yang sudah dicoba tercantum di bagian Status.

| Keadaan | Perilaku |
|---|---|
| Di bawah Android 12 | Blur latar foto tidak tersedia, dan aplikasi mengatakannya |
| Android 6 dan 7 | Sertifikat akar Let's Encrypt dibawa sendiri karena sistemnya belum punya |
| Tanpa Google Play services | Login Google tidak tersedia |
| Island di Android | Hanya di dalam aplikasi, di bawah notch. Di luar aplikasi dipakai notifikasi media Android |
| Island di Windows | Jendela kecil di atas layar saat Pita diminimalkan |
| Codec | Mengikuti yang didukung sistem operasi |

## Status

Diperiksa 27 Desember 2026.

**Sudah dicoba dan berfungsi**

- Windows 11, aplikasi terpaket: memutar Audius, kontrol media sistem (putar, jeda, lompat, lagu berikutnya, sampul), dan island mengambang saat diminimalkan.
- Emulator Android API 37, APK rilis: memutar Audius dan berkas lokal, kartu Ikat dengan foto galeri, geser card, simpan PNG, bagikan, pasang di Jelajah, dan keadaan offline.
- Emulator yang sama, APK debug: pencarian, antrean, tetap memutar di latar dan saat layar terkunci, notifikasi media, tombol headset (dikirim lewat ADB), rotasi, dan tema gelap.
- LRCLIB: lirik per baris dan per kata.
- Login Google di Windows, dan pengiriman riwayat ke Drive milik pengguna.
- Pencarian dan halaman artis Audius: datanya dicoba dengan layanan aslinya.
- 42 tes otomatis: lirik, streak, pencatat waktu dengar, antrean, login, sinkron, editor, dan tampilan.

Pengujian di emulator Android dilakukan sebelum paket rilis 1.0.0 dibuat. APK 1.0.0 sendiri belum dijalankan di perangkat.

**Perlu kredensial, belum pernah dicoba dengan layanan aslinya**

- Login Google di Android, dan sinkron antara dua perangkat. Penggabungannya baru diuji dengan Drive tiruan.
- Jamendo.

**Belum diuji**

- HP fisik, headset atau Bluetooth sungguhan, dan panggilan masuk.
- Android selain API 37, termasuk Android 6 yang menjadi batas minimum.
- Pemasangan lewat MSI, menu tray, dan berkas lokal di Windows.
- TalkBack, Narrator, dan pemakaian baterai jangka panjang.

**Keterbatasan yang diketahui**

- Memori aplikasi Windows sekitar 330 MB saat jendela terbuka.
- Installer Windows belum bertanda tangan.

## Lisensi

Belum ada lisensi terbuka untuk kode Pita, jadi hak cipta tetap pada pemiliknya. Font Anybody dan Hanken Grotesk memakai SIL OFL; teksnya ada di [licenses](licenses). Musik, sampul, dan lirik adalah milik pemegang haknya masing-masing.
