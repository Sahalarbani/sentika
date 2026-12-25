package id.sentika.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val EDGE_TAG = "SentikaEdgeTts"

/**
 * Suara online Edge TTS (keputusan user 2026-12-26): Gadis kecepatan
 * NORMAL dinilai paling mending; versi diperlambat dinilai lemes, dan
 * suara offline kecil dinilai robot/tua/kosong. Syarat user: muda,
 * jelas, isinya sampai.
 *
 * Protokol ini TIDAK resmi: websocket fitur Read Aloud Microsoft Edge
 * dengan TrustedClientToken bawaan Edge + token DRM Sec-MS-GEC,
 * mengikuti acuan implementasi edge-tts (rany2/edge-tts). Microsoft
 * bisa mengubah token/DRM/protokol atau membatasi IP kapan saja
 * (terbukti saat contoh dibuat: dua percobaan pertama ditutup server
 * 1006 sebelum audio). Karena itu pemanggil WAJIB fallback ke suara
 * offline Tutur terbundel bila sintesis gagal/timeout/tidak ada
 * internet; aplikasi tidak boleh bisu gara-gara jalur ini.
 */
object EdgeTts {
    // Token publik bawaan Microsoft Edge untuk Read Aloud (sama di
    // semua instalasi Edge, bukan kredensial user).
    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
    private const val SEC_MS_GEC_VERSION = "2-$CHROMIUM_FULL_VERSION"
    private const val WSS_BASE =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"

    /** Token DRM Sec-MS-GEC v2 untuk waktu Unix tertentu (detik). */
    fun secMsGec(unixSeconds: Long): String {
        var ticks = unixSeconds + 11644473600L // epoch Windows 1601
        ticks -= ticks % 300L // bulatkan ke bawah 5 menit
        ticks *= 10_000_000L // ke satuan 100 ns
        val data = "$ticks$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val digest = EdgeDrm.sha256Digest(data)
        val cs64 = EdgeDrm.cs64Digest(data, digest)
        return cs64 + "-" + digest.joinToString("") { "%02X".format(it) }
    }

    private fun connectId(): String = UUID.randomUUID().toString().replace("-", "")

