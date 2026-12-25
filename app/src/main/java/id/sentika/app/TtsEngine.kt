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
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

private const val TAG = "SentikaTts"

/**
 * TTS offline build-in: sherpa-onnx + model Tutur Indonesia (4 suara,
 * CC BY 4.0, atribusi di README/aplikasi) yang dibundel di assets APK.
 * TIDAK memakai TextToSpeech bawaan HP sama sekali (keputusan user:
 * TTS HP kadang tidak support). Model diekstrak sekali dari assets ke
 * filesDir dengan penanda versi, lalu dimuat dari file nyata.
 * Suara Supertonic laki-laki (pilihan G user) adalah unduhan opsional
 * 145 MB di filesDir (lihat SupertonicModel), tidak dibundel.
 */
class TtsEngine(private val context: Context) {
    @Volatile
    private var tts: OfflineTts? = null

    @Volatile
    private var loadedSupertonic: Boolean? = null

    val isReady: Boolean get() = tts != null

    /** Muat model untuk suara terpilih; panggil dari thread latar. */
    @Synchronized
    fun ensureLoaded(voice: VoiceChoice = VoiceChoice.DEFAULT) {
        if (tts != null && loadedSupertonic == voice.isSupertonic) return
        // Ganti keluarga model: bebaskan yang lama supaya RAM tidak dobel.
        runCatching { tts?.release() }
        tts = null
        loadedSupertonic = null
        val config = if (voice.isSupertonic) {
            check(SupertonicModel.isInstalled(context)) {
                "Suara Supertonic belum diunduh. Unduh dulu di pengaturan suara."
            }
            val dir = SupertonicModel.dir(context)
            OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    supertonic = OfflineTtsSupertonicModelConfig(
                        durationPredictor = File(dir, "duration_predictor.int8.onnx").absolutePath,
                        textEncoder = File(dir, "text_encoder.int8.onnx").absolutePath,
                        vectorEstimator = File(dir, "vector_estimator.int8.onnx").absolutePath,
                        vocoder = File(dir, "vocoder.int8.onnx").absolutePath,
                        ttsJson = File(dir, "tts.json").absolutePath,
                        unicodeIndexer = File(dir, "unicode_indexer.bin").absolutePath,
                        voiceStyle = File(dir, "voice.bin").absolutePath,
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
            )
        } else {
            val dir = extractModelIfNeeded()
            OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(dir, "tutur.onnx").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        dataDir = File(dir, "espeak-ng-data").absolutePath,
                    ),
                    numThreads = 2,
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
            )
        }
        val loaded = OfflineTts(assetManager = null, config = config)
        Log.i(
            TAG,
            "model suara dimuat supertonic=${voice.isSupertonic} " +
                "sampleRate=${loaded.sampleRate()} speakers=${loaded.numSpeakers()}",
        )
        tts = loaded
        loadedSupertonic = voice.isSupertonic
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
    fun speak(
        text: String,
        speed: Float,
        voice: VoiceChoice = VoiceChoice.DEFAULT,
    ) {
        ensureLoaded(voice)
        val engine = tts ?: throw IllegalStateException("Mesin suara belum siap")
        val audio = if (voice.isSupertonic) {
            engine.generateWithConfig(
                text,
                GenerationConfig(
                    speed = speed.coerceIn(0.7f, 1.5f),
                    sid = voice.sid,
                    numSteps = 8,
                    extra = mapOf("lang" to "id"),
                ),
            )
        } else {
            engine.generate(text, voice.sid, speed.coerceIn(0.7f, 1.5f))
        }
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
        const val MODEL_DIR = "tutur"
        // Naik dari piper-id_ID-news_tts-medium-1: extractModelIfNeeded
        // menghapus root lama (model Piper di filesDir ikut bersih).
        const val MODEL_VERSION = "tutur-v1-int8-1"
    }
}
