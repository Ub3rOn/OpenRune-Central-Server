package dev.or2.central.admin

import java.sql.Connection
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class SlotValue(val obj: String, val count: Int)

/** `slot == null` adds the item (first free slot, or onto its stack); `value == null` clears the slot. */
@Serializable
data class SlotEdit(val inv: String, val slot: Int? = null, val expected: SlotValue? = null, val value: SlotValue? = null)

@Serializable
data class XpEdit(val statId: Int, val expectedXp: Int, val xp: Int)

/**
 * Changes an offline character's save in one realm. Every edit runs in one transaction that locks the
 * progress row, refuses while the character has a session or presence, checks that the panel saw the
 * current value, and bumps `save_version` so an older in-memory save on a game server is refused.
 */
class SaveEditService(
    private val dataSource: DataSource,
    private val catalog: () -> SaveCatalog?,
    private val audit: AdminAuditRepository,
) {
    private data class StoredSlot(val obj: String, val count: Int, val vars: Int)

    fun editSlot(actor: AdminPrincipal, accountId: Long, characterId: Long, edit: SlotEdit, realmId: Int? = null): AdminResult<Unit> {
        AdminPolicy.check(actor.rank, AdminAction.EditSave).failOn()?.let { return it }
        val catalog = catalog() ?: return NO_CATALOG
        val schema =
            when (val selected = dataSource.selectSave(realmId)) {
                is AdminResult.Ok -> selected.value.schema
                is AdminResult.Fail -> return selected
            }
        return dataSource.inAdminTransaction { conn ->
            lockOffline(conn, schema, accountId, characterId)
            val inv = catalog.inv(edit.inv) ?: fail(400, "Unknown inventory")
            val slot = edit.slot
            if (slot == null) {
                add(conn, schema, catalog, inv, actor, accountId, characterId, edit.value ?: fail(400, "Nothing to add"))
            } else {
                set(conn, schema, catalog, inv, actor, accountId, characterId, slot, edit)
            }
            conn.update("save_version_bump", characterId, schema = schema)
            Unit
        }
    }

    fun setXp(actor: AdminPrincipal, accountId: Long, characterId: Long, edit: XpEdit, realmId: Int? = null): AdminResult<Unit> {
        AdminPolicy.check(actor.rank, AdminAction.EditSave).failOn()?.let { return it }
        val catalog = catalog() ?: return NO_CATALOG
        val schema =
            when (val selected = dataSource.selectSave(realmId)) {
                is AdminResult.Ok -> selected.value.schema
                is AdminResult.Fail -> return selected
            }
        return dataSource.inAdminTransaction { conn ->
            lockOffline(conn, schema, accountId, characterId)
            catalog.stat(edit.statId) ?: fail(400, "Unknown skill")
            if (edit.xp !in 0..XpTable.MAX_XP) fail(400, "XP must be between 0 and ${XpTable.MAX_XP}")
            val before = conn.queryOne("save_stat_get", characterId, edit.statId, schema = schema) { rs -> rs.getInt("fine_xp") / FINE_XP_PER_XP to rs.getInt("base_level") }
            if ((before?.first ?: 0) != edit.expectedXp) fail(409, SAVE_CHANGED)
            val level = XpTable.levelForXp(edit.xp)
            conn.update("save_stat_upsert", characterId, edit.statId, level, level, edit.xp * FINE_XP_PER_XP, schema = schema)
            conn.update("save_version_bump", characterId, schema = schema)
            audit(conn, actor, "save.xp", accountId) {
                put("schema", JsonPrimitive(schema.name))
                put("characterId", JsonPrimitive(characterId))
                put("statId", JsonPrimitive(edit.statId))
                put("beforeXp", JsonPrimitive(before?.first ?: 0))
                put("afterXp", JsonPrimitive(edit.xp))
                put("beforeLevel", JsonPrimitive(before?.second ?: XpTable.levelForXp(0)))
                put("afterLevel", JsonPrimitive(level))
            }
            Unit
        }
    }

    private fun lockOffline(conn: Connection, schema: SaveSchema, accountId: Long, characterId: Long) {
        conn.queryOne("character_belongs_to_account", characterId, accountId) { true } ?: fail(404, "Character not found")
        val (online, recentlyOnline) =
            conn.queryOne("save_lock_progress", characterId, schema = schema) { rs ->
                (rs.longOrNull("online_central_world_id") != null) to rs.getBoolean("recently_online")
            } ?: fail(404, "Character has no save")
        if (online || conn.queryOne("save_session_exists", accountId, characterId) { true } != null) {
            fail(409, "Player is online")
        }
        if (recentlyOnline) fail(409, "Player may still be online, try again in a few minutes")
    }

    private fun set(
        conn: Connection,
        schema: SaveSchema,
        catalog: SaveCatalog,
        inv: CatalogInv,
        actor: AdminPrincipal,
        accountId: Long,
        characterId: Long,
        slot: Int,
        edit: SlotEdit,
    ) {
        if (slot !in 0 until inv.size) fail(400, "Slot out of range")
        val current = conn.queryOne("save_slot_get", characterId, inv.name, slot, schema = schema) { rs -> StoredSlot(rs.getString("obj"), rs.getInt("count"), rs.getInt("vars")) }
        if (current?.let { SlotValue(it.obj, it.count) } != edit.expected) fail(409, SAVE_CHANGED)
        val value = edit.value
        if (value == null) {
            conn.update("save_slot_delete", characterId, inv.name, slot, schema = schema)
        } else {
            val obj = validate(catalog, inv, value)
            if (stacks(obj, inv)) {
                val elsewhere = conn.queryList("save_inv_find_obj", characterId, inv.name, value.obj, schema = schema) { rs -> rs.getInt("slot") }.any { it != slot }
                if (elsewhere) fail(400, "This item is already in another slot")
            }
            val vars = if (current != null && current.obj == value.obj) current.vars else 0
            conn.update("save_inv_ensure", characterId, inv.name, schema = schema)
            conn.update("save_slot_upsert", characterId, inv.name, slot, value.obj, value.count, vars, schema = schema)
        }
        auditSlot(conn, schema, actor, accountId, characterId, inv.name, slot, current?.let { SlotValue(it.obj, it.count) }, value)
    }

    private fun add(
        conn: Connection,
        schema: SaveSchema,
        catalog: SaveCatalog,
        inv: CatalogInv,
        actor: AdminPrincipal,
        accountId: Long,
        characterId: Long,
        value: SlotValue,
    ) {
        val obj = validate(catalog, inv, value)
        conn.update("save_inv_ensure", characterId, inv.name, schema = schema)
        if (stacks(obj, inv)) {
            val existing = conn.queryOne("save_inv_find_obj", characterId, inv.name, value.obj, schema = schema) { rs -> rs.getInt("slot") to rs.getInt("count") }
            if (existing != null) {
                val (slot, count) = existing
                val total = count.toLong() + value.count
                if (total > Int.MAX_VALUE) fail(400, "Stack would overflow")
                val vars = conn.queryOne("save_slot_get", characterId, inv.name, slot, schema = schema) { rs -> rs.getInt("vars") } ?: 0
                conn.update("save_slot_upsert", characterId, inv.name, slot, value.obj, total.toInt(), vars, schema = schema)
                auditSlot(conn, schema, actor, accountId, characterId, inv.name, slot, SlotValue(value.obj, count), SlotValue(value.obj, total.toInt()))
                return
            }
        }
        val used = conn.queryList("save_inv_slots", characterId, inv.name, schema = schema) { rs -> rs.getInt("slot") }.toSet()
        val slot = (0 until inv.size).firstOrNull { it !in used } ?: fail(400, "Inventory is full")
        conn.update("save_slot_upsert", characterId, inv.name, slot, value.obj, value.count, 0, schema = schema)
        auditSlot(conn, schema, actor, accountId, characterId, inv.name, slot, null, value)
    }

    private fun validate(catalog: SaveCatalog, inv: CatalogInv, value: SlotValue): CatalogObj {
        val obj = catalog.obj(value.obj) ?: fail(400, "Unknown item")
        if (value.count < 1) fail(400, "Amount must be at least 1")
        if (!stacks(obj, inv) && value.count != 1) fail(400, "This item does not stack here; amount must be 1")
        return obj
    }

    private fun stacks(obj: CatalogObj, inv: CatalogInv): Boolean = obj.stackable || inv.stackAll

    private fun auditSlot(
        conn: Connection,
        schema: SaveSchema,
        actor: AdminPrincipal,
        accountId: Long,
        characterId: Long,
        inv: String,
        slot: Int,
        before: SlotValue?,
        after: SlotValue?,
    ) {
        audit(conn, actor, "save.slot", accountId) {
            put("schema", JsonPrimitive(schema.name))
            put("characterId", JsonPrimitive(characterId))
            put("inv", JsonPrimitive(inv))
            put("slot", JsonPrimitive(slot))
            put("before", before.json())
            put("after", after.json())
        }
    }

    private fun SlotValue?.json(): JsonElement =
        this?.let { buildJsonObject { put("obj", JsonPrimitive(it.obj)); put("count", JsonPrimitive(it.count)) } } ?: JsonNull

    private fun audit(conn: Connection, actor: AdminPrincipal, action: String, target: Long, details: JsonObjectBuilder.() -> Unit) {
        audit.insert(conn, actor.accountId, actor.username, action, target, buildJsonObject(details))
    }

    private companion object {
        const val FINE_XP_PER_XP = 10
        const val SAVE_CHANGED = "Save changed, reload"
        val NO_CATALOG = AdminResult.Fail(503, "Item catalog not loaded")
    }
}
