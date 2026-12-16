package dev.or2.central.admin.http

import dev.or2.central.admin.AdminTestDb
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

class AccountRoutesTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    private suspend fun HttpClient.loginAs(name: String) {
        val res = post("/api/admin/login") { jsonWrite("""{"username":"$name","password":"pass123"}""") }
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
    }

    private fun account(name: String, rights: String) = AdminTestDb.insertAccount(name, AdminHttpTestSupport.hasher.hash("pass123"), rights)

    @Test
    fun modPutRankIs403() =
        testApplication {
            account("Helper", "MOD")
            val target = account("Player", "")
            val client = adminApp()
            client.loginAs("Helper")
            val res = client.put("/api/admin/accounts/$target/rank") { jsonWrite("""{"rank":"MOD"}""") }
            assertEquals(HttpStatusCode.Forbidden, res.status)
            assertEquals("", AdminTestDb.rightsOf(target))
        }

    @Test
    fun ownerPutRankWorks() =
        testApplication {
            account("Boss", "ADMINISTRATOR,OWNER")
            val target = account("Player", "")
            val client = adminApp()
            client.loginAs("Boss")
            val res = client.put("/api/admin/accounts/$target/rank") { jsonWrite("""{"rank":"MOD"}""") }
            assertEquals(HttpStatusCode.OK, res.status)
            assertContains(res.bodyAsText(), "\"rank\":\"MOD\"")
        }

    @Test
    fun searchFindsByName() =
        testApplication {
            account("Helper", "MOD")
            account("Zezima", "")
            val client = adminApp()
            client.loginAs("Helper")
            val body = client.get("/api/admin/accounts?query=zez").bodyAsText()
            assertContains(body, "\"username\":\"Zezima\"")
            assertContains(body, "\"total\":1")
        }

    @Test
    fun accountsNeedLogin() =
        testApplication {
            assertEquals(HttpStatusCode.Unauthorized, adminApp().get("/api/admin/accounts").status)
        }

    @Test
    fun demotedAdminLosesAccessImmediately() =
        testApplication {
            val admin = account("Admin", "ADMINISTRATOR")
            val client = adminApp()
            client.loginAs("Admin")
            AdminTestDb.scalarLong("UPDATE accounts SET rights = 'MOD' WHERE id = ? RETURNING id", admin)
            val target = account("Player", "")
            val res = client.put("/api/admin/accounts/$target/rank") { jsonWrite("""{"rank":"MOD"}""") }
            assertEquals(HttpStatusCode.Forbidden, res.status)
        }

    @Test
    fun badIdIs400() =
        testApplication {
            account("Helper", "MOD")
            val client = adminApp()
            client.loginAs("Helper")
            assertEquals(HttpStatusCode.BadRequest, client.get("/api/admin/accounts/abc").status)
        }
}
