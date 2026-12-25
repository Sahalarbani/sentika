# STATE Sentika

## Status

- v1.2.2: suara utama Gadis online kecepatan NORMAL (keputusan
  user 2026-12-26 dari contoh: semangat-1 normal "1 mendingan";
  Gadis diperlambat -15% dinilai "lemes amat"; Tutur/Supertonic
  perempuan dinilai tua, suara Inggris robot/kosong/tidak jelas,
  ChatGPT dinilai lebih bagus tapi Gemini TTS gratis hanya
  ~10 permintaan/hari sehingga tidak layak komentar live, ChatTTS
  hanya Inggris/Mandarin + butuh GPU + noise sengaja). Syarat user:
  muda, jelas, isinya sampai. Implementasi EdgeTts.kt: websocket
  Read Aloud Microsoft + TrustedClientToken bawaan Edge + token DRM
  Sec-MS-GEC v2 port dari edge-tts 7.4.2 (digest SHA-256
  termodifikasi + CS64; unit test vektor token cocok). TIDAK resmi:
  Microsoft bisa mengubah token/DRM/protokol atau membatasi IP
  (terbukti 1006 saat contoh dibuat); maks 1 retry singkat, lalu
  fallback otomatis Tutur offline + catatan status/log, tidak bisu.
  Pilihan suara UI: Gadis (online, default migrasi sekali v3),
  Ardi (online), Tutur offline 4 suara, Supertonic unduhan tetap.
  Tes Suara memakai mode terpilih. Antrean utamakan TERBARU
  (keluhan user antrean tidak siap komentar paling baru): maks 3
  menunggu, umur maks 10 detik saat giliran baca, basi dibuang+
  dihitung ditampilkan, unit test. Prefetch: sintesis berikutnya
  selagi sekarang diputar. Awal/akhir aneh: bantalan hening 120 ms
  + fade 30 ms audio offline; MP3 online diputar sampai tuntas
  (completion listener), jeda antar komentar 250 ms. Offline
  cadangan: default 0,75x + jeda frasa 220/380 ms + normalisasi
  angka/slang (contoh kejelasan 4+5). versionCode 10202. Belum
  terbukti di HP: latensi Edge di jaringan HP user, connect sampai
  komentar terbaca Gadis, fallback saat online gagal, antrean
  terbaru terasa di live ramai.

- v1.2.1: penyebab "JsonObject not found in LiveData.Response"
  DIBUKTIKAN dengan uji reproduksi sebelum rilis (teguran user
  2026-12-26 "lu gak uji coba dulu kek untuk cari penyebabnya").
  Bukti HP v1.2.0 (screenshot + log DevMCP 04:16-04:17 WIB,
  asyaasyaa845): probe api-live/user/room HTTP 200 user.status=2
  LIVE roomId=7723338606578060053, lalu library gagal di
  LiveDataMapper <- getLiveData. Source library: getLiveData =
  GET webcast.tiktok.com/webcast/room/info dengan SEMUA parameter
  default, mapper mengharapkan root JsonObject. Reproduksi dari
  lingkungan build untuk host yang sama sedang live: parameter
  lengkap library -> HTTP 200 badan 0 byte (JsonParser -> JsonNull
  -> error persis itu); aid+room_id saja -> JSON 51 KB. Biseksi:
  HANYA version_code=180800 penyebab kosong; tanpa version_code
  JSON, version_code>=300000 JSON, 190000-250000 kosong.
  tiktok-live-connector Node hanya memakai version_code di URL
  websocket, bukan parameter HTTP. Perbaikan: TikTokHttpParams.fix
  membuang version_code dari parameter HTTP library (unit test).
  Tahap berikutnya signing EulerStream: uji dari jaringan build
  membalas 401 "Anonymous access is not available from your
  network. Create a free API key at eulerstream.com" untuk semua
  varian parameter; dari jaringan HP user belum terbukti. Karena
  itu ditambah field API key EulerStream opsional di Baca Komentar
  (tersimpan lokal saja, cfg.setApiKey) dan pemetaan error signing
  anonim tidak di-retry. Permintaan user "tambah in app update":
  updater sudah ada sejak v1.0.0 tapi panelnya hanya muncul bila
  ada versi baru sehingga tidak terlihat; sekarang ada kartu
  Pembaruan aplikasi + tombol Cek update selalu terlihat di layar
  utama dengan status hasil. Logika updater diverifikasi terhadap
  GitHub Releases latest (v1.2.0, aset Sentika-v1.2.0.apk 69523563
  byte + digest sha256 cocok). versionCode 10201. Belum terbukti
  di HP: connect sampai komentar terbaca (signing dari jaringan
  HP), tombol Cek update menemukan v1.2.1 dari v1.2.0.

