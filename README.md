# Maglev: catatan perbaikan unduhan HLS (HTTP 401 pada segmen)

Dokumen ini mencatat masalah, penyebab terbukti, solusi permanen, dan semua log yang dipakai sebagai bukti.
Nama host dan ID video di log diganti placeholder (`<host-playlist>`, `<host-segmen>`, `<id>`); token tidak pernah dicatat.

## Ringkasan

| | |
|---|---|
| Gejala | Playlist terbuka (HTTP 200), tetapi semua segmen ditolak HTTP 401, baik di Analyst maupun saat unduh |
| Penyebab (terbukti) | Token `t` dan `pm` hanya ada di query playlist. Segmen ada di host CDN lain **tanpa query**, jadi server segmen menolak (nginx: "401 Authorization Required") |
| Solusi permanen | Host yang disebut playlist yang sudah terbuka boleh menerima query token playlist, hanya setelah permintaan polos ditolak 401/403 (`TokenCarry.adopt`) |
| Bukti | Log Fix #4 di bawah: hanya varian "query token dari playlist" yang HTTP 200, 7 varian header/cookie lain tetap 401 |

## Solusi (kode)

`app/src/main/java/com/maglev/hls/TokenCarry.kt`

- `adopt(playlistUrl, uris)`: mendaftarkan host segmen/kunci/init yang tertulis di media playlist sebagai host milik penyedia yang sama, dengan induk = URL playlist yang berhasil dibuka (membawa query `t`, `pm`).
- `intercept`: permintaan polos dikirim dulu. Kalau dibalas 401/403, diulang dengan parameter induk yang belum ada. Host yang terbukti butuh token dicatat (`needing`) supaya permintaan berikutnya langsung membawa token.
- Aturan keamanan: token hanya dikirim ke host yang **disebut playlist yang sah** dan hanya setelah 401/403. Host lain tidak pernah menerimanya.

Dipanggil dari `HlsDownloadManager.kt`:

- `loadPlan` (unduhan sungguhan): video dan audio, sebelum `verifyMedia`.
- `analyze` (Analyst): sebelum pengecekan segmen, supaya laporan sama dengan perilaku unduhan.

## Alat diagnosis yang ditambahkan

- **🩺 Fix** (tombol kiri bawah Manager unduhan)
  - 🧪 *Uji otomatis segmen*: segmen #1 dicoba dengan beberapa variasi (dengan/tanpa Range, tanpa Origin, tanpa Referer/Origin, Referer = asal playlist, cookie WebView, query token playlist, header kandidat lain). Laporan menyebut variasi yang diterima dan menawarkan Unduh.
  - 🔴 *Log live pemutar*: mencatat apa yang benar-benar dikirim dan diterima pemutar di WebView (header, nama cookie, nama query, kode jawaban), dengan ringkasan per host (sukses terakhir vs ditolak terakhir). Kredensial tidak pernah dicatat: query hanya nama parameter, cookie hanya nama, Referer/Origin hanya host.
- Cara memakai log live: Fix → Log live → 🔄 Muat ulang → putar video → buka lagi dialog. Pencatatan tetap jalan saat dialog ditutup.

## Bug yang ketemu dan sudah diperbaiki

- `NetworkOnMainThreadException` di `fetchHead` (Downloader.kt) dan di pengujian Fix: menutup respons HTTP/2 yang belum habis dibaca menulis ke soket, dan itu terjadi di thread utama saat Analyst dijalankan dari UI. Sekarang respons dibaca dan ditutup di `Dispatchers.IO`. Gejalanya acak: hanya kena saat isi balasan lebih panjang dari yang dibaca.

## Log

### Log 1: Analyst, MPEG-TS, 4395 segmen (sebelum perbaikan)

```
ANALYST · https://<host-playlist>/v/<id>/data-NNNNNN.json
[1] ✔ Percobaan 1 (UA, Referer ya, Origin ya): HTTP 200, application/vnd.apple.mpegurl, isi playlist M3U8
[2] ℹ media · HLS v3 · MPEG-TS · disamarkan sebagai css/gif/html/jpg/js/png/svg/webp
[4] ✔ 4395 segmen, durasi 155 mnt 27 dtk, MPEG-TS tanpa init segment
    ✔ Tidak terenkripsi
[5] ✖ Video segmen #1: HTTP 401
    ✖ Video segmen #2198: HTTP 401
    ✖ Video segmen #4395: HTTP 401
HASIL: BELUM SIAP ✖
```

Temuan: playlist 200, semua segmen 401 (bukan 403), jadi bukan pemblokiran User-Agent/Referer.

### Log 2: Fix (versi awal), MPEG-TS (tidak valid karena bug)

```
[2] ℹ Host playlist BERBEDA dari host segmen (<host-playlist> → <host-segmen>)
    ℹ Query segmen: tidak ada
    ℹ Query playlist: t, pm
    ℹ Cookie WebView tersedia: tidak
[3] ✖ seperti Analyst (pakai Range): HTTP 401
    ✖ tanpa Range: HTTP 401
    ✖ tanpa Range, tanpa Origin: HTTP 401
    ✖ tanpa Range, tanpa Referer/Origin: HTTP 401
    ✖ tanpa Range, Referer+Origin = asal playlist: HTTP 401
    ✖ tanpa Range + query token dari playlist: NetworkOnMainThreadException: null
    ✖ tanpa Range, header kandidat 2: HTTP 401
    ✖ tanpa Range, header kandidat 3: HTTP 401
```

