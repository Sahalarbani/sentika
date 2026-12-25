package id.sentika.app

import kotlin.math.hypot
import kotlin.math.pow
import kotlin.random.Random

enum class RhythmMode { MANUSIA_CEPAT, ACAK_BIASA }

enum class RhythmPhase { BURST, BIASA, ACAK }

/**
 * Satu ketukan berikutnya dalam aliran tap kontinu.
 *
 * [delayBeforeMs] jeda sebelum ketukan ini, [offsetX]/[offsetY] geser dari
 * titik target (px), [touchDurationMs] lama sentuh.
 */
data class TapStep(
    val delayBeforeMs: Long,
    val offsetX: Float,
    val offsetY: Float,
    val touchDurationMs: Long,
    val phase: RhythmPhase,
)

/**
 * Mesin ritme murni: tanpa Android, deterministik dari [seed], ter-unit-test.
 *
 * Keputusan user 2026-12-25 (final, menggantikan fase istirahat
 * sebelumnya): "buat tanpa jeda atau tap tap tap tap" — tap terus-menerus
 * beruntun seperti orang klik cepat tanpa berhenti. Tidak ada istirahat
 * panjang, tidak ada jeda mikro, tidak ada jeda >300 ms di mode default
 * kecuali user stop atau timer berhenti otomatis habis.
 *
 * Dasar mekaniknya tetap temuan user: like di live butuh double-tap (dua
 * ketuk cepat = 1 like, jeda kelamaan tidak terbaca). Aliran tap kontinu
 * dengan jeda antar tap 130-230 ms dibaca aplikasi live sebagai
 * double-tap beruntun; perkiraan like = jumlah tap / 2.
 *
 * Ritme manusia: jeda berubah gradual/berkorelasi (naik-turun pelan
 * seperti ritme jari, bukan angka tetap dan bukan lompat acak), dengan
 * gelombang fase burst (target 130-180 ms) dan fase biasa (180-230 ms),
 * distribusi miring ke cepat. Posisi drift pelan mengelilingi titik
 * target (random walk terbatas radius jitter), sesekali meleset sedikit
 * lebih jauh. Durasi sentuh 40-90 ms.
 *
 * Mode Acak Biasa: jeda antar tap uniform dalam rentang min-maks pilihan
 * user, tetap aliran tap kontinu berbasis pasangan yang sama.
 *
 * Ambang persis tiap aplikasi live bisa beda dan perlu dites di live
 * asli (counter pasangan Sentika vs hati yang muncul).
 */
class RhythmEngine(
    seed: Long,
    private val mode: RhythmMode,
    private val speed: Float = 1f,
    private val minMs: Int = 140,
    private val maxMs: Int = 230,
    private val jitterPx: Int = 18,
) {
    private val random = Random(seed)

    private var phase: RhythmPhase =
        if (mode == RhythmMode.MANUSIA_CEPAT) RhythmPhase.BURST else RhythmPhase.ACAK
    private var phaseRemainingMs: Long = phaseDurationMs()

    /** Interval berjalan yang dihaluskan; membuat ritme berkorelasi. */
    private var currentIntervalMs: Double = 165.0

    private var driftX: Float = 0f
    private var driftY: Float = 0f

    fun next(): TapStep {
        if (mode == RhythmMode.ACAK_BIASA) return nextUniform()
        return nextHuman()
    }

    private fun nextHuman(): TapStep {
        if (phaseRemainingMs <= 0L) {
            phase = if (phase == RhythmPhase.BURST) RhythmPhase.BIASA else RhythmPhase.BURST
            phaseRemainingMs = phaseDurationMs()
        }

        val target = when (phase) {
            RhythmPhase.BURST -> 130.0 + random.nextDouble().pow(1.5) * 50.0
            else -> 180.0 + random.nextDouble().pow(1.4) * 50.0
        }
        // Naik-turun gradual: interval baru dekat interval sebelumnya,
        // bukan lompat acak. Noise kecil supaya tidak terlalu mulus.
        val noise = (random.nextDouble() - 0.5) * 14.0
        currentIntervalMs = currentIntervalMs * 0.68 + target * 0.32 + noise
        currentIntervalMs = currentIntervalMs.coerceIn(125.0, 245.0)

        // Tanpa jeda panjang: jeda dijaga selalu di dalam jendela
        // double-tap, termasuk saat slider kecepatan diubah.
        val delay = (currentIntervalMs / speed.coerceIn(0.5f, 2f)).toLong()
            .coerceIn(90L, MAX_DELAY_MS)
        phaseRemainingMs -= delay

        val (ox, oy) = nextOffset()
        return TapStep(delay, ox, oy, touchDurationMs(), phase)
    }

    private fun nextUniform(): TapStep {
        val lo = minMs.coerceIn(50, 2_000)
        val hi = maxMs.coerceIn(lo, 3_000)
        val delay = if (hi > lo) lo + random.nextInt(hi - lo + 1) else lo
        val (ox, oy) = nextOffset()
        return TapStep(delay.toLong(), ox, oy, touchDurationMs(), RhythmPhase.ACAK)
    }

    /**
     * Drift pelan: random walk langkah kecil, dibatasi radius jitter.
     * Sesekali (3%) meleset sampai 1,6x radius, seperti jari kurang pas.
     */
    private fun nextOffset(): Pair<Float, Float> {
        if (jitterPx <= 0) return 0f to 0f
        val step = jitterPx * 0.38f
        driftX += (random.nextFloat() - 0.5f) * 2f * step
        driftY += (random.nextFloat() - 0.5f) * 2f * step
        val radius = hypot(driftX, driftY)
        if (radius > jitterPx) {
            val scale = jitterPx / radius
            driftX *= scale
            driftY *= scale
        }
        return if (random.nextDouble() < 0.03) {
            (driftX * 1.6f) to (driftY * 1.6f)
        } else {
            driftX to driftY
        }
    }

    private fun touchDurationMs(): Long =
        40L + (random.nextDouble().pow(1.3) * 50.0).toLong()

    private fun phaseDurationMs(): Long = 2_000L + random.nextInt(4_001).toLong()

    companion object {
        /** Jeda antar tap mode Manusia Cepat tidak pernah melewati ini. */
        const val MAX_DELAY_MS: Long = 290L
    }
}
