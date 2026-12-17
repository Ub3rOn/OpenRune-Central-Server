package dev.or2.central.admin.http

import dev.or2.central.admin.AdminAction
import dev.or2.central.admin.AdminPolicy
import dev.or2.central.admin.BroadcastRequest
import dev.or2.central.admin.RealmInput
import dev.or2.central.admin.RebootRequest
import dev.or2.central.admin.WorldInput
import dev.or2.central.admin.clampPage
import dev.or2.central.admin.clampPageSize
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put

fun Route.worldRoutes(deps: AdminRouteDeps) {
    get("/worlds") { staff(deps) { call.respondResult(deps.worlds.list(it)) } }

    post("/worlds") {
        staff(deps) { actor ->
            val body = call.readBody<WorldInput>() ?: return@staff
            call.respondResult(deps.worlds.create(actor, body))
        }
    }

    put("/worlds/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<WorldInput>() ?: return@staff
            call.respondResult(deps.worlds.update(actor, id, body))
        }
    }

    delete("/worlds/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.worlds.delete(actor, id))
        }
    }

    get("/worlds/{id}/whitelist") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.worlds.whitelist(actor, id))
        }
    }

    get("/worlds/{id}/key") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.worlds.viewKey(actor, id))
        }
    }

    post("/worlds/{id}/key") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.worlds.generateKey(actor, id))
        }
    }

    delete("/worlds/{id}/key") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.worlds.clearKey(actor, id))
        }
    }

    get("/reboots") { staff(deps) { call.respondResult(deps.worlds.activeReboots(it)) } }

    post("/reboots") {
        staff(deps) { actor ->
            val body = call.readBody<RebootRequest>() ?: return@staff
            call.respondResult(deps.worlds.scheduleReboot(actor, body))
        }
    }

    delete("/reboots/{id}") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            call.respondResult(deps.worlds.cancelReboot(actor, id))
        }
    }

    post("/broadcasts") {
        staff(deps) { actor ->
            val body = call.readBody<BroadcastRequest>() ?: return@staff
            call.respondResult(deps.worlds.broadcast(actor, body))
        }
    }
}

fun Route.realmRoutes(deps: AdminRouteDeps) {
    get("/realms") { staff(deps) { call.respondResult(deps.realms.list(it)) } }

    post("/realms") {
        staff(deps) { actor ->
            val body = call.readBody<RealmInput>() ?: return@staff
            call.respondResult(deps.realms.create(actor, body))
        }
    }

    put("/realms/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            val body = call.readBody<RealmInput>() ?: return@staff
            call.respondResult(deps.realms.update(actor, id, body))
        }
    }

    delete("/realms/{id}") {
        staff(deps) { actor ->
            val id = intIdParam("id") ?: return@staff
            call.respondResult(deps.realms.delete(actor, id))
        }
    }
}

fun Route.auditRoutes(deps: AdminRouteDeps) {
    get("/audit") {
        staff(deps) { actor ->
            if (!call.respondPolicy(AdminPolicy.check(actor.rank, AdminAction.ViewAudit))) return@staff
            val q = call.request.queryParameters
            call.respond(deps.audit.page(clampPage(q["page"]?.toIntOrNull()), clampPageSize(q["pageSize"]?.toIntOrNull())))
        }
    }
}
