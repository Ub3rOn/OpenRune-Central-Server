package dev.or2.central.admin

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SaveViewServiceTest {
    private val service = SaveViewService(AdminTestDb.dataSource)

    @BeforeTest fun reset() = AdminTestDb.reset()

    private val mod = AdminPrincipal(0, "Helper", AdminRank.MOD, "x")

    @Test
    fun readsStatsAndInventory() {
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        AdminTestDb.scalarLong("INSERT INTO main.character_progress (character_id, x, z, level, run_energy) VALUES (?, 2606, 3102, 1, 5000) RETURNING character_id", char)
        AdminTestDb.scalarLong("INSERT INTO main.stats (character_id, stat_id, vis_level, base_level, fine_xp) VALUES (?, 0, 50, 52, 1234560) RETURNING stat_id", char)
        AdminTestDb.scalarLong("INSERT INTO main.stats (character_id, stat_id, vis_level, base_level, fine_xp) VALUES (?, 3, 10, 10, 11540) RETURNING stat_id", char)
        AdminTestDb.scalarLong("INSERT INTO main.inventories (character_id, inv) VALUES (?, 'inv.inv') RETURNING character_id", char)
        AdminTestDb.scalarLong("INSERT INTO main.inventory_objs (character_id, inv, slot, obj, count, vars) VALUES (?, 'inv.inv', 3, 'obj.abyssal_whip', 1, 0) RETURNING slot", char)

        val view = assertIs<AdminResult.Ok<SaveView>>(service.view(mod, account, char)).value
        assertEquals(2606, view.x)
        assertEquals(3102, view.z)
        assertEquals(1, view.plane)
        assertEquals(5000, view.runEnergy)
        assertEquals(listOf(StatRow(0, 50, 52, 123456), StatRow(3, 10, 10, 1154)), view.stats)
        assertEquals(listOf(SlotRow(3, "obj.abyssal_whip", 1)), view.inventories["inv.inv"])
    }

    @Test
    fun characterWithoutSaveIsEmpty() {
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        val view = assertIs<AdminResult.Ok<SaveView>>(service.view(mod, account, char)).value
        assertEquals(false, view.hasSave)
        assertEquals(emptyList(), view.stats)
    }

    @Test
    fun wrongAccountIs404() {
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val other = AdminTestDb.insertAccount("Other", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        assertEquals(404, assertIs<AdminResult.Fail>(service.view(mod, other, char)).status)
    }

    @Test
    fun playerCannotView() {
        val account = AdminTestDb.insertAccount("Player", "x", "")
        val char = AdminTestDb.insertCharacter(account, "Player")
        assertEquals(403, assertIs<AdminResult.Fail>(service.view(mod.copy(rank = AdminRank.PLAYER), account, char)).status)
    }
}
