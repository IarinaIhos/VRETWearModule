package com.iarinaihos.vret

import com.iarinaihos.vret.data.simulation.SyntheticSignals

/**
 * Thin alias over the production generator, so the tests and the on-device simulator are
 * provably exercising the same waveforms.
 */
object TestSignals {

    const val ECG_HZ = SyntheticSignals.ECG_HZ
    const val PPG_HZ = SyntheticSignals.PPG_HZ

    fun rrSeries(
        meanRrMs: Int = 800,
        beats: Int = 40,
        variabilityMs: Int = 30,
        seed: Long = 42L
    ) = SyntheticSignals.rrSeries(meanRrMs, beats, variabilityMs, seed)

    fun flatRrSeries(meanRrMs: Int = 800, beats: Int = 40) =
        SyntheticSignals.flatRrSeries(meanRrMs, beats)

    fun ecgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = ECG_HZ,
        leadInSec: Double = 0.3,
        noiseAmplitude: Double = 0.0,
        seed: Long = 7L
    ) = SyntheticSignals.ecgWaveform(rrIntervalsMs, samplingHz, leadInSec, noiseAmplitude, seed)

    fun ppgWaveform(
        rrIntervalsMs: List<Int>,
        samplingHz: Int = PPG_HZ,
        dcOffset: Int = 1_500_000,
        amplitude: Int = 20_000,
        driftAmplitude: Int = 0
    ) = SyntheticSignals.ppgWaveform(
        rrIntervalsMs, samplingHz, dcOffset, amplitude, driftAmplitude
    )
}
