package dev.or2.central.admin.http

import dev.or2.central.admin.AdminTestDb
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ContentRoutesTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    private val poll =
        """{"title":"Next boss","description":"Pick one","closesAt":null,"questions":[{"text":"Which?","options":["KBD","KQ"]},{"text":"When?","options":["Now","Later"]}]}"""

    private suspend fun login(client: HttpClient, name: String, rights: String): HttpClient {
        AdminTestDb.insertAccount(name, AdminHttpTestSupport.hasher.hash("pass123"), rights)
        val response = client.post("/api/admin/login") { jsonWrite("""{"username":"$name","password":"pass123"}""") }
        assertEquals(HttpStatusCode.OK, response.status)
        return client
    }

    private suspend fun ApplicationTestBuilder.admin() = login(adminApp(), "Admin", "ADMINISTRATOR")

    private suspend fun HttpResponse.json(expected: HttpStatusCode = HttpStatusCode.OK): JsonObject {
        val text = bodyAsText()
        assertEquals(expected, status, text)
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int

    @Test
    fun newsIsDraftedPublishedAndUnpublished() =
        testApplication {
            val admin = admin()
            val created =
                admin.post("/api/admin/news") { jsonWrite("""{"title":" Welcome ","body":"One\r\nTwo\n\n"}""") }
                    .json(HttpStatusCode.Created)
            val id = created.int("id")
            assertEquals("Welcome", created.string("title"))
            assertEquals("One\nTwo", created.string("body"))
            assertEquals("draft", created.string("status"))
            assertEquals(JsonNull, created["publishedAt"])
            assertEquals(JsonNull, admin.get("/api/admin/news").json()["latest"])

            val published = admin.post("/api/admin/news/$id/publish") { jsonWrite("{}") }.json()
            assertEquals("published", published.string("status"))
            val publishedAt = published.string("publishedAt")
            assertEquals(id, admin.get("/api/admin/news").json().getValue("latest").jsonObject.int("id"))
            val again = admin.post("/api/admin/news/$id/publish") { jsonWrite("""{"publishedAt":null}""") }.json()
            assertEquals(publishedAt, again.string("publishedAt"))

            val redated =
                admin.post("/api/admin/news/$id/publish") { jsonWrite("""{"publishedAt":"2020-01-01T00:00:00Z"}""") }.json()
            assertEquals("2020-01-01T00:00:00Z", redated.string("publishedAt"))

            val hidden = admin.post("/api/admin/news/$id/unpublish") { jsonWrite("{}") }.json()
            assertEquals("draft", hidden.string("status"))
            assertEquals(JsonNull, admin.get("/api/admin/news").json()["latest"])
            val republished = admin.post("/api/admin/news/$id/publish") { jsonWrite("{}") }.json().string("publishedAt")
            assertNotEquals("2020-01-01T00:00:00Z", republished)

            val later = Instant.now().plusSeconds(3600).toString()
            val soon = admin.post("/api/admin/news") { jsonWrite("""{"title":"Soon","body":"x"}""") }.json(HttpStatusCode.Created)
            val scheduled =
                admin.post("/api/admin/news/${soon.int("id")}/publish") { jsonWrite("""{"publishedAt":"$later"}""") }.json()
            assertEquals("scheduled", scheduled.string("effectiveStatus"))
            assertEquals(id, admin.get("/api/admin/news").json().getValue("latest").jsonObject.int("id"))

            val updated = admin.put("/api/admin/news/$id") { jsonWrite("""{"title":"Hello","body":"y"}""") }.json()
            assertEquals("Hello", updated.string("title"))
            assertEquals(republished, updated.string("publishedAt"))

            admin.post("/api/admin/news") { jsonWrite("""{"title":"","body":""}""") }.json(HttpStatusCode.BadRequest)
            admin.post("/api/admin/news/$id/publish") { jsonWrite("""{"publishedAt":"tomorrow"}""") }.json(HttpStatusCode.BadRequest)
            assertEquals("""{"ok":true}""", admin.delete("/api/admin/news/$id") { jsonWrite("{}") }.bodyAsText())
            admin.get("/api/admin/news/$id").json(HttpStatusCode.NotFound)

            val audit = admin.get("/api/admin/audit").bodyAsText()
            for (action in listOf("news.create", "news.update", "news.publish", "news.unpublish", "news.delete")) {
                assertContains(audit, action)
            }
            assertContains(audit, "Hello")
        }

    @Test
    fun pollIsOpenedVotedAndLocked() =
        testApplication {
            val admin = admin()
            val id = admin.post("/api/admin/polls") { jsonWrite(poll) }.json(HttpStatusCode.Created).int("id")
            admin.post("/api/admin/polls/$id/test-vote") { jsonWrite("""{"voterName":"Bob","answers":[0,0]}""") }
                .json(HttpStatusCode.BadRequest)
            val opened = admin.post("/api/admin/polls/$id/status") { jsonWrite("""{"status":"open"}""") }.json()
            assertEquals("open", opened.string("effectiveStatus"))

            val voted =
                admin.post("/api/admin/polls/$id/test-vote") { jsonWrite("""{"voterName":"Bob","answers":[1,0]}""") }.json()
            assertEquals(1, voted.int("votes"))
            val options = voted.getValue("questions").jsonArray[0].jsonObject.getValue("options").jsonArray
            assertEquals(listOf(0, 1), options.map { it.jsonObject.int("votes") })
            assertEquals(1000, options[1].jsonObject.int("permille"))
            assertEquals("Bob", voted.getValue("recentVotes").jsonArray.single().jsonObject.string("voterName"))

            admin.post("/api/admin/polls/$id/test-vote") { jsonWrite("""{"voterName":"bob","answers":[0,0]}""") }
                .json(HttpStatusCode.Conflict)
            val wrong =
                admin.post("/api/admin/polls/$id/test-vote") { jsonWrite("""{"voterName":"Eve","answers":[5,0]}""") }
                    .json(HttpStatusCode.BadRequest)
            assertContains(wrong.string("error"), "not one of its options")

            admin.put("/api/admin/polls/$id") { jsonWrite(poll.replace("KQ", "Kraken")) }.json(HttpStatusCode.Conflict)
            val renamed = admin.put("/api/admin/polls/$id") { jsonWrite(poll.replace("Next boss", "Boss")) }.json()
            assertEquals("Boss", renamed.string("title"))
            assertEquals(1, renamed.int("votes"))
            admin.post("/api/admin/polls/$id/status") { jsonWrite("""{"status":"draft"}""") }.json(HttpStatusCode.BadRequest)

            val summary = Json.parseToJsonElement(admin.get("/api/admin/polls").bodyAsText()).jsonArray.single().jsonObject
            assertEquals(1, summary.int("votes"))
            assertEquals(2, summary.int("questionCount"))

            assertEquals(1, admin.delete("/api/admin/polls/$id/votes") { jsonWrite("{}") }.json().int("removed"))
            val rebuilt = admin.put("/api/admin/polls/$id") { jsonWrite(poll.replace("KQ", "Kraken")) }.json()
            val texts = rebuilt.getValue("questions").jsonArray[0].jsonObject.getValue("options").jsonArray
            assertEquals(listOf("KBD", "Kraken"), texts.map { it.jsonObject.string("text") })

            assertEquals("""{"ok":true}""", admin.delete("/api/admin/polls/$id") { jsonWrite("{}") }.bodyAsText())
            admin.get("/api/admin/polls/$id").json(HttpStatusCode.NotFound)
            admin.delete("/api/admin/polls/$id/votes") { jsonWrite("{}") }.json(HttpStatusCode.NotFound)

            val audit = admin.get("/api/admin/audit").bodyAsText()
            for (action in listOf("create", "update", "status", "test_vote", "clear_votes", "delete")) {
                assertContains(audit, "poll.$action")
            }
        }

    @Test
    fun pollLimitsAreEnforced() =
        testApplication {
            val admin = admin()
            val question = """{"text":"Q","options":["a","b"]}"""
            val tooManyOptions = (1..16).joinToString(",") { "\"o$it\"" }
            val invalid =
                listOf(
                    """{"title":"","questions":[$question]}""",
                    """{"title":"${"x".repeat(81)}","questions":[$question]}""",
                    """{"title":"T","questions":[]}""",
                    """{"title":"T","questions":[${List(5) { question }.joinToString(",")}]}""",
                    """{"title":"T","questions":[{"text":"Q","options":["a"]}]}""",
                    """{"title":"T","questions":[{"text":"Q","options":[$tooManyOptions]}]}""",
                    """{"title":"T","closesAt":"soon","questions":[$question]}""",
                )
            for (body in invalid) {
                val error = admin.post("/api/admin/polls") { jsonWrite(body) }.json(HttpStatusCode.BadRequest)
                assertTrue(error.string("error").isNotBlank(), body)
            }
            assertEquals("[]", admin.get("/api/admin/polls").bodyAsText())

            val past = """{"title":"T","closesAt":"2000-01-01T00:00:00Z","questions":[$question]}"""
            val id = admin.post("/api/admin/polls") { jsonWrite(past) }.json(HttpStatusCode.Created).int("id")
            admin.post("/api/admin/polls/$id/status") { jsonWrite("""{"status":"open"}""") }.json(HttpStatusCode.BadRequest)
        }

    @Test
    fun modReadsButCannotWrite() =
        testApplication {
            val admin = admin()
            val news = admin.post("/api/admin/news") { jsonWrite("""{"title":"N","body":""}""") }.json(HttpStatusCode.Created).int("id")
            val id = admin.post("/api/admin/polls") { jsonWrite(poll) }.json(HttpStatusCode.Created).int("id")
            val mod = login(createClient { install(HttpCookies) }, "Helper", "MOD")

            for (path in listOf("/api/admin/news", "/api/admin/news/$news", "/api/admin/polls", "/api/admin/polls/$id")) {
                assertEquals(HttpStatusCode.OK, mod.get(path).status, path)
            }
            val writes =
                listOf(
                    mod.post("/api/admin/news") { jsonWrite("""{"title":"N","body":""}""") },
                    mod.put("/api/admin/news/$news") { jsonWrite("""{"title":"N","body":""}""") },
                    mod.post("/api/admin/news/$news/publish") { jsonWrite("{}") },
                    mod.post("/api/admin/news/$news/unpublish") { jsonWrite("{}") },
                    mod.delete("/api/admin/news/$news") { jsonWrite("{}") },
                    mod.post("/api/admin/polls") { jsonWrite(poll) },
                    mod.put("/api/admin/polls/$id") { jsonWrite(poll) },
                    mod.post("/api/admin/polls/$id/status") { jsonWrite("""{"status":"open"}""") },
                    mod.delete("/api/admin/polls/$id") { jsonWrite("{}") },
                    mod.delete("/api/admin/polls/$id/votes") { jsonWrite("{}") },
                    mod.post("/api/admin/polls/$id/test-vote") { jsonWrite("""{"voterName":"Bob","answers":[0,0]}""") },
                )
            for (response in writes) assertEquals(HttpStatusCode.Forbidden, response.status, response.bodyAsText())
        }
}
