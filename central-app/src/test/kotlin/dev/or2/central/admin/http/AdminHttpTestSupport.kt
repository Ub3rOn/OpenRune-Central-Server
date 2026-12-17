package dev.or2.central.admin.http

import dev.or2.central.admin.AdminAuditRepository
import dev.or2.central.admin.AdminAuthService
import dev.or2.central.admin.AdminSessionService
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.admin.LoginThrottle
import dev.or2.central.admin.SaveCatalog
import dev.or2.central.admin.SetupCode
import dev.or2.central.auth.CompositePasswordHasher
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.Json

object AdminHttpTestSupport {
    val hasher = CompositePasswordHasher("bcrypt", 4)
    const val SETUP_CODE = "ABCD-EFGH"

    fun deps(saveCatalog: SaveCatalog? = null): AdminRouteDeps {
        val ds = AdminTestDb.dataSource
        val sessions = AdminSessionService(ds)
        val audit = AdminAuditRepository(ds)
        return AdminRouteDeps(
            dataSource = ds,
            auth = AdminAuthService(ds, hasher, sessions, LoginThrottle(), audit, SetupCode(SETUP_CODE)) { emptySet() },
            sessions = sessions,
            audit = audit,
            hasher = hasher,
            badWordRoots = { emptySet() },
            trustProxy = false,
            saveCatalog = { saveCatalog },
        )
    }
}

fun ApplicationTestBuilder.adminApp(deps: AdminRouteDeps = AdminHttpTestSupport.deps(), behindProxy: Boolean = false): HttpClient {
    application {
        if (behindProxy) installForwardedHeaders()
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        routing { adminRoutes(deps) }
    }
    return createClient { install(HttpCookies) }
}

fun HttpRequestBuilder.jsonWrite(body: String) {
    contentType(ContentType.Application.Json)
    header("X-OpenRune-Admin", "1")
    setBody(body)
}
