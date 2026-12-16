package dev.or2.central.admin

import java.util.ArrayDeque

class LoginThrottle(private val clock: () -> Long = System::currentTimeMillis) {
    private val failures = HashMap<String, ArrayDeque<Long>>()
    private val blockedUntil = HashMap<String, Long>()

    @Synchronized
    fun isBlocked(name: String, ip: String): Boolean {
        val now = clock()
        return keys(name, ip).any { (blockedUntil[it] ?: 0L) > now }
    }

    @Synchronized
    fun recordFailure(name: String, ip: String) {
        val now = clock()
        forgetStale(now)
        for (key in keys(name, ip)) {
            val times = failures.getOrPut(key) { ArrayDeque() }
            times.addLast(now)
            while (times.isNotEmpty() && now - times.peekFirst() > WINDOW_MS) times.removeFirst()
            if (times.size >= MAX_FAILURES) {
                blockedUntil[key] = now + BLOCK_MS
                times.clear()
            }
        }
    }

    @Synchronized
    fun recordSuccess(name: String, ip: String) {
        val key = nameKey(name)
        failures.remove(key)
        blockedUntil.remove(key)
    }

    private fun forgetStale(now: Long) {
        failures.values.removeIf { times -> times.isEmpty() || now - times.peekLast() > WINDOW_MS }
        blockedUntil.values.removeIf { until -> until <= now }
    }

    @Synchronized
    fun trackedKeys(): Int = (failures.keys + blockedUntil.keys).size

    private fun keys(name: String, ip: String) = listOf(nameKey(name), "ip:$ip")

    private fun nameKey(name: String) = "name:" + name.trim().lowercase()

    private companion object {
        const val MAX_FAILURES = 5
        const val WINDOW_MS = 5 * 60_000L
        const val BLOCK_MS = 60_000L
    }
}
