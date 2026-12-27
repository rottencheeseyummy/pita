# Setup dan konfigurasi

Tanpa konfigurasi apa pun, Pita sudah bisa memutar lagu dari Audius dan berkas lokal, mencari lirik di LRCLIB, menghitung streak, dan membuat Ikat. Bagian 3 dan 4 hanya untuk login Google dan Jamendo.

## 1. Alat yang diperlukan

| Alat | Versi yang dipakai | Untuk |
|---|---|---|
| JDK | 17 | Semua build |
| Android SDK | platform 37 | APK |
| Rust | toolchain `x86_64-pc-windows-gnu` | Hanya bila mengubah `native/` |

Isi lokasi SDK di `local.properties` (tidak ikut git):

```
sdk.dir=C\:\\Users\\NAMA\\AppData\\Local\\Android\\Sdk
```

Gradle diunduh sendiri oleh `gradlew`. WiX, pembuat installer Windows, juga diunduh sendiri oleh plugin Compose.

## 2. Menjalankan dan membuat paket

Jalankan dari folder proyek di PowerShell. Bila `java` bawaan bukan versi 17:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot"
```

| Tujuan | Perintah |
|---|---|
| Menjalankan di Windows | `.\gradlew :desktopApp:run` |
| Installer Windows | `.\gradlew :desktopApp:packageMsi` |
| Folder portabel Windows | `.\gradlew :desktopApp:createDistributable` |
| Memasang ke HP lewat USB | `.\gradlew :androidApp:installDebug` |
| APK rilis | `.\gradlew :androidApp:assembleRelease` |
| Tes | `.\gradlew :shared:jvmTest` |
| Tes ditambah gambar tiap layar | `.\gradlew :shared:jvmTest "-Ppita.screens=1"` (perlu internet, hasil di `shared/build/screens`) |

Untuk membangun ulang mesin audio Windows setelah mengubah Rust, jalankan `.\gradlew :desktopApp:copyNative`. Tanpa Rust, build memakai `pita_engine.dll` yang sudah ada di `desktopApp/appResources`.

### Tanda tangan APK

Tanpa `keystore.properties`, APK rilis ditandatangani kunci debug. Itu cukup untuk dipasang sendiri, tetapi tidak diterima Play Store. Untuk kunci sendiri:

```powershell
keytool -genkeypair -v -keystore pita-release.jks -alias pita -keyalg RSA -keysize 4096 -validity 10000
```

Lalu buat `keystore.properties` di folder proyek (sudah ada di `.gitignore`):

```
storeFile=pita-release.jks
storePassword=...
keyAlias=pita
keyPassword=...
```

Simpan cadangan berkas `.jks`. Bila hilang, aplikasi yang sudah terpasang tidak bisa diperbarui.

## 3. Login Google dan sinkron

Pita tidak punya server. Riwayat, streak, dan lagu disukai disimpan di folder aplikasi tersembunyi pada Google Drive milik pengguna. Pita hanya meminta izin `drive.appdata`, jadi berkas Drive lain tidak bisa dibaca.

1. Buka [Google Cloud Console](https://console.cloud.google.com/) dan buat satu project. Android dan Windows **harus** memakai project yang sama. Kalau berbeda, keduanya mendapat folder terpisah dan tidak akan tersinkron.
2. Aktifkan **Google Drive API** di *APIs & Services > Library*.
3. Isi *Google Auth Platform* (layar persetujuan). Tambahkan scope `.../auth/drive.appdata`, lalu tambahkan akun sendiri sebagai *test user*.
4. **Windows**: buat OAuth client bertipe *Desktop app*. Salin client secret saat itu juga, karena Google hanya menampilkannya sekali. Bila terlewat, buat secret baru lewat *Add Secret*.
5. **Android**: buat OAuth client bertipe *Android* dengan package `app.pita.music` dan SHA-1 dari kunci yang menandatangani APK. Lihat SHA-1 dengan:

   ```powershell
   .\gradlew :androidApp:signingReport
   ```

   Kunci debug dan kunci rilis punya SHA-1 berbeda. Buat satu client untuk masing-masing.
6. Salin `pita.local.properties.example` menjadi `pita.local.properties`, lalu isi:

   ```
   google.desktop.clientId=....apps.googleusercontent.com
   google.desktop.clientSecret=....
   google.android.enabled=true
   ```

7. Build ulang kedua aplikasi.

Yang perlu diketahui:

- Selama project berstatus *Testing*, token Windows kedaluwarsa setelah 7 hari dan harus login lagi. Ubah ke *In production* untuk menghilangkannya.
- `clientSecret` tidak pernah ada di kode sumber, tetapi ikut masuk ke aplikasi Windows hasil build. Google memang memperlakukan secret client desktop sebagai bukan rahasia, dan pengamannya di sini PKCE. Jangan pernah menaruh secret client bertipe *Web* di sini.
- Refresh token Windows dienkripsi dengan DPAPI, jadi hanya terbaca oleh akun Windows yang sama. Di Android token dikelola Play services, dan Pita tidak menyimpannya.
- HP tanpa Google Play services tidak bisa login. Fitur lain tetap jalan.

## 4. Jamendo

1. Daftar di [devportal.jamendo.com](https://devportal.jamendo.com) dan buat aplikasi.
2. Isi `jamendo.clientId=` di `pita.local.properties`, lalu build ulang.

Kunci gratis Jamendo hanya untuk pemakaian non-komersial.

## 5. Sebelum dibagikan ke orang lain

- Isi `app.contactUrl` dengan halaman proyekmu. LRCLIB meminta aplikasi memperkenalkan diri lewat User-Agent.
- Siapkan halaman kebijakan privasi. Audius dan verifikasi Google memintanya.
- Baca [SUMBER.md](SUMBER.md) tentang batas tiap sumber musik.
- Tandatangani installer Windows. Tanpa sertifikat, SmartScreen akan memperingatkan pengguna.
- Periksa ketersediaan nama "Pita" sebagai merek. Ini belum diperiksa.
