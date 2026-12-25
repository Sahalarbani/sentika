# PRD Sentika

## Tujuan

Sentika membantu user memberi like berulang saat menonton live tanpa harus
mengetuk layar terus-menerus sampai capek. Nama Sentika dipilih user
(2026-12-25) sebagai nama unik/netral: aplikasi sejenis dari Play Store
sudah dikenal dan terdeteksi aplikasi target. Nama aplikasi, package
(`id.sentika.app`), dan label aksesibilitas tidak memakai kata auto/click/like.

## Temuan kunci user: like butuh double-tap

Kata user (2026-12-25): dua ketuk cepat terhitung satu like, dan "kalau
jedanya lama tiap ketuk gak kebaca". Artinya like di live memang butuh
DOUBLE-TAP: dua ketuk cepat = 1 like, dan kalau jeda antar ketuknya
kelamaan, tidak terbaca sebagai double-tap sehingga tidak jadi like sama
sekali.

## Keputusan final user: tap tanpa jeda

Kata user (2026-12-25, menggantikan fase istirahat sebelumnya): "buat
tanpa jeda atau tap tap tap tap". Tap terus-menerus beruntun seperti
orang klik cepat tanpa berhenti. Tidak ada istirahat 5-15 detik, tidak
ada jeda mikro 1-3 detik, tidak ada jeda panjang antar pasangan di mode
default. Satu-satunya yang menghentikan aliran tap: user menekan Stop
atau timer berhenti otomatis habis.

Pola final mode default Manusia Cepat:

- Aliran tap kontinu, jeda antar tap 130-230 ms, berubah
  gradual/berkorelasi (naik-turun pelan seperti ritme jari, bukan angka
  tetap dan bukan lompat acak), sehingga aplikasi live membacanya
  sebagai double-tap beruntun (tiap 2 tap = 1 like).
- Gelombang fase burst (target jeda 130-180 ms) dan fase biasa
  (180-230 ms) bergantian tiap beberapa detik, tanpa jeda panjang di
  antaranya. Jeda tidak pernah melewati 290 ms di mode ini, termasuk
  saat slider kecepatan diubah.
- Posisi drift pelan mengelilingi titik target dalam radius jitter
  (default ±18 px), sesekali meleset sedikit lebih jauh. Durasi sentuh
  bervariasi 40-90 ms.
- Counter overlay menghitung perkiraan like (jumlah tap / 2) dan
  menampilkan tap mentah juga.
- Slider kecepatan mengatur rentang jeda antar tap. UI memperingatkan
  bila jeda diatur di atas 300 ms (tidak terbaca double-tap) di mode
  Acak Biasa.
- Toggle istirahat acak dari mockup awal dihilangkan: istirahat bukan
  perilaku default dan tidak ditawarkan, sesuai maunya user.

Mode Acak Biasa: jeda antar tap uniform dalam rentang min-maks pilihan
user (default 140-230 ms), tetap aliran tap kontinu berbasis pasangan
yang sama, bukan tap tunggal berjeda panjang.

Catatan koreksi: sempat ada tafsir awal lantai jeda 320 ms, lalu pola
pasangan dengan jeda antar pasangan dan fase istirahat. Keduanya
digantikan keputusan tap tanpa jeda di atas sebelum rilis pertama.

## Mode utama: Rekam Gerakan di atas live

Keputusan user 2026-12-25: "bikin apknya dulu buat rekam gerakan gw",
lalu dikoreksi "gw rekam di atas live biar tau" — merekam DI ATAS
aplikasi live langsung, bukan di area rekam dalam aplikasi, supaya
terasa/terlihat konteks aslinya. Mode ini jalur utama, menggantikan
tebakan ritme buatan; mode tap kontinu tanpa jeda tetap jadi fallback
bila belum ada rekaman. Rekam di dalam aplikasi disediakan sebagai
cadangan bila perekaman overlay bermasalah di HP user.

Alur overlay perekam (TYPE_ACCESSIBILITY_OVERLAY dari service):

1. User membuka live, menampilkan overlay Sentika, memencet Rekam pada
   pill melayang, tap-tap seperti biasa di atas live, memencet
   Berhenti, rekaman tersimpan.
2. Lapisan tangkap sentuhan transparan layar penuh dengan indikator
   seminimal mungkin: bingkai tipis pink. Pill kontrol melayang
   "Rekam/Berhenti · counter tap · durasi" adalah window terpisah yang
   ditambahkan sesudah lapisan tangkap (selalu di atas, selalu bisa
   dipencet = jalan keluar darurat) dan bisa digeser.
