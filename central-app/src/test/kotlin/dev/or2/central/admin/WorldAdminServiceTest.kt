package dev.or2.central.admin

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WorldAdminServiceTest {
    private val ds = AdminTestDb.dataSource
    private val worlds = WorldAdminService(ds, AdminAuditRepository(ds))
    private val realms = RealmAdminService(ds, AdminAuditRepository(ds))
    private lateinit var admin: AdminPrincipal
    private lateinit var mod: AdminPrincipal

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        admin = AdminPrincipal(AdminTestDb.insertAccount("Admin", "x", "ADMINISTRATOR"), "Admin", AdminRank.ADMIN, "x")
        mod = AdminPrincipal(AdminTestDb.insertAccount("Helper", "x", "MOD"), "Helper", AdminRank.MOD, "x")
        assertIs<AdminResult.Ok<*>>(realms.create(admin, realm(255)))
    }

    private fun realm(id: Int, name: String = "Realm $id") =
        RealmInput(realmId = id, name = name, spawnCoord = "0_40_48_46_30", respawnCoord = "0_40_48_46_30")

    private fun world(id: Int, realmId: Int = 255, whitelist: List<String> = emptyList()) =
        WorldInput(worldId = id, host = "10.0.0.46", activity = "Dodian", realmId = realmId, whitelist = whitelist)

    private fun audit(action: String) = AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = ?", action)

    @Test
    fun modCannotCreateWorld() {
        assertEquals(403, assertIs<AdminResult.Fail>(worlds.create(mod, world(1))).status)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM worlds"))
    }

    @Test
    fun modCanListWorlds() {
        worlds.create(admin, world(1))
        val list = assertIs<AdminResult.Ok<List<WorldRow>>>(worlds.list(mod)).value
        assertEquals(1, list.single().worldId)
        assertEquals("Realm 255", list.single().realmName)
        assertEquals(false, list.single().hasKey)
    }

    @Test
    fun createDuplicateIs409() {
        worlds.create(admin, world(1))
        assertEquals(409, assertIs<AdminResult.Fail>(worlds.create(admin, world(1))).status)
    }

    @Test
    fun updateWritesFieldsAndWhitelist() {
        worlds.create(admin, world(1, whitelist = listOf("Bob")))
        val updated = world(1, whitelist = listOf("Alice", "Carol")).copy(activity = "PvP", maxPlayers = 500, loginGateWhitelistEnabled = true)
        assertIs<AdminResult.Ok<*>>(worlds.update(admin, 1, updated))
        val row = assertIs<AdminResult.Ok<List<WorldRow>>>(worlds.list(admin)).value.single()
        assertEquals("PvP", row.activity)
        assertEquals(500, row.maxPlayers)
        assertEquals(true, row.loginRestrictionsEnabled)
        assertEquals(listOf("Alice", "Carol"), assertIs<AdminResult.Ok<List<String>>>(worlds.whitelist(admin, 1)).value)
        assertEquals(2, audit("world.update") + audit("world.create"))
    }

    @Test
    fun adminRenamesWorldMovesCharacters() {
        worlds.create(admin, world(1, whitelist = listOf("Bob")))
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id, world_id, online_central_world_id) VALUES (?, 1, 1) RETURNING character_id", char)
        assertIs<AdminResult.Ok<*>>(worlds.update(admin, 1, world(2, whitelist = listOf("Bob"))))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM worlds WHERE world_id = 1"))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM main.character_progress WHERE world_id = 2 AND online_central_world_id = 2"))
        assertEquals(listOf("Bob"), assertIs<AdminResult.Ok<List<String>>>(worlds.whitelist(admin, 2)).value)
    }

    @Test
    fun renameOntoExistingIs409AndRollsBack() {
        worlds.create(admin, world(1))
        worlds.create(admin, world(2))
        assertEquals(409, assertIs<AdminResult.Fail>(worlds.update(admin, 1, world(2))).status)
        assertEquals(2, AdminTestDb.scalarLong("SELECT count(*) FROM worlds"))
    }

    @Test
    fun deleteClearsCharacterLinks() {
        worlds.create(admin, world(1))
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id, world_id) VALUES (?, 1) RETURNING character_id", char)
        assertIs<AdminResult.Ok<*>>(worlds.delete(admin, 1))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM worlds"))
        assertEquals(1, AdminTestDb.scalarLong("SELECT count(*) FROM main.character_progress WHERE world_id IS NULL"))
        assertEquals(404, assertIs<AdminResult.Fail>(worlds.delete(admin, 1)).status)
    }

    @Test
    fun worldKeyStoredAsHash() {
        worlds.create(admin, world(1))
        val key = assertIs<AdminResult.Ok<WorldKey>>(worlds.generateKey(admin, 1)).value.worldKey
        assertTrue(key.length >= 32)
        assertEquals(sha256Hex(key), AdminTestDb.scalarString("SELECT encode(world_key_sha256, 'hex') FROM worlds WHERE world_id = 1"))
        assertEquals(true, assertIs<AdminResult.Ok<List<WorldRow>>>(worlds.list(admin)).value.single().hasKey)
        assertIs<AdminResult.Ok<*>>(worlds.clearKey(admin, 1))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM worlds WHERE world_key_sha256 IS NOT NULL"))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE details::text LIKE ?", "%$key%"))
    }

    @Test
    fun rebootScheduleAndCancel() {
        worlds.create(admin, world(1))
        assertEquals(403, assertIs<AdminResult.Fail>(worlds.scheduleReboot(mod, RebootRequest(worldIds = listOf(1), delaySeconds = 60, message = "x"))).status)
        assertIs<AdminResult.Ok<*>>(worlds.scheduleReboot(admin, RebootRequest(worldIds = null, delaySeconds = 60, message = "Update")))
        val active = assertIs<AdminResult.Ok<List<RebootRow>>>(worlds.activeReboots(mod)).value
        assertEquals(1, active.size)
        assertEquals(null, active.single().worldId)
        assertEquals("Admin", AdminTestDb.scalarString("SELECT created_by FROM world_reboot_schedules"))
        assertIs<AdminResult.Ok<*>>(worlds.cancelReboot(admin, active.single().id))
        assertEquals(emptyList(), assertIs<AdminResult.Ok<List<RebootRow>>>(worlds.activeReboots(mod)).value)
        assertEquals(400, assertIs<AdminResult.Fail>(worlds.scheduleReboot(admin, RebootRequest(worldIds = null, delaySeconds = 0, message = "x"))).status)
    }

    @Test
    fun broadcastPerWorld() {
        worlds.create(admin, world(1))
        worlds.create(admin, world(2))
        assertIs<AdminResult.Ok<*>>(worlds.broadcast(admin, BroadcastRequest(worldIds = listOf(1, 2), message = "Hello")))
        assertEquals(2, AdminTestDb.scalarLong("SELECT count(*) FROM world_broadcast_log WHERE created_by = 'Admin'"))
        assertEquals(400, assertIs<AdminResult.Fail>(worlds.broadcast(admin, BroadcastRequest(worldIds = null, message = " "))).status)
    }

    @Test
    fun deleteRealmWithWorldsIs409() {
        worlds.create(admin, world(1))
        assertEquals(409, assertIs<AdminResult.Fail>(realms.delete(admin, 255)).status)
    }

    @Test
    fun realmRenameMovesWorlds() {
        worlds.create(admin, world(1))
        assertIs<AdminResult.Ok<*>>(realms.update(admin, 255, realm(7, "Dodian")))
        assertEquals(7, AdminTestDb.scalarLong("SELECT realm_id FROM worlds WHERE world_id = 1"))
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM realms WHERE realm_id = 255"))
        assertEquals("Dodian", assertIs<AdminResult.Ok<List<RealmRow>>>(realms.list(mod)).value.single().name)
    }

    @Test
    fun realmCreateValidatesAndModDenied() {
        assertEquals(403, assertIs<AdminResult.Fail>(realms.create(mod, realm(9))).status)
        assertEquals(400, assertIs<AdminResult.Fail>(realms.create(admin, realm(9, " "))).status)
        assertEquals(409, assertIs<AdminResult.Fail>(realms.create(admin, realm(255, "Other"))).status)
        assertIs<AdminResult.Ok<*>>(realms.create(admin, realm(9).copy(playerXpRateInHundreds = 1000, devMode = true)))
        val r = assertIs<AdminResult.Ok<List<RealmRow>>>(realms.list(admin)).value.single { it.realmId == 9 }
        assertEquals(1000, r.playerXpRateInHundreds)
        assertEquals(true, r.devMode)
        assertIs<AdminResult.Ok<*>>(realms.delete(admin, 9))
    }

    @Test
    fun auditPageNewestFirst() {
        worlds.create(admin, world(1))
        worlds.delete(admin, 1)
        val page = AdminAuditRepository(ds).page(1, 10)
        assertEquals(listOf("world.delete", "world.create", "realm.create"), page.items.map { it.action })
    }

    private fun owner() = AdminPrincipal(AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER"), "Boss", AdminRank.OWNER, "x")

    @Test
    fun ownerCanReadTheCurrentKey() {
        val owner = owner()
        worlds.create(admin, world(1))
        val key = assertIs<AdminResult.Ok<WorldKey>>(worlds.generateKey(admin, 1)).value.worldKey
        assertEquals(WorldKeyView(hasKey = true, worldKey = key), assertIs<AdminResult.Ok<WorldKeyView>>(worlds.viewKey(owner, 1)).value)
        assertEquals(403, assertIs<AdminResult.Fail>(worlds.viewKey(admin, 1)).status)
        assertIs<AdminResult.Ok<*>>(worlds.clearKey(admin, 1))
        assertEquals(WorldKeyView(hasKey = false, worldKey = null), assertIs<AdminResult.Ok<WorldKeyView>>(worlds.viewKey(owner, 1)).value)
        assertEquals(2, audit("world.key_view"))
    }

    @Test
    fun keySetOnlyAsHashIsUnknownToTheOwner() {
        val owner = owner()
        worlds.create(admin, world(1))
        AdminTestDb.scalarLong("UPDATE worlds SET world_key_sha256 = decode('00ff', 'hex') WHERE world_id = 1 RETURNING world_id")
        assertEquals(WorldKeyView(hasKey = true, worldKey = null), assertIs<AdminResult.Ok<WorldKeyView>>(worlds.viewKey(owner, 1)).value)
    }

    @Test
    fun renamedWorldKeepsItsReadableKey() {
        val owner = owner()
        worlds.create(admin, world(1))
        val key = assertIs<AdminResult.Ok<WorldKey>>(worlds.generateKey(admin, 1)).value.worldKey
        assertIs<AdminResult.Ok<*>>(worlds.update(admin, 1, world(2)))
        assertEquals(key, assertIs<AdminResult.Ok<WorldKeyView>>(worlds.viewKey(owner, 2)).value.worldKey)
    }

    @Test
    fun worldWithUnknownRealmIs400() {
        assertEquals(400, assertIs<AdminResult.Fail>(worlds.create(admin, world(1, realmId = 7))).status)
        worlds.create(admin, world(1))
        assertEquals(400, assertIs<AdminResult.Fail>(worlds.update(admin, 1, world(1, realmId = 7))).status)
    }

    @Test
    fun tooLongRebootMessageIsRefused() {
        worlds.create(admin, world(1))
        val request = RebootRequest(worldIds = listOf(1), delaySeconds = 60, message = "x".repeat(501))
        assertEquals(400, assertIs<AdminResult.Fail>(worlds.scheduleReboot(admin, request)).status)
        assertEquals(0, AdminTestDb.scalarLong("SELECT count(*) FROM world_reboot_schedules"))
    }
}
