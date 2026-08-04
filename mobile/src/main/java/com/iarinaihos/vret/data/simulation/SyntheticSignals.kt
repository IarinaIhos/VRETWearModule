package com.iarinaihos.vret.data.simulation

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Synthetic ECG and PPG generated from an explicit list of RR intervals, so the correct answer
 * is known before any detector runs.
 *
 * Used both by the unit tests and by [SimulatedWatch]. Lives in the main source set because the
 * simulator needs it at runtime on the emulator.
 */
object SyntheticSignals {

    const val ECG_HZ = 500
    const val PPG_HZ = 25

    fun rrSeries(
        meanRrMs: Int = 800,
        beats: Int = 40,
        variabilityMs: Int = 30,
        seed: Long = 42L
    ): List<Int> {
        val random = Random(seed)
        return List(beats) { meanRrMs + random.nextInt(-variabilityMs, variabilityMs + 1) }
    }

    fun flatRrSeries(meanRrMs: Int = 800, beats: Int = 40): List<Int> = List(beats) { meanRrMs }

    /** Sum of Gaussians approximating the Q, R, S and T deflections of each beat. */
    fun ecgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = ECG_HZ,
        leadInSec: Double = 0.3,
        noiseAmplitude: Double = 0.0,
        seed: Long = 7L
    ): List<Float> {
        val totalMs = rrIntervalsMs.sum()
        val sampleCount = totalMs * samplingHz / 1000
        if (sampleCount <= 0) return emptyList()

        val peakTimes = mutableListOf<Double>()
        var cursorMs = 0
        for (rr in rrIntervalsMs) {
            peakTimes.add(leadInSec + cursorMs / 1000.0)
            cursorMs += rr
        }

        val random = Random(seed)
        return List(sampleCount) { index ->
            val t = index.toDouble() / samplingHz
            var value = 0.0
            for (peak in peakTimes) {
                val dt = t - peak
                if (dt < -0.10 || dt > 0.40) continue
                value += -0.15 * gaussian(dt, -0.020, 0.008) +
                    1.00 * gaussian(dt, 0.0, 0.006) +
                    -0.25 * gaussian(dt, 0.020, 0.008) +
                    0.30 * gaussian(dt, 0.180, 0.040)
            }
            if (noiseAmplitude > 0.0) {
                value += (random.nextDouble() - 0.5) * 2.0 * noiseAmplitude
            }
            value.toFloat()
        }
    }

    /**
     * Pulse wave on a large DC offset, with a second harmonic standing in for the dicrotic
     * notch - the feature that defeats naive local-maximum detection.
     */
    fun ppgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = PPG_HZ,
        dcOffset: Int = 1_500_000,
        amplitude: Int = 20_000,
        driftAmplitude: Int = 0
    ): List<Int> {
        val totalMs = rrIntervalsMs.sum()
        val sampleCount = totalMs * samplingHz / 1000
        if (sampleCount <= 0) return emptyList()

        return List(sampleCount) { index ->
            val tMs = index * 1000.0 / samplingHz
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
            val drift = if (driftAmplitude > 0) {
                driftAmplitude * sin(2 * PI * tMs / 20_000.0)
            } else {
                0.0
            }
            (dcOffset + amplitude * pulse + drift).toInt()
        }
    }

    private fun gaussian(x: Double, centre: Double, width: Double): Double =
        exp(-((x - centre).pow(2)) / (2 * width.pow(2)))
}