3. Masalah teknis: lapisan tangkap yang touchable menelan tap sehingga
   aplikasi live di bawahnya tidak menerima like selama merekam.
   Solusinya: setiap tap yang tertangkap dicatat (waktu, x/y layar
   asli, durasi), lalu SEGERA diteruskan ke aplikasi di bawahnya dengan
   dispatchGesture pada koordinat yang sama sambil lapisan tangkap
   sesaat dibuat FLAG_NOT_TOUCHABLE, lalu dikembalikan touchable
   setelah gesture selesai/dibatalkan. Penerusan diantrikan bila tap
   berikutnya datang saat penerusan masih berjalan. Tap hasil
   penerusan tidak ikut terekam karena lapisan sedang not-touchable
   (cegah loop). Durasi gesture penerusan sependek wajar (40-90 ms),
   latensi antri+gesture diukur dan dicatat log tag Sentika. Kegagalan
   penerusan tercatat log, tampil di pill ("gagal terus N") dan pesan
   error aplikasi, tidak diam.
4. Risiko yang disadari: selama jendela not-touchable yang sesaat itu,
   tap fisik user langsung masuk ke live tapi tidak terekam; delay
   penerusan juga bisa memecah double-tap. Ini wajib dites user di HP:
   apakah hati tetap muncul selama merekam dan apakah jumlah tap
   terekam sama dengan tap fisiknya.
5. Lapisan tangkap bersih total saat Berhenti/service mati (window
   dihapus, overlay normal ditampilkan lagi); tidak ada window bocor
   yang menghalangi layar.
6. Rekaman minimum 10 tap, di bawah itu ditolak pesan jelas. UI
   menganjurkan rekam 15-30 detik supaya loopnya panjang dan tidak
   gampang dikenali pola ulangnya.
7. Penyimpanan: satu rekaman aktif di filesDir/recording.json, format
   {"version":1,"createdAtMs":...,"taps":[{"t":ms,"x":px,"y":px,"d":ms}]}
   dengan x/y koordinat layar asli saat merekam. Tombol Rekam Ulang dan
   Hapus; ringkasan tersimpan ditampilkan (tanggal, durasi, jumlah tap,
   tap/detik). Multi-profil tidak dibuat di v1.
8. Putar ulang: urutan tap dipetakan relatif terhadap centroid rekaman
   ke titik target overlay yang digeser user (perilaku tunggal yang
   dipilih dan didokumentasikan di sini; bukan koordinat asli), sehingga
   pola geser jari user ikut terbawa ke mana pun titik digeser. Loop
   terus tanpa jeda panjang: sambungan akhir-ke-awal memakai jeda antar
   tap median rekaman. Tiap putaran variasi kecil: skala waktu acak ±3%
   dan geser posisi keseluruhan beberapa px.
9. Slider kecepatan putar 0,8x-1,2x, default 1,0x persis gerakan user.
   Counter overlay: perkiraan like + tap terputar.
10. Model data + logika loop/variasi murni di Recording.kt, ter-unit-test
    (pemetaan centroid, sambungan loop, variasi, validasi).

Mode rekam cadangan di dalam aplikasi: area tap besar, tombol
Batal/Selesai di bar atas, statistik langsung (durasi, tap, tap/detik,
perkiraan like), penjelasan "Tap di area ini seperti saat nonton live".

## Fitur v1.0.0

