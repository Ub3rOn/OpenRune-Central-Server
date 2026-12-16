package dev.or2.central.admin

import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.Types
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class AdminAuditRepository(private val dataSource: DataSource) {
    fun insert(
        conn: Connection,
        actorId: Long?,
        actorName: String,
        action: String,
        targetId: Long?,
        details: JsonObject,
    ) {
        conn.prepareStatement(OpenRuneSql.text("central/admin/audit_insert.sql")).use { ps ->
            if (actorId == null) ps.setNull(1, Types.INTEGER) else ps.setLong(1, actorId)
            ps.setString(2, actorName)
            ps.setString(3, action)
            if (targetId == null) ps.setNull(4, Types.INTEGER) else ps.setLong(4, targetId)
            ps.setString(5, details.toString())
            ps.executeUpdate()
        }
    }

    fun page(page: Int, pageSize: Int): Page<AuditEntry> =
        dataSource.connection.use { conn ->
            val total =
                conn.prepareStatement(OpenRuneSql.text("central/admin/audit_count.sql")).use { ps ->
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
                }
            val items =
                conn.prepareStatement(OpenRuneSql.text("central/admin/audit_page.sql")).use { ps ->
                    ps.setInt(1, pageSize)
                    ps.setInt(2, (page - 1) * pageSize)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) {
                                add(
                                    AuditEntry(
                                        id = rs.getLong("id"),
                                        at = rs.getTimestamp("at").toInstant().toString(),
                                        actorAccountId = rs.getLong("actor_account_id").takeUnless { rs.wasNull() },
                                        actorName = rs.getString("actor_name"),
                                        action = rs.getString("action"),
                                        targetAccountId = rs.getLong("target_account_id").takeUnless { rs.wasNull() },
                                        details = Json.parseToJsonElement(rs.getString("details")).jsonObject,
                                    ),
                                )
                            }
                        }
                    }
                }
            Page(items, total, page, pageSize)
        }
}
