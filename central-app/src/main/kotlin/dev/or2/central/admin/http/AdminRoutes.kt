package dev.or2.central.admin.http

import dev.or2.central.admin.AccountAdminService
import dev.or2.central.admin.AdminAuditRepository
import dev.or2.central.admin.AdminAuthService
import dev.or2.central.admin.AdminSessionService
import dev.or2.central.admin.AuthResult
import dev.or2.central.admin.NewsAdminService
import dev.or2.central.admin.PollAdminService
import dev.or2.central.admin.RealmAdminService
import dev.or2.central.admin.SaveCatalog
import dev.or2.central.admin.SaveEditService
import dev.or2.central.admin.SaveViewService
import dev.or2.central.admin.WorldAdminService
import dev.or2.central.auth.PasswordHasher
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import javax.sql.DataSource
import kotlinx.serialization.Serializable

class AdminRouteDeps(
    val dataSource: DataSource,
    val auth: AdminAuthService,
    val sessions: AdminSessionService,
    val audit: AdminAuditRepository,
    val hasher: PasswordHasher,
    val badWordRoots: () -> Set<String>,
    val trustProxy: Boolean,
    val saveCatalog: () -> SaveCatalog? = { null },
) {
    val accounts by lazy { AccountAdminService(dataSource, sessions, audit, hasher, badWordRoots) }
    val saves by lazy { SaveViewService(dataSource) }
    val worlds by lazy { WorldAdminService(dataSource, audit) }
    val realms by lazy { RealmAdminService(dataSource, audit) }
    val saveEdits by lazy { SaveEditService(dataSource, saveCatalog, audit) }
    val news by lazy { NewsAdminService(dataSource, audit) }
    val polls by lazy { PollAdminService(dataSource, audit) }
}

@Serializable
data class SetupStatus(val needsOwner: Boolean)

@Serializable
data class SetupRequest(val setupCode: String, val username: String, val password: String)

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class MeResponse(val accountId: Long, val username: String, val rank: String)

@Serializable
data class OkResponse(val ok: Boolean = true)

fun Route.adminRoutes(deps: AdminRouteDeps) {
    route("/api/admin") {
        get("/setup") { call.respond(SetupStatus(deps.auth.needsOwner())) }

        post("/setup") {
            if (!call.requireWrite()) return@post
            val body = call.readBody<SetupRequest>() ?: return@post
            call.respondAuth(deps, deps.auth.setup(body.setupCode, body.username, body.password, call.clientIp(), call.userAgent()))
        }

        post("/login") {
            if (!call.requireWrite()) return@post
            val body = call.readBody<LoginRequest>() ?: return@post
            call.respondAuth(deps, deps.auth.login(body.username, body.password, call.clientIp(), call.userAgent()))
        }

        post("/logout") {
            if (!call.requireWrite()) return@post
            call.request.cookies[ADMIN_COOKIE]?.let { deps.sessions.delete(it) }
            call.clearSessionCookie(deps.trustProxy)
            call.respond(OkResponse())
        }

        get("/me") {
            val principal = call.requirePrincipal(deps) ?: return@get
            call.respond(MeResponse(principal.accountId, principal.username, principal.rank.name))
        }

        accountRoutes(deps)
        worldRoutes(deps)
        realmRoutes(deps)
        newsRoutes(deps)
        pollRoutes(deps)
        auditRoutes(deps)
        saveCatalogRoutes(deps)
    }
}

private suspend fun ApplicationCall.respondAuth(deps: AdminRouteDeps, result: AuthResult) {
    when (result) {
        is AuthResult.Ok -> {
            setSessionCookie(result.rawToken, deps.trustProxy)
            respond(MeResponse(result.principal.accountId, result.principal.username, result.principal.rank.name))
        }
        is AuthResult.Fail -> respondError(result.status, result.message)
    }
}
