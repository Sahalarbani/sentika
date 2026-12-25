# STATE Sentika

## Status

- v1.0.1: perbaikan overlay tidak bisa dihapus (bug user 2026-12-25
  21:37 WIB, screenshot overlay di atas Muse). Akar masalah:
  `onServiceConnected()` v1.0.0 langsung `showOverlay()` dan pill
  tidak punya tombol tutup. Sekarang overlay hanya tampil atas
  permintaan user, pill punya tombol X 48dp (X saat berjalan =
  stop dulu baru sembunyi; X saat merekam = batal tanpa simpan),
  toggle Overlay melayang di aplikasi mencerminkan
  EngineState.overlayVisible. versionCode 10001.
- v1.0.0: rilis pertama. Package `id.sentika.app`, repo
  `Sahalarbani/sentika`, minSdk 26, targetSdk 34, compileSdk 36,
  versionCode 10000 (formula SemVer skill: 1*10000+0*100+0).
- Mesin ritme murni di `Rhythm.kt` (deterministik dari seed) +
  unit test `RhythmEngineTest` dan `UpdaterTest` jalan di CI
  (`testReleaseUnitTest`).
- Keystore rilis khusus Sentika disimpan lokal di luar repo
  (`~/workspace/sentika/signing/` di mesin Muse); secrets repo:
  KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD.
- Tes HP belum dilakukan; daftar belum-terbukti ada di docs/PRD.md.

## Keputusan penting

- Aliran tap kontinu tanpa jeda istirahat (keputusan final user
  2026-12-25, lihat PRD). Tafsir lantai 320 ms dan fase istirahat sempat
  muncul dan sudah dibatalkan sebelum rilis; jangan hidupkan lagi.
- Overlay memakai TYPE_ACCESSIBILITY_OVERLAY dari service, bukan
  SYSTEM_ALERT_WINDOW, jadi tidak ada izin tambahan.
- Updater memakai HttpURLConnection streaming ke .part (pola terbukti di
  Sstiker) dengan verifikasi ukuran persis, SHA-256 bila ada, package,
  versi lebih baru, dan signature sama. Ambang ukuran minimum 500 KB
  (bukan 10 MB seperti contoh reference) karena APK Sentika kecil.
- Setting SharedPreferences, bukan Room: datanya sedikit dan sederhana.

## Known CI Failure Patterns

- Fungsi lokal Compose (`fun update`) tidak bisa dipanggil dari blok
  yang ditulis sebelum deklarasinya: `Unresolved reference 'update'`
  (CI 51798532055). Blok early-return layar Rekam harus memakai
  assignment + SettingsStore.save langsung, atau deklarasikan helper
  sebelum blok itu.
