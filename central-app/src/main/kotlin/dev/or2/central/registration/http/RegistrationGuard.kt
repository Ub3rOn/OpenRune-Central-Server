package dev.or2.central.registration.http

import dev.or2.central.config.RegistrationConfig
import dev.or2.central.http.RateLimiter
import dev.or2.central.http.publicClientIp
import dev.or2.central.util.constantTimeEquals
import dev.or2.central.util.sha256
import dev.or2.central.util.toHex
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readRemaining
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlinx.io.readByteArray

class Rejection(val status: Int, val code: String, val message: String)

/** Decides whether a registration request may run, before anything parses its body. */
class RegistrationGuard(
    private val config: RegistrationConfig,
    private val trustProxy: Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val limits = config.rateLimits
    private val blockMs = limits.blockMinutes * 60_000L
    private val failures = RateLimiter((limits.failedSignaturesPerMinute - 1).coerceAtLeast(0), 60_000L, clock)
    private val requests = RateLimiter(limits.requestsPerMinute, 60_000L, clock)
    private val registrations = RateLimiter(limits.accountsPerHour, 3_600_000L, clock)
    private val blockedUntil = ConcurrentHashMap<String, Long>()
    private val nonces = ConcurrentHashMap<String, Long>()

    suspend fun check(call: ApplicationCall): Pair<Rejection?, ByteArray> {
        if (!config.allowHttp && call.request.origin.scheme != "https") {
            return reject(403, "https_required", "HTTPS is required")
        }
        val ip = call.publicClientIp(trustProxy)
        if (config.allowedIps.isNotEmpty() && ip !in config.allowedIps) {
            return reject(403, "forbidden", "Address not allowed")
        }
        if ((blockedUntil[ip] ?: 0L) > clock()) {
            return reject(429, "rate_limited", "Too many failed requests")
        }
        val path = call.request.path()
        val maxBody = if (path.trimEnd('/') == ROLE_BATCH_PATH) MAX_BATCH_BODY else MAX_BODY
        val body = call.receiveChannel().readRemaining(maxBody + 1L).readByteArray()
        if (body.size > maxBody) return reject(413, "too_large", "Request too large")
        if (!signatureValid(call, path, body)) {
            recordFailure(ip)
            return reject(401, "unauthorized", "Invalid signature")
        }
        if (!requests.tryAcquire(GLOBAL)) return reject(429, "rate_limited", "Too many requests")
        if (call.request.httpMethod == HttpMethod.Post && path.trimEnd('/') == ACCOUNTS_PATH &&
            !registrations.tryAcquire(GLOBAL)
        ) {
            return reject(429, "rate_limited", "Too many registrations")
        }
        return null to body
    }

    private fun signatureValid(call: ApplicationCall, path: String, body: ByteArray): Boolean {
        val timestamp = call.request.headers["X-Gamelink-Timestamp"] ?: return false
        val nonce = call.request.headers["X-Gamelink-Nonce"] ?: return false
        val signature = call.request.headers["X-Gamelink-Signature"] ?: return false
        val seconds = timestamp.toLongOrNull() ?: return false
        val now = clock()
        if (abs(now / 1000 - seconds) > MAX_SKEW_SECONDS || !NONCE.matches(nonce)) return false
        val expected = sign(config.secret, call.request.httpMethod.value, path, timestamp, nonce, body)
        if (!constantTimeEquals(expected.toByteArray(), signature.lowercase().toByteArray())) return false
        nonces.values.removeIf { it < now }
        return nonces.putIfAbsent(nonce.lowercase(), now + NONCE_MEMORY_MS) == null
    }

    private fun recordFailure(ip: String) {
        if (failures.tryAcquire(ip)) return
        val now = clock()
        blockedUntil.values.removeIf { it <= now }
        blockedUntil[ip] = now + blockMs
    }

    private fun reject(status: Int, code: String, message: String) = Rejection(status, code, message) to ByteArray(0)

    companion object {
        private const val ACCOUNTS_PATH = "/api/registration/accounts"
        private const val GLOBAL = "all"
        private const val ROLE_BATCH_PATH = "/api/registration/roles/batch"
        private const val MAX_BODY = 8 * 1024
        private const val MAX_BATCH_BODY = 256 * 1024
        private const val MAX_SKEW_SECONDS = 300L
        private const val NONCE_MEMORY_MS = 11 * 60_000L
        private val NONCE = Regex("[0-9a-fA-F]{32}")

        fun sign(secret: String, method: String, path: String, timestamp: String, nonce: String, body: ByteArray): String {
            val canonical = "${method.uppercase()}\n$path\n$timestamp\n$nonce\n${sha256(body).toHex()}"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            return mac.doFinal(canonical.toByteArray(Charsets.UTF_8)).toHex()
        }
    }
}
