package com.iarinaihos.vret.data.sensor

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Deterministic synthetic PPG for the unit tests and for FakeSensorDataSource on an emulator.
 * Waveforms are generated from an explicit RR series, so the correct answer is known up front*/
object SyntheticSignals {

    /** An RR series with controlled variability, deterministic for a given seed */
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

    /** A rigid RR series: RMSSD and pNN50 over it must be exactly 0 */
    fun flatRrSeries(meanRrMs: Int = 800, beats: Int = 40): List<Int> =
        List(beats) { meanRrMs }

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

    const val PPG_SAMPLING_HZ = 25
}
