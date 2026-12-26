package dev.or2.central.http

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import java.util.ArrayDeque

/** At most [limit] hits per key in a sliding window of [windowMs]. */
class RateLimiter(
    private val limit: Int,
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val hits = HashMap<String, ArrayDeque<Long>>()
    private var nextPrune = 0L

    @Synchronized
    fun tryAcquire(key: String): Boolean {
        val now = clock()
        if (now >= nextPrune) {
            hits.values.removeIf { it.isEmpty() || now - it.peekLast() >= windowMs }
            nextPrune = now + windowMs
        }
        val times = hits.getOrPut(key) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.peekFirst() >= windowMs) times.removeFirst()
        if (times.size >= limit) return false
        times.addLast(now)
        return true
    }
}

/** Behind the tunnel every request comes from cloudflared, which puts the visitor in `CF-Connecting-IP`. */
fun ApplicationCall.publicClientIp(trustProxy: Boolean): String =
    request.headers["CF-Connecting-IP"]?.takeIf { trustProxy && it.isNotBlank() }?.trim()
        ?: request.origin.remoteAddress
