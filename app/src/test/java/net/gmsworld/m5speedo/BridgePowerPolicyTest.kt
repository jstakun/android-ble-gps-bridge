package net.gmsworld.m5speedo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgePowerPolicyTest {

    @Test
    fun relaxesGpsIntervalAfterStationaryHoldAndRestoresOnMovement() {
        val policy = BridgePowerPolicy()
        assertEquals(1000L, policy.activeGpsIntervalMs())

        // Driving at 20 m/s stays at 1000 ms
        assertNull(policy.evaluateGpsInterval(speedMps = 20.0f, nowMs = 1000L))
        assertEquals(1000L, policy.activeGpsIntervalMs())

        // Stop at t=5000 ms: still 1000 ms during first 20 s
        assertNull(policy.evaluateGpsInterval(speedMps = 0.0f, nowMs = 5000L))
        assertNull(policy.evaluateGpsInterval(speedMps = 0.2f, nowMs = 20000L))

        // At t=25000 ms (>= 20 s stationary): relaxes to 3000 ms
        assertEquals(3000L, policy.evaluateGpsInterval(speedMps = 0.0f, nowMs = 25000L))
        assertEquals(3000L, policy.activeGpsIntervalMs())
        // Stays 3000 ms without redundant updates
        assertNull(policy.evaluateGpsInterval(speedMps = 0.0f, nowMs = 30000L))

        // Moving again (>= 1.5 m/s) restores 1000 ms immediately
        assertEquals(1000L, policy.evaluateGpsInterval(speedMps = 2.0f, nowMs = 32000L))
        assertEquals(1000L, policy.activeGpsIntervalMs())
    }

    @Test
    fun throttlesNotificationRefreshesUnlessForced() {
        val policy = BridgePowerPolicy(minNotificationGapMs = 3000L)
        assertTrue(policy.shouldRefreshNotification(nowMs = 1000L))
        assertFalse(policy.shouldRefreshNotification(nowMs = 2000L))
        assertFalse(policy.shouldRefreshNotification(nowMs = 3999L))
        assertTrue(policy.shouldRefreshNotification(nowMs = 4000L))
        assertTrue(policy.shouldRefreshNotification(nowMs = 4500L, force = true))
    }

    @Test
    fun defaultDisconnectAutoStopIsTenMinutes() {
        val policy = BridgePowerPolicy()
        assertEquals(600_000L, policy.disconnectAutoStopDelayMs())
    }
}