Temuan: petunjuk pertama (host berbeda, segmen tanpa query, playlist punya `t`/`pm`). Varian query token tidak teruji karena bug main thread (lihat bagian bug).

### Log 3: Fix (run ulang), MPEG-TS

Sama seperti Log 2. Satu varian lain ikut melempar `NetworkOnMainThreadException`, jadi tidak ada kesimpulan dari baris itu. Menegaskan bug bersifat acak.

### Log 4: Fix setelah perbaikan, fMP4 (BERHASIL)

```
FIX · https://<host-playlist>/v/z5/<id>/config-NNNNNN.json
[1] ✔ Playlist terbuka (UA, Referer ya, Origin ya)
[2] ℹ Host playlist BERBEDA dari host segmen (<host-playlist> → <host-segmen>)
    ℹ Query segmen: tidak ada
    ℹ Query playlist: t, pm
    ℹ Cookie WebView tersedia: tidak
[3] Uji segmen #1 (fMP4)
    ✖ seperti Analyst (pakai Range): HTTP 401, balasan: "<html> <head><title>401 Authorization Required</title>…"
    ✖ tanpa Range: HTTP 401
    ✖ tanpa Range, tanpa Origin: HTTP 401
    ✖ tanpa Range, tanpa Referer/Origin: HTTP 401
    ✖ tanpa Range, Referer+Origin = asal playlist: HTTP 401
    ✔ tanpa Range + query token dari playlist: HTTP 200
    ✖ tanpa Range, header kandidat 2: HTTP 401
    ✖ tanpa Range, header kandidat 3: HTTP 401
    ✔ Segmen tengah dengan variasi yang sama: HTTP 200
HASIL: PENYEBAB DITEMUKAN ✔
```

Temuan: hanya query token playlist yang membuat segmen diterima (#1 dan tengah). Tidak ada cookie, tidak ada Authorization; tidak ada hubungannya dengan Range, Origin, Referer, atau User-Agent. Ini mengonfirmasi penyebab dan solusi di atas.

## Pola penyamaran yang teramati (referensi)

- Playlist: `config-NNNNNN.json` (master), `data-NNNNNN.json` (media), isinya `#EXTM3U` biasa (`application/vnd.apple.mpegurl`).
- Segmen: ekstensi samaran `css, gif, html, jpg, js, png, svg, webp` (nama seperti `chunk-N.js`, `photo-N.jpg`, `style-N.css`, `page-N.html`, `image-N.webp`, `icon-N.png`, `vec-N.svg`), isinya MPEG-TS asli atau fMP4. Daftar ekstensi bisa bertambah (di log muncul `gif`), jadi **jangan hardcode**: Maglev membaca isi playlist dan byte awal segmen, bukan nama berkas.
- Dua varian yang teramati: HLS v3 + MPEG-TS tanpa init segment (jalur `/v/<hash>/`), dan HLS v6 + fMP4 dengan `#EXT-X-MAP` (jalur `/v/zN/<id>/`).
- Host segmen berputar (`gN.*`) dan berbeda dari host playlist; token ada di query playlist (`t`, `pm`), bukan di segmen.

## Keterbatasan yang diketahui

- Token `t` terikat sesi dan bisa kedaluwarsa. Untuk unduhan besar (±3,7 GB, 4000+ segmen) yang lama, token bisa habis di tengah jalan: putar ulang video, pilih ulang dari 📁, lalu "Coba lagi" (potongan selesai tidak diunduh ulang).
- Log live tidak melihat jawaban untuk permintaan Web Worker lewat hook JS. Permintaannya tetap tercatat dari sisi WebView dan kodenya terlihat bila 400 ke atas.
- DRM/SAMPLE-AES dan BYTERANGE belum didukung (lihat katalog "Kemungkinan gagal" di Manager).

## File yang diubah (patch `Maglev-fix-button.zip`)

- `hls/TokenCarry.kt`: `adopt` (token lintas host terbatas)
- `hls/HlsDownloadManager.kt`: `fixSegments`, pemanggilan `adopt`, perbaikan thread
- `hls/Downloader.kt`: `fetchHead` menutup respons di thread IO
- `browser/DownloadsSheet.kt`: tombol 🩺 Fix, menu uji otomatis dan log live
- `browser/MainActivity.kt`: sambungan tombol ke browser
- `engine/browser/NetLog.kt` (baru): log live
- `engine/browser/MaglevBrowserView.kt`: hook pencatatan permintaan/jawaban

Zip ini tanpa `settings.gradle`, jadi workflow memperlakukannya sebagai patch: commit **setelah** `Maglev-native.zip` dan `Maglev-manager-analyst.zip`.

## Rencana berikutnya

- Ganti ikon jadi 📽️ dan nama jadi "Film Merah".
- Ide (belum diputuskan): mode arsip mentah, yaitu simpan potongan penyamaran apa adanya lalu gabung ke MP4 belakangan di ponsel.
