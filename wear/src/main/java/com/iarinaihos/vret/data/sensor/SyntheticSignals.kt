package com.iarinaihos.vret.data.sensor

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Deterministic synthetic ECG and PPG, used both by the unit tests and by
 * [FakeSensorDataSource] on an emulator.
 *
 * Every waveform is generated from an explicit list of RR intervals, so the correct answer
 * is known up front: a peak detector run over the output must recover the same intervals.
 */
object SyntheticSignals {

    /**
     * An RR series with a controlled amount of variability. Deterministic for a given seed,
     * so expected HRV values stay stable across runs.
     */
    fun rrSeries(
        meanRrMs: Int = 800,
        beats: Int = 40,
        variabilityMs: Int = 30,
        seed: Long = 42L
    ): List<Int> {
        val random = Random(seed)
        return List(beats) {
            meanRrMs + random.nextInt(-variabilityMs, variabilityMs + 1)
        }
    }

    /**
     * A rigid RR series with zero variability. RMSSD and pNN50 over this must be exactly 0,
     * which makes it a clean lower bound for tests.
     */
    fun flatRrSeries(meanRrMs: Int = 800, beats: Int = 40): List<Int> =
        List(beats) { meanRrMs }

    /**
     * ECG-like waveform in millivolts. Each beat is a sum of Gaussians approximating the
     * Q, R, S and T deflections - enough structure for R-peak detection to be exercised
     * without pretending to be clinically real.
     */
    fun ecgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = EcgPacket.ECG_SAMPLING_HZ,
        /**
         * Offsets the first beat away from sample zero. A real recording never starts exactly
         * on an R peak, and a peak sitting at index 0 has no left neighbour to compare
         * against, so it is structurally invisible to any local-maximum detector.
         */
        leadInSec: Double = 0.1
    ): List<Float> {
        val totalMs = rrIntervalsMs.sum()
        val sampleCount = totalMs * samplingHz / 1000
        if (sampleCount <= 0) return emptyList()

        // Absolute time of each R peak, derived from the cumulative RR series.
        val peakTimesSec = mutableListOf<Double>()
        var cursorMs = 0
        for (rr in rrIntervalsMs) {
            peakTimesSec.add(leadInSec + cursorMs / 1000.0)
            cursorMs += rr
        }

        return List(sampleCount) { index ->
            val t = index.toDouble() / samplingHz
            var value = 0.0
            for (peak in peakTimesSec) {
                val dt = t - peak
                // Beats only influence samples close to them; skip the rest.
                if (dt < -0.10 || dt > 0.40) continue
                value += -0.15 * gaussian(dt, -0.020, 0.008) +
                    1.00 * gaussian(dt, 0.0, 0.006) +
                    -0.25 * gaussian(dt, 0.020, 0.008) +
                    0.30 * gaussian(dt, 0.180, 0.040)
            }
            value.toFloat()
        }
    }

    /**
     * PPG-like green channel counts. A pulse wave is smoother than ECG, so this is a raised
     * sine with a dicrotic-notch style second harmonic, on a large DC offset like the real sensor.
     */
    fun ppgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = PPG_SAMPLING_HZ,
        dcOffset: Int = 1_500_000,
        amplitude: Int = 20_000
    ): List<Int> {
        val totalMs = rrIntervalsMs.sum()
        val sampleCount = totalMs * samplingHz / 1000
        if (sampleCount <= 0) return emptyList()

        return List(sampleCount) { index ->
            val tMs = index * 1000.0 / samplingHz
            // Which beat this sample falls inside, and how far through it.
            var elapsed = 0.0
            var phase = 0.0
            for (rr in rrIntervalsMs) {
                if (tMs < elapsed + rr) {
                    phase = (tMs - elapsed) / rr
                    break
                }
                elapsed += rr
            }
            val pulse = sin(2 * PI * phase) + 0.35 * sin(4 * PI * phase)
            (dcOffset + amplitude * pulse).toInt()
        }
    }

    private fun gaussian(x: Double, center: Double, width: Double): Double =
        exp(-((x - center).pow(2)) / (2 * width.pow(2)))

    const val PPG_SAMPLING_HZ = 25
}
