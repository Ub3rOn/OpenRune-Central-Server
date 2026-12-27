package dev.or2.central.registration.http

import dev.or2.central.config.RegistrationConfig
import dev.or2.central.discord.DiscordAccountLinks
import dev.or2.central.registration.RegistrationFailure
import dev.or2.central.registration.RegistrationService
import dev.or2.central.roles.DiscordRoleApplier
import dev.or2.central.roles.RoleBatchRequest
import dev.or2.central.roles.RoleRequest
import dev.or2.central.roles.RoleSyncService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
data class ApiError(val error: String, val code: String, val reason: String? = null)

@Serializable
private data class CheckNameRequest(val username: String)

@Serializable
private data class CreateRequest(val username: String, val passwordHash: String, val email: String)

@Serializable
private data class LinkRequest(val forumUserId: Int)

@Serializable
private data class PasswordRequest(val passwordHash: String)

@Serializable
private data class EmailRequest(val email: String)

@Serializable
private data class DiscordRequest(val discordUserId: String)

private val VERIFIED_BODY = AttributeKey<ByteArray>("gamelink.body")
private val json = Json { ignoreUnknownKeys = true }

fun Route.registrationRoutes(
    service: RegistrationService,
    roleSync: RoleSyncService,
    discordRoles: DiscordRoleApplier,
    discordLinks: DiscordAccountLinks,
    config: RegistrationConfig,
    trustProxy: Boolean,
    clock: () -> Long = System::currentTimeMillis,
) {
    if (config.secret.isBlank()) return
    val guard = RegistrationGuard(config, trustProxy, clock)
    val signed =
        createRouteScopedPlugin("GamelinkSignature") {
            onCall { call ->
                val (rejection, body) = guard.check(call)
                if (rejection == null) {
                    call.attributes.put(VERIFIED_BODY, body)
                } else {
                    call.respond(HttpStatusCode.fromValue(rejection.status), ApiError(rejection.message, rejection.code))
                }
            }
        }
    route("/api/registration") {
        install(signed)
        post("/check-name") {
            call.handle { call.respond(service.checkName(call.body<CheckNameRequest>().username)) }
        }
        post("/accounts") {
            call.handle {
                val request = call.body<CreateRequest>()
                val created = service.create(request.username, request.passwordHash, request.email)
                call.respond(HttpStatusCode.Created, created)
            }
        }
        post("/accounts/{accountId}/link") {
            call.handle {
                service.link(call.id("accountId"), call.body<LinkRequest>().forumUserId)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        delete("/accounts/{accountId}") {
            call.handle {
                service.rollback(call.id("accountId"))
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/accounts/by-forum/{forumUserId}/activate") {
            call.handle {
                service.activate(call.forumUserId())
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/accounts/by-forum/{forumUserId}/password") {
            call.handle {
                service.setPassword(call.forumUserId(), call.body<PasswordRequest>().passwordHash)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/accounts/by-forum/{forumUserId}/email") {
            call.handle {
                service.setEmail(call.forumUserId(), call.body<EmailRequest>().email)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        put("/accounts/by-forum/{forumUserId}/discord") {
            call.handle {
                val forumUserId = call.forumUserId()
                val discordUserId = call.body<DiscordRequest>().discordUserId
                withContext(Dispatchers.IO) { discordLinks.link(forumUserId, discordUserId) }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        delete("/accounts/by-forum/{forumUserId}/discord") {
            call.handle {
                val forumUserId = call.forumUserId()
                withContext(Dispatchers.IO) { discordLinks.unlink(forumUserId) }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        // Role calls wait on the database and on Discord, so they stay off the event loop.
        get("/discord/roles") {
            call.handle { call.respond(withContext(Dispatchers.IO) { discordRoles.roles() }) }
        }
        post("/accounts/by-forum/{forumUserId}/roles") {
            call.handle {
                val forumUserId = call.forumUserId()
                val request = call.body<RoleRequest>()
                call.respond(withContext(Dispatchers.IO) { roleSync.set(forumUserId, request) })
            }
        }
        post("/roles/batch") {
            call.handle {
                val request = call.body<RoleBatchRequest>()
                call.respond(withContext(Dispatchers.IO) { roleSync.batch(request) })
            }
        }
    }
}

private suspend fun ApplicationCall.handle(block: suspend () -> Unit) {
    try {
        block()
    } catch (f: RegistrationFailure) {
        respond(HttpStatusCode.fromValue(f.status), ApiError(f.message, f.code, f.reason))
    }
}

private inline fun <reified T> ApplicationCall.body(): T =
    try {
        json.decodeFromString<T>(attributes[VERIFIED_BODY].decodeToString())
    } catch (_: SerializationException) {
        throw RegistrationFailure(400, "invalid_request", "Invalid input")
    } catch (_: IllegalArgumentException) {
        throw RegistrationFailure(400, "invalid_request", "Invalid input")
    }

private fun ApplicationCall.id(name: String): Long =
    parameters[name]?.toLongOrNull() ?: throw RegistrationFailure(404, "not_found", "Account not found")

private fun ApplicationCall.forumUserId(): Int =
    parameters["forumUserId"]?.toIntOrNull() ?: throw RegistrationFailure(404, "not_found", "Account not found")
