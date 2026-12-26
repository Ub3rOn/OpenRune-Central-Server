package dev.or2.central.admin

import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.sql.Types
import javax.sql.DataSource

fun <T> DataSource.inTransaction(block: (Connection) -> T): T =
    connection.use { conn ->
        conn.autoCommit = false
        try {
            block(conn).also { conn.commit() }
        } catch (t: Throwable) {
            conn.rollback()
            throw t
        }
    }

/** Thrown inside a transaction to roll it back and answer with an error. */
class AdminFailure(val status: Int, override val message: String) : RuntimeException(message)

fun <T> DataSource.inAdminTransaction(block: (Connection) -> T): AdminResult<T> =
    try {
        AdminResult.Ok(inTransaction(block))
    } catch (f: AdminFailure) {
        AdminResult.Fail(f.status, f.message)
    }

fun fail(status: Int, message: String): Nothing = throw AdminFailure(status, message)

/** [schema] fills the `{schema}` placeholder of the player-save statements. */
fun Connection.statement(name: String, vararg params: Any?, schema: SaveSchema? = null): PreparedStatement {
    val text = OpenRuneSql.text("central/admin/$name.sql")
    val ps = prepareStatement(if (schema == null) text else text.replace("{schema}", "\"${schema.name}\""))
    params.forEachIndexed { i, value -> ps.bind(i + 1, value) }
    return ps
}

private fun PreparedStatement.bind(index: Int, value: Any?) {
    when (value) {
        null -> setNull(index, Types.NULL)
        is Long -> setLong(index, value)
        is Int -> setInt(index, value)
        is String -> setString(index, value)
        is Boolean -> setBoolean(index, value)
        is Timestamp -> setTimestamp(index, value)
        else -> setObject(index, value)
    }
}

fun <T> Connection.queryList(name: String, vararg params: Any?, schema: SaveSchema? = null, map: (ResultSet) -> T): List<T> =
    statement(name, *params, schema = schema).use { ps ->
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(map(rs)) }
        }
    }

fun <T> Connection.queryOne(name: String, vararg params: Any?, schema: SaveSchema? = null, map: (ResultSet) -> T): T? =
    queryList(name, *params, schema = schema, map = map).firstOrNull()

fun Connection.update(name: String, vararg params: Any?, schema: SaveSchema? = null): Int =
    statement(name, *params, schema = schema).use { it.executeUpdate() }

fun ResultSet.longOrNull(column: String): Long? = getLong(column).takeUnless { wasNull() }

fun ResultSet.isoOrNull(column: String): String? = getTimestamp(column)?.toInstant()?.toString()
