package dev.or2.central.admin.http

import dev.or2.central.admin.AdminPrincipal
import dev.or2.central.admin.AdminRank
import dev.or2.central.admin.PunishRequest
import dev.or2.central.admin.clampPage
import dev.or2.central.admin.clampPageSize
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

@Serializable
data class RankRequest(val rank: String)

@Serializable
data class PasswordRequest(val newPassword: String)

@Serializable
data class DisplayNameRequest(val displayName: String)

@Serializable
data class StatusRequest(val status: String)

internal fun ApplicationCall.longParam(name: String): Long? = parameters[name]?.toLongOrNull()

/** Runs [block] for a logged-in staff member; writes are checked for the CSRF header first. */
internal suspend fun RoutingContext.staff(deps: AdminRouteDeps, block: suspend (AdminPrincipal) -> Unit) {
    if (!call.requireWrite()) return
    val principal = call.requirePrincipal(deps) ?: return
    block(principal)
}

internal suspend fun RoutingContext.idParam(name: String): Long? =
    call.longParam(name) ?: run {
        call.respondError(400, "Invalid id")
        null
    }

internal class RealmParam(val realmId: Int?)

/** The optional `realmId` query parameter; answers 404 and returns null when it is not a number. */
internal suspend fun RoutingContext.realmParam(): RealmParam? {
    val raw = call.request.queryParameters["realmId"] ?: return RealmParam(null)
    return raw.toIntOrNull()?.let(::RealmParam) ?: run {
        call.respondError(404, "Realm not found")
        null
    }
}

internal suspend fun RoutingContext.intIdParam(name: String): Int? {
    val id = call.longParam(name)
    if (id == null || id !in Int.MIN_VALUE..Int.MAX_VALUE) {
        call.respondError(400, "Invalid id")
        return null
    }
    return id.toInt()
}

fun Route.accountRoutes(deps: AdminRouteDeps) {
    get("/accounts") {
        staff(deps) { actor ->
            val q = call.request.queryParameters
            call.respondResult(
                deps.accounts.list(actor, q["query"], clampPage(q["page"]?.toIntOrNull()), clampPageSize(q["pageSize"]?.toIntOrNull())),
            )
        }
    }

    get("/accounts/{id}") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            call.respondResult(deps.accounts.detail(actor, id))
        }
    }

    get("/accounts/{id}/characters/{cid}/save") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val cid = idParam("cid") ?: return@staff
            val realm = realmParam() ?: return@staff
            call.respondResult(deps.saves.view(actor, id, cid, realm.realmId))
        }
    }

    put("/accounts/{id}/rank") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val body = call.readBody<RankRequest>() ?: return@staff
            val rank = AdminRank.entries.firstOrNull { it.name == body.rank } ?: return@staff call.respondError(400, "Unknown rank")
            call.respondResult(deps.accounts.changeRank(actor, id, rank))
        }
    }

    post("/accounts/{id}/password") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val body = call.readBody<PasswordRequest>() ?: return@staff
            call.respondResult(deps.accounts.resetPassword(actor, id, body.newPassword))
        }
    }

    put("/accounts/{id}/characters/{cid}/display-name") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val cid = idParam("cid") ?: return@staff
            val body = call.readBody<DisplayNameRequest>() ?: return@staff
            call.respondResult(deps.accounts.changeDisplayName(actor, id, cid, body.displayName))
        }
    }

    post("/accounts/{id}/punishments") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val body = call.readBody<PunishRequest>() ?: return@staff
            call.respondResult(deps.accounts.punish(actor, id, body))
        }
    }

    put("/punishments/{id}/status") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val body = call.readBody<StatusRequest>() ?: return@staff
            call.respondResult(deps.accounts.setPunishmentStatus(actor, id, body.status))
        }
    }
}
