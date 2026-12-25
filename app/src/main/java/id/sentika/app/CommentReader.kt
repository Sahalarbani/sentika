package id.sentika.app

/**
 * Logika murni Baca Komentar Live: pembersih teks untuk TTS, filter
 * spam, dan antrean baca terbatas. Tanpa Android supaya ter-unit-test.
 */
object CommentText {
    private val URL = Regex("""(?i)\b(?:https?://|www\.)\S+""")
    private val MENTION = Regex("""@[\w.]+""")
    private val REPEATED_CHAR = Regex("""(.)\1{4,}""")

    /**
     * Bersihkan teks komentar untuk dibacakan: buang URL, mention,
     * emoji/simbol, dan pengulangan huruf berlebihan. Singkatan umum
     * dibiarkan apa adanya. Hasil kosong berarti tidak layak dibaca.
     */
    fun clean(raw: String): String {
        var text = raw
        text = URL.replace(text, " ")
        text = MENTION.replace(text, " ")
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val type = Character.getType(cp)
            val keep = when {
                cp == ' '.code || cp == '\n'.code || cp == '\t'.code -> true
                type == Character.LOWERCASE_LETTER.toInt() ||
                    type == Character.UPPERCASE_LETTER.toInt() ||
                    type == Character.OTHER_LETTER.toInt() ||
                    type == Character.DECIMAL_DIGIT_NUMBER.toInt() -> true
                cp in intArrayOf(
                    '.'.code, ','.code, '!'.code, '?'.code, '\''.code,
                    '-'.code, ':'.code, '('.code, ')'.code,
                ) -> true
                else -> false
            }
            if (keep) sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        text = sb.toString()
        text = REPEATED_CHAR.replace(text) { it.groupValues[1].repeat(3) }
        text = text.replace(Regex("""\s+"""), " ").trim()
        text = text.trim('.', ',', '!', '?', '-', ':', ' ')
        return text
    }

    /** True bila komentar layak dibaca (bukan emoji-saja/link/kosong). */
    fun isReadable(raw: String): Boolean {
        val cleaned = clean(raw)
        if (cleaned.length < 2) return false
        // Minimal ada dua huruf/angka berurutan supaya "a b c" spam lewat.
        return Regex("""[\p{L}\p{N}]{2,}""").containsMatchIn(cleaned)
    }

    /** Potong komentar sangat panjang di batas kata. */
    fun truncate(text: String, maxChars: Int = 180): String {
        if (text.length <= maxChars) return text
        val cut = text.lastIndexOf(' ', maxChars)
        return (if (cut > maxChars / 2) text.substring(0, cut) else text.substring(0, maxChars))
            .trim()
    }

    /** Kalimat yang dibacakan untuk satu komentar. */
    fun spokenComment(sender: String, rawText: String, readSenderName: Boolean): String? {
        if (!isReadable(rawText)) return null
        val body = truncate(clean(rawText))
        if (body.isEmpty()) return null
        if (!readSenderName) return body
        val name = truncate(clean(sender), 40)
        return if (name.isEmpty()) body else "$name: $body"
    }

    fun spokenGift(sender: String, giftName: String, combo: Int): String? {
        val name = truncate(clean(sender), 40)
        val gift = truncate(clean(giftName), 60)
        if (gift.isEmpty()) return null
        val comboText = if (combo > 1) " $combo kali" else ""
        return if (name.isEmpty()) {
            "Ada hadiah $gift$comboText"
        } else {
            "$name mengirim hadiah $gift$comboText"
        }
    }

    fun spokenFollow(sender: String): String? {
        val name = truncate(clean(sender), 40)
        return if (name.isEmpty()) null else "$name mengikuti live ini"
    }
}

/**
 * Antrean baca utamakan TERBARU (keluhan user 2026-12-26: antrean
 * terasa tidak siap menampung komentar paling baru). Antrean pendek
 * (maks 3 menunggu); komentar yang umurnya lewat [maxAgeMs] saat
 * giliran baca dibuang dan dihitung, supaya yang dibacakan selalu
 * komentar segar, bukan tumpukan basi. Komentar sama persis berurutan
 * (spam) tidak dimasukkan dua kali.
 */
