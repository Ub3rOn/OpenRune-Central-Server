package dev.or2.central.admin

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SaveEditServiceTest {
    private val catalog =
        SaveCatalog(
            SaveCatalogFile(
                objs = listOf(CatalogObj("obj.abyssal_whip", "Abyssal whip", false), CatalogObj("obj.coins", "Coins", true)),
                invs = listOf(CatalogInv("inv.inv", 28, false), CatalogInv("inv.bank", 1410, true), CatalogInv("inv.looting_bag", 28, false)),
                stats = listOf(CatalogStat(0, "Attack")),
            ),
        )
    private val audit = AdminAuditRepository(AdminTestDb.dataSource)
    private val service = SaveEditService(AdminTestDb.dataSource, { catalog }, audit)
    private var owner = AdminPrincipal(0, "Boss", AdminRank.OWNER, "x")

    private var account = 0L
    private var char = 0L

    @BeforeTest
    fun reset() {
        AdminTestDb.reset()
        owner = owner.copy(accountId = AdminTestDb.insertAccount("Boss", "x", "ADMINISTRATOR,OWNER"))
        account = AdminTestDb.insertAccount("Player", "x", "")
        char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id) VALUES (?) RETURNING character_id", char)
        AdminTestDb.scalarLong("INSERT INTO main.inventories (character_id, inv) VALUES (?, 'inv.inv') RETURNING character_id", char)
    }

    private fun put(inv: String, slot: Int, obj: String, count: Int, vars: Int = 0) {
        AdminTestDb.scalarLong("WITH x AS (INSERT INTO main.inventories (character_id, inv) VALUES (?, ?) ON CONFLICT DO NOTHING RETURNING 1) SELECT count(*) FROM x", char, inv)
        AdminTestDb.scalarLong("INSERT INTO main.inventory_objs (character_id, inv, slot, obj, count, vars) VALUES (?, ?, ?, ?, ?, ?) RETURNING slot", char, inv, slot, obj, count, vars)
    }

    private fun slots(inv: String): Map<Int, Triple<String, Int, Int>> =
        AdminTestDb.dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT slot, obj, count, vars FROM main.inventory_objs WHERE character_id = ? AND inv = ?").use { ps ->
                ps.setInt(1, char.toInt())
                ps.setString(2, inv)
                ps.executeQuery().use { rs ->
                    buildMap { while (rs.next()) put(rs.getInt(1), Triple(rs.getString(2), rs.getInt(3), rs.getInt(4))) }
                }
            }
        }

    private fun totals(): Map<String, Long> =
        AdminTestDb.dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT obj, sum(count) FROM main.inventory_objs WHERE character_id = ? GROUP BY obj").use { ps ->
                ps.setInt(1, char.toInt())
                ps.executeQuery().use { rs -> buildMap { while (rs.next()) put(rs.getString(1), rs.getLong(2)) } }
            }
        }

    private fun version(): Long = AdminTestDb.scalarLong("SELECT save_version FROM main.character_progress WHERE character_id = ?", char)

    private fun auditCount(action: String): Long = AdminTestDb.scalarLong("SELECT count(*) FROM admin_audit_log WHERE action = ?", action)

    private fun fail(result: AdminResult<Unit>): AdminResult.Fail = assertIs<AdminResult.Fail>(result)

    private fun edit(edit: SlotEdit, actor: AdminPrincipal = owner) = service.editSlot(actor, account, char, edit)

    @Test
    fun ownerSetsSlotAndBumpsVersion() {
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1))))
        assertEquals(mapOf(0 to Triple("obj.abyssal_whip", 1, 0)), slots("inv.inv"))
        assertEquals(1, version())
        assertEquals(1, auditCount("save.slot"))
    }

    @Test
    fun adminCannotEdit() {
        val result = edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1)), owner.copy(rank = AdminRank.ADMIN))
        assertEquals(403, fail(result).status)
        assertEquals(emptyMap(), slots("inv.inv"))
    }

    @Test
    fun onlineByPresenceIsRefused() {
        AdminTestDb.scalarLong("UPDATE main.character_progress SET online_central_world_id = 255 WHERE character_id = ? RETURNING 1", char)
        val result = fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1))))
        assertEquals(409, result.status)
        assertEquals("Player is online", result.message)
        assertEquals(emptyMap(), slots("inv.inv"))
        assertEquals(0, version())
    }

    @Test
    fun onlineBySessionIsRefused() {
        AdminTestDb.scalarLong("INSERT INTO realms (realm_id, name) VALUES (1, 'main') RETURNING realm_id")
        AdminTestDb.scalarLong("INSERT INTO worlds (world_id, host, activity, realm_id) VALUES (1, 'h', 'a', 1) RETURNING world_id")
        AdminTestDb.scalarLong(
            "INSERT INTO sessions (account_id, world_id, token_hash, created_at, last_seen_at) VALUES (?, 1, '\\x01'::bytea, 1, 1) RETURNING id",
            account,
        )
        assertEquals(409, fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1)))).status)
    }

    @Test
    fun recentOnlineSaveIsRefused() {
        AdminTestDb.scalarLong("UPDATE main.character_progress SET last_online_save_at = now() - interval '2 minutes' WHERE character_id = ? RETURNING 1", char)
        val result = fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1))))
        assertEquals(409, result.status)
        assertEquals("Player may still be online, try again in a few minutes", result.message)
        assertEquals(0, version())
    }

    @Test
    fun oldOnlineSaveIsAllowed() {
        AdminTestDb.scalarLong("UPDATE main.character_progress SET last_online_save_at = now() - interval '11 minutes' WHERE character_id = ? RETURNING 1", char)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 1))))
    }

    @Test
    fun staleExpectedIsRefused() {
        val result = fail(edit(SlotEdit("inv.inv", 0, SlotValue("obj.abyssal_whip", 1), null)))
        assertEquals(409, result.status)
        assertEquals("Save changed, reload", result.message)
    }

    @Test
    fun unknownObjIs400() {
        assertEquals(400, fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.no_such_thing", 1)))).status)
    }

    @Test
    fun unknownInvIs400() {
        assertEquals(400, fail(edit(SlotEdit("inv.no_such_inv", 0, null, SlotValue("obj.coins", 1)))).status)
    }

    @Test
    fun nonPositiveCountIs400() {
        assertEquals(400, fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.coins", 0)))).status)
    }

    @Test
    fun nonStackableCountAboveOneIs400InInventory() {
        assertEquals(400, fail(edit(SlotEdit("inv.inv", 0, null, SlotValue("obj.abyssal_whip", 2)))).status)
    }

    @Test
    fun nonStackableCountAboveOneAllowedInBank() {
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.bank", 0, null, SlotValue("obj.abyssal_whip", 5))))
        assertEquals(mapOf("obj.abyssal_whip" to 5L), totals())
    }

    @Test
    fun slotOutOfRangeIs400() {
        assertEquals(400, fail(edit(SlotEdit("inv.inv", 28, null, SlotValue("obj.coins", 1)))).status)
        assertEquals(400, fail(edit(SlotEdit("inv.inv", -1, null, SlotValue("obj.coins", 1)))).status)
    }

    @Test
    fun stackableTwiceInOneInvIs400() {
        put("inv.inv", 5, "obj.coins", 100)
        assertEquals(400, fail(edit(SlotEdit("inv.inv", 6, null, SlotValue("obj.coins", 1)))).status)
        assertEquals(mapOf("obj.coins" to 100L), totals())
    }

    @Test
    fun addStackableMergesIntoExistingSlot() {
        put("inv.inv", 5, "obj.coins", 100)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", null, null, SlotValue("obj.coins", 50))))
        assertEquals(mapOf(5 to Triple("obj.coins", 150, 0)), slots("inv.inv"))
        assertEquals(mapOf("obj.coins" to 150L), totals())
    }

    @Test
    fun addStackableCapsAtIntMax() {
        put("inv.inv", 5, "obj.coins", Int.MAX_VALUE - 1)
        val result = fail(edit(SlotEdit("inv.inv", null, null, SlotValue("obj.coins", 5))))
        assertEquals(400, result.status)
        assertEquals("Stack would overflow", result.message)
        assertEquals(mapOf("obj.coins" to (Int.MAX_VALUE - 1).toLong()), totals())
        assertEquals(0, version())
    }

    @Test
    fun addUsesFirstFreeSlot() {
        put("inv.inv", 0, "obj.abyssal_whip", 1)
        put("inv.inv", 1, "obj.abyssal_whip", 1)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", null, null, SlotValue("obj.abyssal_whip", 1))))
        assertEquals("obj.abyssal_whip", slots("inv.inv")[2]?.first)
        assertEquals(mapOf("obj.abyssal_whip" to 3L), totals())
    }

    @Test
    fun addToFullInvIs400() {
        for (slot in 0 until 28) put("inv.inv", slot, "obj.abyssal_whip", 1)
        assertEquals(400, fail(edit(SlotEdit("inv.inv", null, null, SlotValue("obj.abyssal_whip", 1)))).status)
        assertEquals(mapOf("obj.abyssal_whip" to 28L), totals())
    }

    @Test
    fun addCreatesMissingInventoryRow() {
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.looting_bag", null, null, SlotValue("obj.coins", 10))))
        assertEquals(mapOf(0 to Triple("obj.coins", 10, 0)), slots("inv.looting_bag"))
    }

    @Test
    fun countOnlyChangeKeepsVars() {
        put("inv.inv", 3, "obj.coins", 1, vars = 7)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 3, SlotValue("obj.coins", 1), SlotValue("obj.coins", 2))))
        assertEquals(Triple("obj.coins", 2, 7), slots("inv.inv")[3])
    }

    @Test
    fun objChangeResetsVars() {
        put("inv.inv", 3, "obj.coins", 1, vars = 7)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 3, SlotValue("obj.coins", 1), SlotValue("obj.abyssal_whip", 1))))
        assertEquals(Triple("obj.abyssal_whip", 1, 0), slots("inv.inv")[3])
        assertEquals(mapOf("obj.abyssal_whip" to 1L), totals())
    }

    @Test
    fun clearSlotDeletesRow() {
        put("inv.inv", 3, "obj.coins", 9)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 3, SlotValue("obj.coins", 9), null)))
        assertEquals(emptyMap(), totals())
        assertEquals(1, auditCount("save.slot"))
    }

    @Test
    fun secondEditWithOldExpectationIsRefused() {
        put("inv.inv", 3, "obj.coins", 9)
        assertIs<AdminResult.Ok<Unit>>(edit(SlotEdit("inv.inv", 3, SlotValue("obj.coins", 9), SlotValue("obj.coins", 20))))
        assertEquals(409, fail(edit(SlotEdit("inv.inv", 3, SlotValue("obj.coins", 9), SlotValue("obj.coins", 30)))).status)
        assertEquals(mapOf("obj.coins" to 20L), totals())
    }

    @Test
    fun characterWithoutProgressIs404() {
        val other = AdminTestDb.insertCharacter(account, "Alt")
        assertEquals(404, fail(service.editSlot(owner, account, other, SlotEdit("inv.inv", 0, null, SlotValue("obj.coins", 1)))).status)
    }

    @Test
    fun noCatalogIs503() {
        val bare = SaveEditService(AdminTestDb.dataSource, { null }, audit)
        assertEquals(503, fail(bare.editSlot(owner, account, char, SlotEdit("inv.inv", 0, null, SlotValue("obj.coins", 1)))).status)
    }

    @Test
    fun setXpWritesFineXpAndLevels() {
        assertIs<AdminResult.Ok<Unit>>(service.setXp(owner, account, char, XpEdit(0, 0, 1154)))
        assertEquals(11540, AdminTestDb.scalarLong("SELECT fine_xp FROM main.stats WHERE character_id = ? AND stat_id = 0", char))
        assertEquals(10, AdminTestDb.scalarLong("SELECT base_level FROM main.stats WHERE character_id = ? AND stat_id = 0", char))
        assertEquals(10, AdminTestDb.scalarLong("SELECT vis_level FROM main.stats WHERE character_id = ? AND stat_id = 0", char))
        assertEquals(1, version())
        assertEquals(1, auditCount("save.xp"))
    }

    @Test
    fun setXpChecksTheExpectedXp() {
        AdminTestDb.scalarLong("INSERT INTO main.stats (character_id, stat_id, vis_level, base_level, fine_xp) VALUES (?, 0, 5, 5, 4000) RETURNING 1", char)
        assertEquals(409, fail(service.setXp(owner, account, char, XpEdit(0, 0, 1154))).status)
        assertIs<AdminResult.Ok<Unit>>(service.setXp(owner, account, char, XpEdit(0, 400, 1154)))
    }

    @Test
    fun xpOutOfRangeIs400() {
        assertEquals(400, fail(service.setXp(owner, account, char, XpEdit(0, 0, 200_000_001))).status)
        assertEquals(400, fail(service.setXp(owner, account, char, XpEdit(0, 0, -1))).status)
        assertEquals(400, fail(service.setXp(owner, account, char, XpEdit(99, 0, 10))).status)
    }
}
