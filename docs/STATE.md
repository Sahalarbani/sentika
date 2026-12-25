# STATE Sentika

## Status

- v1.1.1: perbaikan crash Hubungkan (bukti logcat HP user 2026-12-25
  22:03 dan 22:04 WIB, dua kali sama persis):
  `IncompatibleClassChangeError: Found class
  id.sentika.httpcompat.HttpRequest$Builder, but interface was
  expected` di HttpClient.prepareRequest -> TikTokLiveHttpClient
  .getLiveUserData -> tryConnect. Akar: di JDK asli
  `java.net.http.HttpRequest.Builder` adalah INTERFACE, shim dibuat
  sebagai class, bytecode library memanggil invokeinterface, ART
  menolak. Audit menyeluruh semua referensi jar terpatch menemukan
  pola yang sama di `HttpClient$Builder` (5 invokeinterface) dan dua
  method hilang di HttpRequest (`expectContinue()`, `version()`),
  yang akan jadi NoSuchMethodError berikutnya. Perbaikan:
  HttpRequest/HttpClient jadi abstract class, kedua Builder jadi
  interface + implementasi internal, Image jadi abstract, method
  hilang ditambah. Verifikasi baru `tools/verify_shim_refs.py` jalan
  di CI: memindai constant pool + bytecode jar terpatch, memastikan
  invokeinterface/invokevirtual/invokestatic/field/extends/implements
  ke shim cocok jenis tipe dan method/field ada; terbukti menangkap
  mismatch v1.1.0 (21 temuan) dan lolos sesudah perbaikan (143
  referensi diperiksa). Pertahanan runtime: connect, worker suara,
  tes suara menangkap Throwable (Error bukan Exception, itu sebabnya
  catch lama tidak menangkap), callback event dibungkus guard;
  kegagalan library jadi status error UI, tidak pernah crash.
  Pelajaran: compile hijau != runtime cocok untuk jar yang di-patch;
  shim harus cocok interface/class persis dengan JDK. versionCode
  10101. Belum terbukti di HP sampai user menekan Hubungkan lagi;
  titik gagal berikutnya di jalur library (signing/websocket/
  protobuf) masih mungkin, sekarang harus muncul sebagai status
  error, bukan crash.

- v1.1.0: Baca Komentar Live gabung ke Sentika (keputusan user
  2026-12-25). TikTokLiveJava 1.13.1-Release dari JitPack di-patch
  bytecode-nya saat CI (java.net.http tidak ada di Android) ke shim
  id.sentika.httpcompat; sherpa-onnx 1.13.4 AAR + model Piper
  id_ID-news_tts-medium dibundel di APK, diambil saat CI dengan
  checksum SHA-256 terverifikasi, tidak di-commit mentah. ABI
  arm64-v8a + armeabi-v7a. Foreground service mediaPlayback +
  notifikasi Berhenti, audio focus ducking. versionCode 10100.
  Belum terbukti di HP: koneksi TikTok asli, suara model, ducking,
  background, update dari v1.0.1.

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
