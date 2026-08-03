package com.iarinaihos.vret

import com.iarinaihos.vret.domain.analysis.HrvMetrics
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every expected value here is computed by hand from the input, so the test pins the maths
 * rather than restating the implementation.
 */
class HrvMetricsTest {

    private val tolerance = 0.0001

    @Test
    fun `rmssd over a known series`() {
        // RR      = 800, 810, 790, 800
        // diffs   = +10, -20, +10
        // squares = 100, 400, 100  -> mean 200 -> sqrt(200) = 14.14213562
        assertEquals(14.14213562, HrvMetrics.rmssd(listOf(800, 810, 790, 800)), tolerance)
    }

    @Test
    fun `sdnn over a known series`() {
        // mean = 800; deviations = 0, +10, -10, 0
        // squares = 0, 100, 100, 0 -> mean 50 -> sqrt(50) = 7.071067812
        assertEquals(7.071067812, HrvMetrics.sdnn(listOf(800, 810, 790, 800)), tolerance)
    }

    @Test
    fun `mean rr and heart rate agree`() {
        assertEquals(800.0, HrvMetrics.meanRr(listOf(800, 810, 790, 800)), tolerance)
        // 60000 / 800 = exactly 75 bpm
        assertEquals(75, HrvMetrics.heartRate(listOf(800, 810, 790, 800)))
    }

    @Test
    fun `pnn50 is zero when no difference exceeds fifty milliseconds`() {
        // diffs of 10, 20, 10 are all under the 50 ms threshold.
        assertEquals(0.0, HrvMetrics.pnn50(listOf(800, 810, 790, 800)), tolerance)
    }

    @Test
    fun `pnn50 is one hundred percent when every difference exceeds fifty`() {
        // diffs = +100, -100, +100, all over threshold.
        assertEquals(100.0, HrvMetrics.pnn50(listOf(600, 700, 600, 700)), tolerance)
    }

    @Test
    fun `high variability series computed by hand`() {
        val rr = listOf(600, 700, 600, 700)
        // diffs squared are 10000 each -> mean 10000 -> rmssd 100
        assertEquals(100.0, HrvMetrics.rmssd(rr), tolerance)
        // mean 650, deviations +/-50 -> squares 2500 -> sdnn 50
        assertEquals(50.0, HrvMetrics.sdnn(rr), tolerance)
        // 60000 / 650 = 92.3 -> truncated to 92
        assertEquals(92, HrvMetrics.heartRate(rr))
    }

    @Test
    fun `a perfectly regular rhythm has no variability`() {
        val flat = List(20) { 800 }
        assertEquals(0.0, HrvMetrics.rmssd(flat), tolerance)
        assertEquals(0.0, HrvMetrics.sdnn(flat), tolerance)
        assertEquals(0.0, HrvMetrics.pnn50(flat), tolerance)
    }

    @Test
    fun `pnn50 boundary is strictly greater than fifty`() {
        // A difference of exactly 50 ms must not count.
        assertEquals(0.0, HrvMetrics.pnn50(listOf(800, 850)), tolerance)
        assertEquals(100.0, HrvMetrics.pnn50(listOf(800, 851)), tolerance)
    }

    @Test
    fun `degenerate inputs return zero rather than crashing`() {
        // A dropout mid-session must not take the app down.
        assertEquals(0.0, HrvMetrics.rmssd(emptyList()), tolerance)
        assertEquals(0.0, HrvMetrics.rmssd(listOf(800)), tolerance)
        assertEquals(0.0, HrvMetrics.sdnn(emptyList()), tolerance)
        assertEquals(0.0, HrvMetrics.pnn50(emptyList()), tolerance)
        assertEquals(0.0, HrvMetrics.meanRr(emptyList()), tolerance)
        assertEquals(0, HrvMetrics.heartRate(emptyList()))
    }

    @Test
    fun `anxiety index is a fractional drop from the personal baseline`() {
        // Halved RMSSD against a baseline of 40 is a 50 percent drop.
        assertEquals(0.5f, HrvMetrics.anxietyIndex(currentRmssd = 20.0, baselineRmssd = 40.0), 0.0001f)
        // At baseline there is no elevation.
        assertEquals(0f, HrvMetrics.anxietyIndex(currentRmssd = 40.0, baselineRmssd = 40.0), 0.0001f)
        // A 30 percent drop, the first alerting threshold.
        assertEquals(0.3f, HrvMetrics.anxietyIndex(currentRmssd = 28.0, baselineRmssd = 40.0), 0.0001f)
    }

    @Test
    fun `anxiety index clamps rather than going negative or above one`() {
        // Calmer than baseline is still zero anxiety, not a negative score.
        assertEquals(0f, HrvMetrics.anxietyIndex(currentRmssd = 90.0, baselineRmssd = 40.0), 0.0001f)
        assertEquals(1f, HrvMetrics.anxietyIndex(currentRmssd = 0.0, baselineRmssd = 40.0), 0.0001f)
    }

    @Test
    fun `anxiety index is zero when no baseline exists`() {
        // Guards against dividing by an uncalibrated baseline.
        assertEquals(0f, HrvMetrics.anxietyIndex(currentRmssd = 20.0, baselineRmssd = 0.0), 0.0001f)
    }

    @Test
    fun `the same relative drop scores equally for different people`() {
        // The clinical reason for a relative index: an athlete at 80 ms and a sedentary
        // patient at 25 ms both score 0.4 for the same proportional drop.
        val athlete = HrvMetrics.anxietyIndex(currentRmssd = 48.0, baselineRmssd = 80.0)
        val sedentary = HrvMetrics.anxietyIndex(currentRmssd = 15.0, baselineRmssd = 25.0)
        assertEquals(athlete, sedentary, 0.0001f)
        assertEquals(0.4f, athlete, 0.0001f)
    }
}
