package dev.or2.central.admin

import dev.or2.central.db.FlywayMigrator
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class RealmSaveTest {
    private val catalog =
        SaveCatalog(
            SaveCatalogFile(
                objs = listOf(CatalogObj("obj.coins", "Coins", true)),
                invs = listOf(CatalogInv("inv.inv", 28, false)),
                stats = listOf(CatalogStat(0, "Attack")),
            ),
        )
    private val audit = AdminAuditRepository(AdminTestDb.dataSource)
    private val realms = RealmAdminService(AdminTestDb.dataSource, audit)
    private val views = SaveViewService(AdminTestDb.dataSource)
    private val edits = SaveEditService(AdminTestDb.dataSource, { catalog }, audit)
    private var owner = AdminPrincipal(0, "Boss", AdminRank.OWNER, "x")

    private var account = 0L
    private var char = 0L

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        owner = owner.copy(accountId = AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER"))
        account = AdminTestDb.insertAccount("Player", "x", "")
        char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO realms (realm_id, name) VALUES (255, 'Main') RETURNING realm_id")
        assertIs<AdminResult.Ok<OkResult>>(realms.create(owner, input(2, "Speed")))
    }

    @AfterTest
    fun dropRealmSchemas() {
        AdminTestDb.dataSource.connection.use { conn ->
            conn.createStatement().use {
                it.execute("DROP SCHEMA IF EXISTS realm2_main CASCADE")
                it.execute("DROP SCHEMA IF EXISTS realm2_2_main CASCADE")
            }
        }
        FlywayMigrator.migrateWorldTypes(AdminTestDb.dataSource, emptyList())
    }

    private fun input(id: Int, name: String) = RealmInput(id, name, spawnCoord = "0_50_50_21_18", respawnCoord = "0_50_50_21_18")

    private fun prefixOf(realmId: Int): String? =
        assertIs<AdminResult.Ok<List<RealmRow>>>(realms.list(owner)).value.first { it.realmId == realmId }.savePrefix

    private fun createSpeedSchema() = FlywayMigrator.migrateWorldTypes(AdminTestDb.dataSource, listOf("realm2_main"))

    private fun insertSave(schema: String, x: Int) {
        AdminTestDb.scalarLong("INSERT INTO $schema.character_progress (character_id, x) VALUES (?, $x) RETURNING character_id", char)
    }

    private fun count(table: String): Long = AdminTestDb.scalarLong("SELECT count(*) FROM $table WHERE character_id = ?", char)

    private fun view(realmId: Int?) = views.view(owner, account, char, realmId)

    private val addCoins = SlotEdit("inv.inv", null, null, SlotValue("obj.coins", 5))

    @Test
    fun schemaNameFollowsThePrefix() {
        assertEquals("main", SaveSchema.of(null).name)
        assertEquals("realm2_main", SaveSchema.of("realm2").name)
        assertEquals("realm2_league", SaveSchema.of("realm2", "league").name)
        assertFailsWith<IllegalArgumentException> { SaveSchema.of("x\"; DROP SCHEMA main") }
        assertFailsWith<IllegalArgumentException> { SaveSchema.of("a".repeat(32)) }
    }

    @Test
    fun migrationConstrainsThePrefix() {
        assertNull(prefixOf(255))
        assertFailsWith<SQLException> { AdminTestDb.scalarLong("UPDATE realms SET save_prefix = 'Bad-Name' WHERE realm_id = 255 RETURNING 1") }
        assertFailsWith<SQLException> { AdminTestDb.scalarLong("UPDATE realms SET save_prefix = 'realm2' WHERE realm_id = 255 RETURNING 1") }
    }

    @Test
    fun newRealmGetsItsOwnPrefixAndUpdateKeepsIt() {
        assertEquals("realm2", prefixOf(2))
        assertIs<AdminResult.Ok<OkResult>>(realms.update(owner, 2, input(2, "Speed 50x")))
        assertEquals("realm2", prefixOf(2))
        assertIs<AdminResult.Ok<OkResult>>(realms.update(owner, 2, input(3, "Speed 50x")))
        assertEquals("realm2", prefixOf(3))
    }

    @Test
    fun newRealmNeverReusesLeftoverSaves() {
        createSpeedSchema()
        AdminTestDb.scalarLong("UPDATE realms SET save_prefix = NULL WHERE realm_id = 2 RETURNING 1")
        AdminTestDb.scalarLong("DELETE FROM realms WHERE realm_id = 2 RETURNING 1")
        assertIs<AdminResult.Ok<OkResult>>(realms.create(owner, input(2, "Speed again")))
        assertEquals("realm2_2", prefixOf(2))
    }

    @Test
    fun deletingARealmDropsOnlyItsSaves() {
        createSpeedSchema()
        insertSave("main", 1)
        insertSave("realm2_main", 2)
        assertIs<AdminResult.Ok<OkResult>>(realms.create(owner, input(3, "Other")))
        AdminTestDb.scalarLong("UPDATE realms SET save_prefix = 'realm2_2' WHERE realm_id = 3 RETURNING 1")
        FlywayMigrator.migrateWorldTypes(AdminTestDb.dataSource, listOf("realm2_main", "realm2_2_main"))
        insertSave("realm2_2_main", 3)

        assertIs<AdminResult.Ok<OkResult>>(realms.delete(owner, 2))

        assertEquals(listOf("main", "realm2_2_main"), FlywayMigrator.worldTypeSchemas(AdminTestDb.dataSource))
        assertEquals(2, count("progress_all"))
        assertIs<AdminResult.Ok<OkResult>>(realms.delete(owner, 255))
        assertEquals(1, count("main.character_progress"))
    }

    @Test
    fun ownershipIgnoresNumberedPrefixes() {
        assertEquals(true, SaveSchema.ownedBy("realm2", "realm2_main"))
        assertEquals(false, SaveSchema.ownedBy("realm2", "realm2_2_main"))
        assertEquals(true, SaveSchema.ownedBy("realm2_2", "realm2_2_main"))
        assertEquals(false, SaveSchema.ownedBy("realm2", "realm23_main"))
    }

    @Test
    fun viewReadsTheChosenRealm() {
        createSpeedSchema()
        insertSave("main", 1000)
        insertSave("realm2_main", 2000)
        val main = assertIs<AdminResult.Ok<SaveView>>(view(null)).value
        assertEquals(1000, main.x)
        assertEquals(255, main.realmId)
        assertEquals(listOf(SaveRealm(2, "Speed"), SaveRealm(255, "Main")), main.realms)
        assertEquals(2000, assertIs<AdminResult.Ok<SaveView>>(view(2)).value.x)
    }

    @Test
    fun editsInASecondRealmLeaveMainAlone() {
        createSpeedSchema()
        insertSave("main", 1000)
        insertSave("realm2_main", 2000)
        assertIs<AdminResult.Ok<Unit>>(edits.editSlot(owner, account, char, addCoins, 2))
        assertIs<AdminResult.Ok<Unit>>(edits.setXp(owner, account, char, XpEdit(0, 0, 83), 2))
        assertEquals(1, count("realm2_main.inventory_objs"))
        assertEquals(1, count("realm2_main.stats"))
        assertEquals(0, count("main.inventory_objs"))
        assertEquals(0, count("main.stats"))
        assertEquals(0, AdminTestDb.scalarLong("SELECT save_version FROM main.character_progress WHERE character_id = ?", char))
        assertEquals(2, AdminTestDb.scalarLong("SELECT save_version FROM realm2_main.character_progress WHERE character_id = ?", char))
    }

    @Test
    fun unknownRealmOrMissingSchemaIs404() {
        insertSave("main", 1000)
        for (realmId in listOf(2, 99)) {
            assertEquals(404, assertIs<AdminResult.Fail>(view(realmId)).status)
            assertEquals(404, assertIs<AdminResult.Fail>(edits.editSlot(owner, account, char, addCoins, realmId)).status)
            assertEquals(404, assertIs<AdminResult.Fail>(edits.setXp(owner, account, char, XpEdit(0, 0, 83), realmId)).status)
        }
        assertEquals(0, count("main.inventory_objs"))
        assertEquals(listOf(SaveRealm(255, "Main")), assertIs<AdminResult.Ok<SaveView>>(view(null)).value.realms)
    }

    @Test
    fun presenceInAnotherRealmShowsInTheAccountAndFollowsWorldDelete() {
        createSpeedSchema()
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES (7, 'h', 'a', 2) RETURNING world_id")
        AdminTestDb.scalarLong("INSERT INTO realm2_main.character_progress (character_id, world_id, online_central_world_id) VALUES (?, 7, 7) RETURNING 1", char)
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM progress_all WHERE character_id = ? AND online_central_world_id = 7", char))
        AdminTestDb.dataSource.connection.use { conn ->
            assertEquals(7L, conn.queryOne("account_characters", account) { it.longOrNull("online_central_world_id") })
            assertEquals(true, conn.queryOne("account_summary", account) { it.getBoolean("online") })
        }
        assertIs<AdminResult.Ok<OkResult>>(WorldAdminService(AdminTestDb.dataSource, audit).delete(owner, 7))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM progress_all WHERE character_id = ? AND (world_id = 7 OR online_central_world_id = 7)", char))
    }

    @Test
    fun totalLevelGateCountsOnlyTheWorldsRealm() {
        createSpeedSchema()
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES (1, 'h', 'a', 255) RETURNING world_id")
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES (2, 'h', 'a', 2) RETURNING world_id")
        AdminTestDb.scalarLong("INSERT INTO main.stats (character_id, stat_id, vis_level, base_level, fine_xp) VALUES (?, 0, 40, 40, 0) RETURNING character_id", char)
        AdminTestDb.scalarLong("INSERT INTO realm2_main.stats (character_id, stat_id, vis_level, base_level, fine_xp) VALUES (?, 0, 7, 7, 0) RETURNING character_id", char)
        val worlds = dev.or2.central.db.repositories.WorldRepository(AdminTestDb.dataSource)
        assertEquals(40, worlds.characterTotalBaseLevel(1, char.toInt(), account))
        assertEquals(7, worlds.characterTotalBaseLevel(2, char.toInt(), account))
    }
}
