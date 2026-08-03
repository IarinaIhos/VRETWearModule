package com.iarinaihos.vret

import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.domain.model.CalibrationSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watch and the phone are separate modules with separately declared models, so nothing
 * but a test keeps their JSON in agreement.
 *
 * These also guard the bug that made the watch silently mute: without the serialization
 * plugin these types compile but throw at runtime, so merely encoding them is meaningful.
 */
class WireFormatTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun `ppg packet keeps the field names the phone parses`() {
        val encoded = json.encodeToString(
            PpgPacket(
                timestampMs = 1_000L,
                endTimestampMs = 1_040L,
                green = listOf(10, 20, 30),
                ir = listOf(1, 2, 3),
                red = listOf(4, 5, 6),
                greenStatus = listOf(0, 0, 0)
            )
        ).let { Json.parseToJsonElement(it).jsonObject }

        // MobileChannelDataSourceImpl reads these keys by name.
        assertTrue(encoded.containsKey("timestampMs"))
        assertTrue(encoded.containsKey("green"))
        assertTrue(encoded.containsKey("ir"))
        assertTrue(encoded.containsKey("red"))
        assertTrue(encoded.containsKey("greenStatus"))
        assertTrue(encoded.containsKey("endTimestampMs"))
    }

    @Test
    fun `ecg packet carries the raw waveform rather than intervals`() {
        val packet = EcgPacket(
            timestampMs = 5L,
            endTimestampMs = 205L,
            ecgMv = listOf(0.01f, 1.20f, -0.30f),
            sequence = listOf(0, 1, 2),
            leadOff = EcgPacket.LEAD_OFF_ATTACHED
        )
        val encoded = Json.parseToJsonElement(json.encodeToString(packet)).jsonObject

        assertTrue(encoded.containsKey("ecgMv"))
        assertTrue(encoded.containsKey("leadOff"))
        // Regression guard: this used to be sent as "rrIntervalsMs", which was millivolts
        // mislabelled as inter-beat intervals.
        assertTrue(encoded.containsKey("rrIntervalsMs").not())
    }

    @Test
    fun `defaults are encoded so the phone never has to guess`() {
        // leadOff and the status lists all carry defaults; if encodeDefaults were off the
        // phone would see them as absent and could not distinguish "attached" from "unknown".
        val encoded = Json.parseToJsonElement(
            json.encodeToString(HrPacket(timestampMs = 1L, hr = 70))
        ).jsonObject

        assertTrue(encoded.containsKey("hrStatus"))
        assertTrue(encoded.containsKey("ibiList"))
    }

    @Test
    fun `packets survive a round trip`() {
        val original = EcgPacket(
            timestampMs = 1L,
            endTimestampMs = 2L,
            ecgMv = listOf(0.5f, -0.25f),
            sequence = listOf(7, 8),
            leadOff = EcgPacket.LEAD_OFF_DETACHED
        )
        assertEquals(original, json.decodeFromString<EcgPacket>(json.encodeToString(original)))
    }

    @Test
    fun `calibration summary tells the phone the sampling rate`() {
        // The phone's R-peak detector needs the rate explicitly instead of assuming 500 Hz.
        val encoded = Json.parseToJsonElement(
            json.encodeToString(
                CalibrationSummary(
                    startedAtMs = 0L,
                    endedAtMs = 30_000L,
                    sampleCount = 15_000,
                    samplingHz = EcgPacket.ECG_SAMPLING_HZ,
                    contactLossCount = 0,
                    complete = true
                )
            )
        ).jsonObject

        assertTrue(encoded.containsKey("samplingHz"))
        assertTrue(encoded.containsKey("sampleCount"))
        assertTrue(encoded.containsKey("complete"))
    }

    @Test
    fun `contact state is derived from the lead off flag`() {
        val attached = EcgPacket(1L, 2L, listOf(0f), leadOff = EcgPacket.LEAD_OFF_ATTACHED)
        val detached = EcgPacket(1L, 2L, listOf(0f), leadOff = EcgPacket.LEAD_OFF_DETACHED)

        assertTrue(attached.hasContact)
        assertTrue(detached.hasContact.not())
    }
}
