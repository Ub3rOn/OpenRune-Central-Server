package dev.or2.central.admin.http

import dev.or2.central.admin.AdminAction
import dev.or2.central.admin.AdminPolicy
import dev.or2.central.admin.CatalogInv
import dev.or2.central.admin.CatalogObj
import dev.or2.central.admin.CatalogStat
import dev.or2.central.admin.SlotEdit
import dev.or2.central.admin.XpEdit
import dev.or2.central.admin.map
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

@Serializable
data class SaveCatalogMeta(val loaded: Boolean, val invs: List<CatalogInv>, val stats: List<CatalogStat>)

fun Route.saveCatalogRoutes(deps: AdminRouteDeps) {
    get("/save-catalog/meta") {
        staff(deps) { actor ->
            if (!call.respondPolicy(AdminPolicy.check(actor.rank, AdminAction.ViewAccounts))) return@staff
            val catalog = deps.saveCatalog()
            call.respond(SaveCatalogMeta(catalog != null, catalog?.file?.invs.orEmpty(), catalog?.file?.stats.orEmpty()))
        }
    }

    get("/save-catalog/objs") {
        staff(deps) { actor ->
            if (!call.respondPolicy(AdminPolicy.check(actor.rank, AdminAction.ViewAccounts))) return@staff
            val query = call.request.queryParameters["q"].orEmpty()
            call.respond(deps.saveCatalog()?.search(query) ?: emptyList<CatalogObj>())
        }
    }

    put("/accounts/{id}/characters/{cid}/save/slot") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val cid = idParam("cid") ?: return@staff
            val realm = realmParam() ?: return@staff
            val body = call.readBody<SlotEdit>() ?: return@staff
            call.respondResult(deps.saveEdits.editSlot(actor, id, cid, body, realm.realmId).map { OkResponse() })
        }
    }

    put("/accounts/{id}/characters/{cid}/save/xp") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val cid = idParam("cid") ?: return@staff
            val realm = realmParam() ?: return@staff
            val body = call.readBody<XpEdit>() ?: return@staff
            call.respondResult(deps.saveEdits.setXp(actor, id, cid, body, realm.realmId).map { OkResponse() })
        }
    }

    post("/accounts/{id}/characters/{cid}/kick") {
        staff(deps) { actor ->
            val id = idParam("id") ?: return@staff
            val cid = idParam("cid") ?: return@staff
            call.respondResult(deps.accounts.kick(actor, id, cid).map { OkResponse() })
        }
    }
}
