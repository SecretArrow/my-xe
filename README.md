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
| Airplane mode via **Root (su)** | ✓ | ✗ (UI disembunyikan, jalur eksekusi dimatikan) |
| Airplane mode via **ADB / WRITE_SECURE_SETTINGS** | ✓ | ✗ |
| Opsi matikan Wi-Fi saat siklus | ✓ | ✗ (butuh shell root/adb) |
| Aktifkan accessibility otomatis via root/adb | ✓ | ✗ (aktifkan manual di Pengaturan → Aksesibilitas) |

Keduanya bisa terpasang berdampingan. Flavor didefinisikan di `app/build.gradle` (`productFlavors`); Lite dibedakan lewat `BuildConfig.LITE`.

## Build

Semua build berjalan di GitHub Actions (`.github/workflows/android-ci.yml`):

- `push`/`pull_request` ke `main`: unit test + lint + `assembleRelease` (APK per ABI) dan E2E di emulator API 34.
- Tag `vX.Y.Z` (atau *Run workflow* dengan `publish_release`): membuat GitHub Release dengan `my-xe_<version>_<abi>.apk` + `SHA256SUMS.txt`.

Signing memakai repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Tanpa secrets, APK release dibangun tanpa tanda tangan.

## Catatan keamanan

`wallets.json` berisi recovery phrase, seed, dan password dalam teks biasa (sama seperti skrip asli). File disimpan di penyimpanan privat aplikasi dan **dikecualikan dari backup**; ekspor hanya dilakukan atas permintaan pengguna ke lokasi yang mereka pilih.
