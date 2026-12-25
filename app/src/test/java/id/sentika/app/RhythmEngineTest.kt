package id.sentika.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class RhythmEngineTest {

    @Test
    fun `deterministik dari seed yang sama`() {
        val a = RhythmEngine(seed = 42L, mode = RhythmMode.MANUSIA_CEPAT)
        val b = RhythmEngine(seed = 42L, mode = RhythmMode.MANUSIA_CEPAT)
        repeat(500) {
            assertEquals(a.next(), b.next())
        }
    }

    @Test
    fun `tanpa jeda panjang semua jeda di jendela double-tap`() {
        val engine = RhythmEngine(seed = 7L, mode = RhythmMode.MANUSIA_CEPAT)
        val delays = mutableListOf<Long>()
        repeat(5_000) {
            val step = engine.next()
            delays += step.delayBeforeMs
            assertTrue(
                "jeda ${step.delayBeforeMs} ms di luar 90-290 ms",
                step.delayBeforeMs in 90L..RhythmEngine.MAX_DELAY_MS,
            )
        }
        assertTrue(
            "rata-rata jeda ${delays.average()} harus cepat (130-230 ms)",
            delays.average() in 130.0..230.0,
        )
    }

    @Test
    fun `burst lebih cepat dari fase biasa`() {
        val engine = RhythmEngine(seed = 13L, mode = RhythmMode.MANUSIA_CEPAT)
        val burst = mutableListOf<Long>()
        val biasa = mutableListOf<Long>()
        repeat(5_000) {
            val step = engine.next()
            when (step.phase) {
                RhythmPhase.BURST -> burst += step.delayBeforeMs
                RhythmPhase.BIASA -> biasa += step.delayBeforeMs
                RhythmPhase.ACAK -> Unit
            }
        }
        assertTrue(burst.isNotEmpty() && biasa.isNotEmpty())
        assertTrue(
            "rata-rata burst ${burst.average()} harus di bawah fase biasa ${biasa.average()}",
            burst.average() < biasa.average(),
        )
    }

    @Test
    fun `interval berkorelasi tidak lompat acak tiap tap`() {
        val engine = RhythmEngine(seed = 99L, mode = RhythmMode.MANUSIA_CEPAT)
        val delays = List(3_000) { engine.next().delayBeforeMs }
        val diffs = delays.zipWithNext { a, b -> abs(b - a) }
        assertTrue(
            "rata-rata lompatan ${diffs.average()} harus kecil",
            diffs.average() < 25.0,
        )
    }

    @Test
    fun `drift posisi terbatas radius jitter kecuali meleset sesekali`() {
        val engine = RhythmEngine(
            seed = 5L, mode = RhythmMode.MANUSIA_CEPAT, jitterPx = 18,
        )
        var previous: Pair<Float, Float>? = null
        var smallSteps = 0
        var total = 0
        repeat(3_000) {
            val step = engine.next()
            val radius = hypot(step.offsetX, step.offsetY)
            assertTrue("offset $radius melebihi 1,7x jitter", radius <= 18f * 1.7f + 0.01f)
            assertTrue(step.touchDurationMs in 40L..90L)
            previous?.let { (px, py) ->
                total++
                if (hypot(step.offsetX - px, step.offsetY - py) <= 18f) smallSteps++
            }
            previous = step.offsetX to step.offsetY
        }
        assertTrue(
            "drift harus pelan: mayoritas langkah kecil",
            smallSteps > total * 0.9,
        )
    }

    @Test
    fun `mode acak biasa patuh rentang min maks dan tetap kontinu`() {
        val engine = RhythmEngine(
            seed = 3L, mode = RhythmMode.ACAK_BIASA, minMs = 140, maxMs = 230,
        )
        repeat(2_000) {
            val step = engine.next()
            assertEquals(RhythmPhase.ACAK, step.phase)
            assertTrue(step.delayBeforeMs in 140L..230L)
        }
    }

    @Test
    fun `slider kecepatan menggeser ritme tapi jeda tetap di bawah 300ms`() {
        fun averageDelay(speed: Float): Double {
            val engine = RhythmEngine(
                seed = 11L, mode = RhythmMode.MANUSIA_CEPAT, speed = speed,
            )
            return List(2_000) { engine.next().delayBeforeMs }.average()
        }
        assertTrue(averageDelay(1.4f) < averageDelay(0.8f))

        val slow = RhythmEngine(seed = 21L, mode = RhythmMode.MANUSIA_CEPAT, speed = 0.8f)
        repeat(2_000) {
            assertTrue(slow.next().delayBeforeMs <= RhythmEngine.MAX_DELAY_MS)
        }
    }
}
