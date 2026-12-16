package dev.or2.central.admin

import dev.or2.sql.OpenRuneSql
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.util.Base64
import javax.sql.DataSource

data class AdminPrincipal(
    val accountId: Long,
    val username: String,
    val rank: AdminRank,
    val tokenSha256: String,
)

class AdminSessionService(
    private val dataSource: DataSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()

    fun create(accountId: Long, ip: String?, userAgent: String?, conn: Connection? = null): String {
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        val raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val now = clock()
        withConnection(conn) { c ->
            c.prepareStatement(OpenRuneSql.text("central/admin/session_insert.sql")).use { ps ->
                ps.setString(1, sha256Hex(raw))
                ps.setLong(2, accountId)
                ps.setTimestamp(3, Timestamp(now))
                ps.setTimestamp(4, Timestamp(now))
                ps.setTimestamp(5, Timestamp(now + MAX_LIFETIME_MS))
                ps.setString(6, ip)
                ps.setString(7, userAgent?.take(MAX_USER_AGENT))
                ps.executeUpdate()
            }
        }
        return raw
    }

    fun resolve(rawToken: String): AdminPrincipal? {
        val hash = sha256Hex(rawToken)
        val now = clock()
        return dataSource.connection.use { conn ->
            val row =
                conn.prepareStatement(OpenRuneSql.text("central/admin/session_select.sql")).use { ps ->
                    ps.setString(1, hash)
                    ps.executeQuery().use { rs ->
                        if (!rs.next()) return@use null
                        SessionRow(
                            accountId = rs.getLong("account_id"),
                            lastSeen = rs.getTimestamp("last_seen_at").time,
                            expires = rs.getTimestamp("expires_at").time,
                            username = rs.getString("username"),
                            rights = rs.getString("rights"),
                        )
                    }
                } ?: return@use null
            if (now > row.expires || now - row.lastSeen > IDLE_TIMEOUT_MS) {
                deleteHash(conn, hash)
                return@use null
            }
            val rank = AdminRank.fromRightsColumn(row.rights)
            if (rank == AdminRank.PLAYER || hasBlockingPunishment(conn, row.accountId)) {
                deleteForAccount(row.accountId, conn)
                return@use null
            }
            conn.prepareStatement(OpenRuneSql.text("central/admin/session_touch.sql")).use { ps ->
                ps.setTimestamp(1, Timestamp(now))
                ps.setString(2, hash)
                ps.executeUpdate()
            }
            AdminPrincipal(row.accountId, row.username, rank, hash)
        }
    }

    fun delete(rawToken: String) {
        dataSource.connection.use { deleteHash(it, sha256Hex(rawToken)) }
    }

    fun deleteForAccount(accountId: Long, conn: Connection? = null) {
        withConnection(conn) { c ->
            c.prepareStatement(OpenRuneSql.text("central/admin/session_delete_for_account.sql")).use { ps ->
                ps.setLong(1, accountId)
                ps.executeUpdate()
            }
        }
    }

    fun purgeExpired() {
        val now = clock()
        dataSource.connection.use { conn ->
            conn.prepareStatement(OpenRuneSql.text("central/admin/session_delete_expired.sql")).use { ps ->
                ps.setTimestamp(1, Timestamp(now))
                ps.setTimestamp(2, Timestamp(now - IDLE_TIMEOUT_MS))
                ps.executeUpdate()
            }
        }
    }

    private fun deleteHash(conn: Connection, hash: String) {
        conn.prepareStatement(OpenRuneSql.text("central/admin/session_delete.sql")).use { ps ->
            ps.setString(1, hash)
            ps.executeUpdate()
        }
    }

    private fun <T> withConnection(conn: Connection?, block: (Connection) -> T): T =
        if (conn != null) block(conn) else dataSource.connection.use(block)

    private data class SessionRow(
        val accountId: Long,
        val lastSeen: Long,
        val expires: Long,
        val username: String,
        val rights: String?,
    )

    companion object {
        const val IDLE_TIMEOUT_MS = 60 * 60_000L
        const val MAX_LIFETIME_MS = 12 * 60 * 60_000L
        private const val TOKEN_BYTES = 32
        private const val MAX_USER_AGENT = 512
    }
}

fun hasBlockingPunishment(conn: Connection, accountId: Long): Boolean =
    conn.prepareStatement(OpenRuneSql.text("central/admin/active_block_punishment.sql")).use { ps ->
        ps.setLong(1, accountId)
        ps.executeQuery().use { it.next() }
    }

fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
