package com.iarinaihos.vret

import com.iarinaihos.vret.data.sensor.EcgPacket
import com.iarinaihos.vret.data.sensor.HrPacket
import com.iarinaihos.vret.data.sensor.PpgPacket
import com.iarinaihos.vret.data.sensor.SensorError
import com.iarinaihos.vret.domain.model.SessionState
import com.iarinaihos.vret.domain.repository.SessionRepositoryImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Calibration runs on a wall clock, so these use virtual time - the whole 30 second capture
 * completes instantly.
 *
 * The repository is deliberately given a scope backed by the test scheduler rather than
 * `backgroundScope`: `advanceUntilIdle` does not run background work, so the repository's
 * own collectors would never subscribe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionStateMachineTest {

    private class Fixture(scope: TestScope) {
        val sensor = RecordingSensorDataSource()
        val channel = RecordingChannelDataSource()
        val controller = RecordingServiceController()
        val repositoryScope = CoroutineScope(StandardTestDispatcher(scope.testScheduler))
        val repository = SessionRepositoryImpl(sensor, channel, controller, repositoryScope)

        fun tearDown() = repositoryScope.cancel()
    }

    private fun ecgPacket(sampleCount: Int, contact: Boolean = true) = EcgPacket(
        timestampMs = 0L,
        endTimestampMs = 200L,
        ecgMv = List(sampleCount) { 0.1f },
        sequence = List(sampleCount) { it },
        leadOff = if (contact) EcgPacket.LEAD_OFF_ATTACHED else EcgPacket.LEAD_OFF_DETACHED
    )

    @Test
    fun `calibration accumulates for the full window before reaching ready`() = runTest {
        val f = Fixture(this)

        // runCurrent, not advanceUntilIdle: the latter would fast-forward through the whole
        // countdown and skip past the state being asserted.
        f.repository.beginCalibration()
        runCurrent()

        // Regression guard: this previously ended on the very first packet and dropped
        // straight back to Idle, so no baseline was ever accumulated.
        f.sensor.emitEcg(ecgPacket(sampleCount = 600))
        runCurrent()
        assertTrue(
            "Should still be calibrating after one packet",
            f.repository.sessionState.value is SessionState.Calibrating
        )

        f.sensor.emitEcg(ecgPacket(sampleCount = 600))
        runCurrent()

        advanceTimeBy(31_000)
        advanceUntilIdle()

        assertEquals(SessionState.Ready, f.repository.sessionState.value)
        assertEquals(1_200, f.channel.summary?.sampleCount)
        assertEquals(EcgPacket.ECG_SAMPLING_HZ, f.channel.summary?.samplingHz)
        assertTrue(f.channel.summary?.complete == true)
        f.tearDown()
    }

    @Test
    fun `calibration counts down and reports remaining seconds`() = runTest {
        val f = Fixture(this)

        f.repository.beginCalibration()
        runCurrent()
        assertEquals(
            30,
            (f.repository.sessionState.value as SessionState.Calibrating).secondsRemaining
        )

        advanceTimeBy(5_500)
        runCurrent()
        assertEquals(
            25,
            (f.repository.sessionState.value as SessionState.Calibrating).secondsRemaining
        )
        f.tearDown()
    }

    @Test
    fun `losing finger contact is reflected in the state`() = runTest {
        val f = Fixture(this)

        f.repository.beginCalibration()
        runCurrent()

        f.sensor.emitEcg(ecgPacket(sampleCount = 100, contact = true))
        runCurrent()
        assertTrue((f.repository.sessionState.value as SessionState.Calibrating).hasContact)

        f.sensor.emitEcg(ecgPacket(sampleCount = 100, contact = false))
        runCurrent()
        assertTrue((f.repository.sessionState.value as SessionState.Calibrating).hasContact.not())
        f.tearDown()
    }

    @Test
    fun `ecg is streamed over the channel during calibration`() = runTest {
        val f = Fixture(this)

        f.repository.beginCalibration()
        runCurrent()
        f.sensor.emitEcg(ecgPacket(sampleCount = 250))
        runCurrent()

        // Streamed live rather than buffered to the end, so the therapist can watch the
        // waveform build up - and because 30s at 500 Hz exceeds the message size cap.
        assertTrue(f.channel.calls.contains("openEcg"))
        assertEquals(1, f.channel.ecgPackets.size)
        assertEquals(250, f.channel.ecgPackets.first().ecgMv.size)
        f.tearDown()
    }

    @Test
    fun `too little ecg fails calibration instead of producing a bogus baseline`() = runTest {
        val f = Fixture(this)

        f.repository.beginCalibration()
        runCurrent()
        f.sensor.emitEcg(ecgPacket(sampleCount = 50))
        runCurrent()
        advanceTimeBy(31_000)
        advanceUntilIdle()

        assertTrue(f.repository.sessionState.value is SessionState.Error)
        assertTrue(f.channel.summary?.complete == false)
        f.tearDown()
    }

    @Test
    fun `starting a session stops ecg before starting the continuous trackers`() = runTest {
        val f = Fixture(this)

        f.repository.beginCalibration()
        advanceUntilIdle()
        advanceTimeBy(31_000)
        advanceUntilIdle()

        f.sensor.calls.clear()
        f.repository.startSession()
        advanceUntilIdle()

        // The SDK returns invalid ECG values if a continuous tracker overlaps it, so the
        // ordering here is the constraint, not an implementation detail.
        val stopIndex = f.sensor.calls.indexOf("stopAll")
        val ppgIndex = f.sensor.calls.indexOf("startPpg")
        assertTrue("stopAll must precede startPpg", stopIndex in 0 until ppgIndex)
        assertEquals(SessionState.Active, f.repository.sessionState.value)
        f.tearDown()
    }

    @Test
    fun `session streams both ppg and hr to the phone`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        advanceUntilIdle()

        f.sensor.emitPpg(
            PpgPacket(
                timestampMs = 1L,
                endTimestampMs = 40L,
                green = listOf(1, 2, 3),
                ir = listOf(1, 2, 3),
                red = listOf(1, 2, 3),
                greenStatus = listOf(0, 0, 0)
            )
        )
        f.sensor.emitHr(HrPacket(timestampMs = 1L, hr = 72, ibiList = listOf(830, 815)))
        advanceUntilIdle()

        assertEquals(1, f.channel.ppgPackets.size)
        assertEquals(1, f.channel.hrPackets.size)
        assertEquals(72, f.channel.hrPackets.first().hr)
        f.tearDown()
    }

    @Test
    fun `foreground service runs only while the session is active`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        advanceUntilIdle()
        assertTrue("Service must run so trackers survive screen off", f.controller.running)

        f.repository.pauseSession()
        advanceUntilIdle()
        assertEquals(SessionState.Paused, f.repository.sessionState.value)
        assertTrue(f.controller.running.not())

        f.repository.resumeSession()
        advanceUntilIdle()
        assertEquals(SessionState.Active, f.repository.sessionState.value)
        assertTrue(f.controller.running)

        f.repository.stopSession()
        advanceUntilIdle()
        assertEquals(SessionState.Stopped, f.repository.sessionState.value)
        assertTrue(f.controller.running.not())
        f.tearDown()
    }

    @Test
    fun `an unreachable phone surfaces an error instead of hanging`() = runTest {
        val f = Fixture(this)
        f.channel.setPhoneUnreachable()

        f.repository.beginCalibration()
        advanceUntilIdle()

        assertTrue(f.repository.sessionState.value is SessionState.Error)
        f.tearDown()
    }

    @Test
    fun `sensor errors are forwarded to the phone`() = runTest {
        val f = Fixture(this)

        // The node id is only known once something has resolved it.
        f.repository.startSession()
        advanceUntilIdle()

        f.sensor.emitError(SensorError.PermissionDenied)
        advanceUntilIdle()

        assertNotNull(f.channel.errors.firstOrNull { it.first == "PERMISSION_DENIED" })
        f.tearDown()
    }

    @Test
    fun `watch state transitions are reported to the phone`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        advanceUntilIdle()
        f.repository.pauseSession()
        advanceUntilIdle()

        // The desktop gates its buttons on these, so the names must stay stable.
        assertTrue(f.channel.states.contains("ACTIVE"))
        assertTrue(f.channel.states.contains("PAUSED"))
        f.tearDown()
    }
}
