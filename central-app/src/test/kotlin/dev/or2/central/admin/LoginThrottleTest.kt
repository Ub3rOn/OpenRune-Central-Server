package dev.or2.central.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginThrottleTest {
    private var now = 0L
    private val throttle = LoginThrottle { now }
    private val minute = 60_000L

    @Test
    fun fiveFailuresBlockName() {
        repeat(5) { throttle.recordFailure("bob", "ip$it") }
        assertTrue(throttle.isBlocked("bob", "other"))
        assertFalse(throttle.isBlocked("alice", "other"))
    }

    @Test
    fun fiveFailuresBlockIp() {
        repeat(5) { throttle.recordFailure("name$it", "1.1.1.1") }
        assertTrue(throttle.isBlocked("fresh", "1.1.1.1"))
    }

    @Test
    fun fourFailuresDoNotBlock() {
        repeat(4) { throttle.recordFailure("bob", "1.1.1.1") }
        assertFalse(throttle.isBlocked("bob", "1.1.1.1"))
    }

    @Test
    fun blockLiftsAfterOneMinute() {
        repeat(5) { throttle.recordFailure("bob", "1.1.1.1") }
        now += minute - 1
        assertTrue(throttle.isBlocked("bob", "1.1.1.1"))
        now += 1
        assertFalse(throttle.isBlocked("bob", "1.1.1.1"))
    }

    @Test
    fun failuresOlderThanFiveMinutesDontCount() {
        repeat(4) { throttle.recordFailure("bob", "1.1.1.1") }
        now += 5 * minute + 1
        throttle.recordFailure("bob", "1.1.1.1")
        assertFalse(throttle.isBlocked("bob", "1.1.1.1"))
    }

    @Test
    fun successResetsName() {
        repeat(4) { throttle.recordFailure("bob", "ip$it") }
        throttle.recordSuccess("bob", "ip0")
        throttle.recordFailure("bob", "ip9")
        assertFalse(throttle.isBlocked("bob", "ip9"))
    }

    @Test
    fun nameIsCaseInsensitive() {
        repeat(5) { throttle.recordFailure("Bob", "ip$it") }
        assertTrue(throttle.isBlocked("bob", "x"))
    }

    @Test
    fun staleEntriesAreForgotten() {
        repeat(100) { throttle.recordFailure("name$it", "ip$it") }
        now += 6 * minute
        throttle.recordFailure("fresh", "freship")
        assertEquals(2, throttle.trackedKeys())
    }
}
