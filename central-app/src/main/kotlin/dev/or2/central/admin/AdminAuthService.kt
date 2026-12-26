package dev.or2.central.admin

import dev.or2.central.account.AccountNameAuthPolicy
import dev.or2.central.account.AccountNameWorldLinkPrecheck
import dev.or2.central.account.AccountNameWorldLinkPrecheckResult
import dev.or2.central.auth.PasswordHasher
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import javax.sql.DataSource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.slf4j.Logger

sealed interface AuthResult {
    data class Ok(val principal: AdminPrincipal, val rawToken: String) : AuthResult

    data class Fail(val status: Int, val message: String) : AuthResult
}

class AdminAuthService(
    private val dataSource: DataSource,
    private val hasher: PasswordHasher,
    private val sessions: AdminSessionService,
    private val throttle: LoginThrottle,
    private val audit: AdminAuditRepository,
    private val setupCode: SetupCode,
    private val badWordRoots: () -> Set<String>,
) {
    fun needsOwner(): Boolean = dataSource.connection.use { ownerCount(it) == 0L }

    fun logSetupCodeIfNeeded(log: Logger) {
        if (needsOwner()) {
            log.warn("No panel owner yet. Admin setup code: {}", setupCode.value)
        }
    }

    fun setup(code: String, username: String, password: String, ip: String?, userAgent: String?): AuthResult {
        val throttleIp = ip ?: "unknown"
        if (throttle.isBlocked(SETUP_THROTTLE_NAME, throttleIp)) return THROTTLED
        if (!setupCode.matches(code)) {
            throttle.recordFailure(SETUP_THROTTLE_NAME, throttleIp)
            return WRONG_CODE
        }
        if (password.length > MAX_PASSWORD) return INVALID
        val canonical = canonicalName(username) ?: return AuthResult.Fail(400, "This name is not allowed")
        return inTransaction { conn ->
            conn.prepareStatement(OpenRuneSql.text("central/admin/account_lock_owner_setup.sql")).use { it.executeQuery().close() }
            if (ownerCount(conn) > 0) return@inTransaction ALREADY_OWNER
            val existing = findForUpdate(conn, canonical)
            val (accountId, name) =
                if (existing == null) {
                    validatePassword(password)?.let { return@inTransaction it }
                    if (collisionTaken(conn, canonical)) return@inTransaction AuthResult.Fail(409, "This name is already in use")
                    insertAccount(conn, canonical, hasher.hash(password), rightsColumnFor(AdminRank.OWNER, "")) to canonical
                } else {
                    if (!hasher.verify(existing.passwordHash, password)) return@inTransaction INVALID
                    if (hasBlockingPunishment(conn, existing.id)) return@inTransaction BLOCKED
                    updateRights(conn, existing.id, rightsColumnFor(AdminRank.OWNER, existing.rights))
                    existing.id to existing.username
                }
            audit.insert(conn, accountId, name, "setup.owner", accountId, buildJsonObject { put("newAccount", JsonPrimitive(existing == null)) })
            val token = sessions.create(accountId, ip, userAgent, conn)
            AuthResult.Ok(AdminPrincipal(accountId, name, AdminRank.OWNER, sha256Hex(token)), token)
        }
    }

    fun login(username: String, password: String, ip: String, userAgent: String?): AuthResult {
        if (throttle.isBlocked(username, ip)) return THROTTLED
        if (password.length > MAX_PASSWORD) return fail(username, ip)
        val canonical = canonicalName(username) ?: return failAfterDummyCheck(username, password, ip)
        val account = dataSource.connection.use { findForUpdate(it, canonical, lock = false) }
            ?: return failAfterDummyCheck(username, password, ip)
        if (!hasher.verify(account.passwordHash, password)) return fail(username, ip)
        val rank = AdminRank.fromRightsColumn(account.rights)
        if (!rank.isAtLeast(AdminRank.MOD)) return fail(username, ip)
        return inTransaction { conn ->
            if (hasBlockingPunishment(conn, account.id)) return@inTransaction BLOCKED
            if (account.forumUserId == null && hasher.shouldUpgrade(account.passwordHash)) updatePassword(conn, account.id, hasher.hash(password))
            throttle.recordSuccess(username, ip)
            audit.insert(conn, account.id, account.username, "login", account.id, buildJsonObject { put("ip", JsonPrimitive(ip)) })
            val token = sessions.create(account.id, ip, userAgent, conn)
            AuthResult.Ok(AdminPrincipal(account.id, account.username, rank, sha256Hex(token)), token)
        }
    }

    /** Spends the same hashing time as a real check, so response time doesn't reveal whether a name exists. */
    private fun failAfterDummyCheck(username: String, password: String, ip: String): AuthResult {
        hasher.verify(dummyHash, password)
        return fail(username, ip)
    }

    private val dummyHash: String by lazy { hasher.hash("dummy-password-for-timing") }

    private fun fail(username: String, ip: String): AuthResult {
        throttle.recordFailure(username, ip)
        return INVALID
    }

    private fun canonicalName(raw: String): String? =
        when (val pre = AccountNameWorldLinkPrecheck.evaluateRawUsernameForLogin(raw, badWordRoots())) {
            is AccountNameWorldLinkPrecheckResult.Ok -> pre.canonical
            else -> null
        }

    private fun <T> inTransaction(block: (Connection) -> T): T =
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            try {
                block(conn).also { conn.commit() }
            } catch (t: Throwable) {
                conn.rollback()
                throw t
            }
        }

    private data class AccountRecord(val id: Long, val username: String, val passwordHash: String, val rights: String?, val forumUserId: Int?)

    private fun findForUpdate(conn: Connection, canonical: String, lock: Boolean = true): AccountRecord? {
        val sql = if (lock) "central/admin/account_by_login_for_update.sql" else "central/account/find_by_username.sql"
        return conn.prepareStatement(OpenRuneSql.text(sql)).use { ps ->
            ps.setString(1, canonical.lowercase())
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@use null
                AccountRecord(rs.getLong("id"), rs.getString("username"), rs.getString("password_hash"), rs.getString("rights"), rs.getObject("forum_user_id") as Int?)
            }
        }
    }

    private fun collisionTaken(conn: Connection, canonical: String): Boolean {
        val key = AccountNameAuthPolicy.collisionKey(canonical)
        if (key.isEmpty()) return false
        return conn.prepareStatement(OpenRuneSql.text("central/account/collision_key_taken.sql")).use { ps ->
            ps.setString(1, key)
            ps.executeQuery().use { it.next() }
        }
    }

    private fun insertAccount(conn: Connection, name: String, hash: String, rights: String): Long =
        conn.prepareStatement(OpenRuneSql.text("central/admin/account_insert_returning.sql")).use { ps ->
            ps.setString(1, name)
            ps.setString(2, hash)
            ps.setString(3, rights)
            ps.executeQuery().use { rs ->
                rs.next()
                rs.getLong(1)
            }
        }

    private fun updatePassword(conn: Connection, accountId: Long, hash: String) {
        conn.prepareStatement(OpenRuneSql.text("central/account/update_password_hash.sql")).use { ps ->
            ps.setString(1, hash)
            ps.setTimestamp(2, java.sql.Timestamp(System.currentTimeMillis()))
            ps.setLong(3, accountId)
            ps.executeUpdate()
        }
    }

    companion object {
        const val MIN_PASSWORD = 6
        const val MAX_PASSWORD = 256
        private const val SETUP_THROTTLE_NAME = "#setup"
        val INVALID = AuthResult.Fail(401, "Wrong name or password")
        private val WRONG_CODE = AuthResult.Fail(403, "Wrong setup code")
        private val ALREADY_OWNER = AuthResult.Fail(409, "There is already an owner")
        private val BLOCKED = AuthResult.Fail(403, "This account is blocked")
        private val THROTTLED = AuthResult.Fail(429, "Too many attempts, try again in a minute")

        fun validatePassword(password: String): AuthResult.Fail? =
            when {
                password.length < MIN_PASSWORD -> AuthResult.Fail(400, "Password must be at least $MIN_PASSWORD characters")
                password.length > MAX_PASSWORD -> AuthResult.Fail(400, "Password is too long")
                else -> null
            }
    }
}

fun ownerCount(conn: Connection): Long =
    conn.prepareStatement(OpenRuneSql.text("central/admin/owner_count.sql")).use { ps ->
        ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
    }

fun updateRights(conn: Connection, accountId: Long, rights: String) {
    conn.prepareStatement(OpenRuneSql.text("central/admin/account_update_rights.sql")).use { ps ->
        ps.setString(1, rights)
        ps.setLong(2, accountId)
        ps.executeUpdate()
    }
}