class SpeechQueue(
    private val maxSize: Int = 3,
    private val maxAgeMs: Long = 10_000L,
) {
    private data class Item(val text: String, val offeredAtMs: Long)

    private val queue = ArrayDeque<Item>()
    private var lastEnqueued: String? = null

    var droppedCount: Long = 0L
        private set

    val size: Int get() = queue.size

    /** True bila masuk antrean. [nowMs] jam monotonik/epoch pemanggil. */
    fun offer(text: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (text.isBlank()) return false
        if (text == lastEnqueued) return false
        purgeStale(nowMs)
        while (queue.size >= maxSize) {
            queue.removeFirst()
            droppedCount++
        }
        queue.addLast(Item(text, nowMs))
        lastEnqueued = text
        return true
    }

    /** Ambil komentar segar berikutnya; yang basi dibuang+dihitung. */
    fun poll(nowMs: Long = System.currentTimeMillis()): String? =
        pollItem(nowMs)?.first

    /** Seperti [poll] tapi ikut waktu masuk (untuk cek basi prefetch). */
    fun pollItem(nowMs: Long = System.currentTimeMillis()): Pair<String, Long>? {
        purgeStale(nowMs)
        if (queue.isEmpty()) return null
        val item = queue.removeFirst()
        return item.text to item.offeredAtMs
    }

    /** Catat satu bacaan terbuang di luar antrean (prefetch basi). */
    fun noteDropped() { droppedCount++ }

    val maxAgeMsValue: Long get() = maxAgeMs

    private fun purgeStale(nowMs: Long) {
        while (queue.isNotEmpty() && nowMs - queue.first().offeredAtMs > maxAgeMs) {
            queue.removeFirst()
            droppedCount++
        }
    }

    fun clear() {
        queue.clear()
        lastEnqueued = null
    }
}

/**
 * Pilihan suara Baca Komentar. Default Gadis online kecepatan normal
 * (keputusan user 2026-12-26: paling mending; diperlambat = lemes,
 * offline kecil = robot/tua/kosong). Tutur offline tetap cadangan
 * otomatis bila online gagal, dan bisa dipilih manual.
 */
