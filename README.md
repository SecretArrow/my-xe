# My XE (Android, Java)

Porting native Android (**Java murni**, tanpa Kotlin/JavaScript) dari tooling Node.js `xe.zip`:
`create-wallet.js`, `faucet.js`, `send.js`, `xe-block.js`, `pow.js`, `proxyUtil.js`.

| Modul asli | Padanan di aplikasi |
|---|---|
| `create-wallet.js` | `core/crypto/Bip39`, `Slip10`, `Ed25519KeyPair`, `VaultCrypto`, `core/wallet/WalletEntry`, `WalletStore` |
| `faucet.js` | `core/work/FaucetEngine` + `core/net/XeApi.requestFaucet` |
| `send.js` / `xe-block.js` | `core/block/Blocks`, `core/work/SendEngine` |
| `pow.js` (blake2b-8) | `core/crypto/Pow` |
| `proxyUtil.js` (round-robin) | `core/net/Http` (OkHttp, satu proxy per request) |

## Fitur

- **Dompet**: buat banyak dompet sekaligus, impor dari file `wallets.json` (kompatibel dengan skrip Node & vault browser), impor dari recovery phrase 24 kata, ekspor ke JSON (Storage Access Framework). Format file identik dengan skrip asli (`recovery_phrase`, `seed_hex`, `encrypted_seed`, dst.).
- **Faucet**: request N kali per wallet dengan jeda, menghormati rate limit (429).

## Apa yang baru di 1.4.0

- **Tujuan hanya wallet bersaldo**: opsi baru di Konfigurasi Send — "Tujuan hanya wallet bersaldo" (default **aktif**). Saat proses dimulai, aplikasi memeriksa saldo on-chain seluruh wallet sekali di awal (4 pengecekan paralel, bisa dibatalkan), lalu penerima acak diambil **hanya dari wallet yang bersaldo (saldo > 0)** — transaksi tidak pernah dikirim ke wallet kosong. Wallet tanpa saldo, dan wallet yang saldonya gagal diverifikasi, dilewati sebagai tujuan (peringatan di log); ringkasan cek muncul di log ("tujuan: N wallet bersaldo (M dilewati tanpa saldo)"). Jika tidak ada satu pun wallet bersaldo, proses langsung berakhir dengan pesan "tidak ada wallet tujuan bersaldo — tidak ada transaksi terkirim". Matikan opsinya untuk perilaku lama (penerima acak dari semua wallet lain, tanpa cek saldo tujuan). Jumlah tx per wallet, paralel, jeda, dan penanganan 429 tidak berubah.

## Apa yang baru di 1.3.2

- **Auto next wallet setelah gagal berulang**: opsi baru di Konfigurasi Faucet — "Auto next wallet setelah gagal (kali)". Jika wallet yang sama gagal berturut-turut mencapai batas (mis. "request timed out" berkali-kali), proses otomatis lanjut ke wallet berikutnya dan menandai wallet itu dilewati (muncul di ringkasan & notifikasi selesai). Isi 0 untuk menonaktifkan (default — wallet yang sama diulang terus). Kegagalan 429 (rate limit) tidak dihitung karena punya penanganan sendiri (probe wallet berikutnya / siklus airplane mode).
- **Mulai faucet dari index tertentu**: tombol Mulai di layar Faucet kini menampilkan dialog input "Mulai dari index wallet"; kosongkan untuk mulai dari awal. Layar Send tidak berubah (langsung mulai tanpa dialog).
- Catatan: log "request timed out after Nms" muncul karena nilai **Request timeout** di Setelan (default 15 detik) — naikkan nilainya bila node sering lambat menjawab.

## Apa yang baru di 1.3.1

- **FAB Dompet satu tombol**: klik tombol mengapung di tab Dompet → bottom sheet **Tambah Dompet / Impor Dompet / Ekspor Dompet**. Impor memilih sumber (file JSON semua dompet, atau recovery phrase satu dompet); ekspor selalu **semua dompet sekaligus** (ekspor per-dompet pada tekan-lama dihapus).

## Apa yang baru di 1.3.0

- **Kontrol proses jeda/lanjut**: tombol Mulai | Jeda / Lanjutkan | Berhenti (grid 2×2) di layar Faucet & Send; proses bisa dijeda dan dilanjutkan tanpa kehilangan posisi, juga dari notifikasi.
- **Operasi dompet berat di foreground service**: buat massal, impor, ekspor, dan segarkan saldo berjalan di layanan latar depan dengan notifikasi progres (bisa dibatalkan), jadi tetap aman saat aplikasi di latar belakang.
- **Impor/ekspor baru**: pilih cakupan (semua dompet / hanya yang bersaldo), strategi duplikat (Lewati / Timpa / Ganti nama), dan enkripsi file opsional (AES-256-GCM, kompatibel dengan format vault). Impor menampilkan ringkasan file (jumlah dompet, duplikat, tidak valid) sebelum diterapkan.
- **User-Agent per wallet otomatis**: setiap wallet memakai UA deterministik (hash dari address — model perangkat & versi Chrome realistis) untuk request faucet, saldo, pending, dan blok; panggilan non-wallet tetap memakai UA dari Setelan.
- **Opsi "lanjut hanya setelah sukses" + batas waktu per aksi**: setelah respons faucet/sent sukses, keberhasilan diverifikasi on-chain (saldo bertambah / tx terkonfirmasi) sebelum lanjut; setiap aksi dibatasi waktu (default otomatis 120 detik, bisa diatur).
- **Klasifikasi 429 otomatis**: rate limit diklasifikasikan per-address vs per-IP (dari teks respons, atau dengan mengetes wallet berikutnya). Batasan per-address melewati siklus mode pesawat dan langsung lanjut ke wallet berikutnya; hanya batasan per-IP yang menjalankan siklus mode pesawat.
- **Default airplane mode lebih cepat**: durasi ON default 3 detik (sebelumnya 8) dan tunggu sinyal default 20 detik (sebelumnya 90).


