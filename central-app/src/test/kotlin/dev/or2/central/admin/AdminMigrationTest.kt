package dev.or2.central.admin

import dev.or2.sql.OpenRuneSql
import java.sql.SQLException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.flywaydb.core.Flyway
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AdminMigrationTest {
    @BeforeTest fun reset() = AdminTestDb.reset()

    @Test
    fun countsOnlyOwners() {
        AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER")
        AdminTestDb.insertAccount("Admin", "x", "ADMINISTRATOR")
        AdminTestDb.insertAccount("Owner Name", "x", "")
        assertEquals(1, AdminTestDb.scalarLong(OpenRuneSql.text("central/admin/owner_count.sql")))
    }

    @Test
    fun saveVersionColumnExists() {
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id) VALUES (?) RETURNING character_id", char)
        assertEquals(0, AdminTestDb.scalarLong("SELECT save_version FROM main.character_progress WHERE character_id = ?", char))
    }

    @Test
    fun lastOnlineSaveColumnStartsEmpty() {
        val account = AdminTestDb.insertAccount("Player2", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player2")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id) VALUES (?) RETURNING character_id", char)
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM main.character_progress WHERE character_id = ? AND last_online_save_at IS NULL", char))
    }

    @Test
    fun accountDiscordRolesTableStartsEmptyAndFollowsAccount() {
        val account = AdminTestDb.insertAccount("Player3", "x", "")
        AdminTestDb.scalarLong("INSERT INTO account_discord_roles (account_id) VALUES (?) RETURNING account_id", account)
        assertEquals(
            1,
            AdminTestDb.scalarLong(
                "SELECT count(*) FROM account_discord_roles WHERE account_id = ? AND wanted = '{}' AND managed = '{}' AND applied_discord_id IS NULL AND updated_at IS NOT NULL",
                account,
            ),
        )
        AdminTestDb.scalarLong("DELETE FROM accounts WHERE id = ? RETURNING id", account)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM account_discord_roles"))
    }

    @Test
    fun duplicateDiscordLinksKeepTheLowestAccount() {
        val dataSource = AdminTestDb.emptyDatabase("discord_link_duplicates")
        fun flyway(target: String) =
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target(target).load()
        fun execute(sql: String) =
            dataSource.connection.use { conn -> conn.createStatement().use { it.execute(sql) } }
        fun discordIds() =
            dataSource.connection.use { conn ->
                conn.createStatement().use { st ->
                    st.executeQuery("SELECT discord_id FROM accounts ORDER BY id").use { rs ->
                        buildList { while (rs.next()) add(rs.getString(1)) }
                    }
                }
            }
        flyway("38").migrate()
        listOf("'111'", "'111'", "'222'", "''", "''", "NULL").forEachIndexed { i, discordId ->
            execute("INSERT INTO accounts (account_name, password_hash, discord_id) VALUES ('p$i', 'x', $discordId)")
        }

        flyway("latest").migrate()

        assertEquals(listOf("111", null, "222", "", "", null), discordIds())
        val refused =
            assertFailsWith<SQLException> {
                execute("INSERT INTO accounts (account_name, password_hash, discord_id) VALUES ('late', 'x', '111')")
            }
        assertEquals("23505", refused.sqlState)
    }

    @Test
    fun discordLinkPendingTableIsGone() {
        assertEquals(
            0,
            AdminTestDb.scalarLong(
                "SELECT count(*) FROM information_schema.tables WHERE table_name = 'discord_link_pending'",
            ),
        )
    }

    @Test
    fun auditRepositoryWritesAndPages() {
        val actor = AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER")
        val repo = AdminAuditRepository(AdminTestDb.dataSource)
        AdminTestDb.dataSource.connection.use { conn ->
            repo.insert(conn, actor, "Boss", "first", null, buildJsonObject { put("a", JsonPrimitive(1)) })
            repo.insert(conn, actor, "Boss", "second", actor, buildJsonObject {})
        }
        val page = repo.page(1, 10)
        assertEquals(2, page.total)
        assertEquals(listOf("second", "first"), page.items.map { it.action })
        assertEquals("""{"a":1}""", page.items[1].details.toString())
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_sessions"))
    }
}
