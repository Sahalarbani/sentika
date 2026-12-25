package id.sentika.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SentikaSettings(
    val mode: RhythmMode = RhythmMode.MANUSIA_CEPAT,
    val speed: Float = 1f,
    val minMs: Int = 140,
    val maxMs: Int = 230,
    val jitterPx: Int = 18,
    /** 0 = mati. */
    val timerMinutes: Int = 30,
    /** Putar rekaman gerakan user (jalur utama bila rekaman ada). */
    val useRecording: Boolean = true,
    val playbackSpeed: Float = 1f,
    /** Baca Komentar Live: username default pilihan user sendiri (tanpa @), kosong bila belum diatur. Tidak pernah diisi dari aplikasi. */
    val tiktokUsername: String = "",
    val readSenderName: Boolean = true,
    val announceGift: Boolean = true,
    val announceFollow: Boolean = false,
    /** Kecepatan suara OFFLINE; default 0,75x (contoh kejelasan 4+5).
     * Suara online Gadis selalu kecepatan normal (diperlambat=lemes). */
    val speechSpeed: Float = 0.75f,
    /** Suara Baca Komentar; default Gadis online (keputusan 2026-12-26). */
    val voice: VoiceChoice = VoiceChoice.DEFAULT,
    /** API key EulerStream opsional milik user; kosong = akses anonim. */
    val eulerApiKey: String = "",
)

object SettingsStore {
    private const val PREFS = "sentika_settings"

    fun load(context: Context): SentikaSettings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = runCatching {
            RhythmMode.valueOf(p.getString("mode", RhythmMode.MANUSIA_CEPAT.name)!!)
        }.getOrDefault(RhythmMode.MANUSIA_CEPAT)
        return SentikaSettings(
            mode = mode,
            speed = p.getFloat("speed", 1f).coerceIn(0.7f, 1.4f),
            minMs = p.getInt("minMs", 140).coerceIn(80, 1_000),
            maxMs = p.getInt("maxMs", 230).coerceIn(90, 1_500),
            jitterPx = p.getInt("jitterPx", 18).coerceIn(0, 60),
            timerMinutes = p.getInt("timerMinutes", 30).coerceIn(0, 600),
            useRecording = p.getBoolean("useRecording", true),
            playbackSpeed = p.getFloat("playbackSpeed", 1f).coerceIn(0.8f, 1.2f),
            tiktokUsername = p.getString("tiktokUsername", "") ?: "",
            readSenderName = p.getBoolean("readSenderName", true),
            announceGift = p.getBoolean("announceGift", true),
            announceFollow = p.getBoolean("announceFollow", false),
            // Migrasi sekali v1.2.2: suara utama Gadis online normal,
            // offline cadangan 0,75x+jeda+normalisasi. Tanpa penanda
            // v3, paksa default baru sekali; sesudah user memilih
            // sendiri, pilihannya dihormati.
            speechSpeed = if (p.contains("voiceModelV3")) {
                p.getFloat("speechSpeed", 0.75f).coerceIn(0.7f, 1.5f)
            } else {
                0.75f
            },
            voice = if (p.contains("voiceModelV3")) {
                VoiceChoice.fromId(p.getString("voice", VoiceChoice.DEFAULT.id))
            } else {
                VoiceChoice.DEFAULT
            },
            eulerApiKey = p.getString("eulerApiKey", "") ?: "",
        )
    }

    fun save(context: Context, s: SentikaSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("mode", s.mode.name)
            .putFloat("speed", s.speed)
            .putInt("minMs", s.minMs)
            .putInt("maxMs", s.maxMs)
            .putInt("jitterPx", s.jitterPx)
            .putInt("timerMinutes", s.timerMinutes)
            .putBoolean("useRecording", s.useRecording)
            .putFloat("playbackSpeed", s.playbackSpeed)
            .putString("tiktokUsername", s.tiktokUsername)
            .putBoolean("readSenderName", s.readSenderName)
            .putBoolean("announceGift", s.announceGift)
            .putBoolean("announceFollow", s.announceFollow)
            .putFloat("speechSpeed", s.speechSpeed)
            .putString("voice", s.voice.id)
            .putString("eulerApiKey", s.eulerApiKey.trim())
            .putBoolean("voiceModelV2", true)
            .putBoolean("voiceModelV3", true)
            .apply()
    }

    fun loadMarkerPos(context: Context): Pair<Int, Int>? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("markerX")) return null
        return p.getInt("markerX", 0) to p.getInt("markerY", 0)
    }

    fun saveMarkerPos(context: Context, x: Int, y: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("markerX", x).putInt("markerY", y).apply()
    }

    fun loadPillPos(context: Context): Pair<Int, Int>? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.contains("pillX")) return null
        return p.getInt("pillX", 0) to p.getInt("pillY", 0)
    }

    fun savePillPos(context: Context, x: Int, y: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("pillX", x).putInt("pillY", y).apply()
    }
}

/** Keadaan mesin yang dibaca UI dan overlay. Satu sumber kebenaran. */
object EngineState {
    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _overlayVisible = MutableStateFlow(false)
    /** True bila window overlay (marker/pill/perekam) sedang tampil. */
    val overlayVisible: StateFlow<Boolean> = _overlayVisible

    private val _tapCount = MutableStateFlow(0L)
    val tapCount: StateFlow<Long> = _tapCount

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    fun setServiceConnected(v: Boolean) { _serviceConnected.value = v }
    fun setRunning(v: Boolean) { _running.value = v }
    fun setOverlayVisible(v: Boolean) { _overlayVisible.value = v }
    fun resetCount() { _tapCount.value = 0L }
    fun incrementCount() { _tapCount.value += 1L }
    fun setError(message: String?) { _lastError.value = message }

    private val _recordingVersion = MutableStateFlow(0)
    /** Naik tiap rekaman overlay tersimpan/dihapus; UI memuat ulang ringkasan. */
    val recordingVersion: StateFlow<Int> = _recordingVersion
    fun bumpRecordingVersion() { _recordingVersion.value += 1 }
}
