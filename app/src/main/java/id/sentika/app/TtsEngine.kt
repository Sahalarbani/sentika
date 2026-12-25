package id.sentika.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

private const val TAG = "SentikaTts"

/**
 * TTS offline build-in: sherpa-onnx + model Piper Indonesia
 * (id_ID-news_tts-medium) yang dibundel di assets APK. TIDAK memakai
 * TextToSpeech bawaan HP sama sekali (keputusan user: TTS HP kadang
 * tidak support). Model diekstrak sekali dari assets ke filesDir
 * dengan penanda versi, lalu dimuat dari file nyata.
 */
class TtsEngine(private val context: Context) {
    @Volatile
    private var tts: OfflineTts? = null

    val isReady: Boolean get() = tts != null

    /** Muat model; panggil dari thread latar. Lempar bila gagal. */
    @Synchronized
    fun ensureLoaded() {
        if (tts != null) return
        val dir = extractModelIfNeeded()
        val onnx = dir.listFiles { f -> f.extension == "onnx" }?.firstOrNull()
            ?: throw IllegalStateException("File model suara tidak ditemukan di ${dir.absolutePath}")
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = onnx.absolutePath,
                    tokens = File(dir, "tokens.txt").absolutePath,
                    dataDir = File(dir, "espeak-ng-data").absolutePath,
                ),
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            maxNumSentences = 1,
        )
        val loaded = OfflineTts(assetManager = null, config = config)
        Log.i(TAG, "model suara dimuat, sampleRate=${loaded.sampleRate()}")
        tts = loaded
    }

    private fun extractModelIfNeeded(): File {
        val root = File(context.filesDir, "tts-model")
        val marker = File(root, ".version")
        if (marker.exists() && marker.readText().trim() == MODEL_VERSION) {
            return File(root, MODEL_DIR)
        }
        Log.i(TAG, "mengekstrak model suara dari assets")
        root.deleteRecursively()
        root.mkdirs()
        copyAssetDir("tts/$MODEL_DIR", File(root, MODEL_DIR))
        marker.writeText(MODEL_VERSION)
        Log.i(TAG, "model suara terekstrak ke ${root.absolutePath}")
        return File(root, MODEL_DIR)
    }

    private fun copyAssetDir(assetPath: String, target: File) {
        val children = context.assets.list(assetPath) ?: emptyArray()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        target.mkdirs()
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(target, child))
        }
    }

    /**
     * Sintesis + putar satu kalimat sampai selesai. Audio focus diminta
     * dengan ducking supaya musik latar mengecil, bukan berhenti total.
     * Panggil dari thread latar.
     */
    fun speak(text: String, speed: Float) {
        ensureLoaded()
        val engine = tts ?: throw IllegalStateException("Mesin suara belum siap")
        val audio = engine.generate(text, 0, speed.coerceIn(0.7f, 1.5f))
        val samples = audio.samples
        if (samples.isEmpty()) {
            Log.w(TAG, "sintesis kosong untuk teks: $text")
            return
        }
        playPcm(samples, audio.sampleRate)
    }

    private fun playPcm(samples: FloatArray, sampleRate: Int) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()
        val focusResult = audioManager.requestAudioFocus(focusRequest)
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.w(TAG, "audio focus ditolak, suara tetap diputar")
        }
        var track: AudioTrack? = null
        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
            )
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuffer, samples.size * 4))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            track.play()
            val durationMs = samples.size * 1000L / sampleRate
            Thread.sleep(durationMs + 120L)
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    companion object {
        const val MODEL_DIR = "vits-piper-id_ID-news_tts-medium"
        const val MODEL_VERSION = "piper-id_ID-news_tts-medium-1"
    }
}
