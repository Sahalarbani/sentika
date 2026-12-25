# Sentika

Teman nonton live: Sentika mengetuk titik yang kamu pilih di layar dengan
rekaman pola tap kamu sendiri yang diputar berulang, atau aliran tap kontinu tanpa jeda, supaya kamu
tidak capek mengetuk sendiri.

## Cara pakai

1. Pasang APK dari halaman Releases.
2. Buka Sentika, aktifkan aksesibilitas Sentika di Pengaturan >
   Aksesibilitas. Sentika tidak membaca isi layar.
3. Tekan **Rekam di atas live**, buka live-nya, pencet **Rekam** pada
   tombol melayang, tap seperti biasa selama 15-30 detik (tap diteruskan
   ke live), lalu pencet **Berhenti**.
4. Buka live yang mau ditonton. Geser lingkaran putus-putus ke titik
   tujuan, lalu tekan **Mulai** pada tombol melayang. Sentika memutar
   rekamanmu berulang di titik itu.
5. Tekan **Stop** pada tombol melayang untuk berhenti. Angka di tombol
   adalah perkiraan like (jumlah tap dibagi dua) dan tap mentah sesi ini.

## Rekaman Gerakan

Mode utama Sentika. Rekaman disimpan di perangkat dan diputar berulang
dengan variasi kecil tiap putaran. Kecepatan putar bisa diatur
0,8x-1,2x. Tanpa rekaman, mode ritme di bawah yang dipakai.

## Mode ritme (fallback)

- **Manusia Cepat** (default): tap terus tanpa jeda istirahat, jeda antar
  tap 130-230 ms naik-turun pelan seperti ritme jari, posisi drift pelan
  mengelilingi titik target.
- **Acak Biasa**: jeda antar tap acak rata dalam rentang pilihanmu.

Like di live butuh double-tap, jadi aliran tap cepat ini terbaca sebagai
double-tap beruntun (tiap dua tap satu like). Jeda antar tap di atas
300 ms biasanya tidak terbaca sebagai double-tap.

## Pengaturan

Kecepatan, geser posisi acak, dan timer berhenti otomatis. Semua tersimpan di perangkat.

## Baca Komentar Live

Tab **Baca Komentar**: masukkan username host TikTok yang sedang live
(tidak ada username bawaan; tekan **Jadikan default** untuk menyimpan
username pilihanmu sendiri supaya field terisi otomatis tiap aplikasi
dibuka, dan mengganti username untuk sesi lain tidak menghapus default),
tekan **Hubungkan**, dan komentar yang masuk dibacakan suara Gadis
online kecepatan normal (tanpa TTS HP dan tanpa login TikTok).
Pilihan lain: Ardi online, empat suara Tutur offline terbundel di
APK (sherpa-onnx), dan suara laki-laki Supertonic unduhan opsional
sekitar 145 MB. Bila suara online gagal/tidak ada internet,
otomatis memakai suara offline cadangan dengan catatan status.
Antrean baca utamakan komentar terbaru; yang basi dibuang. Jalan di background dengan
notifikasi dan tombol Berhenti; musik latar mengecil saat komentar
dibacakan. Komentar emoji saja, tautan, dan spam berulang disaring.
Tombol **Tes Suara** membacakan kalimat contoh memakai suara
terpilih. Suara online memakai jalur Read Aloud Microsoft yang
tidak resmi dan bisa berubah/dibatasi sewaktu-waktu. Ukuran APK
besar karena model suara offline dan runtime dibundel di dalamnya.

Pembaca komentar memakai TikTokLiveJava, library tidak resmi hasil
reverse engineering; TikTok bisa mengubah protokolnya kapan saja
sehingga koneksi bisa berhenti bekerja.

## Lisensi pihak ketiga

- sherpa-onnx: Apache-2.0 (github.com/k2-fsa/sherpa-onnx)
- TikTokLiveJava: MIT (github.com/jwdeveloper/TikTokLiveJava)
- Suara Tutur (faisalburhanudin/tutur): CC BY 4.0, atribusi untuk
  Faisal Burhanudin; espeak-ng-data: GPL-3.0
- Suara Supertonic 3 (unduhan opsional): OpenRAIL-M, pembatasan
  penggunaannya berlaku untuk pemakai (LICENSE ikut diunduh)

## Update

Sentika mengecek GitHub Releases saat dibuka dan menawarkan update di
dalam aplikasi bila ada versi baru.

## Privasi

Sentika hanya melakukan ketukan pada titik pilihanmu dan, bila kamu
menghubungkannya, membaca komentar live publik dari username yang kamu
masukkan. Sentika tidak membaca isi layar dan tidak mengumpulkan data.
Koneksi jaringan: GitHub untuk mengecek update, layanan live TikTok
saat Baca Komentar terhubung, dan server suara online Microsoft bila
suara Gadis/Ardi dipilih (teks komentar dikirim untuk disintesis).
Suara offline dihasilkan di perangkat.
