package dev.or2.central.admin.http

import dev.or2.central.admin.AdminAction
import dev.or2.central.admin.AdminPolicy
import dev.or2.central.admin.CatalogInv
import dev.or2.central.admin.CatalogObj
import dev.or2.central.admin.CatalogStat
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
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
}
