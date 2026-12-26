package dev.or2.central.admin

import dev.or2.central.db.FlywayMigrator
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.util.Base64
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class WorldInput(
    val worldId: Int,
    val flags: String = "",
    val host: String,
    val activity: String,
    val location: Int = 0,
    val sortOrder: Int = 0,
    val enabled: Boolean = true,
    val maxPlayers: Int? = null,
    val realmId: Int,
    val loginGateMinLevelEnabled: Boolean = false,
    val loginMinTotalLevel: Int = 0,
    val loginGateRightsEnabled: Boolean = false,
    val loginMinRightsToken: String? = null,
    val loginGateWhitelistEnabled: Boolean = false,
    val whitelist: List<String> = emptyList(),
)

@Serializable
data class WorldRow(
    val worldId: Int,
    val flags: String,
    val host: String,
    val activity: String,
    val location: Int,
    val sortOrder: Int,
    val enabled: Boolean,
    val maxPlayers: Int?,
    val realmId: Int,
    val realmName: String,
    val loginRestrictionsEnabled: Boolean,
    val loginGateMinLevelEnabled: Boolean,
    val loginMinTotalLevel: Int,
    val loginGateRightsEnabled: Boolean,
    val loginMinRightsToken: String?,
    val loginGateWhitelistEnabled: Boolean,
    val hasKey: Boolean,
    val onlineCount: Int,
)

@Serializable
data class WorldKey(val worldKey: String)

@Serializable
data class WorldKeyView(val hasKey: Boolean, val worldKey: String?)

@Serializable
data class RebootRequest(val worldIds: List<Int>? = null, val delaySeconds: Long, val message: String = "")

@Serializable
data class RebootRow(val id: Long, val worldId: Int?, val rebootAt: String, val message: String, val createdBy: String)

@Serializable
data class BroadcastRequest(val worldIds: List<Int>? = null, val message: String, val url: String = "", val icon: String = "")

class WorldAdminService(private val dataSource: DataSource, private val audit: AdminAuditRepository) {
    private val random = SecureRandom()

    fun list(actor: AdminPrincipal): AdminResult<List<WorldRow>> {
        AdminPolicy.check(actor.rank, AdminAction.ViewWorlds).failOn()?.let { return it }
        return dataSource.connection.use { conn ->
            AdminResult.Ok(
                conn.queryList("worlds_list") { rs ->
                    WorldRow(
                        worldId = rs.getInt("world_id"),
                        flags = rs.getString("flags"),
                        host = rs.getString("host"),
                        activity = rs.getString("activity"),
                        location = rs.getInt("location"),
                        sortOrder = rs.getInt("sort_order"),
                        enabled = rs.getInt("enabled") != 0,
                        maxPlayers = rs.longOrNull("max_players")?.toInt(),
                        realmId = rs.getInt("realm_id"),
                        realmName = rs.getString("realm_name"),
                        loginRestrictionsEnabled = rs.getInt("login_restrictions_enabled") != 0,
                        loginGateMinLevelEnabled = rs.getInt("login_gate_min_level_enabled") != 0,
                        loginMinTotalLevel = rs.getInt("login_min_total_level"),
                        loginGateRightsEnabled = rs.getInt("login_gate_rights_enabled") != 0,
                        loginMinRightsToken = rs.getString("login_min_rights_token"),
                        loginGateWhitelistEnabled = rs.getInt("login_gate_whitelist_enabled") != 0,
                        hasKey = rs.getBoolean("has_key"),
                        onlineCount = rs.getInt("online_count"),
                    )
                },
            )
        }
    }

    fun whitelist(actor: AdminPrincipal, worldId: Int): AdminResult<List<String>> {
        AdminPolicy.check(actor.rank, AdminAction.ViewWorlds).failOn()?.let { return it }
        return dataSource.connection.use { conn -> AdminResult.Ok(conn.queryList("world_whitelist_list", worldId) { it.getString(1) }) }
    }

    fun create(actor: AdminPrincipal, input: WorldInput): AdminResult<OkResult> =
        edit(actor) { conn ->
            validate(conn, input)
            if (exists(conn, input.worldId)) fail(409, "World ${input.worldId} already exists")
            conn.update("world_insert", input.worldId, *fieldParams(input).toTypedArray())
            writeWhitelist(conn, input.worldId, input.whitelist)
            log(conn, actor, "world.create") { put("worldId", JsonPrimitive(input.worldId)) }
            OkResult()
        }

