package dev.or2.central.admin.http

import dev.or2.central.admin.AdminTestDb
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class WorldRoutesTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    private suspend fun HttpClient.loginAs(name: String) {
        assertEquals(HttpStatusCode.OK, post("/api/admin/login") { jsonWrite("""{"username":"$name","password":"pass123"}""") }.status)
    }

    private fun account(name: String, rights: String) = AdminTestDb.insertAccount(name, AdminHttpTestSupport.hasher.hash("pass123"), rights)

    private val realm = """{"realmId":255,"name":"Dodian","spawnCoord":"0_40_48_46_30","respawnCoord":"0_40_48_46_30","playerXpRateInHundreds":100}"""
    private val world = """{"worldId":1,"host":"10.0.0.46","activity":"Dodian","realmId":255}"""

    @Test
    fun adminCreatesRealmAndWorldModOnlyReads() =
        testApplication {
            account("Admin", "ADMINISTRATOR")
            account("Helper", "MOD")
            val admin = adminApp()
            admin.loginAs("Admin")
            assertEquals(HttpStatusCode.OK, admin.post("/api/admin/realms") { jsonWrite(realm) }.status)
            assertEquals(HttpStatusCode.OK, admin.post("/api/admin/worlds") { jsonWrite(world) }.status)
            val key = admin.post("/api/admin/worlds/1/key") { jsonWrite("{}") }.bodyAsText()
            assertContains(key, "worldKey")

            val mod = createClient { install(io.ktor.client.plugins.cookies.HttpCookies) }
            mod.loginAs("Helper")
            assertContains(mod.get("/api/admin/worlds").bodyAsText(), "\"hasKey\":true")
            assertEquals(HttpStatusCode.Forbidden, mod.delete("/api/admin/worlds/1") { jsonWrite("{}") }.status)
            assertEquals(HttpStatusCode.Forbidden, mod.get("/api/admin/audit").status)
            assertContains(admin.get("/api/admin/audit").bodyAsText(), "world.key")
        }

    @Test
    fun worldIdAboveIntRangeIsRefused() =
        testApplication {
            account("Admin", "ADMINISTRATOR")
            val admin = adminApp()
            admin.loginAs("Admin")
            assertEquals(HttpStatusCode.OK, admin.post("/api/admin/realms") { jsonWrite(realm) }.status)
            assertEquals(HttpStatusCode.OK, admin.post("/api/admin/worlds") { jsonWrite(world) }.status)
            assertEquals(HttpStatusCode.BadRequest, admin.delete("/api/admin/worlds/4294967297") { jsonWrite("{}") }.status)
            assertContains(admin.get("/api/admin/worlds").bodyAsText(), "\"worldId\":1")
        }
}
