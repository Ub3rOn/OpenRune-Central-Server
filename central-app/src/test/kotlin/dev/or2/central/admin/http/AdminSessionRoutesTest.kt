package dev.or2.central.admin.http

import dev.or2.central.admin.AdminTestDb
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminSessionRoutesTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    private val setupBody = """{"setupCode":"ABCD-EFGH","username":"Boss","password":"secret12"}"""

    @Test
    fun setupThenMe() =
        testApplication {
            val client = adminApp()
            assertContains(client.get("/api/admin/setup").bodyAsText(), "\"needsOwner\":true")
            val res = client.post("/api/admin/setup") { jsonWrite(setupBody) }
            assertEquals(HttpStatusCode.OK, res.status)
            val cookie = res.headers.getAll(HttpHeaders.SetCookie).orEmpty().single { it.startsWith("or_admin=") }
            assertContains(cookie, "HttpOnly")
            assertContains(cookie, "SameSite=Strict")
            assertContains(cookie, "Path=/api/admin")
            assertFalse(cookie.contains("Secure"))
            val me = client.get("/api/admin/me").bodyAsText()
            assertContains(me, "\"rank\":\"OWNER\"")
            assertContains(me, "\"username\":\"Boss\"")
            assertContains(client.get("/api/admin/setup").bodyAsText(), "\"needsOwner\":false")
        }

    @Test
    fun meWithoutCookieIs401() =
        testApplication {
            val res = adminApp().get("/api/admin/me")
            assertEquals(HttpStatusCode.Unauthorized, res.status)
            assertContains(res.bodyAsText(), "\"error\"")
        }

    @Test
    fun writeWithoutHeaderIs403() =
        testApplication {
            val res =
                adminApp().post("/api/admin/setup") {
                    contentType(ContentType.Application.Json)
                    setBody(setupBody)
                }
            assertEquals(HttpStatusCode.Forbidden, res.status)
            assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM accounts"))
        }

    @Test
    fun formPostIs403() =
        testApplication {
            val res =
                adminApp().post("/api/admin/setup") {
                    contentType(ContentType.Application.FormUrlEncoded)
                    headers.append("X-OpenRune-Admin", "1")
                    setBody("setupCode=ABCD-EFGH")
                }
            assertEquals(HttpStatusCode.Forbidden, res.status)
        }

    @Test
    fun loginAndLogout() =
        testApplication {
            AdminTestDb.insertAccount("Helper", AdminHttpTestSupport.hasher.hash("pass123"), "MOD")
            val client = adminApp()
            val bad = client.post("/api/admin/login") { jsonWrite("""{"username":"Helper","password":"nope"}""") }
            assertEquals(HttpStatusCode.Unauthorized, bad.status)
            val ok = client.post("/api/admin/login") { jsonWrite("""{"username":"Helper","password":"pass123"}""") }
            assertEquals(HttpStatusCode.OK, ok.status)
            assertEquals(HttpStatusCode.OK, client.get("/api/admin/me").status)
            assertEquals(HttpStatusCode.OK, client.post("/api/admin/logout") { jsonWrite("{}") }.status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/admin/me").status)
            assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions"))
        }

    @Test
    fun badJsonIs400() =
        testApplication {
            val res = adminApp().post("/api/admin/login") { jsonWrite("""{"username":""") }
            assertEquals(HttpStatusCode.BadRequest, res.status)
            assertTrue(res.bodyAsText().contains("error"))
        }

    @Test
    fun spoofedFirstForwardedAddressDoesNotDodgeTheIpThrottle() =
        testApplication {
            val client = adminApp(behindProxy = true)
            repeat(5) { n ->
                client.post("/api/admin/login") {
                    jsonWrite("""{"username":"guess$n","password":"wrongpass"}""")
                    headers.append("X-Forwarded-For", "198.51.100.$n, 203.0.113.7")
                }
            }
            val res =
                client.post("/api/admin/login") {
                    jsonWrite("""{"username":"guess9","password":"wrongpass"}""")
                    headers.append("X-Forwarded-For", "198.51.100.99, 203.0.113.7")
                }
            assertEquals(HttpStatusCode.TooManyRequests, res.status)
        }

    @Test
    fun auditRecordsTheForwardedAddressBehindTheProxy() =
        testApplication {
            AdminTestDb.insertAccount("Helper", AdminHttpTestSupport.hasher.hash("pass123"), "MOD")
            val client = adminApp(behindProxy = true)
            val res =
                client.post("/api/admin/login") {
                    jsonWrite("""{"username":"Helper","password":"pass123"}""")
                    headers.append("X-Forwarded-For", "203.0.113.7")
                }
            assertEquals(HttpStatusCode.OK, res.status)
            assertEquals("203.0.113.7", AdminTestDb.scalarString("SELECT details->>'ip' FROM admin_audit_log WHERE action = 'login'"))
        }
}
