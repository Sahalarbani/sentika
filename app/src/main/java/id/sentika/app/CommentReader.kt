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
 * Antrean baca terbatas: bila menumpuk, yang paling lama dibuang dan
 * dihitung. Komentar yang sama persis berurutan (spam berulang dari
 * orang yang sama) tidak dimasukkan dua kali.
 */
class SpeechQueue(private val maxSize: Int = 8) {
    private val queue = ArrayDeque<String>()
    private var lastEnqueued: String? = null

    var droppedCount: Long = 0L
        private set

    val size: Int get() = queue.size

    /** True bila masuk antrean. */
    fun offer(text: String): Boolean {
        if (text.isBlank()) return false
        if (text == lastEnqueued) return false
        if (queue.size >= maxSize) {
            queue.removeFirst()
            droppedCount++
        }
        queue.addLast(text)
        lastEnqueued = text
        return true
    }

    fun poll(): String? = if (queue.isEmpty()) null else queue.removeFirst()

    fun clear() {
        queue.clear()
        lastEnqueued = null
    }
}
