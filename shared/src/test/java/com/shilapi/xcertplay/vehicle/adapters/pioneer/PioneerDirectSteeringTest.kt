package com.shilapi.xcertplay.vehicle.adapters.pioneer

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.view.KeyEvent
import com.shilapi.xcertplay.pioneer.PioneerDebugRuntime
import com.shilapi.xcertplay.vehicle.api.MediaCommand
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], manifest = Config.NONE)
class PioneerDirectSteeringTest {
    private fun key(code: Int, action: Int = KeyEvent.ACTION_DOWN, down: Long = 100,
                    repeat: Int = 0, device: Int = 1) = KeyEvent(down, down + 1, action, code, repeat, 0, device, 0)

    private fun awaitReport(reports: LinkedBlockingQueue<String>, prefix: String): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val line = reports.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (line.startsWith(prefix)) return line
        }
        throw AssertionError("Timed out waiting for report starting with $prefix")
    }

    @Test fun downRepeatAndUpOnlySkipOnceButAnotherPressSkipsAgain() {
        val sent = mutableListOf<MediaCommand>()
        val router = PioneerSteeringKeyRouter { sent.add(it); true }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554)))
        assertTrue(router.onKey(key(554)))
        assertTrue(router.onKey(key(554, repeat = 1)))
        assertTrue(router.onKey(key(554, KeyEvent.ACTION_UP)))
        assertTrue(router.onKey(key(554, down = 110)))
        assertTrue(router.onKey(key(555, down = 120)))
        assertEquals(listOf(MediaCommand.NEXT, MediaCommand.NEXT, MediaCommand.PREVIOUS), sent)
    }

    @Test fun disabledUnknownAndOrphanRepeatAreNotConsumed() {
        var count = 0
        val router = PioneerSteeringKeyRouter { count++; true }
        assertFalse(router.onKey(key(554)))
        router.setEnabled(true)
        assertFalse(router.onKey(key(554, repeat = 2)))
        assertFalse(router.onKey(key(555, KeyEvent.ACTION_UP)))
        assertFalse(router.onKey(key(KeyEvent.KEYCODE_VOLUME_UP)))
        assertEquals(0, count)
    }

    @Test fun disconnectClearsPressAndRejectedCommandDoesNotConsumeRelease() {
        var accepts = true
        val router = PioneerSteeringKeyRouter { accepts }
        router.setEnabled(true)
        assertTrue(router.onKey(key(554)))
        router.setEnabled(false)
        assertFalse(router.onKey(key(554, KeyEvent.ACTION_UP)))
        router.setEnabled(true)
        accepts = false
        assertFalse(router.onKey(key(555)))
        assertFalse(router.onKey(key(555, KeyEvent.ACTION_UP)))
    }

    private class Service : Binder() {
        var callback: IBinder? = null
        var mode = -1
        var death: IBinder.DeathRecipient? = null
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val released = CountDownLatch(1)
        var delay = false
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) { death = recipient }
        override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean = death === recipient
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            data.enforceInterface("jp.pioneer.ceam.KeyManager.IKeyManager")
            val peer = data.readStrongBinder()
            if (code == 1) {
                callback = peer
                mode = data.readInt()
                entered.countDown()
                if (delay) check(unblock.await(5, TimeUnit.SECONDS))
            } else {
                assertEquals(2, code)
                assertSame(callback, peer)
                assertEquals(0, data.dataAvail())
                released.countDown()
            }
            reply!!.writeNoException()
            return true
        }
    }

    private fun callback(peer: IBinder, code: Int, event: KeyEvent? = null): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("jp.pioneer.ceam.KeyManager.IKeyManagerListener")
            if (code == 1) { data.writeInt(if (event == null) 0 else 1); event?.writeToParcel(data, 0) }
            assertTrue(peer.transact(code, data, reply, 0))
            reply.readException()
            return reply.readInt()
        } finally { reply.recycle(); data.recycle() }
    }

    @Test fun protocolHandshakeAndUnregisterDeactivateTheCallback() {
        val service = Service()
        var count = 0
        val registered = PioneerKeyManagerClient { service }.register({ count++; true }, {})
        val peer = service.callback!!
        assertEquals(5, service.mode)
        assertEquals(1, callback(peer, 2))
        assertEquals(Process.myPid(), callback(peer, 3))
        assertEquals(1, callback(peer, 1, key(554)))
        registered.close()
        registered.close()
        assertEquals(0, callback(peer, 1, key(554)))
        assertEquals(1, count)
    }

    @Test fun keyManagerBinderEventsReachTheSessionWithoutQQMusic() {
        val service = Service()
        val token = Any()
        val sent = mutableListOf<MediaCommand>()
        val registered = CountDownLatch(1)
        val steering = PioneerDirectSteering({ owner, command ->
            assertSame(token, owner)
            sent.add(command)
            true
        }, { if (it == "Vehicle: direct wheel state=registered") registered.countDown() },
            PioneerKeyManagerClient { service })
        try {
            assertFalse(steering.ready)
            steering.sessionChanged(token)
            assertTrue(registered.await(5, TimeUnit.SECONDS))
            assertTrue(steering.ready)
            val peer = service.callback!!
            assertEquals(1, callback(peer, 1, key(554)))
            assertEquals(1, callback(peer, 1, key(554, repeat = 1)))
            assertEquals(1, callback(peer, 1, key(554, KeyEvent.ACTION_UP)))
            assertEquals(1, callback(peer, 1, key(555, down = 110)))
            assertEquals(listOf(MediaCommand.NEXT, MediaCommand.PREVIOUS), sent)
            steering.sessionChanged(null)
            assertFalse(steering.ready)
            assertEquals(0, callback(peer, 1, key(554, down = 120)))
            assertEquals(2, sent.size)
        } finally { steering.close() }
    }

    @Test fun registrationFinishingAfterCloseIsReleasedAndCannotSend() {
        val service = Service().apply { delay = true }
        var count = 0
        val steering = PioneerDirectSteering({ _, _ -> count++; true }, {}, PioneerKeyManagerClient { service })
        assertFalse(steering.ready)
        steering.sessionChanged(Any())
        assertTrue(service.entered.await(5, TimeUnit.SECONDS))
        assertFalse(steering.ready)
        steering.close()
        assertFalse(steering.ready)
        service.unblock.countDown()
        assertTrue(service.released.await(5, TimeUnit.SECONDS))
        assertFalse(steering.ready)
        assertEquals(0, callback(service.callback!!, 1, key(554)))
        assertEquals(0, count)
    }

    @Test fun readyFollowsOnlyCurrentRegistrationAndDiagnosticsStartIdle() {
        val service = Service().apply { delay = true }
        val reports = LinkedBlockingQueue<String>()
        val steering = PioneerDirectSteering({ _, _ -> true }, { reports.offer(it) },
            PioneerKeyManagerClient { service })
        try {
            assertFalse(steering.ready)
            val idle = JSONObject(PioneerDebugRuntime.steeringWheelState)
            assertEquals("DIRECT_KEY_MANAGER", idle.getString("policy"))
            assertEquals("idle", idle.getString("state"))
            assertEquals(0, idle.getInt("commands"))
            assertTrue(idle.isNull("error"))

            steering.sessionChanged(Any())
            assertTrue(service.entered.await(5, TimeUnit.SECONDS))
            assertFalse(steering.ready)
            service.unblock.countDown()
            awaitReport(reports, "Vehicle: direct wheel state=registered")
            assertTrue(steering.ready)

            steering.sessionChanged(null)
            assertFalse(steering.ready)
            awaitReport(reports, "Vehicle: direct wheel state=stopped")

            steering.sessionChanged(Any())
            awaitReport(reports, "Vehicle: direct wheel state=registered")
            assertTrue(steering.ready)

            steering.close()
            assertFalse(steering.ready)
            assertEquals("closed", JSONObject(PioneerDebugRuntime.steeringWheelState).getString("state"))
        } finally { steering.close() }
    }

    @Test fun serviceDeathFailsSessionAndClearsReady() {
        val service = Service()
        val reports = LinkedBlockingQueue<String>()
        var count = 0
        val steering = PioneerDirectSteering({ _, _ -> count++; true }, { reports.offer(it) },
            PioneerKeyManagerClient { service })
        try {
            steering.sessionChanged(Any())
            awaitReport(reports, "Vehicle: direct wheel state=registered")
            assertTrue(steering.ready)
            service.death!!.binderDied()
            assertFalse(steering.ready)
            awaitReport(reports, "Vehicle: direct wheel state=failed error=")
            val failed = JSONObject(PioneerDebugRuntime.steeringWheelState)
            assertEquals("DIRECT_KEY_MANAGER", failed.getString("policy"))
            assertEquals("failed", failed.getString("state"))
            assertFalse(failed.isNull("error"))
            assertEquals(0, callback(service.callback!!, 1, key(554)))
            assertEquals(0, count)
        } finally { steering.close() }
    }

    @Test fun registrationFailureClearsReadyAndPublishesError() {
        val reports = LinkedBlockingQueue<String>()
        val steering = PioneerDirectSteering({ _, _ -> true }, { reports.offer(it) },
            PioneerKeyManagerClient { null })
        try {
            assertFalse(steering.ready)
            steering.sessionChanged(Any())
            val failed = awaitReport(reports, "Vehicle: direct wheel state=failed error=")
            assertTrue(failed.contains("IllegalStateException"))
            assertFalse(steering.ready)
            val state = JSONObject(PioneerDebugRuntime.steeringWheelState)
            assertEquals("DIRECT_KEY_MANAGER", state.getString("policy"))
            assertEquals("failed", state.getString("state"))
            assertEquals(0, state.getInt("commands"))
            assertFalse(state.isNull("error"))
        } finally { steering.close() }
    }
}
