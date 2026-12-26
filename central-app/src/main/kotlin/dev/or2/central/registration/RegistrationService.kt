package dev.or2.central.registration

import dev.or2.central.account.AccountNameAuthPolicy
import dev.or2.central.admin.AdminAuditRepository
import dev.or2.central.admin.inTransaction
import dev.or2.central.auth.ForumPasswordHash
import dev.or2.central.db.repositories.AccountRepository
import dev.or2.central.display.DisplayNameFormatResult
import dev.or2.sql.OpenRuneSql
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import javax.sql.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Rolls back the transaction it is thrown in and becomes the HTTP error answer. */
class RegistrationFailure(
    val status: Int,
    val code: String,
    override val message: String,
    val reason: String? = null,
) : RuntimeException(message)

@Serializable
data class NameCheck(
    val ok: Boolean,
    val canonical: String? = null,
    val displayName: String? = null,
    val code: String? = null,
    val message: String? = null,
)

@Serializable
data class CreatedAccount(val accountId: Long, val canonical: String, val displayName: String)

class RegistrationService(
    private val dataSource: DataSource,
    private val audit: AdminAuditRepository,
    private val accounts: AccountRepository = AccountRepository(dataSource),
    private val badWordRoots: () -> Set<String>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun checkName(username: String): NameCheck {
        val trimmed = username.trim()
        if (trimmed.length > AccountNameAuthPolicy.MAX_RAW_UTF_BYTES) {
            return refused(DisplayNameFormatResult.TooLong(trimmed.length), "too_long")
        }
        val canonical = AccountNameAuthPolicy.canonicalize(trimmed)
        when (val result = AccountNameAuthPolicy.validateCanonical(canonical, badWordRoots())) {
            DisplayNameFormatResult.Ok -> Unit
            DisplayNameFormatResult.Empty -> return refused(result, "empty")
            is DisplayNameFormatResult.TooLong -> return refused(result, "too_long")
            DisplayNameFormatResult.ContainsMod -> return refused(result, "contains_mod")
            is DisplayNameFormatResult.Deceptive -> return refused(result, "deceptive")
            is DisplayNameFormatResult.Profanity -> return refused(result, "profanity")
            DisplayNameFormatResult.InvalidLoginCharacters -> return refused(result, "illegal_characters")
        }
        // The game client cannot type anything else, and the name-taken query only compares ASCII.
        if (canonical.any { it.code > ASCII_MAX }) {
            return refused(DisplayNameFormatResult.InvalidLoginCharacters, "illegal_characters")
        }
        if (accounts.collisionKeyTaken(AccountNameAuthPolicy.collisionKey(canonical))) {
            return NameCheck(ok = false, code = "taken", message = TAKEN_MESSAGE)
        }
        val displayName = toDisplayName(canonical)
        if (!displayName.equals(username, ignoreCase = true)) {
            return NameCheck(ok = false, code = "cleaned", message = CLEANED_MESSAGE, displayName = displayName)
        }
        return NameCheck(ok = true, canonical = canonical, displayName = displayName)
    }

    fun create(username: String, passwordHash: String, email: String): CreatedAccount {
        val check = checkName(username)
        if (!check.ok) {
            if (check.code == "taken") throw nameTaken()
            throw RegistrationFailure(400, "invalid_name", check.message.orEmpty(), check.code)
        }
        requireHash(passwordHash)
        requireEmail(email)
        val displayName = check.displayName!!
        val key = AccountNameAuthPolicy.collisionKey(displayName)
        return dataSource.inTransaction { conn ->
            conn.queryOne("name_lock", key) { }
            if (accounts.collisionKeyTaken(key)) throw nameTaken()
            val now = Timestamp(clock())
            val id =
                conn.queryOne("account_insert_pending", displayName, passwordHash, email, now, now) { it.getLong(1) }
                    ?: throw nameTaken()
            audit(conn, "registration.create", id) {
                put("accountId", JsonPrimitive(id))
                put("name", JsonPrimitive(displayName))
            }
            CreatedAccount(id, check.canonical!!, displayName)
        }
    }

    fun link(accountId: Long, forumUserId: Int) {
        if (forumUserId <= 0) throw RegistrationFailure(400, "invalid_request", "Invalid forum user id")
        try {
            dataSource.inTransaction { conn ->
                val (state, linked) =
                    conn.queryOne("account_for_update", accountId) { it.getString(1) to it.intOrNull(2) }
                        ?: throw notFound()
                if (linked == forumUserId) return@inTransaction
                // Accounts from before registration can never be claimed by a forum user.
                if (linked != null || state == null) throw alreadyLinked()
                conn.update("account_link", forumUserId, Timestamp(clock()), accountId)
                audit(conn, "registration.link", accountId) {
                    put("accountId", JsonPrimitive(accountId))
                    put("forumUserId", JsonPrimitive(forumUserId))
                }
            }
        } catch (e: SQLException) {
            if (e.sqlState == UNIQUE_VIOLATION) throw alreadyLinked()
            throw e
        }
    }

    fun activate(forumUserId: Int) =
        changeByForumId(forumUserId, "registration.activate") { conn, id ->
            conn.update("account_activate", Timestamp(clock()), id)
        }

    fun setPassword(forumUserId: Int, passwordHash: String) {
        requireHash(passwordHash)
        changeByForumId(forumUserId, "registration.password") { conn, id ->
            conn.update("account_set_password", passwordHash, Timestamp(clock()), id, passwordHash)
        }
    }

    fun setEmail(forumUserId: Int, email: String) {
        requireEmail(email)
        changeByForumId(forumUserId, "registration.email") { conn, id ->
            conn.update("account_set_email", email, Timestamp(clock()), id, email)
        }
    }

    /** Undoes [create] when the forum could not save its own user. Repeating it is harmless. */
    fun rollback(accountId: Long) {
        dataSource.inTransaction { conn ->
            val (state, linked) =
                conn.queryOne("account_for_update", accountId) { it.getString(1) to it.intOrNull(2) }
                    ?: return@inTransaction
            if (state != "pending" || linked != null) {
                throw RegistrationFailure(409, "not_pending", "This account can no longer be removed")
            }
            conn.update("account_delete", accountId)
            audit(conn, "registration.rollback", null) { put("accountId", JsonPrimitive(accountId)) }
        }
    }

    /** Removes registrations that never got a forum user, so their names become free again. */
    fun deleteOrphans(): Int =
        dataSource.inTransaction { conn ->
            val removed =
                conn.queryList("orphans_delete", Timestamp(clock() - ORPHAN_AGE_MS)) { it.getLong(1) to it.getString(2) }
            for ((id, name) in removed) {
                audit(conn, "registration.cleanup", null, actor = "central") {
                    put("accountId", JsonPrimitive(id))
                    put("name", JsonPrimitive(name))
                }
            }
            removed.size
        }

    private fun changeByForumId(forumUserId: Int, action: String, change: (Connection, Long) -> Int) {
        dataSource.inTransaction { conn ->
            val id = conn.queryOne("account_by_forum_id", forumUserId) { it.getLong(1) } ?: throw notFound()
            if (change(conn, id) > 0) {
                audit(conn, action, id) { put("forumUserId", JsonPrimitive(forumUserId)) }
            }
        }
    }

    private fun requireHash(hash: String) {
        if (!ForumPasswordHash.isAllowed(hash)) {
            throw RegistrationFailure(400, "invalid_hash", "Password hash not accepted")
        }
    }

    private fun requireEmail(email: String) {
        val at = email.indexOf('@')
        val valid =
            email.length <= MAX_EMAIL &&
                at > 0 &&
                at == email.lastIndexOf('@') &&
                at < email.length - 1 &&
                email.none { it.isWhitespace() || it.isISOControl() }
        if (!valid) throw RegistrationFailure(400, "invalid_email", "Invalid e-mail address")
    }

    private fun audit(
        conn: Connection,
        action: String,
        target: Long?,
        actor: String = "forum",
        details: JsonObjectBuilder.() -> Unit,
    ) {
        audit.insert(conn, null, actor, action, target, buildJsonObject(details))
    }

    private fun refused(reason: DisplayNameFormatResult, code: String): NameCheck {
        val lines = AccountNameAuthPolicy.policyScriptLines(reason)
        val message = lines.toList().filter { it.isNotBlank() }.joinToString(" ")
        return NameCheck(ok = false, code = code, message = message)
    }

    private fun nameTaken() = RegistrationFailure(409, "name_taken", TAKEN_MESSAGE)

    private fun notFound() = RegistrationFailure(404, "not_found", "Account not found")

    private fun alreadyLinked() = RegistrationFailure(409, "already_linked", "Already linked")

    companion object {
        const val ORPHAN_AGE_MS = 24 * 60 * 60 * 1000L
        private const val MAX_EMAIL = 254
        private const val ASCII_MAX = 127
        private const val UNIQUE_VIOLATION = "23505"
        private const val TAKEN_MESSAGE = "That name is already taken."
        private const val CLEANED_MESSAGE = "That name contains characters or spacing the game does not allow."

        /** Must match `toDisplayName` in the game server's `AccountLoadResponseHook`. */
        fun toDisplayName(name: String): String =
            name.trim().split(Regex(" +")).joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
    }
}

private fun Connection.prepare(name: String, params: Array<out Any>) =
    prepareStatement(OpenRuneSql.text("central/registration/$name.sql")).also { ps ->
        params.forEachIndexed { i, value -> ps.setObject(i + 1, value) }
    }

private fun <T> Connection.queryList(name: String, vararg params: Any, map: (ResultSet) -> T): List<T> =
    prepare(name, params).use { ps ->
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
    }

private fun <T> Connection.queryOne(name: String, vararg params: Any, map: (ResultSet) -> T): T? =
    queryList(name, *params, map = map).firstOrNull()

private fun Connection.update(name: String, vararg params: Any): Int = prepare(name, params).use { it.executeUpdate() }

private fun ResultSet.intOrNull(column: Int): Int? = getInt(column).takeUnless { wasNull() }
