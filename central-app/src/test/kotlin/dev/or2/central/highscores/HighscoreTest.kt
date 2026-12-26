package dev.or2.central.highscores

import dev.or2.central.admin.AdminTestDb
import dev.or2.central.config.HighscoresConfig
import dev.or2.central.db.FlywayMigrator
import dev.or2.central.highscores.http.highscoreRoutes
import dev.or2.central.http.RateLimiter
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.sql.Timestamp
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val EXTRA_SCHEMAS = listOf("realm2_main", "realm2_2_main", "league")

class HighscoreTest {
    private val ds = AdminTestDb.dataSource
    private val service = HighscoreService(ds, HighscoresConfig())
    private var created = 1_000_000L

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        FlywayMigrator.migrateWorldTypes(ds, EXTRA_SCHEMAS)
        sql("INSERT INTO realms (realm_id, name) VALUES (255, 'Dodian Alpha')")
        sql("INSERT INTO realms (realm_id, name, save_prefix) VALUES (2, 'Speed test', 'realm2')")
        sql("INSERT INTO realms (realm_id, name, save_prefix) VALUES (3, 'Empty', 'realm3')")
    }

    @AfterTest
    fun dropSchemas() {
        for (schema in EXTRA_SCHEMAS) sql("DROP SCHEMA IF EXISTS $schema CASCADE")
        FlywayMigrator.migrateWorldTypes(ds, emptyList())
    }

    private fun sql(text: String) {
        ds.connection.use { conn -> conn.createStatement().use { it.execute(text) } }
    }

    private fun character(name: String?, rights: String = ""): Long {
        val account = AdminTestDb.insertAccount("acc${created}", "x", rights)
        val id = AdminTestDb.insertCharacter(account, name)
        ds.connection.use { conn ->
            conn.prepareStatement("UPDATE account_characters SET created_at = ? WHERE id = ?").use {
                it.setTimestamp(1, Timestamp(created))
                it.setLong(2, id)
                it.executeUpdate()
            }
        }
        created += 1000
        return id
    }

    private fun stat(id: Long, statId: Int, level: Int, xp: Long, schema: String = "main") {
        sql(
            "INSERT INTO $schema.stats (character_id, stat_id, vis_level, base_level, fine_xp) " +
                "VALUES ($id, $statId, $level, $level, ${xp * 10}) " +
                "ON CONFLICT (character_id, stat_id) DO UPDATE SET base_level = $level, fine_xp = ${xp * 10}",
        )
    }

    private fun player(name: String?, rights: String = "", schema: String = "main", woodcutting: Long = 100): Long =
        character(name, rights).also {
            stat(it, 3, 10, 1154, schema)
            stat(it, 8, 2, woodcutting, schema)
        }

    private fun realm(id: Int = 255) = service.refresh().realms.getValue(id)

    private fun names(key: String = "overall", mode: Mode = Mode.NORMAL, id: Int = 255) =
        realm(id).board(mode, key)!!.rows.map { it.name }

    @Test
    fun overallOrdersOnLevelThenXpThenAge() {
        val first = player("First", woodcutting = 100)
        player("Second", woodcutting = 100)
        player("Richer", woodcutting = 200)
        val higher = player("Higher", woodcutting = 50)
        stat(higher, 7, 5, 1)
        assertEquals(listOf("Higher", "Richer", "First", "Second"), names())
        val top = realm().board(Mode.NORMAL, "overall")!!.rows.first()
        assertEquals(24 - 3 + 10 + 2 + 5, top.level)
        assertEquals(1154 + 50 + 1, top.xp)
        stat(first, 8, 99, 13_000_000)
        assertEquals("First", names().first())
    }

    @Test
    fun skillListsSkipUntrainedCharacters() {
        player("Chopper", woodcutting = 500)
        player("Idle", woodcutting = 0)
        player("Older", woodcutting = 100)
        val younger = player("Fighter", woodcutting = 100)
        stat(younger, 3, 10, 1155)
        assertEquals(listOf("Chopper", "Older", "Fighter"), names("woodcutting"))
        assertEquals(listOf("Fighter"), names("hitpoints"))
    }

    @Test
    fun skillerListDropsAnyoneWhoTrainsCombat() {
        val skiller = player("Skiller")
        assertEquals(listOf("Skiller"), names(mode = Mode.SKILLER))
        assertEquals(listOf("Skiller"), names("woodcutting", Mode.SKILLER))
        assertNull(realm().board(Mode.SKILLER, "attack"))
        stat(skiller, 0, 2, 83)
        assertEquals(emptyList(), names(mode = Mode.SKILLER))
        assertEquals(listOf("Skiller"), names())
    }

    @Test
    fun leavesOutExcludedCharacters() {
        player("Shown")
        val mod = player("Moddy", "MOD")
        stat(mod, 23, 2, 100)
        player("Boss", "ADMINISTRATOR,OWNER")
        player("Admin", "ADMINISTRATOR")
        player(null)
        val banned = player("Banned")
        val locked = player("Locked")
        val expired = player("Expired")
        for ((id, kind, expires) in listOf(Triple(banned, "ban", "NULL"), Triple(locked, "locked", "NULL"), Triple(expired, "temp_ban", "'2000-01-01'"))) {
            sql(
                "INSERT INTO punishments (scope, account_id, kind, expires_at, issued_by) " +
                    "SELECT 'account', account_id, '$kind', $expires, 'x' FROM account_characters WHERE id = $id",
            )
        }
        val characterBanned = player("CharBanned")
        sql("INSERT INTO punishments (scope, character_id, kind, issued_by) VALUES ('character', $characterBanned, 'ban', 'x')")
        player("League", schema = "league")
        player("OtherPrefix", schema = "realm2_2_main")
        val unreleased = player("Unreleased", woodcutting = 1)
        stat(unreleased, 24, 99, 13_000_000)

        assertEquals(setOf("Shown", "Moddy", "Expired", "Unreleased"), names().toSet())
        assertEquals("Unreleased", names().last { it == "Unreleased" })
        assertEquals(24 - 2 + 10 + 2, realm().board(Mode.NORMAL, "overall")!!.rows.first { it.name == "Unreleased" }.level)
        assertEquals(listOf("Moddy"), names("sailing"))
        assertEquals(setOf(255), service.refresh().realms.keys)
    }

    private fun ApplicationTestBuilder.app(limiter: RateLimiter = RateLimiter(1000, 60_000L)) =
        application {
            install(ContentNegotiation) { json() }
            routing { highscoreRoutes(service, false, limiter) }
        }

    private suspend fun ApplicationTestBuilder.fetch(path: String, status: Int = 200): String {
        val response = client.get("/api/highscores$path")
        val text = response.bodyAsText()
        assertEquals(status, response.status.value, "$path $text")
        return text
    }

    @Test
    fun keepsRealmsApart() = testApplication {
        app()
        player("Alpha")
        player("Speedy", schema = "realm2_main")
        assertEquals("""[{"id":255,"name":"Dodian Alpha","default":true},{"id":2,"name":"Speed test","default":false}]""", fetch("/realms"))
        val main = fetch("/table/overall")
        assertTrue("Alpha" in main && "Speedy" !in main && "\"realm\":255" in main)
        val speed = fetch("/table/overall?realm=2")
        assertTrue("Speedy" in speed && "\"name\":\"Alpha\"" !in speed)
        for (realm in listOf("999", "3", "abc")) assertTrue("unknown_realm" in fetch("/table/overall?realm=$realm", 404))
        fetch("/player/Speedy", 404)
        fetch("/player/Speedy?realm=2")
    }

    @Test
    fun answersTheContract() = testApplication {
        app()
        for (i in 1..5) player("Player $i", woodcutting = 1000L - i)
        player("Jeroen G", woodcutting = 1)

        assertTrue(fetch("/skills").startsWith("""[{"id":-1,"key":"overall","name":"Overall"},{"id":0,"key":"attack","name":"Attack"}"""))
        val page = fetch("/table/woodcutting?page=2&size=2")
        assertTrue("\"total\":6" in page && "\"page\":2" in page && "\"size\":2" in page)
        assertTrue("""{"rank":3,"name":"Player 3","level":2,"xp":997}""" in page)
        assertTrue("\"rows\":[]" in fetch("/table/woodcutting?page=99"))
        assertTrue("\"size\":50" in fetch("/table/woodcutting?size=500"))
        assertEquals("""{"rank":5,"page":3}""", fetch("/table/woodcutting/rank?name=player_5&size=2"))
        fetch("/table/attack/rank?name=Player+1", 404)
        fetch("/table/woodcutting/rank?name=nobody", 404)

        val player = fetch("/player/jeroen_g")
        assertTrue("\"name\":\"Jeroen G\"" in player && "\"skiller\":true" in player)
        assertTrue(""""skills":[{"key":"overall","rank":6,"level":34,"xp":1155},{"key":"attack","rank":null,"level":1,"xp":0}""" in player)
        fetch("/player/nobody", 404)

        assertTrue("unknown_skill" in fetch("/table/flying", 404))
        assertTrue("unknown_skill" in fetch("/table/attack?mode=skiller", 404))
        assertTrue("unknown_mode" in fetch("/table/overall?mode=hard", 404))

        for (answer in listOf(player, page, fetch("/realms"))) {
            assertTrue("account" !in answer && "@" !in answer && "characterId" !in answer)
        }
        assertEquals("public, max-age=60", client.get("/api/highscores/skills").headers[HttpHeaders.CacheControl])
    }

    @Test
    fun servesTheSnapshotUntilRefreshed() = testApplication {
        app()
        val id = player("Alpha", woodcutting = 100)
        assertTrue("\"xp\":100" in fetch("/table/woodcutting"))
        stat(id, 8, 3, 200)
        assertTrue("\"xp\":100" in fetch("/table/woodcutting"))
        service.refresh()
        assertTrue("\"xp\":200" in fetch("/table/woodcutting"))
    }

    @Test
    fun limitsRequestsPerAddress() = testApplication {
        app(RateLimiter(2, 60_000L))
        fetch("/skills")
        fetch("/skills")
        assertTrue("rate_limited" in fetch("/skills", 429))
    }
}