    private fun dateToString(): String {
        val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun buildSsml(voiceName: String, text: String): String =
        "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='id-ID'>" +
            "<voice name='$voiceName'>" +
            // Keputusan user: kecepatan NORMAL. Diperlambat = lemes.
            "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>" +
            escapeXml(text) +
            "</prosody></voice></speak>"

    /**
     * Sintesis satu kalimat jadi MP3 utuh. Maksimal 1 retry singkat
     * (total 2 percobaan); gagal dilempar supaya pemanggil fallback
     * offline. Panggil dari thread latar.
     */
    fun synthesize(voiceName: String, text: String): ByteArray {
        var lastError: Throwable? = null
        for (attempt in 1..2) {
            try {
                return synthesizeOnce(voiceName, text)
            } catch (e: Throwable) {
                lastError = e
                Log.w(EDGE_TAG, "sintesis Edge gagal percobaan $attempt: ${e.message}")
                if (attempt == 1) Thread.sleep(600L)
            }
        }
        throw IllegalStateException(
            "Suara online gagal: ${lastError?.message ?: "tidak diketahui"}",
            lastError,
        )
    }

    private fun synthesizeOnce(voiceName: String, text: String): ByteArray {
        val url = "$WSS_BASE?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=${connectId()}" +
            "&Sec-MS-GEC=${secMsGec(System.currentTimeMillis() / 1000L)}" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"
        val muid = ByteArray(16).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02X".format(it) }
        val headers = mapOf(
            "Pragma" to "no-cache",
            "Cache-Control" to "no-cache",
            "Origin" to "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 " +
                "Safari/537.36 Edg/143.0.0.0",
            "Accept-Encoding" to "gzip, deflate, br, zstd",
            "Accept-Language" to "en-US,en;q=0.9",
            "Cookie" to "muid=$muid;",
        )
        val audio = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        val turnEnded = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = java.util.concurrent.atomic.AtomicReference<String?>(null)

        val client = object : WebSocketClient(URI(url), Draft_6455(), headers, 8_000) {
            override fun onOpen(handshakedata: ServerHandshake?) {
                send(
                    "X-Timestamp:${dateToString()}\r\n" +
                        "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{" +
                        "\"sentenceBoundaryEnabled\":\"true\",\"wordBoundaryEnabled\":\"false\"}," +
                        "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"" +
                        "}}}}\r\n"
                )
                send(
                    "X-RequestId:${connectId()}\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:${dateToString()}Z\r\n" +
                        "Path:ssml\r\n\r\n" +
                        buildSsml(voiceName, text)
                )
            }

            override fun onMessage(message: String) {
                if (message.contains("Path:turn.end")) {
                    turnEnded.set(true)
                    done.countDown()
                }
            }

            override fun onMessage(bytes: ByteBuffer) {
                val data = ByteArray(bytes.remaining()).also { bytes.get(it) }
                if (data.size < 2) return
                val headerLength = ((data[0].toInt() and 0xFF) shl 8) or
                    (data[1].toInt() and 0xFF)
                if (headerLength > data.size - 2) return
                val header = String(data, 2, headerLength, Charsets.UTF_8)
                if (!header.contains("Path:audio")) return
                // Badan audio sesudah pemisah header \r\n\r\n.
                val bodyStart = 2 + headerLength + 2
                if (bodyStart < data.size) {
                    synchronized(audio) { audio.write(data, bodyStart, data.size - bodyStart) }
                }
            }

            override fun onClose(code: Int, reason: String?, remote: Boolean) {
                if (!turnEnded.get()) failure.set("koneksi ditutup server (kode $code ${reason.orEmpty()})")
                done.countDown()
            }

            override fun onError(ex: Exception?) {
                failure.set(ex?.message ?: "error websocket")
                done.countDown()
            }
        }
        try {
            if (!client.connectBlocking(8L, TimeUnit.SECONDS)) {
                throw IllegalStateException("timeout menghubungi server suara online")
            }
            if (!done.await(18L, TimeUnit.SECONDS)) {
                throw IllegalStateException("timeout menunggu audio suara online")
            }
        } finally {
            runCatching { client.closeBlocking() }
        }
        val bytes = synchronized(audio) { audio.toByteArray() }
        if (!turnEnded.get() || bytes.isEmpty()) {
            throw IllegalStateException(failure.get() ?: "server suara online tidak mengirim audio")
        }
        Log.i(EDGE_TAG, "audio Edge diterima ${bytes.size} byte suara=$voiceName")
        return bytes
    }

    /**
     * Putar MP3 sampai selesai tuntas (listener selesai, bukan stop
     * paksa di tengah) supaya ujung bacaan tidak kepotong. Audio focus
     * ducking sama seperti jalur offline.
     */
    fun playMp3(context: Context, mp3: ByteArray) {
        val file = File(context.cacheDir, "edge-tts.mp3")
        file.writeBytes(mp3)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        audioManager.requestAudioFocus(focusRequest)
        val player = MediaPlayer()
        try {
            val finished = CountDownLatch(1)
            player.setAudioAttributes(attributes)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { finished.countDown() }
            player.setOnErrorListener { _, what, extra ->
                Log.w(EDGE_TAG, "MediaPlayer error what=$what extra=$extra")
                finished.countDown()
                true
            }
            player.prepare()
            val durationMs = player.duration.coerceAtLeast(0).toLong()
            player.start()
            // Tunggu selesai + margin; jangan stop sebelum tuntas.
            finished.await(durationMs + 5_000L, TimeUnit.MILLISECONDS)
        } finally {
            runCatching { player.release() }
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }
}

/**
 * Port algoritma token DRM edge-tts (drm.py): digest SHA-256 termodifikasi
 * (prefix rahasia 57 byte ter-encode di konstanta jadwal/keadaan) + CS64.
 * Diverifikasi unit test terhadap vektor edge-tts 7.4.2.
 */
internal object EdgeDrm {
    private const val MASK = 0xFFFFFFFFL

    private val INITIAL = longArrayOf(
        0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
        0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19,
    )
    private val STATE = longArrayOf(
        0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A,
        0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2,
    )
    private val SCHEDULE = longArrayOf(
        0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA,
        0xA622EE8C, 0xD1DD9491, 0xC0DD25A0, 0xF9E70AB6,
        0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33,
        0xD258B060, 0x72766564,
    )
    private val K = longArrayOf(
        0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5,
        0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
        0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3,
        0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174,
        0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC,
        0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
        0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7,
        0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
        0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13,
        0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
        0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3,
        0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
        0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5,
        0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
        0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208,
        0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2,
    )
    private const val ADJUSTMENT = 0xC9DC06A7L
    private val BLOCK_K: LongArray = K.copyOf().also { it[14] = ADJUSTMENT }
    private const val SIGMA0_ADJ = 0x059C0B80L
    private const val SIGMA1_ADJ = 0x000B92C0L

    private fun rotr(x: Long, n: Int): Long =
        ((x ushr n) or (x shl (32 - n))) and MASK

    private fun sigma0(x: Long): Long =
        rotr(x, 7) xor rotr(x, 18) xor (x ushr 3)

    private fun sigma1(x: Long): Long =
        rotr(x, 17) xor rotr(x, 19) xor (x ushr 10)

    private fun expand(words: LongArray, firstWord: Int) {
        for (i in firstWord until 64) {
            val s1 = sigma1(words[i - 2])
            val s0 = sigma0(words[i - 15])
            words[i] = (s1 + words[i - 7] + s0 + words[i - 16]) and MASK
        }
    }

    private fun rounds(state: LongArray, words: LongArray, firstRound: Int): LongArray {
        val constants = if (firstRound == 14) BLOCK_K else K
        var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
        var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
        for (i in firstRound until 64) {
            val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
            val ch = (e and f) xor (e.inv() and g)
            val t1 = (h + s1 + (ch and MASK) + constants[i] + words[i]) and MASK
            val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val t2 = (s0 + (maj and MASK)) and MASK
            h = g; g = f; f = e
            e = (d + t1) and MASK
            d = c; c = b; b = a
            a = (t1 + t2) and MASK
        }
        return longArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun sha256Init(first7: ByteArray): LongArray {
        val words = LongArray(64)
        words[14] = ((first7[0].toLong() and 0xFF) shl 16) or
            ((first7[1].toLong() and 0xFF) shl 8) or (first7[2].toLong() and 0xFF)
        words[15] = ((first7[3].toLong() and 0xFF) shl 24) or
            ((first7[4].toLong() and 0xFF) shl 16) or
            ((first7[5].toLong() and 0xFF) shl 8) or (first7[6].toLong() and 0xFF)
        for (i in 16 until 30) {
            var value = SCHEDULE[i - 16]
            if (i - 2 >= 14) {
                value += if (i == 16) sigma1(words[i - 2]) xor SIGMA1_ADJ
                else sigma1(words[i - 2])
            }
            if (i - 7 >= 14) value += words[i - 7]
            if (i - 15 >= 14) {
                value += if (i == 29) sigma0(words[i - 15]) xor SIGMA0_ADJ
                else sigma0(words[i - 15])
            }
            words[i] = value and MASK
        }
        words[30] = (sigma1(words[28]) + words[23] + sigma0(words[15]) +
            words[14] + ADJUSTMENT - K[14]) and MASK
        expand(words, 31)
        val working = rounds(STATE, words, 14)
        return LongArray(8) { (INITIAL[it] + working[it]) and MASK }
    }

    fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "data token minimal 7 byte" }
        val length = 57 + data.size
        val tail = data.copyOfRange(7, data.size)
        val zeroCount = ((55 - length) % 64 + 64) % 64
        val padded = ByteArray(tail.size + 1 + zeroCount + 8)
        tail.copyInto(padded)
        padded[tail.size] = 0x80.toByte()
        var bitLength = length.toLong() * 8L
        for (i in 7 downTo 0) {
            padded[padded.size - 8 + i] = (bitLength and 0xFF).toByte()
            bitLength = bitLength ushr 8
        }
        var state = sha256Init(data.copyOfRange(0, 7))
        var offset = 0
        while (offset < padded.size) {
            val words = LongArray(64)
            for (i in 0 until 16) {
                val p = offset + i * 4
                words[i] = ((padded[p].toLong() and 0xFF) shl 24) or
                    ((padded[p + 1].toLong() and 0xFF) shl 16) or
                    ((padded[p + 2].toLong() and 0xFF) shl 8) or
                    (padded[p + 3].toLong() and 0xFF)
            }
            expand(words, 16)
            val working = rounds(state, words, 0)
            state = LongArray(8) { (state[it] + working[it]) and MASK }
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (state[i] ushr 24).toByte()
            out[i * 4 + 1] = (state[i] ushr 16).toByte()
            out[i * 4 + 2] = (state[i] ushr 8).toByte()
            out[i * 4 + 3] = state[i].toByte()
        }
        return out
    }

    private val CS64_COEFFICIENTS = arrayOf(
        0xE82E91B1L to 0xB32700D0L, 0x44DE24C6L to 0x88DFF51DL,
        0x3BEB65BCL to 0x29514038L, 0xC89C5933L to 0xB328CBDFL,
        0x8D1EC211L to 0xD405B4D5L, 0x314EF5D5L to 0x26E55F3CL,
        0xE92491B1L to 0x607801C6L, 0xF0A5B9D5L to 0x82B2C1FBL,
        0x06064CF3L to 0xFA51A3DAL, 0xDA79FA60L to 0x207CC464L,
        0xBED20560L to 0x3C3C74F3L, 0x89F9C9F8L to 0xD2D14B61L,
        0x35FA38C6L to 0xBB04A2C1L, 0xCB49E3C6L to 0xC5626167L,
    )
    private const val CS64_FACTOR = 0x82893933L
    private const val CS64_ADJ0 = 0xF2F90B1AL
    private const val CS64_ADJ1 = 0x0B1A0000L

    private fun rol16(x: Long): Long {
        val v = x and MASK
        return ((v shl 16) or (v ushr 16)) and MASK
    }

    private fun leWord(bytes: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 4) {
            val idx = offset + i
            val b = if (idx < bytes.size) bytes[idx].toLong() and 0xFF else 0L
            result = result or (b shl (8 * i))
        }
        return result
    }