1. UI Compose Bahasa Indonesia, gelap netral (#121212), aksen pink
   #E8436B, sesuai mockup yang disetujui user: kartu Rekaman Gerakan,
   layar Rekam, status aksesibilitas,
   pilihan mode ritme, slider kecepatan / rentang jeda antar tap, geser
   posisi acak, berhenti otomatis (default 30 menit, bisa mati), tombol
   Mulai/Stop, counter perkiraan like + tap mentah. Setting persisten
   (SharedPreferences).
2. AccessibilityService + dispatchGesture. Tidak membaca isi layar
   (canRetrieveWindowContent=false). Kegagalan gesture dicatat di logcat
   tag Sentika dan ditampilkan di UI, tidak gagal diam-diam.
3. Overlay TYPE_ACCESSIBILITY_OVERLAY (tanpa izin gambar di atas aplikasi
   lain): marker titik ketuk lingkaran putus-putus yang bisa digeser saat
   berhenti dan tidak menelan ketukan saat berjalan
   (FLAG_NOT_TOUCHABLE), pill melayang Mulai/Stop + counter. Overlay
   dibersihkan saat service unbind/destroy.

## Perbaikan v1.0.1: overlay bisa disembunyikan

Bug dari screenshot user 2026-12-25 21:37 WIB: overlay lingkaran target
+ pill "Mulai" muncul di atas aplikasi lain (Muse) dan tidak bisa
dihapus/ditutup. Akar masalah di code v1.0.0: `onServiceConnected()`
langsung memanggil `showOverlay()`, jadi overlay tampil otomatis hanya
karena aksesibilitas aktif, dan pill tidak punya tombol tutup sama
sekali; satu-satunya jalan menghilangkan overlay adalah mematikan
aksesibilitas.

Perilaku v1.0.1:

- Overlay TIDAK muncul otomatis saat service connect. Overlay hanya
  tampil atas permintaan user dari aplikasi: toggle Tampilkan overlay,
  tombol Rekam di atas live, atau tombol Mulai (supaya kontrol Stop
  selalu terlihat selama ketukan berjalan).
- Pill melayang punya tombol X terpisah di ujungnya (target sentuh
  48dp, hanya ketukan tanpa geser di zona X yang memicunya, drag tidak
  memicu). Pencet X = marker + pill hilang total.
- X saat ketukan berjalan: ketukan dihentikan DULU, baru overlay
  disembunyikan. Tidak ada tap yang jalan tanpa kontrol terlihat.
- X pada pill perekam: perekaman dibatalkan tanpa disimpan dan semua
  window perekam (lapisan tangkap + pill) dibersihkan.
- Layar utama punya toggle Overlay melayang yang mencerminkan keadaan
  sebenarnya (EngineState.overlayVisible); menampilkan lagi setelah
  disembunyikan cukup dari toggle itu.
- Setelah rekaman overlay selesai disimpan, marker+pill ditampilkan
  supaya user bisa langsung Mulai putar ulang; pembatalan (X) tidak
  memunculkan overlay lagi.
- Semua window overlay dibersihkan saat sembunyi/service mati.
4. In-app update dari GitHub Releases Sahalarbani/sentika: cek senyap saat
   aplikasi dibuka, panel hanya muncul bila ada versi baru, unduh ke file
   .part, verifikasi ukuran/digest/package/versi/signature, pasang via
   FileProvider, cek izin install. Kegagalan terlihat di UI dan log.
5. Ikon launcher vektor: latar solid netral, ripple sentuh + hati.
6. minSdk 26, targetSdk 34, compileSdk 36 (mengikuti template proyek user
   yang CI-hijau). Build hanya di GitHub Actions, tidak ada build lokal.

## Belum terbukti (tes HP pending)

- Perekaman overlay di atas live: hati tetap muncul selama merekam
  (penerusan tap bekerja), jumlah tap terekam sama dengan tap fisik,
  double-tap tidak pecah karena delay penerusan, pill Berhenti selalu
  bisa dipencet, dan lapisan tangkap bersih total setelah berhenti.
- Hasil putaran rekaman terbaca double-tap beruntun di aplikasi live
  asli atau tidak, dan apakah pola loop terasa dikenali.
- Ambang persis jeda antar tap di aplikasi live asli: perlu dites user
  dengan membandingkan counter pasangan Sentika vs hati yang muncul.
  Tiap aplikasi live bisa beda; aliran 130-230 ms bisa saja terbaca
  berbeda (mis. sebagian tap terbuang atau like terhitung lebih lambat).
- Overlay marker/pill di atas aplikasi live, drag, dan FLAG_NOT_TOUCHABLE
  saat berjalan.
- Gesture dispatchGesture benar-benar terbaca double-tap beruntun oleh
  aplikasi live target.
- Timer berhenti otomatis dan perilaku saat layar mati / aplikasi target
  ditutup.
- In-app update dari v1.0.0 ke v1.0.1 (rilis lebih baru pertama;
  terbukti hanya setelah user memasangnya lewat panel update).
- Perbaikan overlay v1.0.1 di HP: overlay tidak muncul sendiri setelah
  update/aksesibilitas aktif, X menyembunyikan total, toggle di aplikasi
  menampilkan lagi, X saat berjalan menghentikan ketukan dulu.


## Fitur v1.1.0: Baca Komentar Live

Keputusan user 2026-12-25: fitur baca komentar TikTok Live digabung ke
Sentika, TTS offline build-in, model suara langsung di APK. Alasan TTS
build-in: TTS bawaan HP kadang tidak support. Sentika TIDAK memakai
TextToSpeech bawaan HP sama sekali.

- Tab Baca Komentar: input username host, Hubungkan/
  Putuskan, username default diatur sendiri oleh user lewat tombol
  Jadikan default (tidak ada username yang ditanam aplikasi; field
  terisi default tersimpan tiap aplikasi dibuka, mengganti username
  untuk sesi lain tidak menghapus default, tombol Pakai default untuk
  kembali), status jelas (menghubungkan/terhubung/tidak live/error
  dengan sebab manusiawi), daftar komentar terakhir, antrean baca,
  tombol Tes Suara. Tidak butuh login TikTok.
- Konektor TikTokLiveJava 1.13.1-Release dari JitPack. Library TIDAK
  RESMI hasil reverse engineering: TikTok bisa mengubah protokol
  Webcast kapan saja dan koneksi bisa berhenti bekerja tanpa
  pemberitahuan. Kegagalan koneksi/signing ditampilkan sebagai error
  manusiawi; retry terbatas 3 kali untuk error jaringan, tidak ada
  retry untuk host tidak live/tidak ditemukan.
- Android tidak menyediakan java.net.http/java.awt/javax.imageio/
  java.util.concurrent.Flow yang dipakai library. Jar dari JitPack
  di-patch saat CI (tools/patch_tiktok_jar.py, checksum jar diverifikasi)
  mengganti referensi paket itu ke shim Sentika id.sentika.httpcompat
  berbasis HttpURLConnection. Core library desugaring aktif untuk API
  Java 16 library.
- TTS: sherpa-onnx 1.13.4 (AAR diunduh saat CI, checksum diverifikasi)
  + model Piper id_ID-news_tts-medium yang DIBUNDEL di assets APK
  (tarball resmi sherpa-onnx tts-models diambil saat CI, checksum
  SHA-256 634b0169... diverifikasi, tidak di-commit mentah ke repo).
  Model diekstrak sekali dari assets ke filesDir dengan penanda versi.
  Lisensi: sherpa-onnx Apache-2.0, TikTokLiveJava MIT, suara Piper
  mengikuti lisensi dataset/model card di dalam paket model,
  espeak-ng-data GPL-3.0.
- ABI native dibatasi arm64-v8a + armeabi-v7a. APK jadi besar
  (model ~64 MB + runtime) dan itu dilaporkan apa adanya.
- Antrean baca: filter emoji-saja/link/mention/spam berulang, potong
  komentar sangat panjang, antrean maks 8 (terlama dibuang dan
  dihitung), toggle baca nama pengirim, umumkan hadiah (default nyala)
  dan pengikut baru (default mati), kecepatan bicara diatur.
- Background: foreground service mediaPlayback dengan notifikasi
  status + tombol Berhenti; audio focus ducking supaya musik latar
  mengecil saat komentar dibacakan, bukan berhenti total. Izin baru:
  FOREGROUND_SERVICE, FOREGROUND_SERVICE_MEDIA_PLAYBACK,
  POST_NOTIFICATIONS (diminta saat Hubungkan/Tes Suara).
- Logika antrean/filter/pembersih teks murni di CommentReader.kt dan
  ter-unit-test di CI.

Belum terbukti v1.1.0 (tes HP pending): koneksi TikTok asli (live dan
tidak live), kualitas/kecepatan suara model di HP user, ducking musik
latar, ketahanan background, penerusan komentar saat aplikasi live
dibuka, dan in-app update dari v1.0.1 ke v1.1.0 yang jauh lebih besar.

## Perubahan v1.2.0: suara pilihan user + false-offline

- User memilih contoh suara D (Tutur perempuan 3) dan G (Supertonic
  laki-laki) dari 7 contoh; suara lama dinilai terlalu cepat dan
  nadanya seperti Malaysia. Model bundel: Tutur int8 20 MB
  (CC BY 4.0), 4 suara, default D, kecepatan default 0,85x.
  Supertonic unduhan opsional 145 MB di aplikasi (progres,
  SHA-256, bisa dihapus, OpenRAIL-M), tidak dibundel.
- False-offline (host sedang live tapi library bilang offline,
  bukti log HP 2026-12-26 username ceeeece_nb): probe ala
  tiktok-live-connector sebelum connect dan gerbang offline
  internal library dinonaktifkan; offline hanya dinyatakan bila
  api-live, room/info, dan check_alive sepakat. Error dibedakan
  (tidak live/tidak ditemukan/timeout/DNS/signing/params_error)
  dengan detail teknis untuk screenshot; offline tidak di-retry.
- Belum terbukti di HP: koneksi host live asli, suara D/G, unduhan
  Supertonic, ducking, background.


## Perubahan v1.2.2: suara Gadis online + antrean terbaru

- Suara utama Gadis (Edge TTS id-ID-GadisNeural) kecepatan normal,
  keputusan user 2026-12-26; diperlambat dinilai lemes, offline
  kecil dinilai robot/tua/kosong. Ardi online pilihan kedua.
- Jalur Edge tidak resmi (Read Aloud Microsoft): bisa berubah/
  dibatasi; fallback otomatis Tutur offline, status jelas, maks
  1 retry. Tutur/Supertonic tetap bisa dipilih manual.
- Antrean utamakan komentar terbaru: maks 3, basi >10 detik
  dibuang+dihitung; prefetch sintesis berikutnya; jeda 250 ms.
- Bantalan 120 ms + fade awal/akhir offline; MP3 online diputar
  tuntas. Offline cadangan 0,75x + jeda frasa + normalisasi.
- Belum terbukti di HP: latensi Edge jaringan user, komentar
  terbaca Gadis, fallback, antrean live ramai.
