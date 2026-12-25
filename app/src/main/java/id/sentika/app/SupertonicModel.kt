package id.sentika.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val TAG = "SentikaSupertonic"

/**
 * Suara opsional Supertonic 3 laki-laki (pilihan G user): model 145 MB
 * TIDAK dibundel di APK, diunduh sekali dari dalam aplikasi per berkas
 * dari repo resmi sherpa-onnx di Hugging Face (commit dipin), tiap
 * berkas diverifikasi ukuran + SHA-256 sebelum dipakai, disimpan di
 * filesDir, dan bisa dihapus lagi. Lisensi OpenRAIL-M (lihat LICENSE
 * yang ikut diunduh); pembatasan penggunaannya berlaku untuk pemakai.
 */
object SupertonicModel {
    data class RemoteFile(val name: String, val size: Long, val sha256: String)

    private const val BASE_URL =
        "https://huggingface.co/csukuangfj2/" +
            "sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/" +
            "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4/"

    val FILES = listOf(
        RemoteFile(
            "duration_predictor.int8.onnx", 3_700_147L,
            "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
        ),
        RemoteFile(
            "text_encoder.int8.onnx", 36_416_150L,
            "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
        ),
        RemoteFile(
            "vector_estimator.int8.onnx", 78_400_833L,
            "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd",
        ),
        RemoteFile(
            "vocoder.int8.onnx", 25_991_073L,
            "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152",
        ),
        RemoteFile(
            "tts.json", 8_253L,
            "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
        ),
        RemoteFile(
            "unicode_indexer.bin", 262_144L,
            "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30",
        ),
        RemoteFile(
            "voice.bin", 517_168L,
            "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8",
        ),
        RemoteFile(
            "LICENSE", 1_070L,
            "0dfe0d0ba84416fe3879d9a34f4909d8d0137c78d1e95834177b0414ac096fa2",
        ),
    )

    val TOTAL_BYTES: Long = FILES.sumOf { it.size }

    sealed interface State {
        data object BelumUnduh : State
        data class Mengunduh(val doneBytes: Long, val totalBytes: Long) : State {
            val percent: Int
                get() = if (totalBytes == 0L) 0
                else (doneBytes * 100 / totalBytes).toInt().coerceIn(0, 100)
        }
        data object Siap : State
        data class Gagal(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.BelumUnduh)
    val state: StateFlow<State> = _state

    fun dir(context: Context): File = File(context.filesDir, "tts-supertonic")

    /** Siap hanya bila semua berkas ada dengan ukuran persis. */
    fun isInstalled(context: Context): Boolean {
        val root = dir(context)
        return FILES.all { File(root, it.name).length() == it.size }
    }

    fun refreshState(context: Context) {
        if (_state.value is State.Mengunduh) return
        _state.value = if (isInstalled(context)) State.Siap else State.BelumUnduh
    }

    fun delete(context: Context) {
        dir(context).deleteRecursively()
        _state.value = State.BelumUnduh
        Log.i(TAG, "model Supertonic dihapus")
    }

    /**
     * Unduh semua berkas yang belum benar. Berkas yang sudah ada dengan
     * ukuran + SHA-256 cocok dilewati, jadi unduhan terputus bisa
     * dilanjutkan tanpa mengulang dari nol. Panggil dari thread latar.
     */
    @Synchronized
    fun download(context: Context) {
        val root = dir(context)
        root.mkdirs()
        var done = 0L
        try {
            for (remote in FILES) {
                val target = File(root, remote.name)
                if (target.length() == remote.size &&
                    sha256(target) == remote.sha256
                ) {
                    done += remote.size
                    _state.value = State.Mengunduh(done, TOTAL_BYTES)
                    continue
                }
                downloadFile(remote, File(root, remote.name + ".part")) { copied ->
                    _state.value = State.Mengunduh(done + copied, TOTAL_BYTES)
                }
                val part = File(root, remote.name + ".part")
                check(part.length() == remote.size) {
                    "Ukuran ${remote.name} tidak cocok: ${part.length()} dari ${remote.size}"
                }
                check(sha256(part) == remote.sha256) {
                    "SHA-256 ${remote.name} tidak cocok, berkas dibuang"
                }
                target.delete()
                check(part.renameTo(target)) { "Gagal menyimpan ${remote.name}" }
                done += remote.size
                _state.value = State.Mengunduh(done, TOTAL_BYTES)
                Log.i(TAG, "terunduh ${remote.name} ($done/$TOTAL_BYTES)")
            }
            _state.value = State.Siap
        } catch (e: Throwable) {
            Log.e(TAG, "unduh Supertonic gagal", e)
            _state.value = State.Gagal(
                "Unduh suara Supertonic gagal: ${e.message ?: e.javaClass.simpleName}. " +
                    "Tekan unduh lagi untuk melanjutkan."
            )
            throw e
        }
    }

    private fun downloadFile(
        remote: RemoteFile,
        part: File,
        onProgress: (Long) -> Unit,
    ) {
        val connection = URL(BASE_URL + remote.name)
            .openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        try {
            check(connection.responseCode in 200..299) {
                "Server menjawab HTTP ${connection.responseCode} untuk ${remote.name}"
            }
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        onProgress(copied)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
