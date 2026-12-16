package dev.or2.central.admin.http

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.forwardedheaders.XForwardedHeaders

import dev.or2.central.admin.AdminPrincipal
import dev.or2.central.admin.AdminResult
import dev.or2.central.admin.PolicyResult
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

const val ADMIN_COOKIE = "or_admin"
const val ADMIN_HEADER = "X-OpenRune-Admin"
private const val COOKIE_PATH = "/api/admin"
private const val COOKIE_MAX_AGE_SECONDS = 12 * 60 * 60

@Serializable
data class ErrorBody(val error: String)

internal val adminJson = Json { ignoreUnknownKeys = true }

suspend fun ApplicationCall.respondError(status: Int, message: String) {
    respond(HttpStatusCode.fromValue(status), ErrorBody(message))
}

suspend inline fun <reified T : Any> ApplicationCall.respondResult(result: AdminResult<T>) {
    when (result) {
        is AdminResult.Ok -> respond(result.value)
        is AdminResult.Fail -> respondError(result.status, result.message)
    }
}

/** Rejects cross-site writes: a JSON content type and the custom header can't be sent by a plain HTML form. */
suspend fun ApplicationCall.requireWrite(): Boolean {
    val method = request.httpMethod
    if (method == HttpMethod.Get || method == HttpMethod.Head) return true
    val jsonBody = request.contentType().withoutParameters().match(ContentType.Application.Json)
    if (!jsonBody || request.header(ADMIN_HEADER) != "1") {
        respondError(403, "Ongeldig verzoek")
        return false
    }
    return true
}

suspend fun <T> ApplicationCall.readBody(serializer: KSerializer<T>): T? =
    try {
        adminJson.decodeFromString(serializer, receiveText())
    } catch (e: Exception) {
        respondError(400, "Ongeldige invoer")
        null
    }

suspend inline fun <reified T> ApplicationCall.readBody(): T? = readBody(serializer<T>())

suspend fun ApplicationCall.requirePrincipal(deps: AdminRouteDeps): AdminPrincipal? {
    val token = request.cookies[ADMIN_COOKIE]
    val principal = token?.let { deps.sessions.resolve(it) }
    if (principal == null) {
        respondError(401, "Niet ingelogd")
    }
    return principal
}

suspend fun ApplicationCall.respondPolicy(result: PolicyResult): Boolean =
    when (result) {
        PolicyResult.Allowed -> true
        is PolicyResult.Denied -> {
            respondError(result.status, result.message)
            false
        }
    }

/** The proxy in front of Central appends the client address last; earlier entries are client-supplied. */
fun Application.installForwardedHeaders() {
    install(XForwardedHeaders) { useLastProxy() }
}

fun ApplicationCall.clientIp(): String = request.origin.remoteHost

fun ApplicationCall.userAgent(): String? = request.header(HttpHeaders.UserAgent)

fun ApplicationCall.setSessionCookie(token: String, trustProxy: Boolean) {
    response.cookies.append(sessionCookie(token, COOKIE_MAX_AGE_SECONDS, trustProxy && request.origin.scheme == "https"))
}

fun ApplicationCall.clearSessionCookie(trustProxy: Boolean) {
    response.cookies.append(sessionCookie("", 0, trustProxy && request.origin.scheme == "https"))
}

private fun sessionCookie(value: String, maxAge: Int, secure: Boolean) =
    Cookie(
        name = ADMIN_COOKIE,
        value = value,
        maxAge = maxAge,
        path = COOKIE_PATH,
        secure = secure,
        httpOnly = true,
        extensions = mapOf("SameSite" to "Strict"),
    )
