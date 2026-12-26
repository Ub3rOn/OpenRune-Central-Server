package dev.or2.central.admin.http

import dev.or2.central.admin.AdminTestDb
import dev.or2.central.admin.CatalogInv
import dev.or2.central.admin.CatalogObj
import dev.or2.central.admin.CatalogStat
import dev.or2.central.admin.SaveCatalog
import dev.or2.central.admin.SaveCatalogFile
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class SaveRoutesTest {
    private val catalog =
        SaveCatalog(
            SaveCatalogFile(
                objs = listOf(CatalogObj("obj.coins", "Coins", true)),
                invs = listOf(CatalogInv("inv.inv", 28, false)),
                stats = listOf(CatalogStat(0, "Attack")),
            ),
        )

    private var target = 0L
    private var char = 0L

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        account("Boss", "ADMINISTRATOR,OWNER")
        account("Helper", "MOD")
        target = account("Player", "")
        char = AdminTestDb.insertCharacter(target, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id) VALUES (?) RETURNING character_id", char)
    }

    private suspend fun HttpClient.loginAs(name: String) {
        val res = post("/api/admin/login") { jsonWrite("""{"username":"$name","password":"pass123"}""") }
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
    }

    private fun account(name: String, rights: String) = AdminTestDb.insertAccount(name, AdminHttpTestSupport.hasher.hash("pass123"), rights)

    private val addCoins = """{"inv":"inv.inv","value":{"obj":"obj.coins","count":5}}"""

    @Test
    fun slotEditRouteRequiresOwner() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Helper")
            val res = client.put("/api/admin/accounts/$target/characters/$char/save/slot") { jsonWrite(addCoins) }
            assertEquals(HttpStatusCode.Forbidden, res.status)
        }

    @Test
    fun slotEditRouteSaves() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Boss")
            val res = client.put("/api/admin/accounts/$target/characters/$char/save/slot") { jsonWrite(addCoins) }
            assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
            assertEquals(5, AdminTestDb.scalarLong("SELECT count FROM main.inventory_objs WHERE character_id = ?", char))
        }

    @Test
    fun xpRouteSaves() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Boss")
            val res = client.put("/api/admin/accounts/$target/characters/$char/save/xp") { jsonWrite("""{"statId":0,"expectedXp":0,"xp":83}""") }
            assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
            assertEquals(2, AdminTestDb.scalarLong("SELECT base_level FROM main.stats WHERE character_id = ?", char))
        }

    @Test
    fun unknownRealmIdIs404() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Boss")
            val path = "/api/admin/accounts/$target/characters/$char/save"
            for (realmId in listOf("99", "abc")) {
                assertEquals(HttpStatusCode.NotFound, client.get("$path?realmId=$realmId").status)
                val res = client.put("$path/slot?realmId=$realmId") { jsonWrite(addCoins) }
                assertEquals(HttpStatusCode.NotFound, res.status)
            }
            assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM main.inventory_objs WHERE character_id = ?", char))
        }

    @Test
    fun editWithoutCatalogIs503() =
        testApplication {
            val client = adminApp()
            client.loginAs("Boss")
            val res = client.put("/api/admin/accounts/$target/characters/$char/save/slot") { jsonWrite(addCoins) }
            assertEquals(HttpStatusCode.ServiceUnavailable, res.status)
        }

    @Test
    fun kickRouteAudits() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Boss")
            val res = client.post("/api/admin/accounts/$target/characters/$char/kick") { jsonWrite("{}") }
            assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
            assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = 'account.kick'"))
        }

    @Test
    fun modCannotKick() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Helper")
            val res = client.post("/api/admin/accounts/$target/characters/$char/kick") { jsonWrite("{}") }
            assertEquals(HttpStatusCode.Forbidden, res.status)
        }

    @Test
    fun catalogSearchAndMeta() =
        testApplication {
            val client = adminApp(AdminHttpTestSupport.deps(catalog))
            client.loginAs("Helper")
            assertContains(client.get("/api/admin/save-catalog/objs?q=coi").bodyAsText(), "obj.coins")
            assertContains(client.get("/api/admin/save-catalog/meta").bodyAsText(), "\"loaded\":true")
        }
}
