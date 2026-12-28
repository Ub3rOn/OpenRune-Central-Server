package dev.or2.central.bugs

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Sends the request and reads the whole body within [limit]. `HttpRequest.timeout` stops counting at
 * the response headers, so a stalled body would block the caller forever.
 */
internal fun HttpClient.sendWithin(request: HttpRequest, limit: Duration): HttpResponse<String> {
    val pending = sendAsync(request, HttpResponse.BodyHandlers.ofString())
    try {
        return pending.get(limit.toMillis(), TimeUnit.MILLISECONDS)
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } finally {
        pending.cancel(true)
    }
}