    fun update(actor: AdminPrincipal, worldId: Int, input: WorldInput): AdminResult<OkResult> =
        edit(actor) { conn ->
            validate(conn, input)
            if (!exists(conn, worldId)) fail(404, "World not found")
            if (input.worldId != worldId) rename(conn, worldId, input.worldId)
            conn.update("world_update", *(fieldParams(input) + input.worldId).toTypedArray())
            writeWhitelist(conn, input.worldId, input.whitelist)
            log(conn, actor, "world.update") {
                put("worldId", JsonPrimitive(input.worldId))
                if (input.worldId != worldId) put("renamedFrom", JsonPrimitive(worldId))
            }
            OkResult()
        }

    fun delete(actor: AdminPrincipal, worldId: Int): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (!exists(conn, worldId)) fail(404, "World not found")
            conn.update("world_delete_sessions", worldId)
            conn.updateSaves(saveSchemas(), "world_clear_progress_links", worldId, worldId, worldId, worldId)
            conn.update("world_delete", worldId)
            log(conn, actor, "world.delete") { put("worldId", JsonPrimitive(worldId)) }
            OkResult()
        }

    fun generateKey(actor: AdminPrincipal, worldId: Int): AdminResult<WorldKey> =
        edit(actor) { conn ->
            if (!exists(conn, worldId)) fail(404, "World not found")
            val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(WORLD_KEY_BYTES).also(random::nextBytes))
            conn.update("world_set_key", sha256Hex(key), key, worldId)
            log(conn, actor, "world.key") { put("worldId", JsonPrimitive(worldId)) }
            WorldKey(key)
        }

    fun viewKey(actor: AdminPrincipal, worldId: Int): AdminResult<WorldKeyView> {
        AdminPolicy.check(actor.rank, AdminAction.ViewWorldKey).failOn()?.let { return it }
        return dataSource.inAdminTransaction { conn ->
            val (hash, plain) = conn.queryOne("world_key_view", worldId) { it.getString("key_hash") to it.getString("world_key_plain") }
                ?: fail(404, "World not found")
            log(conn, actor, "world.key_view") { put("worldId", JsonPrimitive(worldId)) }
            WorldKeyView(hasKey = !hash.isNullOrEmpty(), worldKey = plain?.takeIf { hash != null && sha256Hex(it) == hash })
        }
    }

    fun clearKey(actor: AdminPrincipal, worldId: Int): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (!exists(conn, worldId)) fail(404, "World not found")
            conn.update("world_clear_key", worldId)
            log(conn, actor, "world.key_clear") { put("worldId", JsonPrimitive(worldId)) }
            OkResult()
        }

    fun activeReboots(actor: AdminPrincipal): AdminResult<List<RebootRow>> {
        AdminPolicy.check(actor.rank, AdminAction.ViewWorlds).failOn()?.let { return it }
        return dataSource.connection.use { conn ->
            AdminResult.Ok(
                conn.queryList("reboots_active") { rs ->
                    RebootRow(rs.getLong("id"), rs.longOrNull("world_id")?.toInt(), rs.getTimestamp("reboot_at").toInstant().toString(), rs.getString("message"), rs.getString("created_by"))
                },
            )
        }
    }

    fun scheduleReboot(actor: AdminPrincipal, request: RebootRequest): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (request.delaySeconds !in 1..MAX_REBOOT_DELAY_SECONDS) fail(400, "Choose a delay between 1 second and 7 days")
            val message = request.message.trim().ifEmpty { "Scheduled reboot." }
            if (message.length > MAX_TEXT) fail(400, "Text is too long")
            val at = Timestamp(System.currentTimeMillis() + request.delaySeconds * 1000)
            for (worldId in targets(conn, request.worldIds)) {
                conn.queryOne("reboot_insert", worldId, at, message, actor.username) { it.getLong(1) }
            }
            log(conn, actor, "world.reboot") {
                put("worlds", worldsJson(request.worldIds))
                put("delaySeconds", JsonPrimitive(request.delaySeconds))
            }
            OkResult()
        }

    fun cancelReboot(actor: AdminPrincipal, rebootId: Long): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (conn.update("reboot_cancel", rebootId) == 0) fail(404, "No active reboot with this id")
            log(conn, actor, "world.reboot_cancel") { put("rebootId", JsonPrimitive(rebootId)) }
            OkResult()
        }

    fun broadcast(actor: AdminPrincipal, request: BroadcastRequest): AdminResult<OkResult> =
        edit(actor) { conn ->
            val message = request.message.trim()
            if (message.isEmpty()) fail(400, "Message is required")
            if (message.length > MAX_TEXT || request.url.length > MAX_TEXT || request.icon.length > MAX_TEXT) fail(400, "Text is too long")
            for (worldId in targets(conn, request.worldIds)) {
                conn.queryOne("broadcast_insert", worldId, message, request.url.trim(), request.icon.trim(), actor.username) { it.getLong(1) }
            }
            log(conn, actor, "world.broadcast") {
                put("worlds", worldsJson(request.worldIds))
                put("message", JsonPrimitive(message))
            }
            OkResult()
        }

    private fun <T> edit(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.EditWorlds).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    private fun targets(conn: Connection, worldIds: List<Int>?): List<Int?> {
        if (worldIds == null) return listOf(null)
        if (worldIds.isEmpty()) fail(400, "Choose at least one world, or all worlds")
        for (id in worldIds.distinct()) if (!exists(conn, id)) fail(404, "World $id not found")
        return worldIds.distinct()
    }

    private fun worldsJson(worldIds: List<Int>?) = worldIds?.let { ids -> JsonArray(ids.map { JsonPrimitive(it) }) } ?: JsonPrimitive("all")

    private fun saveSchemas() = FlywayMigrator.worldTypeSchemas(dataSource)

    private fun exists(conn: Connection, worldId: Int) = conn.queryOne("world_exists", worldId) { true } != null

    private fun rename(conn: Connection, from: Int, to: Int) {
        if (exists(conn, to)) fail(409, "World $to already exists")
        conn.update("world_rename_copy", to, from)
        for (step in RENAME_STEPS) conn.update(step, to, from)
        val schemas = saveSchemas()
        conn.updateSaves(schemas, "world_rename_progress_world", to, from)
        conn.updateSaves(schemas, "world_rename_progress_online", to, from)
        conn.update("world_delete", from)
    }

    private fun validate(conn: Connection, input: WorldInput) {
        if (input.worldId !in 1..MAX_WORLD_ID) fail(400, "World id must be between 1 and $MAX_WORLD_ID")
        if (input.host.isBlank() || input.activity.isBlank()) fail(400, "Host and activity are required")
        if ((input.maxPlayers ?: 0) < 0 || input.loginMinTotalLevel < 0) fail(400, "Numbers cannot be negative")
        if (input.loginGateMinLevelEnabled && input.loginMinTotalLevel < 1) fail(400, "Set a minimum total level of at least 1")
        if (input.whitelist.size > MAX_WHITELIST) fail(400, "Whitelist is too long")
        if (conn.queryOne("realm_exists", input.realmId) { true } == null) fail(400, "Realm ${input.realmId} does not exist")
    }

    private fun fieldParams(input: WorldInput): List<Any?> {
        val anyGate = input.loginGateMinLevelEnabled || input.loginGateRightsEnabled || input.loginGateWhitelistEnabled
        return listOf(
            input.flags.trim(),
            input.host.trim(),
            input.activity.trim(),
            input.location,
            input.sortOrder,
            if (input.enabled) 1 else 0,
            input.maxPlayers,
            input.realmId,
            if (anyGate) 1 else 0,
            input.loginMinTotalLevel,
            input.loginMinRightsToken?.trim()?.takeIf { input.loginGateRightsEnabled && it.isNotEmpty() },
            if (input.loginGateMinLevelEnabled) 1 else 0,
            if (input.loginGateRightsEnabled) 1 else 0,
            if (input.loginGateWhitelistEnabled) 1 else 0,
        )
    }

    private fun writeWhitelist(conn: Connection, worldId: Int, names: List<String>) {
        conn.update("world_whitelist_delete", worldId)
        for (name in names.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) {
            conn.update("world_whitelist_insert", worldId, name)
        }
    }

    private fun log(conn: Connection, actor: AdminPrincipal, action: String, details: JsonObjectBuilder.() -> Unit) {
        audit.insert(conn, actor.accountId, actor.username, action, null, buildJsonObject(details))
    }

    private companion object {
        const val WORLD_KEY_BYTES = 24
        const val MAX_WORLD_ID = 65535
        const val MAX_WHITELIST = 1000
        const val MAX_TEXT = 500
        const val MAX_REBOOT_DELAY_SECONDS = 7L * 24 * 60 * 60
        val RENAME_STEPS =
            listOf(
                "world_rename_whitelist",
                "world_rename_sessions",
                "world_rename_online_samples",
                "world_rename_reboot_schedules",
                "world_rename_broadcast_log",
                "world_rename_activity_logs",
            )
    }
}