- **Airplane mode**: saat 429 → airplane ON → tunggu → OFF → tunggu sinyal/jaringan (dipastikan dengan HTTP probe ke node) → lanjut ke wallet berikutnya → setelah wallet terakhir kembali ke index 0. Ada opsi memastikan IP publik berubah (mengulang siklus sampai maksimal N kali).
  - **Root (su)** — `settings put global airplane_mode_on` + broadcast melalui `su`.
  - **ADB / WRITE_SECURE_SETTINGS** — tanpa root: `adb shell pm grant com.secretarrow.myxe android.permission.WRITE_SECURE_SETTINGS`.
  - **Accessibility** — layanan aksesibilitas menekan tile "Mode pesawat" di quick settings (bisa diaktifkan otomatis lewat root/adb dari layar Setelan → Izin).
- **Send**: klaim pending receive, kirim 5–11% saldo secara acak ke wallet lain, paralel antar wallet, jeda acak, berhenti pada 429.
- **Log**: setiap item bisa diklik untuk membuka detail (request, response, hash, durasi, dsb.), filter kategori, ekspor.
- **Latar belakang**: foreground service + notifikasi progres (jeda/berhenti dari notifikasi), wake lock, lanjut otomatis setelah proses dimatikan sistem.
- **Izin**: layanan pusat izin di Setelan (notifikasi, aksesibilitas, root, adb, optimasi baterai, uji siklus airplane mode).
- Tema terang/gelap/sistem (Material 3), responsif, tanpa Snackbar/Toast (dialog & status inline).

## Versi Full vs Lite

| | Full (`my-xe_<version>_<abi>.apk`) | Lite (`my-xe-lite_<version>_<abi>.apk`, `applicationId com.secretarrow.myxe.lite`) |
|---|---|---|
| Faucet, send, dompet, log, airplane via Accessibility | ✓ | ✓ |
| Airplane mode via **Root (su)** | ✓ | ✗ (kode shell dikecualikan dari APK Lite) |
| Airplane mode via **ADB / WRITE_SECURE_SETTINGS** | ✓ | ✗ (permission juga dihapus dari manifest Lite) |
| Opsi matikan Wi-Fi saat siklus | ✓ | ✗ (butuh shell root/adb) |
| Aktifkan accessibility otomatis via root/adb | ✓ | ✗ (aktifkan manual di Pengaturan → Aksesibilitas) |

Keduanya bisa terpasang berdampingan. Flavor didefinisikan di `app/build.gradle` (`productFlavors`); Lite dibedakan lewat `BuildConfig.LITE`, dengan `src/full/java/.../Shell.java` (implementasi root/adb) hanya ada di flavor full dan stub tanpa eksekusi perintah di `src/lite/java/.../Shell.java`.

## Play Protect memblokir APK?

Normal untuk APK sideload yang dibuat sendiri — keputusan Play Protect ada di sisi server dan tidak bisa dinonaktifkan dari kode aplikasi:

1. **Reputasi nol**: signature keystore kita baru, tidak pernah dikenal Google; setiap build baru punya hash baru.
2. **Pola perilaku**: aplikasi otomatis yang memakai Accessibility untuk menekan tile sistem, mengubah airplane mode, meminta pengecualian baterai, dan mengirim banyak request jaringan — mirip pola yang dianggap "berisiko" oleh heuristik Play Protect.
3. **Cara tetap memasang**: pada dialog Play Protect pilih **Lihat detail lainnya → Tetap instal**; atau sementara matikan pemindaian (Play Store → profil → Play Protect → ikon roda gigi → matikan "Pindai aplikasi dengan Play Protect"), instal, lalu nyalakan kembali. Tekan "Kirim ke Google" saat ada opsi laporan supaya signature ini mulai dikenali (semakin banyak feedback, semakin cepat dikenali).
4. **Mengurangi pemicu**: gunakan varian **Lite** (tanpa kode root/adb, tanpa WRITE_SECURE_SETTINGS di manifest) bila perangkat Anda tidak butuh root/adb, dan selalu update ke rilis terbaru. Tidak ada jaminan — Google yang memutuskan.
5. Matikan Play Protect hanya sementara; mematikannya permanen menurunkan keamanan perangkat.

## Build

Semua build berjalan di GitHub Actions (`.github/workflows/android-ci.yml`):

- `push`/`pull_request` ke `main`: unit test + lint + `assembleRelease` (APK per ABI) dan E2E di emulator API 34.
- Tag `vX.Y.Z` (atau *Run workflow* dengan `publish_release`): membuat GitHub Release dengan `my-xe_<version>_<abi>.apk` + `SHA256SUMS.txt`.

Signing memakai repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Tanpa secrets, APK release dibangun tanpa tanda tangan.

## Catatan keamanan

`wallets.json` berisi recovery phrase, seed, dan password dalam teks biasa (sama seperti skrip asli). File disimpan di penyimpanan privat aplikasi dan **dikecualikan dari backup**; ekspor hanya dilakukan atas permintaan pengguna ke lokasi yang mereka pilih.
