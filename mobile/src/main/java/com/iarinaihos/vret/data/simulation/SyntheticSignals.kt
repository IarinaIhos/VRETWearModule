package com.iarinaihos.vret.data.simulation

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Synthetic PPG generated from a given list of RR intervals, so the expected result is known
 * in advance. Used by the unit tests and by SimulatedWatch; lives in the main source set
 * because the simulator needs it at runtime on the emulator*/
object SyntheticSignals {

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

    /** Pulse wave on a large DC offset, with a second harmonic approximating the dicrotic notch*/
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
}