- v1.2.0: suara pilihan user + perbaikan false-offline.
  Suara: user memilih contoh D (Tutur perempuan 3, speaker 2) dan G
  (Supertonic laki-laki M1) dari 7 contoh; keluhan suara lama
  "terlalu cepat nadanya kek malaisia". Model bundel diganti Piper
  news_tts 63 MB -> Tutur int8 20 MB (CC BY 4.0, atribusi di
  README/aplikasi), 4 suara bisa dipilih, default D, kecepatan
  default 0,85x (migrasi sekali dari 1,0x). Penyesuaian build di
  tools/prepare_tutur.py: metadata ONNX + tokens tanpa 5 diftong,
  terbukti tokens identik contoh; espeak-ng-data dari paket Piper
  resmi. Supertonic G TIDAK dibundel: unduhan opsional per berkas
  dari Hugging Face csukuangfj2 (commit dipin), progres persen/MB,
  verifikasi ukuran+SHA-256 tiap berkas, bisa dihapus; lisensi
  OpenRAIL-M. Penanda model naik tutur-v1-int8-1, model Piper lama
  di filesDir terhapus saat ekstrak ulang.
  False-offline: KOREKSI kesimpulan sebelumnya SALAH. Bukti log HP
  segar (DevMCP izin user 2026-12-26 03:47 WIB, v1.1.1, username
  ceeeece_nb disalin dari TikTok dan host SEDANG LIVE): percobaan
  pertama TikTokLiveRequestException disebabkan
  httpcompat.HttpConnectTimeoutException "timeout: timeout" di
  getLiveUserData; berikutnya berulang
  TikTokLiveOfflineHostException "User is offline: ceeeece_nb".
  Jadi username ditemukan, library yang false-offline, UI lama
  memetakannya menyesatkan, dan retry mengulang untuk offline.
  Investigasi: TikTokLiveJava 1.13.1 adalah rilis terbaru; mapper
  membaca user.status (2 live, 3 jeda, 4 offline) dari
  api-live/user/room dan tryConnect menolak di status 4 sebelum
  room/info. Pembanding tiktok-live-connector Node
  (zerodytrash, AGPL-3.0, referensi perilaku saja, tidak ada code
  disalin; repo web lama user hilang): TIDAK menggerbang
  user.status; room_id diambil dari HTML halaman /@user/live
  (fallback api-live/user/room), gerbangnya hanya room/info
  status 4, lalu im/fetch ditandatangani EulerStream sign_url.
  Reproduksi lingkungan build 2026-12-26: api-live/user/room
  ceeeece_nb mengembalikan user.status=4, liveRoom.status=4,
  room/info status=4, check_alive alive=false (host mungkin sudah
  selesai saat reproduksi atau live tidak terlihat dari jaringan
  ini; signing EulerStream anonim dari jaringan ini 401). Tanpa
  aid=1988 endpoint membalas params_error, dengan aid data user
  kembali; library sebenarnya sudah mengirim aid sebagai default.
  Perbaikan: probe Kotlin ala Node sebelum connect
  (api-live/user/room, silang-cek room/info + check_alive bila
  status 4; connect bila sumber mana pun bilang hidup), gerbang
  offline internal library dinonaktifkan di patch jar
  (Offline->NotFound, HostOffline->HostNotFound khusus
  TikTokLiveClient, CI gagal keras bila pola hilang), fetchGifts
  dimatikan (gift list kosong di sebagian region), normalisasi
  username (URL profil/@/spasi), pemetaan error membedakan
  offline/tidak ditemukan/timeout/DNS/signing/params_error dengan
  detail teknis di status UI + log tag SentikaReader, offline
  tidak di-retry. Belum terbukti di HP: host live benar-benar
  terhubung dan komentar terbaca, suara D, unduh+suara G,
  ducking/background.
  versionCode 10200.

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
