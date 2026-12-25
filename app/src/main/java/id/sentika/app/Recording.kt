package id.sentika.app

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/** Satu tap terekam: waktu relatif dari tap pertama, posisi, durasi sentuh. */
data class RecordedTap(
    val tMs: Long,
    val x: Float,
    val y: Float,
    val durationMs: Long,
)

/** Rekaman gerakan user. Format JSON di filesDir/recording.json, lihat PRD. */
data class Recording(
    val createdAtMs: Long,
    val taps: List<RecordedTap>,
) {
    val durationMs: Long get() = taps.lastOrNull()?.tMs ?: 0L
    val centroidX: Float get() = if (taps.isEmpty()) 0f else taps.map { it.x }.average().toFloat()
    val centroidY: Float get() = if (taps.isEmpty()) 0f else taps.map { it.y }.average().toFloat()
    val tapsPerSecond: Double
        get() = if (durationMs <= 0L) 0.0 else taps.size * 1000.0 / durationMs

    /** Jeda antar tap median; dipakai menyambung akhir rekaman ke awal loop. */
    val medianGapMs: Long
        get() {
            if (taps.size < 2) return 180L
            val gaps = taps.zipWithNext { a, b -> b.tMs - a.tMs }.sorted()
            return gaps[gaps.size / 2].coerceIn(60L, 1_000L)
        }
}

/** Satu tap hasil pemetaan rekaman ke titik target overlay. */
data class PlaybackStep(
    val delayBeforeMs: Long,
    val offsetX: Float,
    val offsetY: Float,
    val durationMs: Long,
)

/**
 * Logika rekam/putar murni: tanpa Android selain penyimpanan, ter-unit-test.
 *
 * Keputusan user 2026-12-25: "bikin apknya dulu buat rekam gerakan gw".
 * Mode Rekam Gerakan adalah jalur utama Sentika: user merekam pola
 * tap-nya sendiri di dalam aplikasi, lalu Sentika memutar ulang rekaman
 * itu berulang (loop) di titik target overlay. Mode tap kontinu tanpa
 * jeda tetap jadi fallback bila belum ada rekaman.
 */
object RecordingLogic {
    const val MIN_TAPS: Int = 10

    fun validate(taps: List<RecordedTap>): String? {
        if (taps.size < MIN_TAPS) {
            return "Rekaman terlalu pendek: ${taps.size} tap, minimum $MIN_TAPS tap. " +
                "Rekam 15-30 detik supaya loopnya panjang."
        }
        return null
    }

    /**
     * Rencana satu putaran loop: tap rekaman dipetakan relatif terhadap
     * centroid rekaman, sehingga pola geser jari user ikut terbawa ke
     * titik target overlay mana pun.
     *
     * Sambungan akhir-ke-awal memakai jeda antar tap median rekaman
     * (tap pertama putaran ini menunggu selama itu), bukan berhenti.
     * Tiap putaran diberi variasi kecil dari [loopSeed]: skala waktu
     * ±3% dan geser posisi keseluruhan beberapa px, supaya loop tidak
     * identik persis, tetap dekat titik target.
     */
    fun playbackSteps(
        recording: Recording,
        speed: Float,
        loopSeed: Long,
    ): List<PlaybackStep> {
        if (recording.taps.isEmpty()) return emptyList()
        val random = Random(loopSeed)
        val timeScale = (0.97 + random.nextDouble() * 0.06) / speed.coerceIn(0.5f, 2f)
        val loopDx = (random.nextFloat() - 0.5f) * 10f
        val loopDy = (random.nextFloat() - 0.5f) * 10f
        val cx = recording.centroidX
        val cy = recording.centroidY
        return recording.taps.mapIndexed { index, tap ->
            val rawDelay = if (index == 0) {
                recording.medianGapMs
            } else {
                (tap.tMs - recording.taps[index - 1].tMs).coerceAtLeast(30L)
            }
            PlaybackStep(
                delayBeforeMs = (rawDelay * timeScale).toLong().coerceAtLeast(30L),
                offsetX = tap.x - cx + loopDx,
                offsetY = tap.y - cy + loopDy,
                durationMs = tap.durationMs.coerceIn(30L, 200L),
            )
        }
    }
}

object RecordingStore {
    private const val TAG = "Sentika"
    private const val FILE_NAME = "recording.json"

    fun load(context: Context): Recording? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        return try {
            val json = JSONObject(file.readText())
            val array = json.getJSONArray("taps")
            val taps = List(array.length()) { i ->
                val o = array.getJSONObject(i)
                RecordedTap(
                    tMs = o.getLong("t"),
                    x = o.getDouble("x").toFloat(),
                    y = o.getDouble("y").toFloat(),
                    durationMs = o.getLong("d"),
                )
            }
            if (taps.isEmpty()) null
            else Recording(createdAtMs = json.optLong("createdAtMs"), taps = taps)
        } catch (e: Exception) {
            Log.e(TAG, "rekaman gagal dibaca", e)
            null
        }
    }

    fun save(context: Context, recording: Recording) {
        val array = JSONArray()
        recording.taps.forEach { tap ->
            array.put(
                JSONObject()
                    .put("t", tap.tMs)
                    .put("x", tap.x.toDouble())
                    .put("y", tap.y.toDouble())
                    .put("d", tap.durationMs)
            )
        }
        val json = JSONObject()
            .put("version", 1)
            .put("createdAtMs", recording.createdAtMs)
            .put("taps", array)
        File(context.filesDir, FILE_NAME).writeText(json.toString())
        Log.i(TAG, "rekaman tersimpan: ${recording.taps.size} tap, ${recording.durationMs} ms")
    }

    fun delete(context: Context) {
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists()) file.delete()
        Log.i(TAG, "rekaman dihapus")
    }
}
