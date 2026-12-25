package id.sentika.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RecordingLogicTest {

    private fun sampleRecording(): Recording {
        // 20 tap tiap 180 ms, posisi bergeser pelan di sekitar (500, 800).
        val taps = List(20) { i ->
            RecordedTap(
                tMs = i * 180L,
                x = 500f + (i % 5 - 2) * 6f,
                y = 800f + (i % 3 - 1) * 8f,
                durationMs = 60L,
            )
        }
        return Recording(createdAtMs = 1_000L, taps = taps)
    }

    @Test
    fun `validasi minimum tap`() {
        assertNotNull(RecordingLogic.validate(sampleRecording().taps.take(5)))
        assertNull(RecordingLogic.validate(sampleRecording().taps))
    }

    @Test
    fun `pemetaan centroid membawa pola geser jari`() {
        val recording = sampleRecording()
        val steps = RecordingLogic.playbackSteps(recording, speed = 1f, loopSeed = 42L)
        assertEquals(recording.taps.size, steps.size)
        // Offset rata-rata dekat nol: pola terpusat di titik target,
        // hanya bergeser variasi loop beberapa px.
        val avgX = steps.map { it.offsetX }.average()
        val avgY = steps.map { it.offsetY }.average()
        assertTrue("rata-rata offsetX $avgX", abs(avgX) <= 6.0)
        assertTrue("rata-rata offsetY $avgY", abs(avgY) <= 6.0)
        // Pola relatif antar tap dipertahankan.
        val expectedDx = recording.taps[1].x - recording.taps[0].x
        val actualDx = steps[1].offsetX - steps[0].offsetX
        assertEquals(expectedDx, actualDx, 0.01f)
    }

    @Test
    fun `sambungan loop memakai jeda median bukan berhenti`() {
        val recording = sampleRecording()
        assertEquals(180L, recording.medianGapMs)
        val steps = RecordingLogic.playbackSteps(recording, speed = 1f, loopSeed = 7L)
        // Tap pertama menunggu sekitar median (skala waktu ±3%).
        assertTrue(
            "jeda sambungan ${steps.first().delayBeforeMs}",
            steps.first().delayBeforeMs in 170L..190L,
        )
        assertTrue(steps.all { it.delayBeforeMs in 30L..400L })
    }

    @Test
    fun `variasi loop kecil dan kecepatan putar bekerja`() {
        val recording = sampleRecording()
        val a = RecordingLogic.playbackSteps(recording, speed = 1f, loopSeed = 1L)
        val b = RecordingLogic.playbackSteps(recording, speed = 1f, loopSeed = 2L)
        val totalA = a.sumOf { it.delayBeforeMs }
        val totalB = b.sumOf { it.delayBeforeMs }
        // Skala waktu antar loop beda paling banyak sekitar 6%.
        assertTrue(abs(totalA - totalB) <= totalA * 0.07)
        val fast = RecordingLogic.playbackSteps(recording, speed = 1.2f, loopSeed = 1L)
        assertTrue(fast.sumOf { it.delayBeforeMs } < totalA)
    }
}
