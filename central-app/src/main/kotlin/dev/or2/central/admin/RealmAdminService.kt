package dev.or2.central.admin

import dev.or2.central.db.FlywayMigrator
import java.sql.Connection
import java.sql.ResultSet
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class RealmInput(
    val realmId: Int,
    val name: String,
    val description: String? = null,
    val loginMessage: String? = null,
    val loginBroadcast: String? = null,
    val spawnCoord: String,
    val respawnCoord: String,
    val devMode: Boolean = false,
    val requireRegistration: Boolean = false,
    val autoAssignDisplayNames: Boolean = false,
    val playerXpRateInHundreds: Int = 100,
    val globalXpRateInHundreds: Int = 100,
)

@Serializable
data class RealmRow(
    val realmId: Int,
    val name: String,
    val description: String?,
    val loginMessage: String?,
    val loginBroadcast: String?,
    val spawnCoord: String,
    val respawnCoord: String,
    val devMode: Boolean,
    val requireRegistration: Boolean,
    val autoAssignDisplayNames: Boolean,
    val playerXpRateInHundreds: Int,
    val globalXpRateInHundreds: Int,
    val savePrefix: String? = null,
)

class RealmAdminService(private val dataSource: DataSource, private val audit: AdminAuditRepository) {
    fun list(actor: AdminPrincipal): AdminResult<List<RealmRow>> {
        AdminPolicy.check(actor.rank, AdminAction.ViewWorlds).failOn()?.let { return it }
        return dataSource.connection.use { conn -> AdminResult.Ok(conn.queryList("realms_list", map = ::row)) }
    }

    fun create(actor: AdminPrincipal, input: RealmInput): AdminResult<OkResult> =
        edit(actor) { conn ->
            validate(conn, input)
            if (exists(conn, input.realmId)) fail(409, "Realm ${input.realmId} already exists")
            conn.update("realm_insert", input.realmId, *fieldParams(input).toTypedArray())
            conn.update("realm_save_prefix_set", freeSavePrefix(conn, input.realmId), input.realmId)
            log(conn, actor, "realm.create", input.realmId, null)
            OkResult()
        }

    fun update(actor: AdminPrincipal, realmId: Int, input: RealmInput): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (!exists(conn, realmId)) fail(404, "Realm not found")
            validate(conn, input, ignoreRealm = realmId)
            if (input.realmId != realmId) {
                if (exists(conn, input.realmId)) fail(409, "Realm ${input.realmId} already exists")
                val savePrefix = conn.queryOne("realm_save_prefix_get", realmId) { it.getString("save_prefix") }
                conn.update("realm_rename_copy", input.realmId, realmId)
                conn.update("realm_rename_worlds", input.realmId, realmId)
                conn.update("realm_delete", realmId)
                conn.update("realm_save_prefix_set", savePrefix, input.realmId)
            }
            conn.update("realm_update", *(fieldParams(input) + input.realmId).toTypedArray())
            log(conn, actor, "realm.update", input.realmId, realmId.takeIf { it != input.realmId })
            OkResult()
        }

    fun delete(actor: AdminPrincipal, realmId: Int): AdminResult<OkResult> =
        edit(actor) { conn ->
            if (!exists(conn, realmId)) fail(404, "Realm not found")
            val worlds = conn.queryOne("realm_world_count", realmId) { it.getLong(1) } ?: 0L
            if (worlds > 0) fail(409, "$worlds world(s) still use this realm")
            val savePrefix = conn.queryOne("realm_save_prefix_get", realmId) { it.getString("save_prefix") }
            conn.update("realm_delete", realmId)
            if (savePrefix != null) dropSaves(conn, savePrefix)
            log(conn, actor, "realm.delete", realmId, null)
            OkResult()
        }

    private fun dropSaves(conn: Connection, savePrefix: String) {
        val schemas = FlywayMigrator.worldTypeSchemas(conn).filter { SaveSchema.ownedBy(savePrefix, it) }
        if (schemas.isEmpty()) return
        conn.createStatement().use { stmt ->
            for (schema in schemas) stmt.execute("DROP SCHEMA \"${SaveSchema.of(null, schema).name}\" CASCADE")
        }
        FlywayMigrator.rebuildCrossWorldTypeViews(conn)
    }

    private fun <T> edit(actor: AdminPrincipal, block: (Connection) -> T): AdminResult<T> {
        AdminPolicy.check(actor.rank, AdminAction.EditWorlds).failOn()?.let { return it }
        return dataSource.inAdminTransaction(block)
    }

    /**
     * `realm<id>`, unless a renamed realm still uses it or a deleted realm left its saves behind: a
     * new realm has to start empty, so it then gets a numbered variant.
     */
    private fun freeSavePrefix(conn: Connection, realmId: Int): String {
        val base = "realm$realmId"
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) base else "${base}_$it" }
            .first { conn.queryOne("realm_save_prefix_taken", it, it) { true } == null }
    }

    private fun exists(conn: Connection, realmId: Int) = conn.queryOne("realm_exists", realmId) { true } != null

    private fun validate(conn: Connection, input: RealmInput, ignoreRealm: Int = input.realmId) {
        if (input.realmId < 1) fail(400, "Realm id must be positive")
        if (input.name.isBlank()) fail(400, "Name is required")
        if (input.spawnCoord.isBlank() || input.respawnCoord.isBlank()) fail(400, "Spawn and respawn are required")
        if (input.playerXpRateInHundreds < 1 || input.globalXpRateInHundreds < 1) fail(400, "XP rate must be at least 1")
        if (conn.queryOne("realm_name_taken", input.name.trim(), ignoreRealm) { true } != null) fail(409, "This realm name already exists")
    }

    private fun fieldParams(input: RealmInput): List<Any?> =
        listOf(
            input.name.trim(),
            input.description?.trim()?.ifEmpty { null },
            input.loginMessage?.trim()?.ifEmpty { null },
            input.loginBroadcast?.trim()?.ifEmpty { null },
            input.spawnCoord.trim(),
            input.respawnCoord.trim(),
            if (input.devMode) 1 else 0,
            if (input.requireRegistration) 1 else 0,
            if (input.autoAssignDisplayNames) 1 else 0,
            input.playerXpRateInHundreds,
            input.globalXpRateInHundreds,
        )

    private fun log(conn: Connection, actor: AdminPrincipal, action: String, realmId: Int, renamedFrom: Int?) {
        audit.insert(
            conn,
            actor.accountId,
            actor.username,
            action,
            null,
            buildJsonObject {
                put("realmId", JsonPrimitive(realmId))
                if (renamedFrom != null) put("renamedFrom", JsonPrimitive(renamedFrom))
            },
        )
    }

    private fun row(rs: ResultSet) =
        RealmRow(
            realmId = rs.getInt("realm_id"),
            name = rs.getString("name"),
            description = rs.getString("description"),
            loginMessage = rs.getString("login_message"),
            loginBroadcast = rs.getString("login_broadcast"),
            spawnCoord = rs.getString("spawn_coord"),
            respawnCoord = rs.getString("respawn_coord"),
            devMode = rs.getInt("dev_mode") != 0,
            requireRegistration = rs.getInt("require_registration") != 0,
            autoAssignDisplayNames = rs.getInt("auto_assign_display_names") != 0,
            playerXpRateInHundreds = rs.getInt("player_xp_rate_in_hundreds"),
            globalXpRateInHundreds = rs.getInt("global_xp_rate_in_hundreds"),
            savePrefix = rs.getString("save_prefix"),
        )
}
