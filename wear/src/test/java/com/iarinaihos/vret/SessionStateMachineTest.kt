package com.iarinaihos.vret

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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The repository gets a scope backed by the test scheduler rather than backgroundScope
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

    @Test
    fun `starting a session connects, opens the channel and starts the trackers`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()

        assertTrue(f.sensor.calls.containsAll(listOf("connect", "startPpg", "startHr")))
        assertTrue(f.channel.calls.contains("openPpg"))
        assertEquals(SessionState.Active, f.repository.sessionState.value)
        f.tearDown()
    }

    @Test
    fun `session streams both ppg and hr to the phone`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()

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
        runCurrent()

        assertEquals(1, f.channel.ppgPackets.size)
        assertEquals(1, f.channel.hrPackets.size)
        assertEquals(72, f.channel.hrPackets.first().hr)
        f.tearDown()
    }

    @Test
    fun `foreground service runs only while the session is active`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()
        assertTrue("Service must run so trackers survive screen off", f.controller.running)

        f.repository.pauseSession()
        runCurrent()
        assertEquals(SessionState.Paused, f.repository.sessionState.value)
        assertTrue(f.controller.running.not())

        f.repository.resumeSession()
        runCurrent()
        assertEquals(SessionState.Active, f.repository.sessionState.value)
        assertTrue(f.controller.running)

        f.repository.stopSession()
        runCurrent()
        assertEquals(SessionState.Stopped, f.repository.sessionState.value)
        assertTrue(f.controller.running.not())
        f.tearDown()
    }

    @Test
    fun `an unreachable phone surfaces an error instead of hanging`() = runTest {
        val f = Fixture(this)
        f.channel.setPhoneUnreachable()

        f.repository.startSession()
        runCurrent()

        assertTrue(f.repository.sessionState.value is SessionState.Error)
        f.tearDown()
    }

    @Test
    fun `sensor errors are forwarded to the phone`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()

        f.sensor.emitError(SensorError.PermissionDenied)
        runCurrent()

        assertNotNull(f.channel.errors.firstOrNull { it.first == "PERMISSION_DENIED" })
        f.tearDown()
    }

    @Test
    fun `watch state transitions are reported to the phone`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()
        f.repository.pauseSession()
        runCurrent()

        assertTrue(f.channel.states.contains("ACTIVE"))
        assertTrue(f.channel.states.contains("PAUSED"))
        f.tearDown()
    }

    @Test
    fun `the accelerometer starts only after the session is active`() = runTest {
        val f = Fixture(this)

        f.repository.startSession()
        runCurrent()

        assertEquals(SessionState.Active, f.repository.sessionState.value)
        assertTrue(f.sensor.calls.contains("startAccel"))
        f.tearDown()
    }

    @Test
    fun `a motion failure leaves the session running`() = runTest {
        val f = Fixture(this)
        f.sensor.accelFailure = IllegalStateException("no accelerometer")

        f.repository.startSession()
        runCurrent()

        assertEquals(SessionState.Active, f.repository.sessionState.value)
        f.tearDown()
    }
}
