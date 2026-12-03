# Eka Corp

Satu aplikasi Android untuk membuka banyak akun Muse (muse.ai)
sekaligus — tiap akun login sendiri-sendiri, dan loginnya tidak
saling menimpa.

Eka Corp adalah versi pengembangan dari proyek Muse Multi-Account
(lihat bagian Kredit), dengan dua perubahan utama: maksimal
**15 akun** dan **foto per akun**.

## Fitur

- **Banyak akun, login terpisah.** Tiap akun punya tempat simpan
  sendiri (proses dan folder data WebView sendiri), jadi cookie
  akun satu tidak menimpa akun lain.
- **Maksimal 15 akun.** Slot akun disiapkan dari awal di
  `AccountRegistry` + `AndroidManifest` + subclass activity di
  `MuseActivity.kt` (`acc_dhy`, `acc_elio`, `acc_myon`,
  `acc_04` … `acc_15`), karena proses Android hanya bisa
  dideklarasikan di Manifest dan tidak bisa dibuat sambil jalan.
- **Foto per akun.** Tahan lama (long-press) kartu akun di menu
  utama, lalu pilih **“Pilih / ganti foto”**. Foto disalin ke
  internal storage aplikasi (`filesDir/account_photos/<slotId>.jpg`)
  dan tampil berbentuk lingkaran di kartu akun, menggantikan
  avatar huruf. Kalau belum ada foto, kartu menampilkan avatar
  huruf seperti biasa. Foto ikut terhapus saat akun dihapus.
- **Nama akun bebas.** Ditulis sendiri saat tambah akun, bisa
  diubah kapan saja lewat long-press kartu akun.
- **Dashboard akun.** Tile ringkasan, badge status, mini-stat,
  bar sisa token, dan aksi cepat per kartu (diwarisi dari proyek
  asal).
- **Notifikasi saat Muse selesai menjawab**, per akun.
- **Download file** dari chat ke folder Downloads.
- **Cek update** manual dan otomatis dari rilis GitHub repo ini
  (lihat “Ganti USERNAME” di bawah).

## Download dan cara pasang

Ambil APK terbaru dari halaman **Releases** repo ini, lalu pasang
seperti aplikasi biasa. Kalau HP minta izin “instal dari sumber
tidak dikenal”, izinkan untuk browser yang dipakai.

Syarat: Android 9 ke atas (`minSdk 28`, batas bawah
`WebView.setDataDirectorySuffix()`).

## Build lewat GitHub Actions

Repo ini dibangun otomatis oleh workflow
`.github/workflows/build-apk.yml`:

1. Push ke branch `main` (untuk perubahan di `app/**`,
   `build.gradle`, `settings.gradle`, atau workflow itu sendiri),
   atau jalankan manual lewat **Actions → Build Eka Corp APK →
   Run workflow**.
2. Workflow menyiapkan Java 17 dan Android SDK, membangun APK
   release dengan `./gradlew assembleRelease`, dan mengunggahnya
   sebagai artifact bernama **EkaCorp-apk**.

### Secrets yang dibutuhkan

APK release ditandatangani keystore tetap supaya update bisa
ditimpa tanpa login ulang. Buat satu keystore release, lalu isi
di **Settings → Secrets and variables → Actions** repo ini:

| Secret | Isi |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Isi file keystore (`.keystore` / `.jks`) dalam base64 |
| `ANDROID_KEYSTORE_PASSWORD` | Password keystore |
| `ANDROID_KEY_ALIAS` | Alias kunci di dalam keystore |
| `ANDROID_KEY_PASSWORD` | Password kunci |

Jangan pernah commit file keystore atau `keystore.properties`
ke repo. Tanpa secrets ini, workflow tetap membangun APK, tapi
hasilnya tidak tertandatangani dengan keystore tetap.

## Ganti USERNAME

Fitur cek update membaca rilis terbaru dari GitHub API. Sebelum
rilis pertama, ganti placeholder `USERNAME` di
`app/src/main/java/com/masdien/musemulti/UpdateChecker.kt`:

```text
https://api.github.com/repos/USERNAME/eka-corp/releases/latest
```

menjadi username GitHub pemilik repo ini, misalnya:

```text
https://api.github.com/repos/<username-pak-bos>/eka-corp/releases/latest
```

Kalau tidak diganti, cek update akan gagal diam-diam (aplikasi
tetap jalan normal, hanya tidak menemukan update).

## Catatan teknis

- `applicationId` aplikasi ini adalah `com.ekacorp.muse`, jadi
  Eka Corp bisa terpasang berdampingan dengan aplikasi asal.
- Namespace dan package internal Kotlin **sengaja tetap**
  `com.masdien.musemulti` (warisan proyek asal) supaya perubahan
  tetap kecil dan tidak merusak referensi antar-file. Yang
  menjadi identitas aplikasi bagi Android dan pengguna adalah
  `applicationId` + nama aplikasi **Eka Corp**.
- Versi awal Eka Corp: `versionName 0.1`, `versionCode 1`.
- Tiap akun yang terbuka memakai RAM sekitar 80–150 MB; membuka
  banyak akun sekaligus tentu lebih berat.
- Ini pembungkus web muse.ai, bukan aplikasi resmi Muse.
  Pembacaan sisa token dan deteksi selesai-menjawab bersifat
  best-effort mengikuti tampilan muse.ai.

## Kredit

Proyek ini berdasarkan **Muse Multi-Account** oleh
sansandyy162-stack:
https://github.com/sansandyy162-stack/muse-multi-account
— dipelajari dari rilis v0.22 dan source di repo tersebut, lalu
dikembangkan menjadi Eka Corp dengan batas 15 akun dan foto
per akun.