    /** CS64 sebagai 16 hex uppercase (2 word little-endian). */
    fun cs64Digest(data: ByteArray, digest: ByteArray): String {
        val keyA = leWord(digest, 0) or 1L
        val keyB = leWord(digest, 4) or 1L
        val factors = longArrayOf(
            (keyA * CS64_FACTOR) and MASK,
            (keyB * CS64_FACTOR) and MASK,
        )
        val terms = mutableListOf<Long>()
        val offsets = mutableListOf<Long>()
        CS64_COEFFICIENTS.forEachIndexed { index, (coefficient, offset) ->
            terms.add((coefficient * factors[index % 2]) and MASK)
            offsets.add(offset)
        }
        val prefixed = byteArrayOf(0) + data
        var wordCount = (prefixed.size + 3) / 4
        if (wordCount % 2 == 1) wordCount++
        for (index in 0 until wordCount) {
            val word = leWord(prefixed, index * 4)
            var term = word * (if (index % 2 == 0) keyA else keyB)
            var offset = rol16(word) *
                (if (index % 2 == 0) 0xEF0569FBL else 0xC31713DBL)
            if (index == 0) {
                term += CS64_ADJ0 * factors[0]
                offset += CS64_ADJ1
            }
            terms.add(term and MASK)
            offsets.add(offset and MASK)
        }
        var swapAcc = 0L
        var swapLast = 0L
        var state = 0L
        var acc = 0L
        var index = 0
        while (index < terms.size) {
            val x = terms[index]
            val y = terms[index + 1]
            var t = rol16((offsets[index] + x) and MASK)
            var q = (t * 0x76F50F34L) and MASK
            swapAcc = (swapAcc + ((rol16(q) * 0xC3EFEA97L + q) and MASK)) and MASK
            t = rol16((offsets[index + 1] + y) and MASK)
            q = (t * 0x1881CE3CL) and MASK
            swapLast = (rol16(q) * 0x35BD1EC9L + q) and MASK
            swapAcc = (swapAcc + swapLast) and MASK

            state = (state * keyA + x) and MASK
            state = (rol16(state) * 0xCF98B111L) and MASK
            state = (rol16(state) * 0x87085B9FL) and MASK
            state = (rol16(state) * 0x12CEB96DL) and MASK
            state = (rol16(state) * 0x257E1D83L) and MASK
            acc = (acc + state) and MASK
            t = (state * keyB + y) and MASK
            t = (rol16(t) * 0xA27416F5L) and MASK
            t = (rol16(t) * 0xD38396FFL) and MASK
            state = (rol16((rol16(t) * 0x7C932B89L) and MASK) * 0xBFA49F69L) and MASK
            acc = (acc + state) and MASK
            index += 2
        }
        val word0 = (swapLast xor state) and MASK
        val word1 = (swapAcc xor acc) and MASK
        val bytes = ByteArray(8)
        for (i in 0 until 4) {
            bytes[i] = (word0 ushr (8 * i)).toByte()
            bytes[4 + i] = (word1 ushr (8 * i)).toByte()
        }
        return bytes.joinToString("") { "%02X".format(it) }
    }
}
