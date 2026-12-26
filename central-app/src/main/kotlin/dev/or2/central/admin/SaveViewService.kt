package dev.or2.central.admin

import javax.sql.DataSource
import kotlinx.serialization.Serializable

@Serializable
data class StatRow(val statId: Int, val level: Int, val baseLevel: Int, val xp: Int)

@Serializable
data class SlotRow(val slot: Int, val obj: String, val count: Int)

@Serializable
data class SaveView(
    val hasSave: Boolean,
    val x: Int,
    val z: Int,
    val plane: Int,
    val runEnergy: Int,
    val stats: List<StatRow>,
    val inventories: Map<String, List<SlotRow>>,
    val realmId: Int?,
    val realms: List<SaveRealm>,
)

class SaveViewService(private val dataSource: DataSource) {
    fun view(actor: AdminPrincipal, accountId: Long, characterId: Long, realmId: Int? = null): AdminResult<SaveView> {
        AdminPolicy.check(actor.rank, AdminAction.ViewAccounts).failOn()?.let { return it }
        val save =
            when (val selected = dataSource.selectSave(realmId)) {
                is AdminResult.Ok -> selected.value
                is AdminResult.Fail -> return selected
            }
        val schema = save.schema
        return dataSource.connection.use { conn ->
            if (conn.queryOne("character_belongs_to_account", characterId, accountId) { true } == null) {
                return@use AdminResult.Fail(404, "Character not found")
            }
            val progress = conn.queryOne("save_progress", characterId, schema = schema) { rs -> listOf(rs.getInt("x"), rs.getInt("z"), rs.getInt("level"), rs.getInt("run_energy")) }
            val stats =
                conn.queryList("save_stats", characterId, schema = schema) { rs ->
                    StatRow(rs.getInt("stat_id"), rs.getInt("vis_level"), rs.getInt("base_level"), rs.getInt("fine_xp") / FINE_XP_PER_XP)
                }
            val slots =
                conn.queryList("save_inventories", characterId, schema = schema) { rs ->
                    rs.getString("inv") to SlotRow(rs.getInt("slot"), rs.getString("obj"), rs.getInt("count"))
                }
            AdminResult.Ok(
                SaveView(
                    hasSave = progress != null,
                    x = progress?.get(0) ?: 0,
                    z = progress?.get(1) ?: 0,
                    plane = progress?.get(2) ?: 0,
                    runEnergy = progress?.get(3) ?: 0,
                    stats = stats,
                    inventories = slots.groupBy({ it.first }, { it.second }),
                    realmId = save.realmId,
                    realms = save.available,
                ),
            )
        }
    }

    private companion object {
        const val FINE_XP_PER_XP = 10
    }
}
