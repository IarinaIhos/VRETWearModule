package com.iarinaihos.vret

import com.iarinaihos.vret.data.sensor.AccelPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**The watch and the phone declare their models separately, so nothing but these tests
 * keeps their JSON field names in agreement*/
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

        assertTrue(encoded.containsKey("timestampMs"))
        assertTrue(encoded.containsKey("green"))
        assertTrue(encoded.containsKey("ir"))
        assertTrue(encoded.containsKey("red"))
        assertTrue(encoded.containsKey("greenStatus"))
        assertTrue(encoded.containsKey("endTimestampMs"))
    }

    @Test
    fun `accel packet keeps the field names the phone parses`() {
        val encoded = json.encodeToString(
            AccelPacket(
                timestampMs = 1_000L,
                endTimestampMs = 1_040L,
                x = listOf(1, 2),
                y = listOf(3, 4),
                z = listOf(5, 6)
            )
        ).let { Json.parseToJsonElement(it).jsonObject }

        assertTrue(encoded.containsKey("timestampMs"))
        assertTrue(encoded.containsKey("endTimestampMs"))
        assertTrue(encoded.containsKey("x"))
        assertTrue(encoded.containsKey("y"))
        assertTrue(encoded.containsKey("z"))
    }

    @Test
    fun `defaults are encoded so the phone never has to guess`() {
        val encoded = Json.parseToJsonElement(
            json.encodeToString(HrPacket(timestampMs = 1L, hr = 70))
        ).jsonObject

        assertTrue(encoded.containsKey("hrStatus"))
        assertTrue(encoded.containsKey("ibiList"))
    }

    @Test
    fun `packets survive a round trip`() {
        val original = PpgPacket(
            timestampMs = 1L,
            endTimestampMs = 2L,
            green = listOf(7, 8),
            ir = listOf(1),
            red = listOf(2),
            greenStatus = listOf(0, 0)
        )
        assertEquals(original, json.decodeFromString<PpgPacket>(json.encodeToString(original)))
    }

    @Test
    fun `truncated accel batches expose the shortest axis length`() {
        val packet = AccelPacket(1L, 2L, x = listOf(1, 2, 3), y = listOf(1, 2), z = listOf(1, 2, 3))
        assertEquals(2, packet.sampleCount)
    }
}
