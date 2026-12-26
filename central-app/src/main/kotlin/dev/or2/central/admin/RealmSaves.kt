package dev.or2.central.admin

import java.sql.Connection
import javax.sql.DataSource
import dev.or2.central.db.FlywayMigrator
import kotlinx.serialization.Serializable

@Serializable
data class SaveRealm(val realmId: Int, val name: String)

/** The save schema a panel request works on; [realmId] is null only on a database without realms. */
class SelectedSave(val realmId: Int?, val schema: SaveSchema, val available: List<SaveRealm>)

/**
 * Resolves the realm of a save request. Without [realmId] this is the lowest realm that has no save
 * prefix. Fails with 404 for an unknown realm or one whose save schema does not exist yet.
 */
fun DataSource.selectSave(realmId: Int?): AdminResult<SelectedSave> {
    val existing = FlywayMigrator.worldTypeSchemas(this).toSet()
    val realms =
        connection.use { conn ->
            conn.queryList("save_realms") { Triple(it.getInt("realm_id"), it.getString("name"), it.getString("save_prefix")) }
        }
    val realm =
        if (realmId == null) {
            realms.firstOrNull { it.third == null }
        } else {
            realms.firstOrNull { it.first == realmId } ?: return AdminResult.Fail(404, "Realm not found")
        }
    val schema = SaveSchema.of(realm?.third)
    if (schema.name !in existing) {
        return AdminResult.Fail(404, "This realm has no saves yet; the game server creates them when it first starts with this realm")
    }
    val available = realms.filter { SaveSchema.of(it.third).name in existing }.map { SaveRealm(it.first, it.second) }
    return AdminResult.Ok(SelectedSave(realm?.first, schema, available))
}

/** Runs a statement on every save schema, for changes that are not tied to one realm. */
fun Connection.updateSaves(schemas: List<String>, statement: String, vararg params: Any?) {
    for (schema in schemas) {
        update(statement, *params, schema = SaveSchema.of(null, schema))
    }
}
