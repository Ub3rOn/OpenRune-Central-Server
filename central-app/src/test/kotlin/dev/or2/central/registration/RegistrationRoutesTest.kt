package dev.or2.central.registration

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.or2.central.admin.AdminTestDb
import dev.or2.central.admin.http.installForwardedHeaders
import dev.or2.central.config.RegistrationConfig
import dev.or2.central.config.RegistrationRateLimits
import dev.or2.central.discord.DiscordAccountLinks
import dev.or2.central.registration.http.RegistrationGuard
import dev.or2.central.registration.http.registrationRoutes
import dev.or2.central.roles.NoDiscordRoles
import dev.or2.central.roles.RoleSyncService
import dev.or2.central.util.sha256
import dev.or2.central.util.toHex
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.security.SecureRandom
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

private const val SECRET = "test-secret-0123456789abcdef"
private const val CHECK = "/api/registration/check-name"
private const val NAME_BODY = """{"username":"Jeroen G"}"""

class RegistrationRoutesTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    private val config = RegistrationConfig(secret = SECRET, allowHttp = true)

    private fun ApplicationTestBuilder.app(
        config: RegistrationConfig = this@RegistrationRoutesTest.config,
        trustProxy: Boolean = false,
        clock: () -> Long = System::currentTimeMillis,
    ) = application {
        if (trustProxy) installForwardedHeaders()
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        val roles = RoleSyncService(AdminTestDb.dataSource, NoDiscordRoles)
        routing {
            val links = DiscordAccountLinks(AdminTestDb.dataSource)
            registrationRoutes(RegistrationTestSupport.service(), roles, NoDiscordRoles, links, config, trustProxy, clock)
        }
    }

    private fun nonce() = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()

    private suspend fun ApplicationTestBuilder.send(
        path: String = CHECK,
        body: String = NAME_BODY,
        method: HttpMethod = HttpMethod.Post,
        secret: String = SECRET,
        timestamp: Long = System.currentTimeMillis() / 1000,
        nonce: String = nonce(),
        sentBody: String = body,
        sentPath: String = path,
        sentTimestamp: Long = timestamp,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse {
        val signature = RegistrationGuard.sign(secret, method.value, path, timestamp.toString(), nonce, body.toByteArray())
        return client.request(sentPath) {
            this.method = method
            header("X-Gamelink-Timestamp", sentTimestamp.toString())
            header("X-Gamelink-Nonce", nonce)
            header("X-Gamelink-Signature", signature)
            headers.forEach { (k, v) -> header(k, v) }
            contentType(ContentType.Application.Json)
            setBody(sentBody)
        }
    }

    @Test
    fun matchesTheExtensionsTestVector() {
        assertEquals("51e535375269d5feeabbbceca01dae96a020ca296cab4a3f29178c771aa20848", sha256(NAME_BODY.toByteArray()).toHex())
        assertEquals(
            "31c188e8312a82a09555275fdf4145461648b448155cbc1829f432df13e46e07",
            RegistrationGuard.sign(SECRET, "POST", CHECK, "1750000000", "000102030405060708090a0b0c0d0e0f", NAME_BODY.toByteArray()),
        )
    }

    @Test
    fun acceptsTheTestVectorRequest() = testApplication {
        app(clock = { 1_750_000_000_000L })
        val response = send(timestamp = 1_750_000_000, nonce = "000102030405060708090a0b0c0d0e0f")
        assertEquals(200, response.status.value)
        assertEquals("""{"ok":true,"canonical":"Jeroen G","displayName":"Jeroen G"}""", response.bodyAsText())
    }

    @Test
    fun rejectsTamperedStaleAndReplayedRequests() = testApplication {
        app()
        val now = System.currentTimeMillis() / 1000
        val once = nonce()
        assertEquals(200, send(nonce = once).status.value)
        assertEquals(401, send(nonce = once).status.value)
        assertEquals(401, send(sentBody = NAME_BODY.replace('G', 'H')).status.value)
        assertEquals(401, send(sentPath = "/api/registration/accounts").status.value)
        assertEquals(401, send(sentTimestamp = now + 1, timestamp = now).status.value)
        assertEquals(401, send(timestamp = now - 301).status.value)
        assertEquals(401, send(secret = "wrong").status.value)
        assertEquals(401, client.request(CHECK) { method = HttpMethod.Post }.status.value)
    }

    @Test
    fun rejectedRequestsChangeNothing() = testApplication {
        app()
        val body = """{"username":"Jeroen G","passwordHash":"$BCRYPT_HASH","email":"a@example.test"}"""
        assertEquals(401, send("/api/registration/accounts", body, secret = "wrong").status.value)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM accounts"))
    }

    @Test
    fun blocksAnAddressAfterTenBadSignatures() = testApplication {
        app()
        repeat(10) { assertEquals(401, send(secret = "wrong").status.value) }
        assertEquals(429, send(secret = "wrong").status.value)
        assertEquals(429, send().status.value)
    }

    @Test
    fun limitsRequestsAndRegistrations() = testApplication {
        app(config.copy(rateLimits = RegistrationRateLimits(requestsPerMinute = 3, accountsPerHour = 1)))
        fun account(name: String) = """{"username":"$name","passwordHash":"x","email":"a@example.test"}"""
        assertEquals(400, send("/api/registration/accounts", account("One")).status.value)
        assertEquals(429, send("/api/registration/accounts", account("Two")).status.value)
        assertEquals(200, send().status.value)
        assertEquals(429, send().status.value)
    }

    @Test
    fun isOffWithoutASecret() = testApplication {
        app(RegistrationConfig(allowHttp = true))
        assertEquals(404, send().status.value)
    }

    @Test
    fun requiresHttps() = testApplication {
        app(config.copy(allowHttp = false), trustProxy = true)
        val refused = send()
        assertEquals(403, refused.status.value)
        assertTrue("https_required" in refused.bodyAsText())
        assertEquals(200, send(headers = mapOf("X-Forwarded-Proto" to "https")).status.value)
    }

    @Test
    fun allowsOnlyListedAddresses() = testApplication {
        app(config.copy(allowedIps = listOf("203.0.113.5")), trustProxy = true)
        assertEquals(403, send(headers = mapOf("CF-Connecting-IP" to "203.0.113.6")).status.value)
        assertEquals(200, send(headers = mapOf("CF-Connecting-IP" to "203.0.113.5")).status.value)
    }

    private fun forumAccount(forumUserId: Int): Long {
        val id = AdminTestDb.insertAccount("Player $forumUserId", "x", "")
        AdminTestDb.scalarLong("UPDATE accounts SET forum_user_id = ? WHERE id = ? RETURNING id", forumUserId, id)
        return id
    }

    @Test
    fun roleRoutesRequireASignature() = testApplication {
        app()
        val id = forumAccount(5)
        val body = """{"rank":"MOD","discordRoles":[],"managedDiscordRoles":[]}"""
        val batch = """{"managedDiscordRoles":[],"accounts":[{"forumUserId":5,"rank":"MOD","discordRoles":[]}]}"""
        assertEquals(401, send("/api/registration/discord/roles", "", HttpMethod.Get, secret = "wrong").status.value)
        assertEquals(401, send("/api/registration/accounts/by-forum/5/roles", body, secret = "wrong").status.value)
        assertEquals(401, send("/api/registration/roles/batch", batch, secret = "wrong").status.value)
        assertEquals("", AdminTestDb.rightsOf(id))
    }

    @Test
    fun servesTheRoleRoutes() = testApplication {
        app()
        val id = forumAccount(5)

        val list = send("/api/registration/discord/roles", "", HttpMethod.Get)
        assertEquals(200, list.status.value)
        assertEquals("""{"available":false,"roles":[]}""", list.bodyAsText())

        val body = """{"rank":"MOD","discordRoles":["1"],"managedDiscordRoles":["1"]}"""
        val set = send("/api/registration/accounts/by-forum/5/roles", body)
        assertEquals(200, set.status.value)
        assertEquals("""{"rank":"MOD","discord":"not_linked"}""", set.bodyAsText())
        assertEquals("MOD", AdminTestDb.rightsOf(id))

        val unknown = send("/api/registration/accounts/by-forum/6/roles", body)
        assertEquals(404, unknown.status.value)
        assertTrue("\"code\":\"unknown_account\"" in unknown.bodyAsText())

        val batch =
            send(
                "/api/registration/roles/batch",
                """{"managedDiscordRoles":[],"accounts":[{"forumUserId":5,"rank":"NONE","discordRoles":[]},""" +
                    """{"forumUserId":6,"rank":"NONE","discordRoles":[]}]}""",
            )
        assertEquals(200, batch.status.value)
        assertEquals("""{"updated":1,"unknown":[6],"discordQueued":0}""", batch.bodyAsText())
        assertEquals("", AdminTestDb.rightsOf(id))
    }

    @Test
    fun servesTheDiscordLinkRoutes() = testApplication {
        app()
        val first = forumAccount(5)
        forumAccount(6)
        val body = """{"discordUserId":"197046182801965057"}"""
        fun path(forumUserId: Int) = "/api/registration/accounts/by-forum/$forumUserId/discord"
        fun linked() = AdminTestDb.scalarLong("SELECT count(*) FROM accounts WHERE discord_id IS NOT NULL")

        assertEquals(401, send(path(5), body, HttpMethod.Put, secret = "wrong").status.value)
        assertEquals(0, linked())
        assertEquals(204, send(path(5), body, HttpMethod.Put).status.value)
        assertEquals(204, send(path(5), body, HttpMethod.Put).status.value)

        val taken = send(path(6), body, HttpMethod.Put)
        assertEquals(409, taken.status.value)
        assertTrue("\"code\":\"discord_in_use\"" in taken.bodyAsText())

        assertEquals(400, send(path(6), """{"discordUserId":"abc"}""", HttpMethod.Put).status.value)
        assertEquals(400, send(path(6), "{}", HttpMethod.Put).status.value)
        assertEquals(404, send(path(7), body, HttpMethod.Put).status.value)

        assertEquals(401, send(path(5), "", HttpMethod.Delete, secret = "wrong").status.value)
        assertEquals("197046182801965057", AdminTestDb.scalarString("SELECT discord_id FROM accounts WHERE id = ?", first))
        assertEquals(204, send(path(5), "", HttpMethod.Delete).status.value)
        assertEquals(204, send(path(5), "", HttpMethod.Delete).status.value)
        assertEquals(0, linked())
    }

    @Test
    fun acceptsAFullBatch() = testApplication {
        app()
        val roles = (1..10).joinToString(",") { "\"${123456789012345000L + it}\"" }
        val accounts = (1..100).joinToString(",") { """{"forumUserId":$it,"rank":"NONE","discordRoles":[$roles]}""" }
        val response =
            send("/api/registration/roles/batch", """{"managedDiscordRoles":[$roles],"accounts":[$accounts]}""")
        assertEquals(200, response.status.value, response.bodyAsText())
    }

    @Test
    fun runsTheWholeContractWithoutLeakingSecrets() = testApplication {
        app()
        val logs = ListAppender<ILoggingEvent>().apply { start() }
        val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        root.addAppender(logs)
        try {
            val answers = StringBuilder()
            suspend fun expect(status: Int, path: String, body: String = "", method: HttpMethod = HttpMethod.Post): String {
                val response = send(path, body, method)
                val text = response.bodyAsText()
                assertEquals(status, response.status.value, "$path $text")
                answers.append(text)
                return text
            }
            val account = """{"username":"jeroen g","passwordHash":"$ARGON2ID_HASH","email":"a@example.test"}"""
            val created = expect(201, "/api/registration/accounts", account)
            val id = Regex("\"accountId\":(\\d+)").find(created)!!.groupValues[1]
            assertTrue("\"displayName\":\"Jeroen G\"" in created)
            assertTrue("name_taken" in expect(409, "/api/registration/accounts", account))
            assertTrue("\"code\":\"invalid_name\"" in expect(400, "/api/registration/accounts", account.replace("jeroen g", "Mod")))
            expect(400, "/api/registration/accounts", "not json")
            expect(204, "/api/registration/accounts/$id/link", """{"forumUserId":5}""")
            expect(204, "/api/registration/accounts/by-forum/5/activate")
            expect(204, "/api/registration/accounts/by-forum/5/password", """{"passwordHash":"$BCRYPT_HASH"}""")
            expect(204, "/api/registration/accounts/by-forum/5/email", """{"email":"b@example.test"}""")
            expect(400, "/api/registration/accounts/by-forum/5/password", """{"passwordHash":"plain"}""")
            assertTrue("\"code\":\"not_found\"" in expect(404, "/api/registration/accounts/by-forum/6/activate"))
            expect(409, "/api/registration/accounts/$id", method = HttpMethod.Delete)

            val audit = RegistrationTestSupport.audit.page(1, 50).items
            assertEquals(
                setOf("registration.create", "registration.link", "registration.activate", "registration.password", "registration.email"),
                audit.map { it.action }.toSet(),
            )
            val everything = answers.toString() + audit.joinToString { it.toString() } + logs.list.joinToString { it.formattedMessage }
            for (hidden in listOf(SECRET, ARGON2ID_HASH, BCRYPT_HASH)) assertFalse(hidden in everything)
            assertFalse(SECRET in config.toString())
        } finally {
            root.detachAppender(logs)
        }
    }
}