enum class VoiceChoice(
    val id: String,
    val label: String,
    /** Speaker id di model offline masing-masing. */
    val sid: Int,
    val isSupertonic: Boolean,
    /** Nama suara Edge TTS; null berarti suara offline. */
    val edgeVoiceName: String? = null,
) {
    EDGE_GADIS("edge-gadis", "Gadis (online, utama)", 2, false, "id-ID-GadisNeural"),
    EDGE_ARDI("edge-ardi", "Ardi (online)", 3, false, "id-ID-ArdiNeural"),
    TUTUR_PEREMPUAN_1("tutur-0", "Tutur Perempuan 1 (offline)", 0, false),
    TUTUR_PEREMPUAN_2("tutur-1", "Tutur Perempuan 2 (offline)", 1, false),
    TUTUR_PEREMPUAN_3("tutur-2", "Tutur Perempuan 3 (offline)", 2, false),
    TUTUR_LAKI_LAKI("tutur-3", "Tutur Laki-laki (offline)", 3, false),
    SUPERTONIC_LAKI_LAKI("supertonic-m1", "Laki-laki Supertonic (unduhan)", 5, true);

    val isOnline: Boolean get() = edgeVoiceName != null

    /** Suara offline untuk fallback/pra-muat model. */
    val offlineFallback: VoiceChoice
        get() = if (isOnline) TUTUR_PEREMPUAN_3 else this

    companion object {
        val DEFAULT = EDGE_GADIS
        fun fromId(id: String?): VoiceChoice =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * Persiapan teks suara OFFLINE (contoh kejelasan 4+5, 2026-12-26):
 * normalisasi angka/slang supaya fonem Indonesia tidak mengeja apa
 * adanya, lalu pecah per frasa untuk jeda napas nyata antar segmen.
 * Suara online Gadis tidak memakai ini (server sudah natural).
 */
object OfflineSpeechText {
    data class Segment(val text: String, val pauseAfterMs: Long)

    private val SLANG = mapOf(
        "banget" to "sekali", "bgt" to "sekali",
        "live-nya" to "laif-nya", "live" to "laif",
        "tap-tap" to "tep-tep", "like" to "laik",
        "yg" to "yang", "dgn" to "dengan", "utk" to "untuk",
        "jgn" to "jangan", "udah" to "sudah", "udh" to "sudah",
        "gak" to "tidak", "nggak" to "tidak", "ga" to "tidak",
        "kk" to "kakak", "kak" to "kakak",
        "makasih" to "terima kasih", "thanks" to "terima kasih",
        "folback" to "folbek", "follow" to "folow",
    )

    private val ONES = arrayOf(
        "nol", "satu", "dua", "tiga", "empat", "lima", "enam",
        "tujuh", "delapan", "sembilan", "sepuluh", "sebelas",
    )

    fun numberToWords(n: Long): String = when {
        n < 0 -> "minus " + numberToWords(-n)
        n < 12 -> ONES[n.toInt()]
        n < 20 -> numberToWords(n - 10) + " belas"
        n < 100 -> numberToWords(n / 10) + " puluh" +
            if (n % 10 == 0L) "" else " " + numberToWords(n % 10)
        n < 200 -> "seratus" +
            if (n % 100 == 0L) "" else " " + numberToWords(n % 100)
        n < 1_000 -> numberToWords(n / 100) + " ratus" +
            if (n % 100 == 0L) "" else " " + numberToWords(n % 100)
        n < 2_000 -> "seribu" +
            if (n % 1_000 == 0L) "" else " " + numberToWords(n % 1_000)
        n < 1_000_000 -> numberToWords(n / 1_000) + " ribu" +
            if (n % 1_000 == 0L) "" else " " + numberToWords(n % 1_000)
        n < 1_000_000_000 -> numberToWords(n / 1_000_000) + " juta" +
            if (n % 1_000_000 == 0L) "" else " " + numberToWords(n % 1_000_000)
        else -> n.toString()
    }

    /** Normalisasi angka (termasuk pola "10 ribu") + slang umum. */
    fun normalize(text: String): String {
        var result = text.replace(
            Regex("""(?i)\b(\d[\d.]*)\s*(ribu|juta|k)\b""")
        ) { m ->
            val digits = m.groupValues[1].replace(".", "")
            val base = digits.toLongOrNull()
            if (base == null) m.value
            else numberToWords(base) + " " +
                if (m.groupValues[2].lowercase() == "k") "ribu"
                else m.groupValues[2].lowercase()
        }
        result = result.replace(Regex("""\b\d[\d.]*\b""")) { m ->
            val value = m.value.replace(".", "").toLongOrNull()
            if (value == null || value > 999_999_999L) m.value
            else numberToWords(value)
        }
        result = result.replace(Regex("""(?i)[\p{L}-]+""")) { m ->
            SLANG[m.value.lowercase()] ?: m.value
        }
        return result.replace(Regex("""\s+"""), " ").trim()
    }

    /**
     * Pecah teks ternormalisasi per frasa: jeda 220 ms sesudah koma/
     * titik dua, 380 ms sesudah akhir kalimat (contoh kejelasan 4).
     */
    fun segments(text: String): List<Segment> {
        val normalized = normalize(text)
        if (normalized.isBlank()) return emptyList()
        val result = mutableListOf<Segment>()
        val current = StringBuilder()
        for (ch in normalized) {
            current.append(ch)
            val pause = when (ch) {
                ',', ':', ';' -> 220L
                '.', '!', '?' -> 380L
                else -> null
            }
            if (pause != null) {
                val segment = current.toString().trim()
                if (segment.any { it.isLetterOrDigit() }) {
                    result.add(Segment(segment, pause))
                }
                current.clear()
            }
        }
        val tail = current.toString().trim()
        if (tail.any { it.isLetterOrDigit() }) {
            result.add(Segment(tail, 0L))
        }
        return result.ifEmpty { listOf(Segment(normalized, 0L)) }
    }
}

/**
 * Normalisasi username TikTok dari isian/tempelan user: buang spasi,
 * @ di depan, dan ambil username dari URL profil
 * (https://www.tiktok.com/@nama/live?x=1 -> nama).
 */
object TikTokUsername {
    private val PROFILE_URL = Regex(
        """(?i)tiktok\.com/@([A-Za-z0-9._]+)""",
    )

    fun normalize(raw: String): String {
        val trimmed = raw.trim()
        PROFILE_URL.find(trimmed)?.let { return it.groupValues[1].trimEnd('.') }
        return trimmed
            .removePrefix("@")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .replace(" ", "")
            .trim()
            .trimEnd('.')
    }
}

/**
 * Perbaikan parameter HTTP bawaan TikTokLiveJava, terbukti dari uji
 * reproduksi 2026-12-26 (host asyaasyaa845 sedang live, user.status=2):
 * GET webcast/room/info dengan parameter lengkap library membalas
 * HTTP 200 badan KOSONG, sehingga LiveDataMapper melempar
 * "JsonObject not found in LiveData.Response". Biseksi parameter:
 * hanya version_code=180800 penyebabnya (200 0 byte); tanpa
 * version_code respons JSON 51 KB; version_code>=300000 juga JSON.
 * tiktok-live-connector Node hanya memakai version_code di URL
 * websocket, bukan parameter HTTP. Jadi buang dari parameter HTTP.
 */
object TikTokHttpParams {
    fun fix(params: MutableMap<String, Any>) {
        params.remove("version_code")
    }
}

enum class ConnectFailureKind {
    TIDAK_LIVE, TIDAK_DITEMUKAN, JARINGAN, SIGNING, DIBLOKIR, LIBRARY, LAINNYA,
}

data class ConnectFailure(
    val kind: ConnectFailureKind,
    val message: String,
    /** True bila layak dicoba lagi otomatis (jaringan/signing sesaat). */
    val retryable: Boolean,
    /** Ringkasan teknis untuk status UI + log, supaya sebab asli tidak tertelan. */
    val detail: String,
)

/**
 * Pemetaan error koneksi TikTokLiveJava ke pesan yang benar.
 *
 * Pelajaran v1.1.1 (user 2026-12-26): username nyata ceeeece_nb yang
 * disalin langsung dari TikTok dilaporkan "tidak ditemukan". Bukti
 * log HP segar (DevMCP, izin user, 2026-12-26 03:47 WIB): percobaan
 * pertama TikTokLiveRequestException disebabkan
 * httpcompat.HttpConnectTimeoutException "timeout: timeout" di
 * getLiveUserData; percobaan berikutnya berulang
 * TikTokLiveOfflineHostException "User is offline: ceeeece_nb".
 * Jadi library berhasil menghubungi TikTok, username ditemukan,
 * host sedang tidak live; UI lama memetakannya jadi pesan
 * menyesatkan dan retry mengulang untuk offline. Reproduksi dari
 * lingkungan build juga menunjukkan tanpa parameter aid=1988 TikTok
 * membalas params_error, dengan aid data user kembali (liveRoom
 * status 4 = tidak live), jadi aid ditambahkan di konfigurasi.
 * Pemetaan lama juga menyamakan UnknownHostException (DNS) dan
 * semua pesan mengandung "not found" menjadi "username tidak
 * ditemukan". Di sini tiap sebab dibedakan dari nama kelas lengkap
 * + pesan aslinya, offline tidak di-retry, dan detail teknis selalu
 * ikut ditampilkan.
 */
object ConnectErrorMapper {
    fun map(
        classNames: List<String>,
        messages: List<String>,
        username: String,
    ): ConnectFailure {
        val classes = classNames.joinToString(" ")
        val msg = messages.filter { it.isNotBlank() }.joinToString(" | ")
        val detail = buildString {
            append(classNames.firstOrNull()?.substringAfterLast('.') ?: "Error")
            if (msg.isNotBlank()) append(": ").append(msg)
        }.take(240)
        fun failure(
            kind: ConnectFailureKind,
            message: String,
            retryable: Boolean,
        ) = ConnectFailure(kind, "$message\nDetail: $detail", retryable, detail)

        return when {
            classes.contains("TikTokLiveOfflineHostException") ||
                msg.contains("User is offline", ignoreCase = true) ->
                failure(
                    ConnectFailureKind.TIDAK_LIVE,
                    "@$username sedang tidak live. Hubungkan lagi saat live dimulai.",
                    retryable = false,
                )
            classes.contains("TikTokLiveUnknownHostException") ->
                // Library melempar ini untuk user_not_found, tapi juga
                // bila respons TikTok bukan JSON yang diharapkan
                // (captcha/blokir -> mapper mengembalikan NotFound).
                failure(
                    ConnectFailureKind.TIDAK_DITEMUKAN,
                    "TikTok tidak mengembalikan data live @$username. " +
                        "Bisa jadi username salah ketik, atau TikTok sedang " +
                        "memblokir/meminta captcha. Bila username sudah benar, " +
                        "coba lagi nanti.",
                    retryable = false,
                )
            msg.contains("params_error", ignoreCase = true) ||
                msg.contains("Unable to fetch roomID", ignoreCase = true) ->
                failure(
                    ConnectFailureKind.LIBRARY,
                    "TikTok menolak parameter permintaan data live " +
                        "(params_error). Ini bukan username salah; protokol " +
                        "library mungkin berubah.",
                    retryable = false,
                )
            msg.contains("Anonymous access is not available", ignoreCase = true) ->
                failure(
                    ConnectFailureKind.SIGNING,
                    "Server penanda tangan TikTok menolak akses anonim dari " +
                        "jaringan ini. Isi API key EulerStream gratis di " +
                        "pengaturan Baca Komentar, lalu hubungkan lagi.",
                    retryable = false,
                )
            classes.contains("TikTokSignServerException") ->
                when {
                    msg.contains("rate limit", ignoreCase = true) ||
                        msg.contains("429") -> failure(
                        ConnectFailureKind.SIGNING,
                        "Server penanda tangan TikTok membatasi permintaan, tunggu sebentar.",
                        retryable = true,
                    )
                    msg.contains("Cloudflare", ignoreCase = true) ||
                        msg.contains("420") -> failure(
                        ConnectFailureKind.DIBLOKIR,
                        "Koneksi diblokir TikTok (Cloudflare), coba lagi nanti.",
                        retryable = true,
                    )
                    else -> failure(
                        ConnectFailureKind.SIGNING,
                        "Server penanda tangan TikTok gagal, coba lagi.",
                        retryable = true,
                    )
                }
            classes.contains("HttpConnectTimeoutException") ||
                classes.contains("HttpTimeoutException") ||
                msg.contains("timeout", ignoreCase = true) ->
                failure(
                    ConnectFailureKind.JARINGAN,
                    "Koneksi ke TikTok timeout, coba lagi.",
                    retryable = true,
                )
            // DNS/jaringan: java.net.UnknownHostException BUKAN username
            // tidak ditemukan. Nama kelas lengkap membedakannya dari
            // TikTokLiveUnknownHostException di atas.
            classes.contains("java.net.UnknownHostException") ||
                classes.contains("SocketTimeoutException") ||
                classes.contains("ConnectException") ||
                classes.contains("SocketException") ||
                classes.contains("SSLException") ||
                classes.contains("java.io.IOException") ->
                failure(
                    ConnectFailureKind.JARINGAN,
                    "Jaringan gagal menjangkau TikTok. Periksa koneksi internet lalu coba lagi.",
                    retryable = true,
                )
            classes.contains("TikTokLiveRequestException") ->
                failure(
                    ConnectFailureKind.LIBRARY,
                    "Permintaan ke TikTok gagal. Ini bukan username salah; " +
                        "TikTok mungkin mengubah protokolnya.",
                    retryable = true,
                )
            msg.contains("user_not_found", ignoreCase = true) ->
                failure(
                    ConnectFailureKind.TIDAK_DITEMUKAN,
                    "Username @$username tidak ditemukan di TikTok. Periksa ejaannya.",
                    retryable = false,
                )
            else -> failure(
                ConnectFailureKind.LAINNYA,
                "Gagal terhubung ke live @$username.",
                retryable = true,
            )
        }
    }

    /** Dari Throwable + rantai cause-nya. */
    fun map(error: Throwable, username: String): ConnectFailure {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        return map(
            classNames = chain.map { it.javaClass.name },
            messages = chain.map { it.message.orEmpty() },
            username = username,
        )
    }
}

/** Hasil probe HTTP sebelum connect (ala tiktok-live-connector). */
data class LiveProbe(
    /** user.status dari api-live/user/room: 2 live, 3 jeda, 4 offline. */
    val userStatus: Int?,
    /** data.status dari webcast room/info, null bila tidak dicek/gagal. */
    val roomStatus: Int?,
    /** alive dari webcast room/check_alive, null bila tidak dicek/gagal. */
    val alive: Boolean?,
    val roomId: String?,
    /** message mentah TikTok, mis. user_not_found / params_error. */
    val message: String?,
)

enum class LiveProbeDecision { CONNECT, OFFLINE, NOT_FOUND, PARAMS_ERROR }

/**
 * Keputusan probe: JANGAN percaya user.status=4 sendirian (false
 * offline terbukti 2026-12-26, host sedang live). Bila room/info atau
 * check_alive bilang hidup, tetap connect. Offline hanya bila semua
 * sumber yang berhasil dicek sepakat offline.
 */
object LiveProbeLogic {
    fun decide(probe: LiveProbe): LiveProbeDecision = when {
        probe.message == "user_not_found" -> LiveProbeDecision.NOT_FOUND
        probe.message == "params_error" -> LiveProbeDecision.PARAMS_ERROR
        probe.userStatus == 2 || probe.userStatus == 3 -> LiveProbeDecision.CONNECT
        probe.roomStatus == 2 || probe.roomStatus == 3 -> LiveProbeDecision.CONNECT
        probe.alive == true -> LiveProbeDecision.CONNECT
        probe.roomId.isNullOrBlank() && probe.userStatus == null ->
            LiveProbeDecision.NOT_FOUND
        else -> LiveProbeDecision.OFFLINE
    }

    fun detail(probe: LiveProbe): String =
        "user.status=${probe.userStatus} room.status=${probe.roomStatus} " +
            "alive=${probe.alive} roomId=${probe.roomId} message=${probe.message}"
}
