package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.CadenceFilter
import com.iarinaihos.vret.domain.analysis.MotionSpectrum
import com.iarinaihos.vret.domain.analysis.RrSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Cadence detection from the accelerometer, and the peak rejection built on it. The property
 * that matters most is the ambiguity guard: when the rhythm itself may be at the cadence, the
 * filter must refuse to act rather than delete a heart.
 */
class CadenceFilterTest {

    // ---------- finding the cadence ----------

    @Test
    fun `a walking rhythm is found at its true frequency`() {
        // Two hertz - a brisk step rate - sampled at 25 Hz for 30 seconds, lightly noised.
        val rng = Random(7)
        val samples = List(750) { i ->
            0.05 * sin(2 * PI * 2.0 * i / 25.0) + rng.nextDouble(-0.005, 0.005)
        }

        val cadence = MotionSpectrum.dominantCadenceHz(samples, 25.0)

        assertTrue(
            "Expected ~2 Hz, got $cadence",
            cadence != null && abs(cadence - 2.0) < 0.15
        )
    }

    @Test
    fun `arrhythmic movement yields no cadence`() {
        val rng = Random(11)
        val samples = List(750) { rng.nextDouble(0.0, 0.1) }

        assertNull(MotionSpectrum.dominantCadenceHz(samples, 25.0))
    }

    @Test
    fun `too short a stretch yields no cadence`() {
        val samples = List(30) { i -> 0.05 * sin(2 * PI * 2.0 * i / 25.0) }
        assertNull(MotionSpectrum.dominantCadenceHz(samples, 25.0))
    }

    // ---------- rejecting step-locked intervals ----------

    @Test
    fun `a minority of step-locked intervals is removed`() {
        // Rhythm near 900 ms with two intrusions at the 500 ms step period of a 2 Hz cadence.
        val series = RrSeries.contiguous(listOf(900, 910, 500, 895, 905, 505, 900, 910))

        val result = CadenceFilter.apply(series, cadenceHz = 2.0)

        assertFalse(result.ambiguous)
        assertEquals(2, result.rejected)
        assertTrue(result.series.intervals.none { it in 460..540 })
    }

    @Test
    fun `a majority at the cadence is ambiguity, not artefact`() {
        // Everything sits at the step period. A heart genuinely beating at 120 bpm during a
        // 2 Hz walk looks exactly like this, and deleting it would manufacture bradycardia.
        val series = RrSeries.contiguous(List(20) { if (it % 2 == 0) 495 else 505 })

        val result = CadenceFilter.apply(series, cadenceHz = 2.0)

        assertTrue(result.ambiguous)
        assertEquals(0, result.rejected)
        assertEquals(20, result.series.size)
    }

    @Test
    fun `the stride period is matched as well as the step period`() {
        // Artefact at half the cadence - 1000 ms for a 2 Hz walk - from the arm not carrying
        // the swing. 900 is outside the 8% band around either period.
        val series = RrSeries.contiguous(listOf(900, 1000, 900, 910, 1005, 895))

        val result = CadenceFilter.apply(series, cadenceHz = 2.0)

        assertFalse(result.ambiguous)
        assertEquals(2, result.rejected)
    }

    @Test
    fun `rejection splits the series so no difference spans the hole`() {
        val series = RrSeries.contiguous(listOf(900, 910, 500, 895, 905))

        val result = CadenceFilter.apply(series, cadenceHz = 2.0)

        assertEquals(
            listOf(listOf(900, 910), listOf(895, 905)),
            result.series.segments
        )
    }

    @Test
    fun `existing gaps survive the filter untouched`() {
        // A Malik removal already split this series; cadence filtering must preserve that
        // boundary even when it rejects nothing on either side of it.
        val series = RrSeries(listOf(listOf(900, 910), listOf(895, 905)))

        val result = CadenceFilter.apply(series, cadenceHz = 2.0)

        assertEquals(0, result.rejected)
        assertEquals(2, result.series.segments.size)
    }

    @Test
    fun `step artefact is caught when the wrist reports the stride rate`() {
        // On hardware a casual walk reads as ~0.78 Hz - the arm swings once per two steps, so
        // the accelerometer fundamental is the stride. Step artefact then sits at *half* that
        // period: 500/0.78 = 641 ms. A filter checking only 1/f and 2/f is blind to it.
        val series = RrSeries.contiguous(listOf(900, 910, 641, 895, 638, 905, 900))

        val result = CadenceFilter.apply(series, cadenceHz = 0.78)

        assertFalse(result.ambiguous)
        assertEquals(2, result.rejected)
        assertTrue(result.series.intervals.none { it in 600..690 })
    }

    @Test
    fun `no cadence means no change`() {
        val series = RrSeries.contiguous(listOf(900, 500, 910))
        val result = CadenceFilter.apply(series, cadenceHz = 0.0)
        assertEquals(series.intervals, result.series.intervals)
        assertEquals(0, result.rejected)
    }
}
